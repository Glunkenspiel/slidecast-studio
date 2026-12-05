(() => {
  'use strict';

  const WPM = 140;
  const LAYOUT_HINTS = {
    'title': 'Short metadata/takeaway chips shown under the hero subtitle.',
    'split-comparison': 'Use "Left point | Right point" to populate the side-by-side cards.',
    'flowchart': 'Use "Stage Name: Short description" for each connected node.',
    'two-column-table': 'Use "Dimension | Key detail or metric" for each table row.',
    'numbered-steps': 'Use "Step Headline: Concise explanation" for each numbered card.',
  };

  const state = {
    stage: 1,
    env: null,
    voices: [],
    sampleDeck: null,
    deckId: null,
    themeInput: '',
    storyInput: '',
    voice: 'en-US-AndrewNeural',
    ttsProvider: 'edge',
    slideTheme: 'obsidian',
    plan: null, // { deck_title, slides: [...] }
    apiKey: localStorage.getItem('slidecast_gemini_key') || '',
    model: localStorage.getItem('slidecast_gemini_model') || 'gemini-3.5-flash',
    eventSource: null,
    previewTimers: new Map(),
  };

  // DOM helpers
  const $ = (id) => document.getElementById(id);

  function showToast(message, type = 'info') {
    const el = $('toast');
    el.textContent = message;
    el.className = `toast ${type}`;
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => el.classList.add('hidden'), 3800);
  }

  function countWords(text) {
    const trimmed = (text || '').trim();
    return trimmed ? trimmed.split(/\s+/).length : 0;
  }

  function formatSeconds(sec) {
    const total = Math.max(0, Math.round(sec));
    const m = Math.floor(total / 60);
    const s = total % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
  }

  function setStage(stageNum) {
    state.stage = stageNum;
    [1, 2, 3].forEach((n) => {
      $(`stage-${n}`).classList.toggle('active', n === stageNum);
      $(`nav-stage-${n}`).classList.toggle('active', n === stageNum);
    });
    const hasPlan = Boolean(state.plan && state.plan.slides && state.plan.slides.length > 0);
    $('nav-stage-2').disabled = !hasPlan;
    $('nav-stage-3').disabled = !hasPlan;

    if (stageNum === 2 && hasPlan) {
      renderStage2();
    } else if (stageNum === 3 && hasPlan) {
      renderStage3Summary();
    }
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  function populateVoiceSelects() {
    const optionsHtml = state.voices
      .map(
        (v) =>
          `<option value="${v.id}">${v.name} (${v.gender}, ${v.accent}) — ${v.style}</option>`
      )
      .join('');
    $('input-voice').innerHTML = optionsHtml;
    $('render-voice-select').innerHTML = optionsHtml;
    $('input-voice').value = state.voice;
    $('render-voice-select').value = state.voice;
  }

  function renderEnvironmentStatus() {
    const env = state.env;
    if (!env) return;

    const pill = $('env-status-pill');
    const label = $('env-status-label');
    if (env.ready_to_render) {
      pill.className = 'env-pill ready';
      label.textContent = 'Render Ready';
    } else {
      pill.className = 'env-pill warn';
      label.textContent = 'Setup Needed';
    }

    const gcpAvail = env.tts.gcp_tts.available;
    const gcpOpt = $('opt-gcp-tts');
    gcpOpt.disabled = !gcpAvail;
    gcpOpt.textContent = gcpAvail
      ? 'Google Cloud TTS (Credentials Detected)'
      : 'Google Cloud TTS (Set GOOGLE_APPLICATION_CREDENTIALS)';

    const hasKey = env.gemini.api_key_in_env || Boolean(state.apiKey);
    const rows = [
      {
        name: 'FFmpeg',
        ok: env.ffmpeg.installed,
        text: env.ffmpeg.installed ? 'INSTALLED' : 'MISSING',
      },
      {
        name: 'Playwright Chromium',
        ok: env.playwright.chromium_ready,
        text: env.playwright.chromium_ready ? 'READY' : 'MISSING',
      },
      {
        name: 'Edge Neural TTS',
        ok: env.tts.edge_tts_installed,
        text: env.tts.edge_tts_installed ? 'READY' : 'MISSING',
      },
      {
        name: 'Gemini API Key',
        ok: hasKey,
        warn: !hasKey,
        text: hasKey ? (env.gemini.api_key_in_env ? 'ENV SET' : 'SETTINGS') : 'ADD IN SETTINGS',
      },
    ];

    const html = rows
      .map((r) => {
        const cls = r.ok ? 'badge-ok' : r.warn ? 'badge-warn' : 'badge-err';
        return `<div class="env-row"><span>${r.name}</span><span class="${cls}">${r.text}</span></div>`;
      })
      .join('');

    $('env-mini-list').innerHTML = html;
    $('settings-env-details').innerHTML = html;
  }

  async function init() {
    $('setting-api-key').value = state.apiKey;
    $('setting-model').value = state.model;

    try {
      const res = await fetch('/api/health');
      const data = await res.json();
      state.env = data.environment;
      state.voices = data.voices || [];
      state.sampleDeck = data.sample_deck;
      populateVoiceSelects();
      renderEnvironmentStatus();
    } catch (err) {
      showToast('Failed to connect to local FastAPI server.', 'error');
    }

    // Check for saved deck
    try {
      const res = await fetch('/api/decks/latest');
      const data = await res.json();
      if (data.found && data.data && data.data.plan) {
        $('btn-resume-saved').classList.remove('hidden');
        $('btn-resume-saved').onclick = () => {
          state.deckId = data.data.deck_id;
          state.plan = data.data.plan;
          state.voice = data.data.voice || state.voice;
          state.slideTheme = data.data.slide_theme || state.slideTheme;
          $('input-voice').value = state.voice;
          $('render-voice-select').value = state.voice;
          $('stage2-theme-select').value = state.slideTheme;
          setStage(2);
          showToast('Loaded your last saved deck.', 'success');
        };
      }
    } catch (_) {
      // Ignore
    }
  }

  // Stage 1: Duration slider live feedback
  function updateDurationMeta() {
    const mins = Number($('input-duration').value);
    const words = mins * WPM;
    const slides = Math.max(3, Math.min(14, Math.round(words / 120)));
    $('duration-val').textContent = `${mins} min`;
    $('duration-meta').textContent = `${mins} min · ~${slides} slides · ~${words} words`;
  }

  $('input-duration').addEventListener('input', updateDurationMeta);
  updateDurationMeta();

  $('input-voice').addEventListener('change', (e) => {
    state.voice = e.target.value;
    $('render-voice-select').value = state.voice;
  });

  $('render-voice-select').addEventListener('change', (e) => {
    state.voice = e.target.value;
    $('input-voice').value = state.voice;
  });

  $('input-slide-theme').addEventListener('change', (e) => {
    state.slideTheme = e.target.value;
    $('stage2-theme-select').value = state.slideTheme;
  });

  $('stage2-theme-select').addEventListener('change', (e) => {
    state.slideTheme = e.target.value;
    $('input-slide-theme').value = state.slideTheme;
    refreshAllPreviews();
  });

  // Voice audition
  $('btn-preview-voice').addEventListener('click', async () => {
    const btn = $('btn-preview-voice');
    btn.disabled = true;
    btn.textContent = 'Loading...';
    try {
      const res = await fetch('/api/preview-voice', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          voice: $('input-voice').value,
          tts_provider: 'edge',
        }),
      });
      if (!res.ok) throw new Error(await res.text());
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const audio = $('voice-preview-audio');
      audio.src = url;
      await audio.play();
    } catch (err) {
      showToast(`Voice preview failed: ${err.message}`, 'error');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Audition Voice';
    }
  });

  // Load Sample Deck
  $('btn-load-sample').addEventListener('click', () => {
    if (!state.sampleDeck) return;
    state.plan = JSON.parse(JSON.stringify(state.sampleDeck));
    state.themeInput = state.plan.deck_title;
    state.storyInput = 'Sample narrated presentation deck';
    setStage(2);
    showToast('Loaded sample 4-slide deck. Edit anything or jump straight to Render!', 'success');
  });

  // Generate Storyboard & Script via Gemini
  $('brief-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const theme = $('input-theme').value.trim();
    const story = $('input-story').value.trim();
    if (!theme || !story) return;

    const btn = $('btn-generate');
    btn.disabled = true;
    btn.textContent = 'Generating with Gemini...';

    try {
      const res = await fetch('/api/generate', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          theme,
          story_angle: story,
          target_duration_minutes: Number($('input-duration').value),
          voice: $('input-voice').value,
          api_key: state.apiKey || null,
          model: state.model || 'gemini-3.5-flash',
        }),
      });
      const data = await res.json();
      if (!res.ok) {
        throw new Error(data.detail || 'Generation failed.');
      }
      state.themeInput = theme;
      state.storyInput = story;
      state.plan = data;
      setStage(2);
      showToast(`Generated ${data.slides.length} slides! Review & tweak below.`, 'success');
    } catch (err) {
      showToast(err.message, 'error');
      if (String(err.message).includes('GEMINI_API_KEY')) {
        openSettings();
      }
    } finally {
      btn.disabled = false;
      btn.textContent = 'Generate Storyboard & Script';
    }
  });

  // Stage 2: Render editable slide cards
  function updateDeckStats() {
    if (!state.plan) return;
    const slides = state.plan.slides;
    const totalWords = slides.reduce((sum, s) => sum + countWords(s.narration_script), 0);
    const estSec = (totalWords / WPM) * 60 + slides.length * 0.55;
    $('deck-stats').textContent = `${slides.length} slides · ${totalWords} words · ~${formatSeconds(estSec)} at ${WPM} WPM`;
  }

  function scalePreviewIframe(outer, iframe) {
    const w = outer.clientWidth;
    if (w > 0) {
      iframe.style.transform = `scale(${w / 1920})`;
    }
  }

  function scheduleSlidePreview(slideIdx) {
    clearTimeout(state.previewTimers.get(slideIdx));
    const timer = setTimeout(() => updateSlidePreview(slideIdx), 140);
    state.previewTimers.set(slideIdx, timer);
  }

  async function updateSlidePreview(slideIdx) {
    if (!state.plan || !state.plan.slides[slideIdx]) return;
    const iframe = document.getElementById(`preview-iframe-${slideIdx}`);
    const outer = document.getElementById(`preview-outer-${slideIdx}`);
    if (!iframe || !outer) return;

    const slide = { ...state.plan.slides[slideIdx], slide_number: slideIdx + 1 };
    try {
      const res = await fetch('/api/preview-slide', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          slide,
          deck_title: state.plan.deck_title,
          total_slides: state.plan.slides.length,
          slide_theme: state.slideTheme,
        }),
      });
      if (!res.ok) return;
      const data = await res.json();
      iframe.srcdoc = data.html;
      scalePreviewIframe(outer, iframe);
    } catch (_) {
      // Ignore transient preview errors
    }
  }

  function refreshAllPreviews() {
    if (!state.plan) return;
    state.plan.slides.forEach((_, idx) => updateSlidePreview(idx));
  }

  window.addEventListener('resize', () => {
    if (!state.plan) return;
    state.plan.slides.forEach((_, idx) => {
      const iframe = document.getElementById(`preview-iframe-${idx}`);
      const outer = document.getElementById(`preview-outer-${idx}`);
      if (iframe && outer) scalePreviewIframe(outer, iframe);
    });
  });

  function renderStage2() {
    const plan = state.plan;
    if (!plan) return;

    $('deck-title-input').value = plan.deck_title;
    $('stage2-theme-select').value = state.slideTheme;
    updateDeckStats();

    const container = $('slides-container');
    container.innerHTML = '';

    plan.slides.forEach((slide, idx) => {
      slide.slide_number = idx + 1;
      const words = countWords(slide.narration_script);
      const estSec = (words / WPM) * 60;

      const card = document.createElement('article');
      card.className = 'slide-card';
      card.innerHTML = `
        <div class="slide-card-head">
          <span class="slide-num-pill">SLIDE ${String(idx + 1).padStart(2, '0')}</span>
          <div class="slide-card-actions">
            <button type="button" class="btn-icon" data-action="up" title="Move up" ${idx === 0 ? 'disabled' : ''}>&uarr;</button>
            <button type="button" class="btn-icon" data-action="down" title="Move down" ${idx === plan.slides.length - 1 ? 'disabled' : ''}>&darr;</button>
            <button type="button" class="btn btn-sm btn-danger-ghost" data-action="delete" ${plan.slides.length <= 1 ? 'disabled' : ''}>Delete Slide</button>
          </div>
        </div>
        <div class="slide-card-body">
          <div class="slide-fields">
            <div class="slide-top-inputs">
              <div class="field">
                <label>Slide Title</label>
                <input type="text" data-field="title" value="${escapeAttr(slide.title)}" />
              </div>
              <div class="field">
                <label>Layout Type</label>
                <select data-field="layout_type">
                  ${['title', 'split-comparison', 'flowchart', 'two-column-table', 'numbered-steps']
                    .map((lt) => `<option value="${lt}" ${slide.layout_type === lt ? 'selected' : ''}>${lt}</option>`)
                    .join('')}
                </select>
              </div>
            </div>

            <div class="field">
              <label>Subtitle</label>
              <input type="text" data-field="subtitle" value="${escapeAttr(slide.subtitle)}" />
            </div>

            <div class="field">
              <label>
                On-Screen Bullet Points / Visual Data
                <button type="button" class="btn btn-sm btn-ghost" data-action="add-bullet">+ Add Item</button>
              </label>
              <span class="field-hint" data-role="layout-hint">${LAYOUT_HINTS[slide.layout_type] || ''}</span>
              <div class="bullets-list" data-role="bullets-list"></div>
            </div>

            <div class="field">
              <label>
                <span>TTS Narration Script</span>
                <span class="mono-meta" data-role="script-meta">${words} words · ~${formatSeconds(estSec)}</span>
              </label>
              <textarea rows="4" data-field="narration_script">${escapeHtml(slide.narration_script)}</textarea>
            </div>
          </div>

          <div class="preview-column">
            <div class="preview-label">
              <span>Live 1920&times;1080 Slide Preview</span>
              <span class="mono-meta">16:9 HD</span>
            </div>
            <div class="preview-frame-outer" id="preview-outer-${idx}">
              <iframe class="preview-iframe" id="preview-iframe-${idx}" sandbox="allow-same-origin" title="Slide ${idx + 1} preview"></iframe>
            </div>
            <div class="regen-box">
              <input type="text" data-role="regen-note" placeholder="Optional tweak note (e.g., make punchier, add metrics)..." />
              <button type="button" class="btn btn-sm btn-secondary" data-action="regen">Regenerate This Slide</button>
            </div>
          </div>
        </div>
      `;

      // Render editable visual_elements list
      const bulletsList = card.querySelector('[data-role="bullets-list"]');
      function renderBullets() {
        bulletsList.innerHTML = '';
        slide.visual_elements.forEach((item, bIdx) => {
          const row = document.createElement('div');
          row.className = 'bullet-row';
          row.innerHTML = `
            <input type="text" value="${escapeAttr(item)}" />
            <button type="button" class="btn-icon" title="Remove item">&times;</button>
          `;
          row.querySelector('input').addEventListener('input', (ev) => {
            slide.visual_elements[bIdx] = ev.target.value;
            scheduleSlidePreview(idx);
          });
          row.querySelector('button').addEventListener('click', () => {
            slide.visual_elements.splice(bIdx, 1);
            renderBullets();
            scheduleSlidePreview(idx);
          });
          bulletsList.appendChild(row);
        });
      }
      renderBullets();

      // Bind text/select inputs
      card.querySelector('[data-field="title"]').addEventListener('input', (ev) => {
        slide.title = ev.target.value;
        scheduleSlidePreview(idx);
      });
      card.querySelector('[data-field="subtitle"]').addEventListener('input', (ev) => {
        slide.subtitle = ev.target.value;
        scheduleSlidePreview(idx);
      });
      card.querySelector('[data-field="layout_type"]').addEventListener('change', (ev) => {
        slide.layout_type = ev.target.value;
        card.querySelector('[data-role="layout-hint"]').textContent = LAYOUT_HINTS[slide.layout_type] || '';
        scheduleSlidePreview(idx);
      });
      card.querySelector('[data-field="narration_script"]').addEventListener('input', (ev) => {
        slide.narration_script = ev.target.value;
        const w = countWords(slide.narration_script);
        card.querySelector('[data-role="script-meta"]').textContent = `${w} words · ~${formatSeconds((w / WPM) * 60)}`;
        updateDeckStats();
      });

      // Add bullet
      card.querySelector('[data-action="add-bullet"]').addEventListener('click', () => {
        slide.visual_elements.push('New point');
        renderBullets();
        scheduleSlidePreview(idx);
      });

      // Reorder / Delete
      card.querySelector('[data-action="up"]').addEventListener('click', () => {
        if (idx === 0) return;
        [plan.slides[idx - 1], plan.slides[idx]] = [plan.slides[idx], plan.slides[idx - 1]];
        renderStage2();
      });
      card.querySelector('[data-action="down"]').addEventListener('click', () => {
        if (idx >= plan.slides.length - 1) return;
        [plan.slides[idx + 1], plan.slides[idx]] = [plan.slides[idx], plan.slides[idx + 1]];
        renderStage2();
      });
      card.querySelector('[data-action="delete"]').addEventListener('click', () => {
        if (plan.slides.length <= 1) return;
        plan.slides.splice(idx, 1);
        renderStage2();
      });

      // Regenerate single slide
      card.querySelector('[data-action="regen"]').addEventListener('click', async (ev) => {
        const btn = ev.currentTarget;
        const note = card.querySelector('[data-role="regen-note"]').value.trim();
        btn.disabled = true;
        btn.textContent = 'Regenerating...';
        try {
          const res = await fetch('/api/regenerate-slide', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              deck_title: plan.deck_title,
              theme: state.themeInput,
              story_angle: state.storyInput,
              slide,
              all_slide_titles: plan.slides.map((s) => s.title),
              instructions: note,
              api_key: state.apiKey || null,
              model: state.model || 'gemini-3.5-flash',
            }),
          });
          const data = await res.json();
          if (!res.ok) throw new Error(data.detail || 'Slide regeneration failed.');
          plan.slides[idx] = data;
          renderStage2();
          showToast(`Slide ${idx + 1} regenerated.`, 'success');
        } catch (err) {
          showToast(err.message, 'error');
        } finally {
          btn.disabled = false;
          btn.textContent = 'Regenerate This Slide';
        }
      });

      container.appendChild(card);
      updateSlidePreview(idx);
    });
  }

  $('deck-title-input').addEventListener('input', (e) => {
    if (!state.plan) return;
    state.plan.deck_title = e.target.value;
    state.plan.slides.forEach((_, idx) => scheduleSlidePreview(idx));
  });

  $('btn-add-slide').addEventListener('click', () => {
    if (!state.plan) return;
    const num = state.plan.slides.length + 1;
    state.plan.slides.push({
      slide_number: num,
      title: `New Slide ${num}`,
      subtitle: 'Key supporting context for this section',
      layout_type: 'numbered-steps',
      visual_elements: [
        'First Point: Concise takeaway here',
        'Second Point: Supporting detail or metric',
        'Third Point: Actionable conclusion',
      ],
      narration_script:
        'Add your conversational narration script here. Aim for around one hundred and twenty words for a smooth fifty-second slide.',
    });
    renderStage2();
    showToast(`Added Slide ${num}.`, 'success');
  });

  $('btn-save-edits').addEventListener('click', async () => {
    if (!state.plan) return;
    try {
      const res = await fetch('/api/decks/save', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          deck_id: state.deckId,
          plan: state.plan,
          voice: state.voice,
          slide_theme: state.slideTheme,
        }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Save failed.');
      state.deckId = data.deck_id;
      showToast('Deck edits saved to local workspace.', 'success');
    } catch (err) {
      showToast(err.message, 'error');
    }
  });

  $('btn-go-render').addEventListener('click', () => setStage(3));
  $('btn-back-stage2').addEventListener('click', () => setStage(2));

  // Stage 3: Render Video
  function renderStage3Summary() {
    if (!state.plan) return;
    const slides = state.plan.slides;
    const totalWords = slides.reduce((sum, s) => sum + countWords(s.narration_script), 0);
    const estSec = (totalWords / WPM) * 60 + slides.length * 0.55;
    $('render-deck-title').textContent = state.plan.deck_title;
    $('render-deck-summary').textContent = `${slides.length} slides · ${totalWords} words · Est. runtime ~${formatSeconds(estSec)}`;
  }

  $('render-crossfade').addEventListener('input', (e) => {
    $('crossfade-val').textContent = `${Number(e.target.value).toFixed(2)}s`;
  });

  $('btn-render-video').addEventListener('click', async () => {
    if (!state.plan) return;
    if (state.eventSource) {
      state.eventSource.close();
      state.eventSource = null;
    }

    const btn = $('btn-render-video');
    btn.disabled = true;
    btn.textContent = 'Rendering Video...';

    const progressBox = $('render-progress-box');
    progressBox.classList.remove('hidden');
    $('render-stage-label').textContent = 'Starting render job...';
    $('render-percent-label').textContent = '0%';
    $('render-progress-fill').style.width = '0%';
    $('render-status-msg').textContent = '';
    $('render-log').textContent = '';

    try {
      const res = await fetch('/api/render', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          plan: state.plan,
          voice: $('render-voice-select').value,
          tts_provider: $('render-provider-select').value,
          slide_theme: state.slideTheme,
          burn_captions: $('render-captions-toggle').checked,
          crossfade_seconds: Number($('render-crossfade').value),
        }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Failed to start render.');

      const es = new EventSource(`/api/render/${data.job_id}/events`);
      state.eventSource = es;

      es.onmessage = (evt) => {
        const job = JSON.parse(evt.data);
        $('render-stage-label').textContent = job.stage;
        $('render-percent-label').textContent = `${job.percent}%`;
        $('render-progress-fill').style.width = `${job.percent}%`;
        $('render-status-msg').textContent = job.message;
        $('render-log').textContent = (job.logs || []).join('\n');
        $('render-log').scrollTop = $('render-log').scrollHeight;

        if (job.status === 'completed') {
          es.close();
          state.eventSource = null;
          btn.disabled = false;
          btn.textContent = 'Re-Render MP4 Video';
          $('video-placeholder').classList.add('hidden');
          $('video-ready').classList.remove('hidden');
          const player = $('final-video-player');
          player.src = `${job.video_url}?t=${Date.now()}`;
          player.load();
          $('btn-download-mp4').href = `${job.video_url}?download=1`;
          $('video-meta-info').textContent = `1920×1080 · H.264 / AAC · ${formatSeconds(job.duration_sec || 0)}`;
          showToast('MP4 video rendered successfully!', 'success');
        } else if (job.status === 'failed') {
          es.close();
          state.eventSource = null;
          btn.disabled = false;
          btn.textContent = 'Retry MP4 Render';
          showToast(job.error || 'Video render failed.', 'error');
        }
      };

      es.onerror = () => {
        es.close();
        state.eventSource = null;
        btn.disabled = false;
        btn.textContent = 'Generate MP4 Video';
      };
    } catch (err) {
      btn.disabled = false;
      btn.textContent = 'Generate MP4 Video';
      showToast(err.message, 'error');
    }
  });

  // Topbar stage navigation
  [1, 2, 3].forEach((n) => {
    $(`nav-stage-${n}`).addEventListener('click', () => setStage(n));
  });

  // Settings modal
  function openSettings() {
    $('settings-modal').classList.remove('hidden');
  }
  function closeSettings() {
    $('settings-modal').classList.add('hidden');
  }

  $('btn-open-settings').addEventListener('click', openSettings);
  $('btn-close-settings').addEventListener('click', closeSettings);
  $('settings-modal').addEventListener('click', (e) => {
    if (e.target === $('settings-modal')) closeSettings();
  });
  $('btn-save-settings').addEventListener('click', () => {
    state.apiKey = $('setting-api-key').value.trim();
    state.model = $('setting-model').value.trim() || 'gemini-3.5-flash';
    localStorage.setItem('slidecast_gemini_key', state.apiKey);
    localStorage.setItem('slidecast_gemini_model', state.model);
    renderEnvironmentStatus();
    closeSettings();
    showToast('Studio settings saved.', 'success');
  });

  function escapeHtml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;');
  }

  function escapeAttr(str) {
    return escapeHtml(str).replace(/"/g, '&quot;');
  }

  init();
})();

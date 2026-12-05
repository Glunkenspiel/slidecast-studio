(() => {
  'use strict';

  const WPM = 140;
  const LAYOUT_TYPES = [
    'title',
    'before-after-flip',
    'threshold-radar',
    'conductor-network',
    'value-inversion',
    'action-roadmap',
  ];
  const LAYOUT_HINTS = {
    'title': 'Opening hook: up to 3 focal promise labels (under 6 words each).',
    'before-after-flip': 'Stark contrast: old habit + tension vs. flipped mental model & 3 concise gains.',
    'threshold-radar': 'Visualizes the tipping point where the familiar habit breaks down (3 zone labels).',
    'conductor-network': 'Hub-and-spoke shift: central conductor headline directing 3 concise execution nodes.',
    'value-inversion': 'Inverts collapsing old cost vs. new leverage with 3 crisp pillar labels.',
    'action-roadmap': '3 sequential steps (under 6 words each) that lock in the new mental model.',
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
      if (!Array.isArray(slide.screen_visual_elements)) {
        slide.screen_visual_elements = [];
      }
      const words = countWords(slide.narration_script);
      const estSec = (words / WPM) * 60;
      const headWords = countWords(slide.screen_headline);
      const headLimitCls = headWords <= 8 ? 'limit-ok' : 'limit-over';

      const card = document.createElement('article');
      card.className = 'slide-card';
      card.innerHTML = `
        <div class="slide-card-head">
          <span class="slide-num-pill">SLIDE ${String(idx + 1).padStart(2, '0')} · TENSION-TO-FLIP</span>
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
                <label>Slide Concept Title</label>
                <input type="text" data-field="title" value="${escapeAttr(slide.title)}" />
              </div>
              <div class="field">
                <label>Epiphany Layout</label>
                <select data-field="layout_type">
                  ${LAYOUT_TYPES
                    .map((lt) => `<option value="${lt}" ${slide.layout_type === lt ? 'selected' : ''}>${lt}</option>`)
                    .join('')}
                </select>
              </div>
            </div>

            <div class="field">
              <label>
                <span>On-Screen Headline (Max 8 words)</span>
                <span class="mono-meta ${headLimitCls}" data-role="headline-meta">${headWords} / 8 words</span>
              </label>
              <input type="text" data-field="screen_headline" value="${escapeAttr(slide.screen_headline)}" />
            </div>

            <div class="epiphany-blueprint">
              <div class="blueprint-title">4-Step Tension-to-Flip Blueprint</div>
              <div class="blueprint-step">
                <label>1. Familiar Anchor (Everyday habit or belief)</label>
                <textarea rows="2" data-field="familiar_anchor">${escapeHtml(slide.familiar_anchor)}</textarea>
              </div>
              <div class="blueprint-step">
                <label>2. Cognitive Tension (Hidden bottleneck or contradiction)</label>
                <textarea rows="2" data-field="cognitive_tension">${escapeHtml(slide.cognitive_tension)}</textarea>
              </div>
              <div class="blueprint-step">
                <label>3. Visual Reframe (Stark metaphor or mental-model flip)</label>
                <textarea rows="2" data-field="visual_reframe">${escapeHtml(slide.visual_reframe)}</textarea>
              </div>
            </div>

            <div class="field">
              <label>
                <span>On-Screen Visual Labels (Max 3 · under 6 words each)</span>
                <button type="button" class="btn btn-sm btn-ghost" data-action="add-bullet" ${slide.screen_visual_elements.length >= 3 ? 'disabled' : ''}>+ Add Label</button>
              </label>
              <span class="field-hint" data-role="layout-hint">${LAYOUT_HINTS[slide.layout_type] || ''}</span>
              <div class="bullets-list" data-role="bullets-list"></div>
            </div>

            <div class="field">
              <label>
                <span>4. Tension-to-Flip Narration Script (~115 words)</span>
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
              <input type="text" data-role="regen-note" placeholder="Optional tweak note (e.g., sharpen the tension, bolder metaphor)..." />
              <button type="button" class="btn btn-sm btn-secondary" data-action="regen">Regenerate This Slide</button>
            </div>
          </div>
        </div>
      `;

      // Render editable screen_visual_elements list (max 3)
      const bulletsList = card.querySelector('[data-role="bullets-list"]');
      const addBulletBtn = card.querySelector('[data-action="add-bullet"]');
      function renderBullets() {
        bulletsList.innerHTML = '';
        addBulletBtn.disabled = slide.screen_visual_elements.length >= 3;
        slide.screen_visual_elements.forEach((item, bIdx) => {
          const wCount = countWords(item);
          const row = document.createElement('div');
          row.className = 'bullet-row';
          row.innerHTML = `
            <input type="text" value="${escapeAttr(item)}" placeholder="Concise label (under 6 words)" />
            <span class="mono-meta ${wCount < 6 ? 'limit-ok' : 'limit-over'}" data-role="lbl-count">${wCount}w</span>
            <button type="button" class="btn-icon" title="Remove label">&times;</button>
          `;
          row.querySelector('input').addEventListener('input', (ev) => {
            slide.screen_visual_elements[bIdx] = ev.target.value;
            const c = countWords(ev.target.value);
            const badge = row.querySelector('[data-role="lbl-count"]');
            badge.textContent = `${c}w`;
            badge.className = `mono-meta ${c < 6 ? 'limit-ok' : 'limit-over'}`;
            scheduleSlidePreview(idx);
          });
          row.querySelector('button').addEventListener('click', () => {
            slide.screen_visual_elements.splice(bIdx, 1);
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
      card.querySelector('[data-field="screen_headline"]').addEventListener('input', (ev) => {
        slide.screen_headline = ev.target.value;
        const hw = countWords(slide.screen_headline);
        const hm = card.querySelector('[data-role="headline-meta"]');
        hm.textContent = `${hw} / 8 words`;
        hm.className = `mono-meta ${hw <= 8 ? 'limit-ok' : 'limit-over'}`;
        scheduleSlidePreview(idx);
      });
      ['familiar_anchor', 'cognitive_tension', 'visual_reframe'].forEach((fieldName) => {
        card.querySelector(`[data-field="${fieldName}"]`).addEventListener('input', (ev) => {
          slide[fieldName] = ev.target.value;
          scheduleSlidePreview(idx);
        });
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

      // Add visual label (max 3)
      addBulletBtn.addEventListener('click', () => {
        if (slide.screen_visual_elements.length >= 3) return;
        slide.screen_visual_elements.push('Concise Visual Label');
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
      title: `Mental Shift ${num}`,
      layout_type: 'before-after-flip',
      familiar_anchor: 'Describe the everyday habit or default belief the viewer currently assumes is normal.',
      cognitive_tension: 'Expose the hidden bottleneck, compounding cost, or contradiction inside that habit.',
      visual_reframe: 'State the single stark metaphor or contrast that flips their mental model.',
      screen_headline: 'Flip the Default Mental Model',
      screen_visual_elements: [
        'Spot Hidden Friction',
        'Invert the Assumption',
        'Unlock New Leverage',
      ],
      narration_script:
        'Start by naming the habit your audience treats as normal, then build tension around why that approach quietly breaks down before delivering the clear aha flip.',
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
          include_intro: $('render-intro-toggle').checked,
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

  $('btn-preview-intro').addEventListener('click', () => {
    $('video-placeholder').classList.add('hidden');
    $('video-ready').classList.remove('hidden');
    const player = $('final-video-player');
    player.src = `/api/intro-preview.mp4?t=${Date.now()}`;
    player.load();
    player.play().catch(() => {});
    $('btn-download-mp4').href = '/api/intro-preview.mp4';
    $('video-meta-info').textContent = 'Conveyor Belt Intro Bumper · 1920×1080 · 3.60s + Jingle';
  });

  // Live Canvas Illumination-parody launch splash (floating bulb rides belt, falls off, cracks!)
  const splash = $('cb-splash');
  const splashCanvas = $('cb-splash-canvas');
  if (splash && splashCanvas) {
    const ctx = splashCanvas.getContext('2d');
    const shards = [[-130,-160],[-85,-205],[-45,-130],[28,-175],[70,-145],[115,-190],[145,-120]];
    let stopped = false;
    const dismiss = () => {
      if (stopped) return;
      stopped = true;
      splash.classList.add('fade-out');
      setTimeout(() => splash.classList.add('hidden'), 460);
    };
    splash.addEventListener('click', dismiss);
    const t0 = performance.now();
    function tick(now) {
      if (stopped) return;
      const t = (now - t0) / 1000;
      if (t >= 3.25) { dismiss(); return; }
      const impact = 2.05, cracked = t >= impact;
      const flick = (t >= 2.18 && t <= 2.24) || (t >= 2.34 && t <= 2.39);
      const lit = !cracked || flick;
      ctx.setTransform(0.5, 0, 0, 0.5, 0, 0);
      ctx.fillStyle = '#07090e'; ctx.fillRect(0, 0, 1920, 1080);
      const sg = ctx.createLinearGradient(960, 0, 960, 920);
      sg.addColorStop(0, `rgba(255,220,130,${lit ? 0.25 : 0.08})`);
      sg.addColorStop(1, 'rgba(7,9,14,0)');
      ctx.fillStyle = sg; ctx.beginPath(); ctx.moveTo(820,-20); ctx.lineTo(1100,-20); ctx.lineTo(1620,900); ctx.lineTo(300,900); ctx.closePath(); ctx.fill();
      ctx.strokeStyle = 'rgba(148,163,184,0.22)'; ctx.lineWidth = 3; ctx.beginPath(); ctx.moveTo(160,888); ctx.lineTo(1760,888); ctx.stroke();
      ctx.font = '900 92px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
      ctx.fillStyle = lit ? '#fff9eb' : '#dce3ee';
      if (!cracked) { ctx.fillText('CONVEYOR BELT', 960, 315); }
      else { ctx.fillText('CONVEYOR BEL', 922, 315); ctx.save(); ctx.translate(1312, 315); ctx.rotate(0.15); ctx.fillText('T', 0, 6); ctx.restore(); }
      const bL = 430, bR = 1310, bT = 660, bH = 52;
      ctx.strokeStyle = '#283244'; ctx.lineWidth = 14; ctx.beginPath(); ctx.moveTo(540,bT+bH); ctx.lineTo(510,888); ctx.moveTo(1190,bT+bH); ctx.lineTo(1220,888); ctx.stroke();
      ctx.fillStyle = '#151c27'; ctx.strokeStyle = lit ? '#eab308' : '#475569'; ctx.lineWidth = 4;
      ctx.beginPath(); ctx.roundRect(bL, bT, bR-bL, bH, 26); ctx.fill(); ctx.stroke();
      for (let rx = bL+46; rx <= bR-40; rx += 132) { ctx.strokeStyle = '#64748b'; ctx.lineWidth = 3; ctx.beginPath(); ctx.arc(rx, bT+26, 14, 0, 6.28); ctx.stroke(); }
      let bx, by, rot;
      if (t < 1.55) { const u = t/1.55; bx = 510 + u*822; by = 538 + Math.sin(t*8)*11; rot = Math.sin(t*5)*0.06; }
      else if (t < 1.68) { const u = (t-1.55)/0.13; bx = 1332 + u*26; by = 538 + u*8; rot = u*0.42; }
      else if (t < impact) { const u = (t-1.68)/(impact-1.68); bx = 1358 + u*66; by = 546 + u*u*306; rot = 0.42 + u*1.42; }
      else { bx = 1428; by = 852; rot = 1.84; }
      ctx.save(); ctx.translate(bx, by); ctx.rotate(rot);
      if (lit) { const g = ctx.createRadialGradient(0,-18,8,0,-18,190); g.addColorStop(0,'rgba(255,240,180,0.68)'); g.addColorStop(1,'rgba(255,180,40,0)'); ctx.fillStyle = g; ctx.beginPath(); ctx.arc(0,-18,190,0,6.28); ctx.fill(); }
      ctx.fillStyle = lit ? '#ffd666' : 'rgba(148,163,184,0.14)'; ctx.strokeStyle = lit ? '#fbbf24' : '#64748b'; ctx.lineWidth = 4;
      ctx.beginPath();
      if (!cracked) { ctx.arc(0,-24,46,2.45,6.97); ctx.lineTo(18,34); ctx.lineTo(-18,34); ctx.closePath(); }
      else { ctx.moveTo(-18,34); ctx.arc(0,-24,46,2.45,4.2); ctx.lineTo(-8,-46); ctx.lineTo(6,-64); ctx.lineTo(16,-38); ctx.lineTo(36,-48); ctx.lineTo(22,12); ctx.lineTo(18,34); ctx.closePath(); }
      ctx.fill(); ctx.stroke();
      ctx.fillStyle = '#334155'; ctx.fillRect(-18,34,36,20);
      ctx.restore();
      if (cracked) {
        const dt = Math.min(0.65, t - impact);
        ctx.fillStyle = 'rgba(226,240,255,0.7)';
        for (const [vx, vy] of shards) {
          const sx = 1428 + vx*2*dt, sy = Math.min(883, 855 + vy*2*dt + 680*dt*dt);
          ctx.fillRect(sx, sy, 14, 10);
        }
      }
      requestAnimationFrame(tick);
    }
    requestAnimationFrame(tick);
  }

  init();
})();

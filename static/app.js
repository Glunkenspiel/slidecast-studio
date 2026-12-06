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
    geminiVoices: [],
    sampleDeck: null,
    deckId: null,
    themeInput: '',
    storyInput: '',
    voice: 'en-US-ChristopherNeural',
    ttsProvider: 'edge',
    slideTheme: 'obsidian',
    plan: null, // { deck_title, slides: [...] }
    splashStyle: localStorage.getItem('slidecast_splash_style') || 'edison',
    ahaSfx: localStorage.getItem('slidecast_aha_sfx') || 'chime',
    bgmFitMode: localStorage.getItem('slidecast_bgm_fit_mode') || 'smart',
    bgmMusicBedSec: 60,
    bgmId: null,
    bgmVolume: 0.16,
    apiKey: localStorage.getItem('slidecast_gemini_key') || '',
    model: localStorage.getItem('slidecast_gemini_model') || 'gemini-1.5-pro',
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

  function hasGeminiKey() {
    const envHas = Boolean(state.env && state.env.gemini && state.env.gemini.api_key_in_env);
    return envHas || Boolean(state.apiKey && state.apiKey.trim());
  }

  function populateVoiceSelects() {
    const edgeHtml = state.voices
      .map(
        (v) =>
          `<option value="${v.id}">${v.name} (${v.gender}, ${v.accent}) — ${v.style}</option>`
      )
      .join('');
    const gemHtml = state.geminiVoices
      .map(
        (v) =>
          `<option value="${v.id}">${v.name} (${v.gender}, Studio AI) — ${v.style}</option>`
      )
      .join('');

    const inputSel = $('input-voice');
    if (gemHtml && hasGeminiKey()) {
      inputSel.innerHTML =
        `<optgroup label="Edge Neural (Free)">${edgeHtml}</optgroup>` +
        `<optgroup label="Gemini Studio AI">${gemHtml}</optgroup>`;
    } else {
      inputSel.innerHTML = edgeHtml;
    }

    const providerSel = $('render-provider-select');
    const activeProvider = (providerSel && providerSel.value) || state.ttsProvider || 'edge';
    const renderSel = $('render-voice-select');
    if (activeProvider === 'gemini' && gemHtml) {
      renderSel.innerHTML = gemHtml;
      if (!String(state.voice || '').startsWith('gemini:')) {
        state.voice = state.geminiVoices[0].id;
      }
      renderSel.value = state.voice;
    } else {
      renderSel.innerHTML = edgeHtml;
      if (!state.voices.some((v) => v.id === state.voice) && state.voices.length > 0) {
        state.voice = state.voices[0].id;
      }
      renderSel.value = state.voice;
    }

    if ([...inputSel.options].some((o) => o.value === state.voice)) {
      inputSel.value = state.voice;
    } else if (inputSel.options.length > 0) {
      inputSel.value = inputSel.options[0].value;
    }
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

    const hasKey = hasGeminiKey();
    const gemOpt = $('opt-gemini-tts');
    if (gemOpt) {
      gemOpt.disabled = !hasKey;
      gemOpt.textContent = hasKey
        ? 'Gemini Studio AI (Ready — API Key Active)'
        : 'Gemini Studio AI (Add Gemini API Key in Settings)';
    }
    if ($('render-provider-select') && $('render-provider-select').value === 'gemini' && !hasKey) {
      $('render-provider-select').value = 'edge';
      state.ttsProvider = 'edge';
    }

    const gcpAvail = env.tts.gcp_tts.available;
    const gcpOpt = $('opt-gcp-tts');
    gcpOpt.disabled = !gcpAvail;
    gcpOpt.textContent = gcpAvail
      ? 'Google Cloud TTS (Credentials Detected)'
      : 'Google Cloud TTS (Set GOOGLE_APPLICATION_CREDENTIALS)';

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
    if ($('setting-splash-select')) $('setting-splash-select').value = state.splashStyle;
    if ($('render-splash-select')) $('render-splash-select').value = state.splashStyle;
    if ($('render-aha-select')) $('render-aha-select').value = state.ahaSfx;
    if ($('btn-preview-aha')) $('btn-preview-aha').disabled = state.ahaSfx === 'off';
    if ($('render-bgm-fit-select')) $('render-bgm-fit-select').value = state.bgmFitMode;

    try {
      const res = await fetch('/api/health');
      const data = await res.json();
      state.env = data.environment;
      state.voices = data.voices || [];
      state.geminiVoices = data.gemini_voices || [];
      state.sampleDeck = data.sample_deck;
      renderEnvironmentStatus();
      populateVoiceSelects();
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
          if (String(state.voice).startsWith('gemini:')) {
            state.ttsProvider = 'gemini';
            if ($('render-provider-select')) $('render-provider-select').value = 'gemini';
          }
          state.slideTheme = data.data.slide_theme || state.slideTheme;
          populateVoiceSelects();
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
    if (String(state.voice).startsWith('gemini:') && hasGeminiKey()) {
      state.ttsProvider = 'gemini';
      if ($('render-provider-select')) $('render-provider-select').value = 'gemini';
    } else if ($('render-provider-select') && $('render-provider-select').value === 'gemini') {
      state.ttsProvider = 'edge';
      $('render-provider-select').value = 'edge';
    }
    populateVoiceSelects();
  });

  if ($('render-provider-select')) {
    $('render-provider-select').addEventListener('change', (e) => {
      state.ttsProvider = e.target.value || 'edge';
      populateVoiceSelects();
    });
  }

  $('render-voice-select').addEventListener('change', (e) => {
    state.voice = e.target.value;
    if ([...$('input-voice').options].some((o) => o.value === state.voice)) {
      $('input-voice').value = state.voice;
    }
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
    const selectedVoice = $('input-voice').value;
    const provider = String(selectedVoice || '').startsWith('gemini:') ? 'gemini' : 'edge';
    try {
      const res = await fetch('/api/preview-voice', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          voice: selectedVoice,
          tts_provider: provider,
          api_key: state.apiKey || null,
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

  function renderStage3Summary() {
    if (!state.plan) return;
    const slides = state.plan.slides;
    const splash = ($('render-splash-select') && $('render-splash-select').value) || state.splashStyle || 'edison';
    const introSec = splash === 'none' ? 0 : (splash === 'minimalist' ? 2.8 : 3.6);
    let totalWords = 0;
    let musicBedSec = 0;
    slides.forEach((s, idx) => {
      const txt = String(s.narration_script || '');
      const clean = txt.replace(/<[^>]+>/g, ' ').trim();
      const w = clean ? clean.split(/\s+/).length : 0;
      let brk = 0;
      const re = /<break\s+time=["']?\s*([0-9]+(?:\.[0-9]+)?)\s*(ms|s)?\s*["']?\s*\/?>/gi;
      let m;
      while ((m = re.exec(txt)) !== null) {
        const val = parseFloat(m[1]) || 0;
        brk += (m[2] && m[2].toLowerCase() === 'ms') ? (val / 1000) : val;
      }
      totalWords += w;
      const lead = (idx === 0 && introSec > 0) ? 1.0 : 0.65;
      musicBedSec += lead + (w / WPM) * 60 + brk + 1.45;
    });
    const estSec = musicBedSec + introSec;
    state.bgmMusicBedSec = Math.max(1, Math.round(musicBedSec * 10) / 10);
    $('render-deck-title').textContent = state.plan.deck_title;
    $('render-deck-summary').textContent =
      `${slides.length} slides · ${totalWords} words · Total ~${formatSeconds(estSec)} · Music Bed ~${formatSeconds(musicBedSec)}`;
    updateWebBgmPlan();
  }

  async function updateWebBgmPlan() {
    const infoEl = $('bgm-analysis-info');
    if (!infoEl) return;
    if (!state.bgmId) {
      infoEl.textContent = '';
      return;
    }
    try {
      const mode = ($('render-bgm-fit-select') && $('render-bgm-fit-select').value) || state.bgmFitMode || 'smart';
      const target = Math.max(1, state.bgmMusicBedSec || 60);
      const res = await fetch(`/api/bgm-plan?bgm_id=${encodeURIComponent(state.bgmId)}&target_sec=${target}&mode=${encodeURIComponent(mode)}`);
      const data = await res.json();
      if (res.ok && data.summary) {
        infoEl.textContent = data.summary;
      }
    } catch (_) {}
  }

  $('render-crossfade').addEventListener('input', (e) => {
    $('crossfade-val').textContent = `${Number(e.target.value).toFixed(2)}s`;
  });

  if ($('render-bgm-volume')) {
    $('render-bgm-volume').addEventListener('input', (e) => {
      const pct = Number(e.target.value);
      state.bgmVolume = pct / 100;
      $('bgm-vol-val').textContent = `${pct}%`;
    });
  }

  if ($('render-bgm-fit-select')) {
    $('render-bgm-fit-select').addEventListener('change', (e) => {
      state.bgmFitMode = e.target.value || 'smart';
      localStorage.setItem('slidecast_bgm_fit_mode', state.bgmFitMode);
      updateWebBgmPlan();
    });
  }

  if ($('render-bgm-file')) {
    $('render-bgm-file').addEventListener('change', async (e) => {
      const file = e.target.files && e.target.files[0];
      if (!file) return;
      $('bgm-status-label').textContent = 'Analyzing MP3...';
      try {
        const fd = new FormData();
        fd.append('file', file);
        const res = await fetch('/api/upload-bgm', { method: 'POST', body: fd });
        const data = await res.json();
        if (!res.ok) throw new Error(data.detail || 'Upload failed.');
        state.bgmId = data.bgm_id;
        const bpmTag = data.bpm ? ` · ~${data.bpm} BPM` : '';
        $('bgm-status-label').textContent = `${data.filename} (${formatSeconds(data.duration_sec)}${bpmTag})`;
        $('btn-clear-bgm').classList.remove('hidden');
        $('bgm-volume-wrap').classList.remove('hidden');
        updateWebBgmPlan();
        showToast(`Analyzed MP3 (${formatSeconds(data.duration_sec)}${bpmTag})!`, 'success');
      } catch (err) {
        state.bgmId = null;
        $('render-bgm-file').value = '';
        $('bgm-status-label').textContent = 'None';
        if ($('bgm-analysis-info')) $('bgm-analysis-info').textContent = '';
        showToast(err.message, 'error');
      }
    });
  }

  const FLOW_MUSIC_PROMPT =
    'Cinematic minimalist ambient electronic and IDM. Thoughtful and tense, precisely timed to a 5-minute presentation arc. Deep sub-bass drones, warm slow-swelling analog synth pads, clean muted electric guitar, and an 8th-note synth arpeggiator. Soft transients only, scooped mid-range (1kHz-4kHz), no heavy drums, and no sharp cymbals. 90 BPM. Instrumental only, no vocals.\n' +
    '[0:00 - 2:30] Phase 1 (The Problem): Sparse, atmospheric, and slightly unresolved. Low drones and breathing pads build cognitive tension as the listener reflects on their struggles with communication. [2:30 - 3:30] Phase 2 (The Mechanism): Forward momentum. A clean, muted 8th-note arpeggiator enters, creating a hypnotic, rhythmic pulse of a system at work. Anticipation builds. [3:30 - 4:45] Phase 3 (The Epiphany): Triumphant, major-key release. Airy, soaring analog synth leads break open the tension into a wide, clear cinematic atmosphere to accompany the script\'s final reveal. [4:45 - 5:00] Outro (The Loop): Circular resolution winding back to the opening ambient texture for a seamless loop.';

  if ($('btn-clear-bgm')) {
    $('btn-clear-bgm').addEventListener('click', () => {
      state.bgmId = null;
      $('render-bgm-file').value = '';
      $('bgm-status-label').textContent = 'None';
      if ($('bgm-analysis-info')) $('bgm-analysis-info').textContent = '';
      $('btn-clear-bgm').classList.add('hidden');
      $('bgm-volume-wrap').classList.add('hidden');
    });
  }

  if ($('btn-copy-bgm-prompt')) {
    $('btn-copy-bgm-prompt').addEventListener('click', async () => {
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          await navigator.clipboard.writeText(FLOW_MUSIC_PROMPT);
        } else {
          const ta = document.createElement('textarea');
          ta.value = FLOW_MUSIC_PROMPT;
          ta.style.position = 'fixed';
          ta.style.opacity = '0';
          document.body.appendChild(ta);
          ta.select();
          document.execCommand('copy');
          document.body.removeChild(ta);
        }
        showToast('Flow music prompt copied! Paste into your AI music generator to create an MP3.', 'success');
      } catch (err) {
        showToast('Could not access clipboard.', 'error');
      }
    });
  }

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
      const chosenSplash = $('render-splash-select').value || 'edison';
      const res = await fetch('/api/render', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          plan: state.plan,
          voice: $('render-voice-select').value,
          tts_provider: $('render-provider-select').value,
          api_key: state.apiKey || null,
          slide_theme: state.slideTheme,
          burn_captions: $('render-captions-toggle').checked,
          crossfade_seconds: Number($('render-crossfade').value),
          include_intro: chosenSplash !== 'none',
          splash_style: chosenSplash,
          aha_sfx: ($('render-aha-select') && $('render-aha-select').value) || state.ahaSfx || 'chime',
          bgm_id: state.bgmId,
          bgm_volume: state.bgmVolume,
          bgm_fit_mode: ($('render-bgm-fit-select') && $('render-bgm-fit-select').value) || state.bgmFitMode || 'smart',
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
          const dlName = job.download_filename || 'Conveyor Belt.mp4';
          $('btn-download-mp4').href = `${job.video_url}?download=1&filename=${encodeURIComponent(dlName)}`;
          $('btn-download-mp4').setAttribute('download', dlName);
          $('video-meta-info').textContent = `1920×1080 · H.264 / AAC · ${formatSeconds(job.duration_sec || 0)} · ${dlName}`;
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

  function syncSplashStyle(val) {
    state.splashStyle = val || 'edison';
    localStorage.setItem('slidecast_splash_style', state.splashStyle);
    if ($('render-splash-select')) $('render-splash-select').value = state.splashStyle;
    if ($('setting-splash-select')) $('setting-splash-select').value = state.splashStyle;
    if ($('btn-preview-intro')) $('btn-preview-intro').disabled = state.splashStyle === 'none';
  }

  if ($('render-splash-select')) {
    $('render-splash-select').addEventListener('change', (e) => syncSplashStyle(e.target.value));
  }
  if ($('setting-splash-select')) {
    $('setting-splash-select').addEventListener('change', (e) => syncSplashStyle(e.target.value));
  }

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
  function applyApiKeyFromSettingsInput() {
    state.apiKey = ($('setting-api-key').value || '').trim();
    localStorage.setItem('slidecast_gemini_key', state.apiKey);
    renderEnvironmentStatus();
    populateVoiceSelects();
  }
  if ($('setting-api-key')) {
    $('setting-api-key').addEventListener('input', applyApiKeyFromSettingsInput);
    $('setting-api-key').addEventListener('change', applyApiKeyFromSettingsInput);
  }
  $('btn-save-settings').addEventListener('click', () => {
    state.apiKey = $('setting-api-key').value.trim();
    state.model = $('setting-model').value.trim() || 'gemini-3.5-flash';
    if ($('setting-splash-select')) syncSplashStyle($('setting-splash-select').value);
    localStorage.setItem('slidecast_gemini_key', state.apiKey);
    localStorage.setItem('slidecast_gemini_model', state.model);
    renderEnvironmentStatus();
    populateVoiceSelects();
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
    const style = $('render-splash-select').value || 'edison';
    if (style === 'none') {
      showToast('Splash is set to None — choose a splash style above!', 'info');
      return;
    }
    $('video-placeholder').classList.add('hidden');
    $('video-ready').classList.remove('hidden');
    const player = $('final-video-player');
    const url = `/api/intro-preview.mp4?style=${encodeURIComponent(style)}&t=${Date.now()}`;
    player.src = url;
    player.load();
    player.play().catch(() => {});
    $('btn-download-mp4').href = `/api/intro-preview.mp4?style=${encodeURIComponent(style)}`;
    $('video-meta-info').textContent = `Conveyor Belt Splash (${style}) · 1920×1080 + Stereo Jingle`;
  });

  if ($('render-aha-select')) {
    $('render-aha-select').addEventListener('change', (e) => {
      state.ahaSfx = e.target.value || 'chime';
      localStorage.setItem('slidecast_aha_sfx', state.ahaSfx);
      if ($('btn-preview-aha')) $('btn-preview-aha').disabled = state.ahaSfx === 'off';
    });
  }

  if ($('btn-preview-aha')) {
    $('btn-preview-aha').addEventListener('click', () => {
      const style = ($('render-aha-select') && $('render-aha-select').value) || state.ahaSfx || 'chime';
      if (style === 'off') {
        showToast('Aha Moment Sound is set to Off.', 'info');
        return;
      }
      const btn = $('btn-preview-aha');
      btn.disabled = true;
      btn.textContent = '...';
      const aud = new Audio(`/api/aha-preview.wav?style=${encodeURIComponent(style)}&t=${Date.now()}`);
      const reset = () => {
        btn.disabled = state.ahaSfx === 'off';
        btn.textContent = 'Preview';
      };
      aud.onended = reset;
      aud.onerror = () => {
        reset();
        showToast('Could not play Aha sound preview.', 'error');
      };
      aud.play().catch(() => reset());
    });
  }

  // 4-Style Live Canvas Splash Player (edison | arctic_fox | minimalist | falling_bulb | none)
  const STARS = [
    [160,92,2.4,0.2],[285,168,1.8,1.4],[410,84,2.8,2.7],[530,210,1.6,0.8],[680,118,2.2,3.5],[825,74,3.0,1.9],
    [960,140,1.7,4.2],[1140,88,2.6,0.5],[1290,156,2.0,2.3],[1450,96,3.1,3.9],[1610,182,1.9,1.1],[1760,112,2.5,4.8],
    [220,310,1.5,2.1],[390,275,2.1,5.2],[1540,290,2.2,0.9],[1710,265,1.7,3.1]
  ];
  const SHARDS = [[-130,-160],[-85,-205],[-45,-130],[28,-175],[70,-145],[115,-190],[145,-120]];

  function edisonGlow(t) {
    if (t < 0.16) return 0.02;
    if (t < 0.23) return 0.48;
    if (t < 0.32) return 0.07;
    if (t < 0.40) return 0.82;
    if (t < 0.47) return 0.18;
    if (t < 0.56) return 0.92;
    if (t < 0.63) return 0.34;
    if (t < 1.06) { const u = Math.min(1, (t - 0.63) / 0.43); return 0.42 + 0.58 * (u * u * (3 - 2 * u)); }
    return Math.min(1, 0.97 + 0.03 * Math.sin(t * 36));
  }
  function edisonTravel(t) {
    if (t <= 1.12) return 0;
    const dt = t - 1.12, accel = 0.45, vMax = 295;
    return dt < accel ? 0.5 * (vMax / accel) * dt * dt : 0.5 * vMax * accel + vMax * (dt - accel);
  }
  function drawSprocket(ctx, cx, cy, r, teeth, deg, glow) {
    ctx.save(); ctx.translate(cx, cy); ctx.rotate(deg * Math.PI / 180);
    ctx.fillStyle = `rgb(${Math.round(58+52*glow)},${Math.round(52+36*glow)},44)`;
    for (let i = 0; i < teeth; i++) {
      ctx.save(); ctx.rotate(i * Math.PI * 2 / teeth);
      ctx.beginPath(); ctx.roundRect(-7, -r - 9, 14, 14, 2); ctx.fill();
      ctx.restore();
    }
    ctx.fillStyle = '#22201e'; ctx.strokeStyle = `rgb(${Math.round(105+80*glow)},${Math.round(88+52*glow)},64)`; ctx.lineWidth = 4;
    ctx.beginPath(); ctx.arc(0, 0, r, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
    ctx.fillStyle = '#b08442'; ctx.beginPath(); ctx.arc(0, 0, 11, 0, Math.PI * 2); ctx.fill();
    ctx.restore();
  }

  let splashRaf = 0;
  function playSplashOverlay(styleToPlay) {
    const splash = $('cb-splash');
    const splashCanvas = $('cb-splash-canvas');
    if (!splash || !splashCanvas) return;
    cancelAnimationFrame(splashRaf);
    const style = styleToPlay || state.splashStyle || 'edison';
    if (style === 'none') {
      splash.classList.add('hidden');
      return;
    }
    const maxDur = style === 'minimalist' ? 2.65 : 3.35;
    const ctx = splashCanvas.getContext('2d');
    let stopped = false;
    splash.classList.remove('hidden', 'fade-out');
    const dismiss = () => {
      if (stopped) return;
      stopped = true;
      splash.classList.add('fade-out');
      setTimeout(() => splash.classList.add('hidden'), 460);
    };
    splash.onclick = dismiss;
    const t0 = performance.now();
    function tick(now) {
      if (stopped) return;
      const t = (now - t0) / 1000;
      if (t >= maxDur) { dismiss(); return; }
      ctx.setTransform(0.5, 0, 0, 0.5, 0, 0);

      if (style === 'arctic_fox') {
        const sky = ctx.createLinearGradient(960, 0, 960, 920);
        sky.addColorStop(0, '#050a16'); sky.addColorStop(0.58, '#0b182c'); sky.addColorStop(1, '#132844');
        ctx.fillStyle = sky; ctx.fillRect(0, 0, 1920, 1080);
        for (const [sx, sy, sr, ph] of STARS) {
          const tw = 0.45 + 0.55 * (0.5 + 0.5 * Math.sin(t * 3.4 + ph));
          ctx.fillStyle = `rgba(232,244,255,${0.86 * tw})`;
          ctx.beginPath(); ctx.arc(sx, sy, sr, 0, Math.PI * 2); ctx.fill();
        }
        const lf = Math.min(1, Math.max(0, (t - 0.30) / 0.90)), le = lf * lf * (3 - 2 * lf), lx = 1080, ly = 258;
        if (le > 0.01) {
          const lg = ctx.createRadialGradient(lx, ly, 10, lx, ly, 420);
          lg.addColorStop(0, `rgba(255,204,102,${0.36 * le})`); lg.addColorStop(1, 'rgba(255,204,102,0)');
          ctx.fillStyle = lg; ctx.beginPath(); ctx.arc(lx, ly, 420, 0, Math.PI * 2); ctx.fill();
          ctx.fillStyle = `rgba(16,28,48,${0.82 * le})`; ctx.strokeStyle = `rgba(232,168,56,${0.95 * le})`; ctx.lineWidth = 3.5;
          ctx.beginPath(); ctx.roundRect(lx - 92, ly - 108, 184, 40, 20); ctx.fill(); ctx.stroke();
          ctx.font = '900 82px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
          ctx.fillStyle = `rgba(248,251,255,${le})`; ctx.fillText('CONVEYOR BELT', lx, ly + 4);
        }
        ctx.fillStyle = '#162842';
        ctx.beginPath(); ctx.moveTo(0,845); ctx.bezierCurveTo(480,770,1120,795,1920,735); ctx.lineTo(1920,1080); ctx.lineTo(0,1080); ctx.closePath(); ctx.fill();
        ctx.fillStyle = '#bcd0eb';
        ctx.beginPath(); ctx.moveTo(0,805); ctx.bezierCurveTo(420,748,820,818,1340,855); ctx.lineTo(1920,838); ctx.lineTo(1920,1080); ctx.lineTo(0,1080); ctx.closePath(); ctx.fill();

        const lp = Math.min(1, Math.max(0, (t - 0.62) / 1.05)), look = lp * lp * (3 - 2 * lp);
        const headRad = (4 - 37 * look) * Math.PI / 180, sway = Math.sin(t * 2.4) * 7;
        ctx.save(); ctx.translate(585, 796);
        ctx.fillStyle = '#eaf2fe';
        ctx.beginPath(); ctx.moveTo(-58, -12); ctx.bezierCurveTo(-148, -26 + sway*0.4, -210, -92 + sway, -176, -146 + sway);
        ctx.bezierCurveTo(-146, -186 + sway, -72, -162 + sway*0.6, -44, -110); ctx.closePath(); ctx.fill();
        ctx.fillStyle = '#eef5ff';
        ctx.beginPath(); ctx.moveTo(-66, 2); ctx.bezierCurveTo(-82, -58, -56, -142, 4, -166); ctx.bezierCurveTo(42, -180, 68, -148, 66, -92); ctx.lineTo(54, 4); ctx.closePath(); ctx.fill();
        ctx.save(); ctx.translate(28, -162); ctx.rotate(headRad);
        ctx.fillStyle = '#f8fbff';
        ctx.beginPath(); ctx.moveTo(-36,-6); ctx.bezierCurveTo(-44,-34,-24,-60,12,-58); ctx.bezierCurveTo(38,-56,54,-38,86,-24);
        ctx.bezierCurveTo(94,-20,94,-10,84,-6); ctx.bezierCurveTo(62,2,44,8,22,12); ctx.closePath(); ctx.fill();
        ctx.fillStyle = '#f5faff'; ctx.beginPath(); ctx.moveTo(-26,-30); ctx.bezierCurveTo(-34,-68,-18,-96,-2,-92); ctx.bezierCurveTo(10,-72,10,-46,2,-24); ctx.closePath(); ctx.fill();
        ctx.fillStyle = '#141924'; ctx.beginPath(); ctx.ellipse(86, -17, 6.5, 5, 0, 0, Math.PI * 2); ctx.fill();
        ctx.beginPath(); ctx.ellipse(36, -27, 8, 5.5, -0.14, 0, Math.PI * 2); ctx.fill();
        ctx.restore(); ctx.restore();
      } else if (style === 'minimalist') {
        ctx.fillStyle = '#0b0d12'; ctx.fillRect(0, 0, 1920, 1080);
        const lu = Math.min(1, t / 0.72), le = 1 - Math.pow(1 - lu, 3), hs = 310 * le;
        ctx.strokeStyle = 'rgba(226,232,240,0.28)'; ctx.lineWidth = 2;
        ctx.beginPath(); ctx.moveTo(960 - hs, 558); ctx.lineTo(960 + hs, 558); ctx.stroke();
        if (le > 0.1) {
          const cu = Math.min(1, Math.max(0, (t - 0.08) / 1.35)), ce = cu * cu * (3 - 2 * cu), cw = 68;
          const cx = (960 - hs + cw/2) + ce * Math.max(0, hs * 2 - cw);
          ctx.fillStyle = '#e8a838'; ctx.beginPath(); ctx.roundRect(cx - cw/2, 555.5, cw, 5, 3); ctx.fill();
        }
        const tu = Math.min(1, Math.max(0, (t - 0.22) / 0.78)), te = 1 - Math.pow(1 - tu, 3);
        if (te > 0.01) {
          ctx.font = '800 62px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
          ctx.fillStyle = `rgba(243,245,248,${te})`;
          ctx.fillText('C O N V E Y O R   B E L T', 960, 508 + (1 - te) * 14);
        }
      } else if (style === 'falling_bulb') {
        const impact = 2.05, cracked = t >= impact;
        const flick = (t >= 2.18 && t <= 2.24) || (t >= 2.34 && t <= 2.39);
        const lit = !cracked || flick;
        ctx.fillStyle = '#07090e'; ctx.fillRect(0, 0, 1920, 1080);
        const sg = ctx.createLinearGradient(960, 0, 960, 920);
        sg.addColorStop(0, `rgba(255,220,130,${lit ? 0.25 : 0.08})`); sg.addColorStop(1, 'rgba(7,9,14,0)');
        ctx.fillStyle = sg; ctx.beginPath(); ctx.moveTo(820,-20); ctx.lineTo(1100,-20); ctx.lineTo(1620,900); ctx.lineTo(300,900); ctx.closePath(); ctx.fill();
        ctx.font = '900 92px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
        ctx.fillStyle = lit ? '#fff9eb' : '#dce3ee';
        if (!cracked) { ctx.fillText('CONVEYOR BELT', 960, 315); }
        else { ctx.fillText('CONVEYOR BEL', 922, 315); ctx.save(); ctx.translate(1312, 315); ctx.rotate(0.15); ctx.fillText('T', 0, 6); ctx.restore(); }
        const bL = 430, bR = 1310, bT = 660, bH = 52;
        ctx.fillStyle = '#151c27'; ctx.strokeStyle = lit ? '#eab308' : '#475569'; ctx.lineWidth = 4;
        ctx.beginPath(); ctx.roundRect(bL, bT, bR-bL, bH, 26); ctx.fill(); ctx.stroke();
        let bx, by, rot;
        if (t < 1.55) { const u = t/1.55; bx = 510 + u*822; by = 538 + Math.sin(t*8)*11; rot = Math.sin(t*5)*0.06; }
        else if (t < 1.68) { const u = (t-1.55)/0.13; bx = 1332 + u*26; by = 538 + u*8; rot = u*0.42; }
        else if (t < impact) { const u = (t-1.68)/(impact-1.68); bx = 1358 + u*66; by = 546 + u*u*306; rot = 0.42 + u*1.42; }
        else { bx = 1428; by = 852; rot = 1.84; }
        ctx.save(); ctx.translate(bx, by); ctx.rotate(rot);
        ctx.fillStyle = lit ? '#ffd666' : 'rgba(148,163,184,0.14)'; ctx.strokeStyle = lit ? '#fbbf24' : '#64748b'; ctx.lineWidth = 4;
        ctx.beginPath(); ctx.arc(0,-24,46,2.45,6.97); ctx.lineTo(18,34); ctx.lineTo(-18,34); ctx.closePath(); ctx.fill(); ctx.stroke();
        ctx.restore();
      } else {
        const glow = edisonGlow(t), travel = edisonTravel(t);
        ctx.fillStyle = '#0a0908'; ctx.fillRect(0, 0, 1920, 1080);
        const bx = 560 + travel, by = 656 + (bx - 300) * 0.038 - 68;
        if (glow > 0.03) {
          const rg = ctx.createRadialGradient(bx, by, 10, bx, by, 820);
          rg.addColorStop(0, `rgba(255,168,52,${0.46 * glow})`); rg.addColorStop(1, 'rgba(10,9,8,0)');
          ctx.fillStyle = rg; ctx.fillRect(0, 0, 1920, 1080);
        }
        const tv = 0.18 + 0.82 * glow;
        ctx.font = '900 88px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
        ctx.fillStyle = `rgba(${Math.round(180+75*glow)},${Math.round(158+78*glow)},${Math.round(126+74*glow)},${tv})`;
        ctx.fillText('CONVEYOR BELT', 960, 255);
        ctx.save(); ctx.translate(300, 656); ctx.rotate(0.038);
        const span = 1320, gh = 88, lbx = bx - 300;
        ctx.fillStyle = '#1c1b1a'; ctx.strokeStyle = `rgb(${Math.round(72+110*glow)},${Math.round(64+68*glow)},54)`; ctx.lineWidth = 3.5;
        ctx.beginPath(); ctx.roundRect(-10, 8, span + 20, gh - 8, 18); ctx.fill(); ctx.stroke();
        const gDeg = travel * 1.15;
        drawSprocket(ctx, 26, gh/2 + 4, 48, 12, gDeg, glow);
        drawSprocket(ctx, span - 26, gh/2 + 4, 48, 12, gDeg, glow);
        const roll = travel / 46;
        ctx.save(); ctx.translate(lbx, -58);
        ctx.fillStyle = '#a87e3c'; ctx.beginPath(); ctx.roundRect(-108, -25, 42, 50, 6); ctx.fill();
        ctx.beginPath(); ctx.moveTo(-66, -24); ctx.bezierCurveTo(-28, -28, 4, -52, 44, -52); ctx.bezierCurveTo(82, -52, 106, -28, 107, -5);
        ctx.lineTo(118, 0); ctx.lineTo(107, 5); ctx.bezierCurveTo(106, 28, 82, 52, 44, 52); ctx.bezierCurveTo(4, 52, -28, 28, -66, 24); ctx.closePath();
        ctx.fillStyle = `rgba(245,180,82,${0.14 + 0.34 * glow})`; ctx.strokeStyle = `rgba(245,192,108,${0.48 + 0.44 * glow})`; ctx.lineWidth = 3; ctx.fill(); ctx.stroke();
        for (let i = 0; i < 6; i++) {
          const th = roll + i * Math.PI / 3, yp = Math.sin(th) * 31;
          ctx.beginPath(); ctx.moveTo(-40, yp * 0.22); ctx.lineTo(-22, yp * 0.78); ctx.bezierCurveTo(8, yp, 40, yp, 64, yp * 0.88); ctx.lineTo(-38, yp * 0.12);
          ctx.strokeStyle = glow > 0.03 ? `rgba(255,220,145,${0.9 * glow})` : 'rgba(85,72,60,0.7)'; ctx.lineWidth = 2.4; ctx.stroke();
        }
        ctx.restore(); ctx.restore();
      }
      splashRaf = requestAnimationFrame(tick);
    }
    splashRaf = requestAnimationFrame(tick);
  }

  if ($('btn-replay-splash')) {
    $('btn-replay-splash').addEventListener('click', () => {
      const style = $('render-splash-select').value || 'edison';
      if (style === 'none') {
        showToast('Splash is set to None — pick a splash style above!', 'info');
        return;
      }
      playSplashOverlay(style);
    });
  }

  playSplashOverlay(state.splashStyle);
  init();
})();

package com.slidecast.studio

object SlideHtmlBuilder {

    private data class ThemePalette(
        val bg: String,
        val surface: String,
        val surfaceAlt: String,
        val border: String,
        val text: String,
        val muted: String,
        val accent: String,
        val accentSoft: String,
        val accentAltSoft: String,
        val tension: String,
        val tensionSoft: String
    )

    private val THEMES = mapOf(
        "obsidian" to ThemePalette(
            bg = "#0d1015", surface = "#161b23", surfaceAlt = "#1d2430",
            border = "rgba(255,255,255,0.09)", text = "#f3f5f8", muted = "#9aa4b4",
            accent = "#e8a838", accentSoft = "rgba(232,168,56,0.14)",
            accentAltSoft = "rgba(56,189,248,0.14)",
            tension = "#f87171", tensionSoft = "rgba(248,113,113,0.14)"
        ),
        "slate" to ThemePalette(
            bg = "#11161d", surface = "#1a222d", surfaceAlt = "#222c3a",
            border = "rgba(226,232,240,0.11)", text = "#f8fafc", muted = "#94a3b8",
            accent = "#2dd4bf", accentSoft = "rgba(45,212,191,0.14)",
            accentAltSoft = "rgba(251,146,60,0.14)",
            tension = "#fb7185", tensionSoft = "rgba(251,113,133,0.14)"
        ),
        "ivory" to ThemePalette(
            bg = "#f6f3ec", surface = "#ffffff", surfaceAlt = "#ede8dc",
            border = "rgba(24,24,27,0.11)", text = "#18181b", muted = "#52525b",
            accent = "#c25e1a", accentSoft = "rgba(194,94,26,0.11)",
            accentAltSoft = "rgba(15,118,110,0.11)",
            tension = "#dc2626", tensionSoft = "rgba(220,38,38,0.10)"
        ),
        "emerald" to ThemePalette(
            bg = "#091513", surface = "#10221e", surfaceAlt = "#162e29",
            border = "rgba(209,250,229,0.11)", text = "#ecfdf5", muted = "#8fb7a9",
            accent = "#34d399", accentSoft = "rgba(52,211,153,0.15)",
            accentAltSoft = "rgba(245,158,11,0.15)",
            tension = "#fb7185", tensionSoft = "rgba(251,113,133,0.14)"
        )
    )

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    fun renderHtml(
        slide: EpiphanySlide,
        deckTitle: String,
        totalSlides: Int,
        slideTheme: String
    ): String {
        val t = THEMES[slideTheme] ?: THEMES.getValue("obsidian")
        val labels = slide.screenVisualElements.map { it.trim() }.filter { it.isNotEmpty() }.take(3)
            .ifEmpty { listOf("Old Habit", "Hidden Friction", "New Leverage") }

        val bodyHtml = when (slide.layoutType) {
            "title" -> {
                val chips = labels.joinToString("") {
                    """<div class="title-chip"><span class="chip-dot"></span>${esc(it)}</div>"""
                }
                """
                <div class="layout-title">
                  <div class="eyebrow">${esc(slide.title.uppercase())}</div>
                  <h1 class="hero-title">${esc(slide.screenHeadline)}</h1>
                  <p class="hero-subtitle">${esc(slide.visualReframe)}</p>
                  <div class="title-chips">$chips</div>
                </div>
                """
            }
            "before-after-flip" -> {
                val pills = labels.joinToString("") {
                    """<div class="flip-pill"><span class="pill-check">&#10003;</span><span>${esc(it)}</span></div>"""
                }
                """
                <div class="layout-flip">
                  <div class="flip-card">
                    <div class="card-kicker tension-kicker">OLD MENTAL MODEL</div>
                    <p class="card-anchor">${esc(slide.familiarAnchor)}</p>
                    <div class="tension-callout">
                      <span class="tension-label">THE HIDDEN TRAP</span>
                      <p>${esc(slide.cognitiveTension)}</p>
                    </div>
                  </div>
                  <div class="flip-arrow-col">
                    <div class="flip-circle">&#8644;</div>
                    <span class="flip-caption">THE FLIP</span>
                  </div>
                  <div class="flip-card new-card">
                    <div class="card-kicker accent-kicker">NEW MENTAL MODEL</div>
                    <p class="card-reframe">${esc(slide.visualReframe)}</p>
                    <div class="flip-pills">$pills</div>
                  </div>
                </div>
                """
            }
            "threshold-radar" -> {
                val l0 = esc(labels.getOrElse(0) { "Comfort Zone" })
                val l1 = esc(labels.getOrElse(1) { "Breaking Threshold" })
                val l2 = esc(labels.getOrElse(2) { "New Regime" })
                """
                <div class="layout-radar">
                  <div class="radar-visual">
                    <svg viewBox="0 0 560 440" width="560" height="440" xmlns="http://www.w3.org/2000/svg">
                      <circle cx="280" cy="220" r="190" fill="none" stroke="${t.border}" stroke-width="2" stroke-dasharray="6 8"/>
                      <circle cx="280" cy="220" r="130" fill="${t.tensionSoft}" stroke="${t.tension}" stroke-width="2.5"/>
                      <circle cx="280" cy="220" r="66" fill="${t.accentSoft}" stroke="${t.accent}" stroke-width="3"/>
                      <line x1="90" y1="220" x2="470" y2="220" stroke="${t.border}" stroke-width="1.5"/>
                      <line x1="280" y1="30" x2="280" y2="410" stroke="${t.border}" stroke-width="1.5"/>
                      <circle cx="430" cy="140" r="10" fill="${t.muted}"/>
                      <circle cx="375" cy="290" r="11" fill="${t.tension}"/>
                      <circle cx="280" cy="220" r="12" fill="${t.accent}"/>
                    </svg>
                    <div class="radar-legend">
                      <div class="legend-item"><span class="dot muted-dot"></span>$l0</div>
                      <div class="legend-item"><span class="dot tension-dot"></span>$l1</div>
                      <div class="legend-item"><span class="dot accent-dot"></span>$l2</div>
                    </div>
                  </div>
                  <div class="radar-insights">
                    <div class="insight-block"><span class="mini-tag">FAMILIAR BASELINE</span><p>${esc(slide.familiarAnchor)}</p></div>
                    <div class="insight-block tension-block"><span class="mini-tag tension-text">WHERE IT BREAKS</span><p>${esc(slide.cognitiveTension)}</p></div>
                    <div class="insight-block reframe-block"><span class="mini-tag accent-text">THE REFRAME</span><p>${esc(slide.visualReframe)}</p></div>
                  </div>
                </div>
                """
            }
            "conductor-network" -> {
                val n0 = esc(labels.getOrElse(0) { "Engine 1" })
                val n1 = esc(labels.getOrElse(1) { "Engine 2" })
                val n2 = esc(labels.getOrElse(2) { "Engine 3" })
                """
                <div class="layout-conductor">
                  <div class="conductor-stage">
                    <div class="hub-node">
                      <span class="hub-kicker">CONDUCTOR</span>
                      <strong>${esc(slide.screenHeadline)}</strong>
                    </div>
                    <div class="spoke-lines">
                      <svg viewBox="0 0 180 340" width="180" height="340" xmlns="http://www.w3.org/2000/svg">
                        <path d="M0 170 C 80 170, 90 56, 180 56" fill="none" stroke="${t.accent}" stroke-width="3.5"/>
                        <path d="M0 170 L 180 170" fill="none" stroke="${t.accent}" stroke-width="3.5"/>
                        <path d="M0 170 C 80 170, 90 284, 180 284" fill="none" stroke="${t.accent}" stroke-width="3.5"/>
                      </svg>
                    </div>
                    <div class="spoke-nodes">
                      <div class="spoke-card"><span class="spoke-idx">01</span><span>$n0</span></div>
                      <div class="spoke-card"><span class="spoke-idx">02</span><span>$n1</span></div>
                      <div class="spoke-card"><span class="spoke-idx">03</span><span>$n2</span></div>
                    </div>
                  </div>
                  <div class="reframe-banner">
                    <span class="banner-kicker">MENTAL MODEL SHIFT</span>
                    <p>${esc(slide.visualReframe)}</p>
                  </div>
                </div>
                """
            }
            "value-inversion" -> {
                val pills = labels.mapIndexed { i, el ->
                    """<div class="inv-pill"><span class="inv-num">0${i + 1}</span><span>${esc(el)}</span></div>"""
                }.joinToString("")
                """
                <div class="layout-inversion">
                  <div class="inv-bars">
                    <div class="inv-row">
                      <div class="inv-meta"><span class="mini-tag tension-text">COLLAPSING COST / OLD BOTTLENECK</span><p>${esc(slide.cognitiveTension)}</p></div>
                      <div class="bar-track"><div class="bar-fill old-bar"></div></div>
                    </div>
                    <div class="inv-row">
                      <div class="inv-meta"><span class="mini-tag accent-text">NEW SCARCITY / COMPOUNDING LEVERAGE</span><p>${esc(slide.visualReframe)}</p></div>
                      <div class="bar-track"><div class="bar-fill new-bar"></div></div>
                    </div>
                  </div>
                  <div class="inv-pillars">$pills</div>
                </div>
                """
            }
            else -> {
                val cards = labels.mapIndexed { idx, el ->
                    val arrow = if (idx < labels.lastIndex) """<div class="road-arrow">&#8594;</div>""" else ""
                    """
                    <div class="road-card">
                      <div class="road-num">0${idx + 1}</div>
                      <div class="road-label">${esc(el)}</div>
                    </div>$arrow
                    """
                }.joinToString("")
                """
                <div class="layout-roadmap">
                  <div class="reframe-banner"><span class="banner-kicker">THE NEW PLAYBOOK</span><p>${esc(slide.visualReframe)}</p></div>
                  <div class="road-track">$cards</div>
                </div>
                """
            }
        }

        val headerHtml = if (slide.layoutType == "title") "" else """
            <header class="slide-header">
              <div class="header-meta">
                <span class="slide-tag">${esc(slide.layoutType.replace('-', ' ').uppercase())}</span>
                <span class="deck-crumb">${esc(slide.title)}</span>
              </div>
              <h1 class="slide-title">${esc(slide.screenHeadline)}</h1>
            </header>
        """

        val pct = ((slide.slideNumber * 100) / maxOf(1, totalSlides)).coerceIn(5, 100)

        return """<!DOCTYPE html>
<html>
<head>
<meta charset="UTF-8" />
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  html, body {
    width: 1920px; height: 1080px; overflow: hidden;
    background: ${t.bg}; color: ${t.text};
    font-family: 'Roboto', -apple-system, sans-serif;
  }
  .canvas {
    position: relative; width: 1920px; height: 1080px;
    padding: 80px 108px 156px 108px;
    display: flex; flex-direction: column; justify-content: space-between;
    background:
      radial-gradient(1200px 640px at 88% 8%, ${t.accentSoft}, transparent 60%),
      radial-gradient(900px 540px at 12% 92%, ${t.accentAltSoft}, transparent 60%),
      ${t.bg};
  }
  .slide-header { margin-bottom: 34px; }
  .header-meta { display: flex; align-items: center; gap: 18px; margin-bottom: 16px; }
  .slide-tag { font-size: 16px; font-weight: 700; letter-spacing: 0.14em; color: ${t.accent}; background: ${t.accentSoft}; padding: 7px 15px; border-radius: 6px; }
  .deck-crumb { font-size: 21px; color: ${t.muted}; font-weight: 500; }
  .slide-title { font-size: 72px; font-weight: 800; line-height: 1.08; letter-spacing: -0.025em; max-width: 1620px; }
  .slide-main { flex: 1; display: flex; align-items: center; width: 100%; }
  .layout-title { display: flex; flex-direction: column; justify-content: center; width: 100%; }
  .eyebrow { font-size: 20px; font-weight: 700; letter-spacing: 0.18em; color: ${t.accent}; margin-bottom: 24px; }
  .hero-title { font-size: 98px; font-weight: 800; line-height: 1.04; letter-spacing: -0.03em; max-width: 1580px; }
  .hero-subtitle { margin-top: 30px; font-size: 36px; line-height: 1.4; color: ${t.muted}; max-width: 1360px; }
  .title-chips { display: flex; flex-wrap: wrap; gap: 20px; margin-top: 52px; }
  .title-chip { display: inline-flex; align-items: center; gap: 14px; background: ${t.surface}; border: 1px solid ${t.border}; padding: 18px 28px; border-radius: 14px; font-size: 26px; font-weight: 600; }
  .chip-dot { width: 11px; height: 11px; border-radius: 50%; background: ${t.accent}; }
  .layout-flip { display: grid; grid-template-columns: 1fr 124px 1.08fr; align-items: stretch; width: 100%; gap: 18px; }
  .flip-card { background: ${t.surface}; border: 1px solid ${t.border}; border-radius: 22px; padding: 42px 44px; display: flex; flex-direction: column; justify-content: space-between; gap: 26px; }
  .new-card { background: ${t.surfaceAlt}; border-color: ${t.accent}; }
  .card-kicker { font-size: 18px; font-weight: 800; letter-spacing: 0.14em; }
  .tension-kicker { color: ${t.tension}; }
  .accent-kicker { color: ${t.accent}; }
  .card-anchor { font-size: 31px; line-height: 1.38; color: ${t.muted}; }
  .tension-callout { background: ${t.tensionSoft}; border-left: 5px solid ${t.tension}; padding: 22px 26px; border-radius: 12px; }
  .tension-label { display: block; font-size: 15px; font-weight: 800; letter-spacing: 0.12em; color: ${t.tension}; margin-bottom: 8px; }
  .tension-callout p { font-size: 25px; line-height: 1.4; }
  .card-reframe { font-size: 34px; font-weight: 700; line-height: 1.32; }
  .flip-pills { display: flex; flex-direction: column; gap: 16px; }
  .flip-pill { display: flex; align-items: center; gap: 16px; background: ${t.surface}; border: 1px solid ${t.border}; padding: 18px 24px; border-radius: 12px; font-size: 26px; font-weight: 600; }
  .pill-check { color: ${t.accent}; font-weight: 800; }
  .flip-arrow-col { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 12px; }
  .flip-circle { width: 74px; height: 74px; border-radius: 50%; background: ${t.accent}; color: ${t.bg}; font-size: 34px; font-weight: 800; display: flex; align-items: center; justify-content: center; }
  .flip-caption { font-size: 15px; font-weight: 800; letter-spacing: 0.14em; color: ${t.accent}; }
  .layout-radar { display: grid; grid-template-columns: 620px 1fr; gap: 48px; align-items: center; width: 100%; }
  .radar-visual { background: ${t.surface}; border: 1px solid ${t.border}; border-radius: 22px; padding: 28px; display: flex; flex-direction: column; align-items: center; gap: 18px; }
  .radar-legend { display: flex; flex-wrap: wrap; justify-content: center; gap: 18px; }
  .legend-item { display: inline-flex; align-items: center; gap: 10px; font-size: 21px; font-weight: 600; }
  .dot { width: 12px; height: 12px; border-radius: 50%; }
  .muted-dot { background: ${t.muted}; }
  .tension-dot { background: ${t.tension}; }
  .accent-dot { background: ${t.accent}; }
  .radar-insights { display: flex; flex-direction: column; gap: 22px; }
  .insight-block { background: ${t.surface}; border: 1px solid ${t.border}; border-radius: 18px; padding: 28px 34px; }
  .tension-block { border-left: 5px solid ${t.tension}; }
  .reframe-block { background: ${t.surfaceAlt}; border: 1px solid ${t.accent}; }
  .mini-tag { display: block; font-size: 16px; font-weight: 800; letter-spacing: 0.14em; color: ${t.muted}; margin-bottom: 10px; }
  .tension-text { color: ${t.tension}; }
  .accent-text { color: ${t.accent}; }
  .insight-block p { font-size: 27px; line-height: 1.38; }
  .layout-conductor { display: flex; flex-direction: column; gap: 36px; width: 100%; }
  .conductor-stage { display: grid; grid-template-columns: 1fr 180px 1.15fr; align-items: center; width: 100%; }
  .hub-node { background: ${t.surfaceAlt}; border: 2px solid ${t.accent}; border-radius: 24px; padding: 46px 42px; display: flex; flex-direction: column; gap: 14px; }
  .hub-kicker { font-size: 17px; font-weight: 800; letter-spacing: 0.16em; color: ${t.accent}; }
  .hub-node strong { font-size: 40px; line-height: 1.18; }
  .spoke-nodes { display: flex; flex-direction: column; gap: 22px; }
  .spoke-card { background: ${t.surface}; border: 1px solid ${t.border}; border-radius: 16px; padding: 26px 32px; display: flex; align-items: center; gap: 22px; font-size: 30px; font-weight: 700; }
  .spoke-idx { font-size: 22px; font-weight: 800; color: ${t.accent}; background: ${t.accentSoft}; padding: 10px 14px; border-radius: 10px; }
  .reframe-banner { background: ${t.surface}; border-left: 6px solid ${t.accent}; border-radius: 14px; padding: 24px 34px; }
  .banner-kicker { display: block; font-size: 15px; font-weight: 800; letter-spacing: 0.15em; color: ${t.accent}; margin-bottom: 8px; }
  .reframe-banner p { font-size: 28px; line-height: 1.38; }
  .layout-inversion { display: flex; flex-direction: column; gap: 36px; width: 100%; }
  .inv-bars { display: flex; flex-direction: column; gap: 26px; }
  .inv-row { background: ${t.surface}; border: 1px solid ${t.border}; border-radius: 18px; padding: 30px 36px; display: flex; flex-direction: column; gap: 18px; }
  .inv-meta p { font-size: 28px; line-height: 1.35; }
  .bar-track { width: 100%; height: 18px; background: ${t.bg}; border-radius: 99px; overflow: hidden; }
  .bar-fill { height: 100%; border-radius: 99px; }
  .old-bar { width: 24%; background: ${t.tension}; }
  .new-bar { width: 92%; background: ${t.accent}; }
  .inv-pillars { display: grid; grid-template-columns: repeat(3, 1fr); gap: 22px; }
  .inv-pill { background: ${t.surfaceAlt}; border: 1px solid ${t.border}; border-radius: 16px; padding: 26px 28px; display: flex; align-items: center; gap: 18px; font-size: 27px; font-weight: 700; }
  .inv-num { color: ${t.accent}; font-size: 24px; font-weight: 800; }
  .layout-roadmap { display: flex; flex-direction: column; gap: 40px; width: 100%; }
  .road-track { display: flex; align-items: stretch; justify-content: space-between; gap: 20px; width: 100%; }
  .road-card { flex: 1; background: ${t.surface}; border: 1px solid ${t.border}; border-radius: 20px; padding: 44px 36px; display: flex; flex-direction: column; gap: 22px; }
  .road-num { width: 64px; height: 64px; border-radius: 14px; background: ${t.accentSoft}; color: ${t.accent}; font-size: 30px; font-weight: 800; display: flex; align-items: center; justify-content: center; }
  .road-label { font-size: 36px; font-weight: 700; line-height: 1.25; }
  .road-arrow { display: flex; align-items: center; font-size: 44px; font-weight: 700; color: ${t.accent}; }
  .slide-footer { position: absolute; left: 108px; right: 108px; bottom: 42px; display: flex; align-items: center; justify-content: space-between; font-size: 18px; color: ${t.muted}; }
  .progress-track { width: 220px; height: 4px; background: ${t.border}; border-radius: 99px; overflow: hidden; }
  .progress-fill { height: 100%; width: ${pct}%; background: ${t.accent}; }
</style>
</head>
<body>
  <div class="canvas">
    $headerHtml
    <main class="slide-main">$bodyHtml</main>
    <footer class="slide-footer">
      <span>${esc(deckTitle)}</span>
      <div style="display:flex;align-items:center;gap:18px;">
        <div class="progress-track"><div class="progress-fill"></div></div>
        <span>${"%02d".format(slide.slideNumber)} / ${"%02d".format(maxOf(1, totalSlides))}</span>
      </div>
    </footer>
  </div>
</body>
</html>"""
    }
}

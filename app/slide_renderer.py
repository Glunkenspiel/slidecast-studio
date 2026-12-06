"""HTML/CSS 1920x1080 Epiphany slide renderer and Playwright screenshot exporter."""

from __future__ import annotations

import html
import shutil
from pathlib import Path
from typing import Callable, Optional

from playwright.async_api import async_playwright

from app.schemas import EpiphanySlide


THEMES: dict[str, dict[str, str]] = {
    "obsidian": {
        "bg": "#0d1015",
        "surface": "#161b23",
        "surface_alt": "#1d2430",
        "border": "rgba(255,255,255,0.09)",
        "text": "#f3f5f8",
        "muted": "#9aa4b4",
        "accent": "#e8a838",
        "accent_soft": "rgba(232,168,56,0.14)",
        "accent_alt": "#38bdf8",
        "accent_alt_soft": "rgba(56,189,248,0.14)",
        "tension": "#f87171",
        "tension_soft": "rgba(248,113,113,0.14)",
    },
    "slate": {
        "bg": "#11161d",
        "surface": "#1a222d",
        "surface_alt": "#222c3a",
        "border": "rgba(226,232,240,0.11)",
        "text": "#f8fafc",
        "muted": "#94a3b8",
        "accent": "#2dd4bf",
        "accent_soft": "rgba(45,212,191,0.14)",
        "accent_alt": "#fb923c",
        "accent_alt_soft": "rgba(251,146,60,0.14)",
        "tension": "#fb7185",
        "tension_soft": "rgba(251,113,133,0.14)",
    },
    "ivory": {
        "bg": "#f6f3ec",
        "surface": "#ffffff",
        "surface_alt": "#ede8dc",
        "border": "rgba(24,24,27,0.11)",
        "text": "#18181b",
        "muted": "#52525b",
        "accent": "#c25e1a",
        "accent_soft": "rgba(194,94,26,0.11)",
        "accent_alt": "#0f766e",
        "accent_alt_soft": "rgba(15,118,110,0.11)",
        "tension": "#dc2626",
        "tension_soft": "rgba(220,38,38,0.10)",
    },
    "emerald": {
        "bg": "#091513",
        "surface": "#10221e",
        "surface_alt": "#162e29",
        "border": "rgba(209,250,229,0.11)",
        "text": "#ecfdf5",
        "muted": "#8fb7a9",
        "accent": "#34d399",
        "accent_soft": "rgba(52,211,153,0.15)",
        "accent_alt": "#f59e0b",
        "accent_alt_soft": "rgba(245,158,11,0.15)",
        "tension": "#fb7185",
        "tension_soft": "rgba(251,113,133,0.14)",
    },
}


def _esc(text: str) -> str:
    return html.escape(text or "", quote=True)


def _concise(text: str, max_words: int = 16) -> str:
    clean = " ".join((text or "").split())
    words = clean.split(" ") if clean else []
    if len(words) <= max_words:
        return clean
    trimmed = " ".join(words[:max_words]).rstrip(",;:")
    return trimmed if trimmed.endswith((".", "!", "?")) else f"{trimmed}…"


def _visual_labels(slide: EpiphanySlide) -> list[str]:
    labels = [_concise(el, 6) for el in slide.screen_visual_elements if el and el.strip()][:3]
    return labels or ["Old Habit", "Hidden Friction", "New Leverage"]


def _render_layout_body(slide: EpiphanySlide, t: dict[str, str]) -> str:
    labels = _visual_labels(slide)
    layout = slide.layout_type

    if layout == "title":
        chips = "".join(
            f'<div class="title-chip beat-detail" style="--d:{idx};"><span class="chip-dot"></span>{_esc(el)}</div>'
            for idx, el in enumerate(labels)
        )
        return f"""
        <div class="layout-title">
            <h1 class="hero-title beat-setup">{_esc(_concise(slide.screen_headline, 10))}</h1>
            <p class="hero-subtitle beat-flip">{_esc(_concise(slide.visual_reframe, 18))}</p>
            <div class="title-chips">{chips}</div>
        </div>
        """

    if layout == "before-after-flip":
        flip_pills = "".join(
            f'<div class="flip-pill beat-detail"><span class="pill-check">&#10003;</span><span>{_esc(el)}</span></div>'
            for el in labels
        )
        return f"""
        <div class="layout-flip">
            <div class="flip-card old-card beat-setup beat-old">
                <div class="card-kicker tension-kicker">OLD MENTAL MODEL</div>
                <p class="card-anchor">{_esc(_concise(slide.familiar_anchor, 16))}</p>
                <div class="tension-callout beat-tension">
                    <span class="tension-label">THE HIDDEN TRAP</span>
                    <p>{_esc(_concise(slide.cognitive_tension, 16))}</p>
                </div>
            </div>

            <div class="flip-arrow-col beat-flip-badge">
                <div class="flip-circle">&#8644;</div>
                <span class="flip-caption">THE FLIP</span>
            </div>

            <div class="flip-card new-card beat-flip">
                <div class="card-kicker accent-kicker">NEW MENTAL MODEL</div>
                <p class="card-reframe">{_esc(_concise(slide.visual_reframe, 16))}</p>
                <div class="flip-pills">{flip_pills}</div>
            </div>
        </div>
        """

    if layout == "threshold-radar":
        l0 = _esc(labels[0]) if len(labels) > 0 else "Comfort Zone"
        l1 = _esc(labels[1]) if len(labels) > 1 else "Breaking Threshold"
        l2 = _esc(labels[2]) if len(labels) > 2 else "New Operating Regime"
        return f"""
        <div class="layout-radar">
            <div class="radar-visual beat-setup">
                <svg viewBox="0 0 560 440" width="560" height="440" xmlns="http://www.w3.org/2000/svg">
                    <circle cx="280" cy="220" r="190" fill="none" stroke="{t['border']}" stroke-width="2" stroke-dasharray="6 8"/>
                    <g class="radar-tension-ring">
                        <circle cx="280" cy="220" r="130" fill="{t['tension_soft']}" stroke="{t['tension']}" stroke-width="2.5"/>
                        <circle cx="375" cy="290" r="11" fill="{t['tension']}"/>
                    </g>
                    <g class="radar-flip-core">
                        <circle cx="280" cy="220" r="66" fill="{t['accent_soft']}" stroke="{t['accent']}" stroke-width="3"/>
                        <circle cx="280" cy="220" r="12" fill="{t['accent']}"/>
                    </g>
                    <line x1="90" y1="220" x2="470" y2="220" stroke="{t['border']}" stroke-width="1.5"/>
                    <line x1="280" y1="30" x2="280" y2="410" stroke="{t['border']}" stroke-width="1.5"/>
                    <circle cx="430" cy="140" r="10" fill="{t['muted']}"/>
                </svg>
                <div class="radar-legend">
                    <div class="legend-item beat-setup"><span class="dot muted-dot"></span>{l0}</div>
                    <div class="legend-item beat-tension"><span class="dot tension-dot"></span>{l1}</div>
                    <div class="legend-item beat-flip"><span class="dot accent-dot"></span>{l2}</div>
                </div>
            </div>

            <div class="radar-insights">
                <div class="insight-block beat-setup beat-old">
                    <span class="mini-tag">FAMILIAR BASELINE</span>
                    <p>{_esc(_concise(slide.familiar_anchor, 15))}</p>
                </div>
                <div class="insight-block tension-block beat-tension beat-old">
                    <span class="mini-tag tension-text">WHERE IT BREAKS</span>
                    <p>{_esc(_concise(slide.cognitive_tension, 15))}</p>
                </div>
                <div class="insight-block reframe-block beat-flip">
                    <span class="mini-tag accent-text">THE REFRAME</span>
                    <p>{_esc(_concise(slide.visual_reframe, 15))}</p>
                </div>
            </div>
        </div>
        """

    if layout == "conductor-network":
        nodes = labels[:3]
        while len(nodes) < 3:
            nodes.append(f"Node {len(nodes) + 1}")
        return f"""
        <div class="layout-conductor">
            <div class="conductor-stage">
                <div class="hub-node beat-setup">
                    <span class="hub-kicker">CONDUCTOR</span>
                    <strong>{_esc(_concise(slide.screen_headline, 10))}</strong>
                </div>
                <div class="spoke-lines beat-tension" aria-hidden="true">
                    <svg viewBox="0 0 180 340" width="180" height="340" xmlns="http://www.w3.org/2000/svg">
                        <path d="M0 170 C 80 170, 90 56, 180 56" fill="none" stroke="{t['accent']}" stroke-width="3.5"/>
                        <path d="M0 170 L 180 170" fill="none" stroke="{t['accent']}" stroke-width="3.5"/>
                        <path d="M0 170 C 80 170, 90 284, 180 284" fill="none" stroke="{t['accent']}" stroke-width="3.5"/>
                    </svg>
                </div>
                <div class="spoke-nodes beat-tension">
                    <div class="spoke-card"><span class="spoke-idx">01</span><span>{_esc(nodes[0])}</span></div>
                    <div class="spoke-card"><span class="spoke-idx">02</span><span>{_esc(nodes[1])}</span></div>
                    <div class="spoke-card"><span class="spoke-idx">03</span><span>{_esc(nodes[2])}</span></div>
                </div>
            </div>
            <div class="reframe-banner beat-flip">
                <span class="banner-kicker">MENTAL MODEL SHIFT</span>
                <p>{_esc(_concise(slide.visual_reframe, 18))}</p>
            </div>
        </div>
        """

    if layout == "value-inversion":
        pills = "".join(
            f'<div class="inv-pill beat-flip"><span class="inv-num">0{i}</span><span>{_esc(el)}</span></div>'
            for i, el in enumerate(labels, start=1)
        )
        return f"""
        <div class="layout-inversion">
            <div class="inv-bars">
                <div class="inv-row beat-tension beat-old">
                    <div class="inv-meta">
                        <span class="mini-tag tension-text">COLLAPSING COST / OLD BOTTLENECK</span>
                        <p>{_esc(_concise(slide.cognitive_tension, 16))}</p>
                    </div>
                    <div class="bar-track"><div class="bar-fill old-bar"></div></div>
                </div>
                <div class="inv-row beat-flip">
                    <div class="inv-meta">
                        <span class="mini-tag accent-text">NEW SCARCITY / COMPOUNDING LEVERAGE</span>
                        <p>{_esc(_concise(slide.visual_reframe, 16))}</p>
                    </div>
                    <div class="bar-track"><div class="bar-fill new-bar"></div></div>
                </div>
            </div>
            <div class="inv-pillars">{pills}</div>
        </div>
        """

    # Default / action-roadmap
    steps = labels[:3]
    cards = []
    for idx, el in enumerate(steps, start=1):
        arrow = '<div class="road-arrow beat-flip">&#8594;</div>' if idx < len(steps) else ""
        step_cls = "beat-setup" if idx == 1 else ("beat-tension" if idx == 2 else "beat-flip")
        cards.append(
            f"""
            <div class="road-card {step_cls}">
                <div class="road-num">0{idx}</div>
                <div class="road-label">{_esc(el)}</div>
            </div>
            {arrow}
            """
        )
    return f"""
    <div class="layout-roadmap">
        <div class="reframe-banner beat-setup">
            <span class="banner-kicker">THE NEW PLAYBOOK</span>
            <p>{_esc(_concise(slide.visual_reframe, 18))}</p>
        </div>
        <div class="road-track">{"".join(cards)}</div>
    </div>
    """


def render_slide_html(
    slide: EpiphanySlide,
    deck_title: str = "Presentation",
    total_slides: int = 1,
    slide_theme: str = "obsidian",
    beat: str = "flip",
) -> str:
    """Return a self-contained 1920x1080 HTML document for the given EpiphanySlide."""
    t = THEMES.get(slide_theme, THEMES["obsidian"])
    body_html = _render_layout_body(slide, t)
    is_title = slide.layout_type == "title"
    safe_beat = beat if beat in ("setup", "tension", "flip") else "flip"

    header_html = (
        f"""
        <header class="slide-header title-top-header">
            <div class="eyebrow beat-setup">{_esc(slide.title.upper())}</div>
            <div class="title-eyebrow-rule beat-setup"></div>
        </header>
        """
        if is_title
        else f"""
        <header class="slide-header">
            <div class="header-meta">
                <span class="slide-tag">{_esc(slide.layout_type.replace('-', ' ').upper())}</span>
                <span class="meta-dot"></span>
                <span class="deck-crumb">{_esc(slide.title)}</span>
            </div>
            <h1 class="slide-title">{_esc(slide.screen_headline)}</h1>
            <div class="header-divider"></div>
        </header>
        """
    )

    progress_pct = min(100, max(5, int((slide.slide_number / max(1, total_slides)) * 100)))

    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=1920, initial-scale=1.0" />
<title>{_esc(slide.screen_headline)}</title>
<style>
  * {{ box-sizing: border-box; margin: 0; padding: 0; }}
  html, body {{
    width: 1920px;
    height: 1080px;
    overflow: hidden;
    background: {t['bg']};
    color: {t['text']};
    font-family: 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
    -webkit-font-smoothing: antialiased;
  }}
  .canvas {{
    position: relative;
    width: 1920px;
    height: 1080px;
    padding: 58px 108px 94px 108px;
    display: flex;
    flex-direction: column;
    justify-content: flex-start;
    background:
      radial-gradient(circle at 50% 50%, transparent 64%, rgba(4, 6, 12, 0.36) 100%),
      radial-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
      radial-gradient(1100px 580px at 88% 8%, {t['accent_soft']}, transparent 60%),
      radial-gradient(900px 520px at 12% 92%, {t['accent_alt_soft']}, transparent 60%),
      {t['bg']};
    background-size: 100% 100%, 44px 44px, 100% 100%, 100% 100%, 100% 100%;
  }}
  .canvas::before {{
    content: "";
    position: absolute;
    left: 108px;
    right: 108px;
    top: 32px;
    height: 1px;
    background: linear-gradient(90deg, {t['accent']}88, {t['border']} 35%, {t['border']} 65%, {t['accent']}88);
    opacity: 0.72;
    pointer-events: none;
  }}
  .slide-header {{
    position: relative;
    height: 208px;
    flex-shrink: 0;
    display: flex;
    flex-direction: column;
    justify-content: flex-start;
    padding-bottom: 18px;
  }}
  .title-top-header {{
    justify-content: flex-end;
    padding-bottom: 24px;
  }}
  .title-eyebrow-rule {{
    width: 96px;
    height: 4px;
    border-radius: 99px;
    background: {t['accent']};
    box-shadow: 0 0 18px {t['accent_soft']};
    margin-top: 12px;
  }}
  .header-meta {{
    display: flex;
    align-items: center;
    gap: 14px;
    margin-bottom: 14px;
  }}
  .slide-tag {{
    font-size: 16px;
    font-weight: 700;
    letter-spacing: 0.14em;
    color: {t['accent']};
    background: {t['accent_soft']};
    border: 1px solid {t['accent']}44;
    padding: 7px 15px;
    border-radius: 7px;
  }}
  .meta-dot {{
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: {t['accent']};
    opacity: 0.6;
  }}
  .deck-crumb {{
    font-size: 21px;
    color: {t['muted']};
    font-weight: 500;
  }}
  .slide-title {{
    font-size: 62px;
    font-weight: 800;
    line-height: 1.07;
    letter-spacing: -0.028em;
    color: {t['text']};
    max-width: 1680px;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }}
  .header-divider {{
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 2px;
    border-radius: 99px;
    background: linear-gradient(90deg, {t['accent']} 0%, {t['accent']}88 28%, {t['border']} 65%, transparent 100%);
  }}
  .slide-main {{
    height: 720px;
    flex-shrink: 0;
    display: flex;
    align-items: center;
    width: 100%;
    padding-top: 10px;
  }}
  /* Title Layout */
  .layout-title {{
    display: flex;
    flex-direction: column;
    justify-content: center;
    width: 100%;
  }}
  .eyebrow {{
    font-size: 20px;
    font-weight: 700;
    letter-spacing: 0.18em;
    color: {t['accent']};
    margin-bottom: 24px;
  }}
  .hero-title {{
    font-size: 98px;
    font-weight: 800;
    line-height: 1.04;
    letter-spacing: -0.032em;
    max-width: 1580px;
  }}
  .hero-subtitle {{
    margin-top: 30px;
    font-size: 36px;
    line-height: 1.4;
    color: {t['muted']};
    max-width: 1360px;
  }}
  .title-chips {{
    display: flex;
    flex-wrap: wrap;
    gap: 20px;
    margin-top: 52px;
  }}
  .title-chip {{
    display: inline-flex;
    align-items: center;
    gap: 14px;
    background: {t['surface']};
    border: 1px solid {t['border']};
    padding: 18px 28px;
    border-radius: 14px;
    font-size: 26px;
    font-weight: 600;
  }}
  .chip-dot {{
    width: 11px;
    height: 11px;
    border-radius: 50%;
    background: {t['accent']};
  }}
  /* Before-After Flip */
  .layout-flip {{
    display: grid;
    grid-template-columns: 1fr 124px 1.08fr;
    align-items: stretch;
    width: 100%;
    gap: 18px;
  }}
  .flip-card {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 22px;
    padding: 42px 44px;
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    gap: 26px;
  }}
  .new-card {{
    background: {t['surface_alt']};
    border-color: {t['accent']};
  }}
  .card-kicker {{
    font-size: 18px;
    font-weight: 800;
    letter-spacing: 0.14em;
  }}
  .tension-kicker {{ color: {t['tension']}; }}
  .accent-kicker {{ color: {t['accent']}; }}
  .card-anchor {{
    font-size: 31px;
    line-height: 1.38;
    color: {t['muted']};
  }}
  .tension-callout {{
    background: {t['tension_soft']};
    border-left: 5px solid {t['tension']};
    padding: 22px 26px;
    border-radius: 12px;
  }}
  .tension-label {{
    display: block;
    font-size: 15px;
    font-weight: 800;
    letter-spacing: 0.12em;
    color: {t['tension']};
    margin-bottom: 8px;
  }}
  .tension-callout p {{
    font-size: 25px;
    line-height: 1.4;
    color: {t['text']};
  }}
  .card-reframe {{
    font-size: 34px;
    font-weight: 700;
    line-height: 1.32;
    color: {t['text']};
  }}
  .flip-pills {{
    display: flex;
    flex-direction: column;
    gap: 16px;
  }}
  .flip-pill {{
    display: flex;
    align-items: center;
    gap: 16px;
    background: {t['surface']};
    border: 1px solid {t['border']};
    padding: 18px 24px;
    border-radius: 12px;
    font-size: 26px;
    font-weight: 600;
  }}
  .pill-check {{
    color: {t['accent']};
    font-weight: 800;
  }}
  .flip-arrow-col {{
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 12px;
  }}
  .flip-circle {{
    width: 74px;
    height: 74px;
    border-radius: 50%;
    background: {t['accent']};
    color: {t['bg']};
    font-size: 34px;
    font-weight: 800;
    display: flex;
    align-items: center;
    justify-content: center;
  }}
  .flip-caption {{
    font-size: 15px;
    font-weight: 800;
    letter-spacing: 0.14em;
    color: {t['accent']};
  }}
  /* Threshold Radar */
  .layout-radar {{
    display: grid;
    grid-template-columns: 620px 1fr;
    gap: 48px;
    align-items: center;
    width: 100%;
  }}
  .radar-visual {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 22px;
    padding: 28px;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 18px;
  }}
  .radar-legend {{
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 18px;
  }}
  .legend-item {{
    display: inline-flex;
    align-items: center;
    gap: 10px;
    font-size: 21px;
    font-weight: 600;
  }}
  .dot {{
    width: 12px;
    height: 12px;
    border-radius: 50%;
  }}
  .muted-dot {{ background: {t['muted']}; }}
  .tension-dot {{ background: {t['tension']}; }}
  .accent-dot {{ background: {t['accent']}; }}
  .radar-insights {{
    display: flex;
    flex-direction: column;
    gap: 22px;
  }}
  .insight-block {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 18px;
    padding: 28px 34px;
  }}
  .tension-block {{
    border-left: 5px solid {t['tension']};
  }}
  .reframe-block {{
    background: {t['surface_alt']};
    border: 1px solid {t['accent']};
  }}
  .mini-tag {{
    display: block;
    font-size: 16px;
    font-weight: 800;
    letter-spacing: 0.14em;
    color: {t['muted']};
    margin-bottom: 10px;
  }}
  .tension-text {{ color: {t['tension']}; }}
  .accent-text {{ color: {t['accent']}; }}
  .insight-block p {{
    font-size: 27px;
    line-height: 1.38;
  }}
  /* Conductor Network */
  .layout-conductor {{
    display: flex;
    flex-direction: column;
    gap: 36px;
    width: 100%;
  }}
  .conductor-stage {{
    display: grid;
    grid-template-columns: 1fr 180px 1.15fr;
    align-items: center;
    width: 100%;
  }}
  .hub-node {{
    background: {t['surface_alt']};
    border: 2px solid {t['accent']};
    border-radius: 24px;
    padding: 46px 42px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }}
  .hub-kicker {{
    font-size: 17px;
    font-weight: 800;
    letter-spacing: 0.16em;
    color: {t['accent']};
  }}
  .hub-node strong {{
    font-size: 40px;
    line-height: 1.18;
  }}
  .spoke-nodes {{
    display: flex;
    flex-direction: column;
    gap: 22px;
  }}
  .spoke-card {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 16px;
    padding: 26px 32px;
    display: flex;
    align-items: center;
    gap: 22px;
    font-size: 30px;
    font-weight: 700;
  }}
  .spoke-idx {{
    font-size: 22px;
    font-weight: 800;
    color: {t['accent']};
    background: {t['accent_soft']};
    padding: 10px 14px;
    border-radius: 10px;
  }}
  .reframe-banner {{
    background: {t['surface']};
    border-left: 6px solid {t['accent']};
    border-radius: 14px;
    padding: 24px 34px;
  }}
  .banner-kicker {{
    display: block;
    font-size: 15px;
    font-weight: 800;
    letter-spacing: 0.15em;
    color: {t['accent']};
    margin-bottom: 8px;
  }}
  .reframe-banner p {{
    font-size: 28px;
    line-height: 1.38;
    color: {t['text']};
  }}
  /* Value Inversion */
  .layout-inversion {{
    display: flex;
    flex-direction: column;
    gap: 36px;
    width: 100%;
  }}
  .inv-bars {{
    display: flex;
    flex-direction: column;
    gap: 26px;
  }}
  .inv-row {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 18px;
    padding: 30px 36px;
    display: flex;
    flex-direction: column;
    gap: 18px;
  }}
  .inv-meta p {{
    font-size: 28px;
    line-height: 1.35;
  }}
  .bar-track {{
    width: 100%;
    height: 18px;
    background: {t['bg']};
    border-radius: 99px;
    overflow: hidden;
  }}
  .bar-fill {{
    height: 100%;
    border-radius: 99px;
  }}
  .old-bar {{
    width: 24%;
    background: {t['tension']};
  }}
  .new-bar {{
    width: 92%;
    background: {t['accent']};
  }}
  .inv-pillars {{
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 22px;
  }}
  .inv-pill {{
    background: {t['surface_alt']};
    border: 1px solid {t['border']};
    border-radius: 16px;
    padding: 26px 28px;
    display: flex;
    align-items: center;
    gap: 18px;
    font-size: 27px;
    font-weight: 700;
  }}
  .inv-num {{
    color: {t['accent']};
    font-size: 24px;
    font-weight: 800;
  }}
  /* Action Roadmap */
  .layout-roadmap {{
    display: flex;
    flex-direction: column;
    gap: 40px;
    width: 100%;
  }}
  .road-track {{
    display: flex;
    align-items: stretch;
    justify-content: space-between;
    gap: 20px;
    width: 100%;
  }}
  .road-card {{
    flex: 1;
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 20px;
    padding: 44px 36px;
    display: flex;
    flex-direction: column;
    gap: 22px;
  }}
  .road-num {{
    width: 64px;
    height: 64px;
    border-radius: 14px;
    background: {t['accent_soft']};
    color: {t['accent']};
    font-size: 30px;
    font-weight: 800;
    display: flex;
    align-items: center;
    justify-content: center;
  }}
  .road-label {{
    font-size: 36px;
    font-weight: 700;
    line-height: 1.25;
  }}
  .road-arrow {{
    display: flex;
    align-items: center;
    font-size: 44px;
    font-weight: 700;
    color: {t['accent']};
  }}
  /* Footer */
  .slide-footer {{
    position: absolute;
    left: 108px;
    right: 108px;
    bottom: 42px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 18px;
    color: {t['muted']};
  }}
  .progress-track {{
    width: 220px;
    height: 4px;
    background: {t['border']};
    border-radius: 99px;
    overflow: hidden;
  }}
  .progress-fill {{
    height: 100%;
    width: {progress_pct}%;
    background: {t['accent']};
  }}
  /* Dynamic Progressive Beat States (reduced cognitive load + anticipation) */
  body[data-beat="setup"] .beat-tension,
  body[data-beat="setup"] .beat-flip,
  body[data-beat="setup"] .beat-detail,
  body[data-beat="setup"] .radar-tension-ring,
  body[data-beat="setup"] .radar-flip-core {{
    opacity: 0;
  }}
  body[data-beat="setup"] .beat-flip-badge {{
    opacity: 0.25;
  }}
  body[data-beat="setup"] .new-card.beat-flip,
  body[data-beat="setup"] .insight-block.beat-flip,
  body[data-beat="setup"] .reframe-banner.beat-flip,
  body[data-beat="setup"] .inv-row.beat-flip {{
    opacity: 0.22;
    border-style: dashed;
  }}
  body[data-beat="tension"] .beat-flip,
  body[data-beat="tension"] .beat-detail,
  body[data-beat="tension"] .radar-flip-core {{
    opacity: 0;
  }}
  body[data-beat="tension"] .beat-flip-badge {{
    opacity: 0.35;
  }}
  body[data-beat="tension"] .new-card.beat-flip,
  body[data-beat="tension"] .insight-block.beat-flip,
  body[data-beat="tension"] .reframe-banner.beat-flip,
  body[data-beat="tension"] .inv-row.beat-flip {{
    opacity: 0.28;
    border-style: dashed;
  }}
  body[data-beat="tension"] .old-bar {{
    width: 38%;
  }}
  body[data-beat="flip"] .beat-old {{
    opacity: 0.56;
  }}
  /* Broadcast Glass Elevation & Eye Candy */
  .flip-card,
  .radar-visual,
  .insight-block,
  .hub-node,
  .spoke-card,
  .reframe-banner,
  .inv-row,
  .inv-pill,
  .road-card,
  .title-chip,
  .flip-pill {{
    box-shadow:
      0 18px 42px rgba(2, 4, 10, 0.44),
      inset 0 1px 0 rgba(255, 255, 255, 0.09);
  }}
  .new-card,
  .hub-node,
  .reframe-block {{
    box-shadow:
      0 20px 48px rgba(2, 4, 10, 0.52),
      0 0 36px {t['accent_soft']},
      inset 0 1px 0 rgba(255, 255, 255, 0.14);
  }}
  .flip-circle,
  .road-num,
  .progress-fill {{
    box-shadow: 0 0 22px {t['accent_soft']};
  }}
</style>
</head>
<body data-beat="{safe_beat}">
  <div class="canvas">
    {header_html}
    <main class="slide-main">
      {body_html}
    </main>
    <footer class="slide-footer">
      <span>{_esc(deck_title)}</span>
      <div style="display:flex;align-items:center;gap:18px;">
        <div class="progress-track"><div class="progress-fill"></div></div>
        <span>{slide.slide_number:02d} / {max(1, total_slides):02d}</span>
      </div>
    </footer>
  </div>
</body>
</html>"""


async def render_slides_to_pngs(
    slides: list[EpiphanySlide],
    deck_title: str,
    output_dir: Path,
    slide_theme: str = "obsidian",
    on_slide_done: Optional[Callable[[int, int], None]] = None,
) -> list[Path]:
    """Render each EpiphanySlide to a crisp 1920x1080 PNG using Playwright Chromium."""
    output_dir.mkdir(parents=True, exist_ok=True)
    png_paths: list[Path] = []
    total = len(slides)

    async with async_playwright() as p:
        try:
            browser = await p.chromium.launch(headless=True)
        except Exception:
            chrome_path = shutil.which("google-chrome") or shutil.which("chromium")
            if not chrome_path:
                raise
            browser = await p.chromium.launch(headless=True, executable_path=chrome_path)

        try:
            context = await browser.new_context(
                viewport={"width": 1920, "height": 1080},
                device_scale_factor=1,
            )
            page = await context.new_page()

            for idx, slide in enumerate(slides, start=1):
                html_doc = render_slide_html(
                    slide=slide,
                    deck_title=deck_title,
                    total_slides=total,
                    slide_theme=slide_theme,
                    beat="flip",
                )
                await page.set_content(html_doc, wait_until="load")
                png_path = output_dir / f"slide_{idx:03d}.png"
                await page.screenshot(path=str(png_path), type="png")
                png_paths.append(png_path)
                if on_slide_done:
                    on_slide_done(idx, total)
        finally:
            await browser.close()

    return png_paths


async def render_slide_beats_to_pngs(
    slides: list[EpiphanySlide],
    deck_title: str,
    output_dir: Path,
    slide_theme: str = "obsidian",
    on_slide_done: Optional[Callable[[int, int], None]] = None,
) -> list[tuple[Path, Path, Path]]:
    """Render 3 progressive beat stills (setup, tension, flip) per slide for dynamic audio-synced video assembly."""
    output_dir.mkdir(parents=True, exist_ok=True)
    beat_sets: list[tuple[Path, Path, Path]] = []
    total = len(slides)

    async with async_playwright() as p:
        try:
            browser = await p.chromium.launch(headless=True)
        except Exception:
            chrome_path = shutil.which("google-chrome") or shutil.which("chromium")
            if not chrome_path:
                raise
            browser = await p.chromium.launch(headless=True, executable_path=chrome_path)

        try:
            context = await browser.new_context(
                viewport={"width": 1920, "height": 1080},
                device_scale_factor=1,
            )
            page = await context.new_page()

            for idx, slide in enumerate(slides, start=1):
                html_doc = render_slide_html(
                    slide=slide,
                    deck_title=deck_title,
                    total_slides=total,
                    slide_theme=slide_theme,
                    beat="setup",
                )
                await page.set_content(html_doc, wait_until="load")

                p_setup = output_dir / f"slide_{idx:03d}_b1_setup.png"
                await page.screenshot(path=str(p_setup), type="png")

                await page.evaluate("document.body.setAttribute('data-beat', 'tension')")
                p_tension = output_dir / f"slide_{idx:03d}_b2_tension.png"
                await page.screenshot(path=str(p_tension), type="png")

                await page.evaluate("document.body.setAttribute('data-beat', 'flip')")
                p_flip = output_dir / f"slide_{idx:03d}_b3_flip.png"
                await page.screenshot(path=str(p_flip), type="png")

                beat_sets.append((p_setup, p_tension, p_flip))
                if on_slide_done:
                    on_slide_done(idx, total)
        finally:
            await browser.close()

    return beat_sets

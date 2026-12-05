"""HTML/CSS 1920x1080 slide renderer and Playwright screenshot exporter."""

from __future__ import annotations

import html
import shutil
from pathlib import Path
from typing import Callable, Optional

from playwright.async_api import async_playwright

from app.schemas import Slide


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
    },
}


def _esc(text: str) -> str:
    return html.escape(text or "", quote=True)


def _split_pair(item: str) -> tuple[str, str]:
    if "|" in item:
        left, right = item.split("|", 1)
        return left.strip(), right.strip()
    if " vs " in item.lower():
        idx = item.lower().index(" vs ")
        return item[:idx].strip(), item[idx + 4 :].strip()
    if ":" in item:
        left, right = item.split(":", 1)
        return left.strip(), right.strip()
    return item.strip(), ""


def _split_head_body(item: str) -> tuple[str, str]:
    if ":" in item:
        head, body = item.split(":", 1)
        return head.strip(), body.strip()
    if " - " in item:
        head, body = item.split(" - ", 1)
        return head.strip(), body.strip()
    return item.strip(), ""


def _render_layout_body(slide: Slide) -> str:
    items = [el.strip() for el in slide.visual_elements if el and el.strip()]
    layout = slide.layout_type

    if layout == "title":
        chips = "".join(
            f'<div class="title-chip"><span class="chip-dot"></span>{_esc(el)}</div>'
            for el in items[:4]
        )
        return f"""
        <div class="layout-title">
            <div class="eyebrow">PRESENTATION OVERVIEW</div>
            <h1 class="hero-title">{_esc(slide.title)}</h1>
            <p class="hero-subtitle">{_esc(slide.subtitle)}</p>
            <div class="title-chips">{chips}</div>
        </div>
        """

    if layout == "split-comparison":
        pairs = [_split_pair(el) for el in items[:5]]
        if not pairs:
            pairs = [("Before", "After")]
        left_rows = "".join(
            f'<div class="comp-item"><span class="comp-bullet left"></span><span>{_esc(l)}</span></div>'
            for l, _ in pairs
        )
        right_rows = "".join(
            f'<div class="comp-item"><span class="comp-bullet right"></span><span>{_esc(r or l)}</span></div>'
            for l, r in pairs
        )
        return f"""
        <div class="layout-split">
            <div class="comp-card">
                <div class="comp-header left-tag">TRADITIONAL / BEFORE</div>
                <div class="comp-list">{left_rows}</div>
            </div>
            <div class="vs-divider"><span>VS</span></div>
            <div class="comp-card highlight">
                <div class="comp-header right-tag">MODERN / AFTER</div>
                <div class="comp-list">{right_rows}</div>
            </div>
        </div>
        """

    if layout == "flowchart":
        steps = items[:5] or ["Step 1: Define", "Step 2: Build", "Step 3: Launch"]
        nodes_html = []
        for idx, raw in enumerate(steps, start=1):
            head, body = _split_head_body(raw)
            arrow = '<div class="flow-arrow">&#8594;</div>' if idx < len(steps) else ""
            body_html = f'<p class="flow-body">{_esc(body)}</p>' if body else ""
            nodes_html.append(
                f"""
                <div class="flow-node">
                    <div class="flow-badge">{idx:02d}</div>
                    <h3 class="flow-title">{_esc(head)}</h3>
                    {body_html}
                </div>
                {arrow}
                """
            )
        return f'<div class="layout-flowchart">{"".join(nodes_html)}</div>'

    if layout == "two-column-table":
        rows = [_split_pair(el) for el in items[:6]] or [("Dimension", "Key Insight")]
        row_html = "".join(
            f"""
            <tr>
                <td class="col-key">{_esc(k)}</td>
                <td class="col-val">{_esc(v or "—")}</td>
            </tr>
            """
            for k, v in rows
        )
        return f"""
        <div class="layout-table-wrap">
            <table class="data-table">
                <thead>
                    <tr>
                        <th>Dimension</th>
                        <th>Key Takeaway &amp; Detail</th>
                    </tr>
                </thead>
                <tbody>
                    {row_html}
                </tbody>
            </table>
        </div>
        """

    # Default / numbered-steps
    steps = items[:6] or ["Identify the core goal", "Execute with precision", "Measure the outcome"]
    step_cards = []
    for idx, raw in enumerate(steps, start=1):
        head, body = _split_head_body(raw)
        body_html = f'<p class="step-body">{_esc(body)}</p>' if body else ""
        step_cards.append(
            f"""
            <div class="step-card">
                <div class="step-num">{idx:02d}</div>
                <div class="step-content">
                    <h3 class="step-title">{_esc(head)}</h3>
                    {body_html}
                </div>
            </div>
            """
        )
    cols_class = "two-col" if len(steps) >= 4 else "one-col"
    return f'<div class="layout-steps {cols_class}">{"".join(step_cards)}</div>'


def render_slide_html(
    slide: Slide,
    deck_title: str = "Presentation",
    total_slides: int = 1,
    slide_theme: str = "obsidian",
) -> str:
    """Return a self-contained 1920x1080 HTML document for the given slide."""
    t = THEMES.get(slide_theme, THEMES["obsidian"])
    body_html = _render_layout_body(slide)
    is_title = slide.layout_type == "title"

    header_html = (
        ""
        if is_title
        else f"""
        <header class="slide-header">
            <div class="header-meta">
                <span class="slide-tag">{_esc(slide.layout_type.replace('-', ' ').upper())}</span>
                <span class="deck-crumb">{_esc(deck_title)}</span>
            </div>
            <h1 class="slide-title">{_esc(slide.title)}</h1>
            {f'<p class="slide-subtitle">{_esc(slide.subtitle)}</p>' if slide.subtitle else ''}
        </header>
        """
    )

    progress_pct = min(100, max(5, int((slide.slide_number / max(1, total_slides)) * 100)))

    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=1920, initial-scale=1.0" />
<title>{_esc(slide.title)}</title>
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
    padding: 84px 108px 156px 108px; /* Bottom safe margin for burned-in captions */
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    background:
      radial-gradient(1200px 640px at 88% 8%, {t['accent_soft']}, transparent 60%),
      radial-gradient(900px 540px at 12% 92%, {t['accent_alt_soft']}, transparent 60%),
      {t['bg']};
  }}
  .slide-header {{
    margin-bottom: 42px;
  }}
  .header-meta {{
    display: flex;
    align-items: center;
    gap: 18px;
    margin-bottom: 18px;
  }}
  .slide-tag {{
    font-size: 17px;
    font-weight: 700;
    letter-spacing: 0.14em;
    color: {t['accent']};
    background: {t['accent_soft']};
    padding: 8px 16px;
    border-radius: 6px;
  }}
  .deck-crumb {{
    font-size: 20px;
    color: {t['muted']};
    font-weight: 500;
  }}
  .slide-title {{
    font-size: 62px;
    font-weight: 800;
    line-height: 1.12;
    letter-spacing: -0.025em;
    color: {t['text']};
    max-width: 1580px;
  }}
  .slide-subtitle {{
    margin-top: 16px;
    font-size: 28px;
    line-height: 1.4;
    color: {t['muted']};
    max-width: 1460px;
  }}
  .slide-main {{
    flex: 1;
    display: flex;
    align-items: center;
    width: 100%;
  }}
  /* Title Layout */
  .layout-title {{
    display: flex;
    flex-direction: column;
    justify-content: center;
    width: 100%;
    padding: 20px 0;
  }}
  .eyebrow {{
    font-size: 20px;
    font-weight: 700;
    letter-spacing: 0.2em;
    color: {t['accent']};
    margin-bottom: 28px;
  }}
  .hero-title {{
    font-size: 92px;
    font-weight: 800;
    line-height: 1.06;
    letter-spacing: -0.03em;
    max-width: 1560px;
    color: {t['text']};
  }}
  .hero-subtitle {{
    margin-top: 32px;
    font-size: 36px;
    line-height: 1.42;
    color: {t['muted']};
    max-width: 1320px;
  }}
  .title-chips {{
    display: flex;
    flex-wrap: wrap;
    gap: 18px;
    margin-top: 56px;
  }}
  .title-chip {{
    display: inline-flex;
    align-items: center;
    gap: 14px;
    background: {t['surface']};
    border: 1px solid {t['border']};
    padding: 16px 26px;
    border-radius: 12px;
    font-size: 24px;
    font-weight: 600;
    color: {t['text']};
  }}
  .chip-dot {{
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: {t['accent']};
  }}
  /* Split Comparison */
  .layout-split {{
    display: grid;
    grid-template-columns: 1fr 84px 1fr;
    align-items: stretch;
    width: 100%;
    gap: 16px;
  }}
  .comp-card {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 20px;
    padding: 40px 44px;
    display: flex;
    flex-direction: column;
    gap: 24px;
  }}
  .comp-card.highlight {{
    background: {t['surface_alt']};
    border-color: {t['accent']};
  }}
  .comp-header {{
    font-size: 19px;
    font-weight: 700;
    letter-spacing: 0.14em;
    padding-bottom: 18px;
    border-bottom: 1px solid {t['border']};
  }}
  .left-tag {{ color: {t['muted']}; }}
  .right-tag {{ color: {t['accent']}; }}
  .comp-list {{
    display: flex;
    flex-direction: column;
    gap: 22px;
  }}
  .comp-item {{
    display: flex;
    align-items: flex-start;
    gap: 18px;
    font-size: 27px;
    line-height: 1.42;
    color: {t['text']};
  }}
  .comp-bullet {{
    width: 12px;
    height: 12px;
    border-radius: 3px;
    margin-top: 13px;
    flex-shrink: 0;
  }}
  .comp-bullet.left {{ background: {t['muted']}; }}
  .comp-bullet.right {{ background: {t['accent']}; }}
  .vs-divider {{
    display: flex;
    align-items: center;
    justify-content: center;
  }}
  .vs-divider span {{
    width: 60px;
    height: 60px;
    border-radius: 50%;
    background: {t['surface_alt']};
    border: 1px solid {t['border']};
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 20px;
    font-weight: 800;
    color: {t['accent']};
  }}
  /* Flowchart */
  .layout-flowchart {{
    display: flex;
    align-items: stretch;
    justify-content: space-between;
    width: 100%;
    gap: 18px;
  }}
  .flow-node {{
    flex: 1;
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 18px;
    padding: 36px 28px;
    display: flex;
    flex-direction: column;
    gap: 18px;
  }}
  .flow-badge {{
    width: 52px;
    height: 52px;
    border-radius: 12px;
    background: {t['accent_soft']};
    color: {t['accent']};
    font-size: 24px;
    font-weight: 800;
    display: flex;
    align-items: center;
    justify-content: center;
  }}
  .flow-title {{
    font-size: 29px;
    font-weight: 700;
    line-height: 1.25;
    color: {t['text']};
  }}
  .flow-body {{
    font-size: 23px;
    line-height: 1.45;
    color: {t['muted']};
  }}
  .flow-arrow {{
    display: flex;
    align-items: center;
    font-size: 38px;
    font-weight: 700;
    color: {t['accent']};
    flex-shrink: 0;
  }}
  /* Two-Column Table */
  .layout-table-wrap {{
    width: 100%;
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 20px;
    overflow: hidden;
  }}
  .data-table {{
    width: 100%;
    border-collapse: collapse;
  }}
  .data-table thead th {{
    text-align: left;
    padding: 26px 38px;
    background: {t['surface_alt']};
    font-size: 20px;
    font-weight: 700;
    letter-spacing: 0.1em;
    text-transform: uppercase;
    color: {t['accent']};
    border-bottom: 1px solid {t['border']};
  }}
  .data-table tbody td {{
    padding: 26px 38px;
    font-size: 27px;
    line-height: 1.38;
    border-bottom: 1px solid {t['border']};
  }}
  .data-table tbody tr:last-child td {{
    border-bottom: none;
  }}
  .col-key {{
    width: 34%;
    font-weight: 700;
    color: {t['text']};
  }}
  .col-val {{
    color: {t['muted']};
  }}
  /* Numbered Steps */
  .layout-steps {{
    width: 100%;
    display: grid;
    gap: 24px;
  }}
  .layout-steps.one-col {{
    grid-template-columns: 1fr;
  }}
  .layout-steps.two-col {{
    grid-template-columns: 1fr 1fr;
  }}
  .step-card {{
    background: {t['surface']};
    border: 1px solid {t['border']};
    border-radius: 18px;
    padding: 32px 36px;
    display: flex;
    align-items: flex-start;
    gap: 26px;
  }}
  .step-num {{
    font-size: 38px;
    font-weight: 800;
    color: {t['accent']};
    line-height: 1;
    min-width: 58px;
    font-variant-numeric: tabular-nums;
  }}
  .step-title {{
    font-size: 30px;
    font-weight: 700;
    line-height: 1.25;
    color: {t['text']};
  }}
  .step-body {{
    margin-top: 10px;
    font-size: 24px;
    line-height: 1.42;
    color: {t['muted']};
  }}
  /* Subtle top/bottom studio chrome */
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
</style>
</head>
<body>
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
    slides: list[Slide],
    deck_title: str,
    output_dir: Path,
    slide_theme: str = "obsidian",
    on_slide_done: Optional[Callable[[int, int], None]] = None,
) -> list[Path]:
    """Render each slide to a crisp 1920x1080 PNG using Playwright Chromium."""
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

"""Conveyor Belt intro splash animation (1920x1080) and synthesized studio jingle."""

from __future__ import annotations

import asyncio
import math
import shutil
import struct
import wave
from pathlib import Path

from playwright.async_api import async_playwright


INTRO_DURATION_SEC = 2.65
SAMPLE_RATE = 48000


def synthesize_jingle_wav(output_wav: Path, duration_sec: float = INTRO_DURATION_SEC) -> Path:
    """Synthesize a warm, clean 2.65s studio jingle synced to the incandescent bulb turn-on at 1.05s."""
    output_wav.parent.mkdir(parents=True, exist_ok=True)
    num_samples = int(duration_sec * SAMPLE_RATE)

    # Notes: (start_sec, freq_hz, dur_sec, amp, warmth)
    # 0.15s & 0.48s: soft rhythmic conveyor belt pulses (C4, G4)
    # 1.05s: bulb ignites -> bright, warm Cmaj9 "aha!" chime shimmer
    notes = [
        (0.14, 261.63, 0.32, 0.18, 0.35),   # C4 pulse 1
        (0.46, 392.00, 0.34, 0.19, 0.35),   # G4 pulse 2
        (0.76, 440.00, 0.28, 0.15, 0.30),   # A4 lift
        # Bulb turns ON at 1.05s:
        (1.05, 523.25, 1.45, 0.24, 0.50),   # C5 fundamental glow
        (1.11, 659.25, 1.38, 0.20, 0.45),   # E5 major third
        (1.17, 783.99, 1.32, 0.19, 0.45),   # G5 fifth
        (1.24, 1174.66, 1.25, 0.15, 0.35),  # D6 bright incandescent sparkle
    ]

    samples = [0.0] * num_samples
    for start_s, freq, dur_s, amp, warmth in notes:
        start_i = int(start_s * SAMPLE_RATE)
        end_i = min(num_samples, int((start_s + dur_s) * SAMPLE_RATE))
        attack_samples = max(1, int(0.012 * SAMPLE_RATE))
        for i in range(start_i, end_i):
            t = (i - start_i) / SAMPLE_RATE
            env = min(1.0, (i - start_i) / attack_samples) * math.exp(-t * (3.2 / max(0.25, dur_s)))
            # Fundamental + gentle 2nd & 3rd harmonics for warm electric-bell timbre
            val = (
                math.sin(2.0 * math.pi * freq * t)
                + warmth * 0.38 * math.sin(2.0 * math.pi * (freq * 2.0) * t)
                + warmth * 0.14 * math.sin(2.0 * math.pi * (freq * 3.0) * t)
            )
            samples[i] += val * amp * env

    # Soft limiter & tail fade-out
    fade_samples = int(0.18 * SAMPLE_RATE)
    pcm_bytes = bytearray()
    for i, s in enumerate(samples):
        if i >= num_samples - fade_samples:
            s *= (num_samples - i) / max(1, fade_samples)
        clamped = max(-0.95, min(0.95, math.tanh(s)))
        sample_i16 = int(clamped * 32767)
        # Stereo (L, R)
        pcm_bytes.extend(struct.pack("<hh", sample_i16, sample_i16))

    with wave.open(str(output_wav), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(bytes(pcm_bytes))

    return output_wav


def _splash_frame_html(stage: str) -> str:
    """Return 1920x1080 HTML for each Conveyor Belt splash keyframe: 'text_only', 'bulb_off', 'bulb_on'."""
    show_bulb = stage in ("bulb_off", "bulb_on")
    is_lit = stage == "bulb_on"

    bulb_opacity = "1" if show_bulb else "0"
    glow_opacity = "1" if is_lit else "0"
    filament_stroke = "#fff6cc" if is_lit else "#4b5563"
    glass_fill = "url(#litGlass)" if is_lit else "rgba(255,255,255,0.03)"
    glass_stroke = "#f5b841" if is_lit else "#475569"
    word_color = "#fff8e7" if is_lit else "#e5e9f0"
    word_shadow = "0 0 42px rgba(255, 200, 87, 0.42)" if is_lit else "none"
    belt_accent = "#f5b841" if is_lit else "#64748b"

    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<style>
  * {{ box-sizing: border-box; margin: 0; padding: 0; }}
  html, body {{
    width: 1920px; height: 1080px; overflow: hidden;
    background: #0c0f14;
    font-family: 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
  }}
  .stage {{
    position: relative;
    width: 1920px; height: 1080px;
    display: flex; flex-direction: column; align-items: center; justify-content: center;
    background: #0c0f14;
  }}
  .ambient-glow {{
    position: absolute;
    width: 980px; height: 980px;
    top: 40px; left: 50%;
    transform: translateX(-50%);
    border-radius: 50%;
    background: radial-gradient(circle, rgba(255, 209, 102, 0.34) 0%, rgba(232, 168, 56, 0.13) 38%, transparent 70%);
    opacity: {glow_opacity};
    pointer-events: none;
  }}
  .bulb-wrap {{
    position: relative;
    z-index: 2;
    margin-bottom: 34px;
    opacity: {bulb_opacity};
  }}
  .wordmark {{
    position: relative;
    z-index: 2;
    font-size: 112px;
    font-weight: 800;
    letter-spacing: -0.03em;
    color: {word_color};
    text-shadow: {word_shadow};
    line-height: 1;
  }}
  .belt-track {{
    position: relative;
    z-index: 2;
    margin-top: 30px;
    width: 680px;
    height: 14px;
    border-radius: 99px;
    border: 2px solid {belt_accent};
    background: rgba(255,255,255,0.03);
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 0 18px;
  }}
  .roller {{
    width: 6px; height: 6px; border-radius: 50%;
    background: {belt_accent};
  }}
  .tagline {{
    position: relative;
    z-index: 2;
    margin-top: 26px;
    font-size: 24px;
    font-weight: 600;
    letter-spacing: 0.22em;
    text-transform: uppercase;
    color: {"#e8a838" if is_lit else "#6b7688"};
  }}
</style>
</head>
<body>
  <div class="stage">
    <div class="ambient-glow"></div>
    <div class="bulb-wrap">
      <svg width="320" height="320" viewBox="0 0 320 320" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <radialGradient id="litGlass" cx="50%" cy="44%" r="55%">
            <stop offset="0%" stop-color="#fffbeb" stop-opacity="0.98"/>
            <stop offset="42%" stop-color="#ffd166" stop-opacity="0.72"/>
            <stop offset="85%" stop-color="#e89a25" stop-opacity="0.28"/>
            <stop offset="100%" stop-color="#e89a25" stop-opacity="0.06"/>
          </radialGradient>
        </defs>
        <!-- Light rays (visible when lit) -->
        <g stroke="#ffd166" stroke-width="5" stroke-linecap="round" opacity="{glow_opacity}">
          <line x1="160" y1="16" x2="160" y2="42"/>
          <line x1="68" y1="54" x2="86" y2="72"/>
          <line x1="252" y1="54" x2="234" y2="72"/>
          <line x1="34" y1="142" x2="62" y2="142"/>
          <line x1="286" y1="142" x2="258" y2="142"/>
          <line x1="66" y1="224" x2="88" y2="208"/>
          <line x1="254" y1="224" x2="232" y2="208"/>
        </g>
        <!-- Glass globe -->
        <path d="M160 58 C110 58 76 94 76 142 C76 174 96 196 112 218 C119 228 122 238 122 248 L198 248 C198 238 201 228 208 218 C224 196 244 174 244 142 C244 94 210 58 160 58 Z"
              fill="{glass_fill}" stroke="{glass_stroke}" stroke-width="5"/>
        <!-- Filament support stems & coiled tungsten filament -->
        <path d="M138 248 L142 174 M182 248 L178 174" stroke="{filament_stroke}" stroke-width="3.5" fill="none"/>
        <path d="M142 174 Q148 152 154 172 Q160 152 166 172 Q172 152 178 174"
              stroke="{filament_stroke}" stroke-width="5" stroke-linecap="round" stroke-linejoin="round" fill="none"/>
        <!-- Screw base -->
        <rect x="124" y="248" width="72" height="16" rx="4" fill="#334155" stroke="#64748b" stroke-width="2.5"/>
        <rect x="128" y="266" width="64" height="14" rx="4" fill="#273244" stroke="#64748b" stroke-width="2.5"/>
        <path d="M138 280 L182 280 L172 296 L148 296 Z" fill="#1e293b" stroke="#64748b" stroke-width="2.5"/>
      </svg>
    </div>
    <div class="wordmark">Conveyor Belt</div>
    <div class="belt-track">
      <span class="roller"></span><span class="roller"></span><span class="roller"></span>
      <span class="roller"></span><span class="roller"></span><span class="roller"></span>
      <span class="roller"></span><span class="roller"></span><span class="roller"></span>
    </div>
    <div class="tagline">IDEAS IN MOTION</div>
  </div>
</body>
</html>"""


async def ensure_intro_splash_mp4(cache_dir: Path) -> Path:
    """Build and cache the 2.65s 1920x1080 Conveyor Belt intro splash MP4 with jingle."""
    cache_dir.mkdir(parents=True, exist_ok=True)
    cached_mp4 = cache_dir / "conveyor_belt_intro_v1.mp4"
    if cached_mp4.exists() and cached_mp4.stat().st_size > 20_000:
        return cached_mp4

    # 1. Synthesize jingle WAV
    jingle_wav = cache_dir / "jingle.wav"
    synthesize_jingle_wav(jingle_wav, INTRO_DURATION_SEC)

    # 2. Capture 3 crisp 1920x1080 keyframes via Playwright
    frame_paths: list[Path] = []
    async with async_playwright() as p:
        try:
            browser = await p.chromium.launch(headless=True)
        except Exception:
            chrome_path = shutil.which("google-chrome") or shutil.which("chromium")
            if not chrome_path:
                raise
            browser = await p.chromium.launch(headless=True, executable_path=chrome_path)
        try:
            context = await browser.new_context(viewport={"width": 1920, "height": 1080})
            page = await context.new_page()
            for idx, st in enumerate(("text_only", "bulb_off", "bulb_on")):
                await page.set_content(_splash_frame_html(st), wait_until="load")
                out_png = cache_dir / f"intro_{idx}_{st}.png"
                await page.screenshot(path=str(out_png), type="png")
                frame_paths.append(out_png)
        finally:
            await browser.close()

    # 3. Assemble animated 2.65s intro with smooth xfade transitions timed to jingle:
    #    - 0.00s..0.60s: "Conveyor Belt" wordmark
    #    - 0.60s..1.05s: unlit bulb appears above wordmark
    #    - 1.05s..2.65s: incandescent bulb ignites with warm glow (synced with chime!)
    filter_complex = (
        "[0:v]scale=1920:1080,format=yuv420p[v0];"
        "[1:v]scale=1920:1080,format=yuv420p[v1];"
        "[2:v]scale=1920:1080,format=yuv420p[v2];"
        "[v0][v1]xfade=transition=fade:duration=0.25:offset=0.45[x1];"
        "[x1][v2]xfade=transition=fade:duration=0.22:offset=0.98[vout]"
    )

    proc = await asyncio.create_subprocess_exec(
        "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
        "-loop", "1", "-framerate", "30", "-t", "0.70", "-i", str(frame_paths[0]),
        "-loop", "1", "-framerate", "30", "-t", "0.75", "-i", str(frame_paths[1]),
        "-loop", "1", "-framerate", "30", "-t", "1.67", "-i", str(frame_paths[2]),
        "-i", str(jingle_wav),
        "-filter_complex", filter_complex,
        "-map", "[vout]", "-map", "3:a",
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "19", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-ac", "2",
        "-t", f"{INTRO_DURATION_SEC:.2f}",
        "-movflags", "+faststart",
        str(cached_mp4),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    _, stderr = await proc.communicate()
    if proc.returncode != 0:
        raise RuntimeError(f"Intro splash FFmpeg failed: {stderr.decode('utf-8', errors='replace')}")

    return cached_mp4

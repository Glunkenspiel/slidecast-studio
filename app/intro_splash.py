"""Conveyor Belt selectable 1920x1080 opening splash bumpers & stereo jingles:
- 'edison': Legitimate antique ST64 squirrel-cage Edison bulb that flickers on, then rolls down a mechanical conveyor belt (3.60s)
- 'arctic_fox': Moonlit polar twilight where a snowy Arctic Fox looks up toward the glowing Conveyor Belt logo (3.60s)
- 'minimalist': Clean Swiss architectural precision track + gliding amber capsule + geometric wordmark (2.80s)
- 'falling_bulb': Illumination-parody floating bulb riding the belt, falling off the edge, and cracking (3.60s)
- 'none': No splash (0.00s)
"""

from __future__ import annotations

import asyncio
import math
import random
import shutil
import struct
import wave
from pathlib import Path

from playwright.async_api import async_playwright


INTRO_DURATION_SEC = 3.60
INTRO_FPS = 24
SAMPLE_RATE = 48000

VALID_SPLASH_STYLES = ("edison", "arctic_fox", "minimalist", "falling_bulb", "none")


def normalize_splash_style(style: str | None) -> str:
    s = (style or "edison").strip().lower()
    return s if s in VALID_SPLASH_STYLES else "edison"


def duration_for_style(style: str | None) -> float:
    s = normalize_splash_style(style)
    if s == "none":
        return 0.0
    if s == "minimalist":
        return 2.80
    return 3.60


def _edison_glow(t: float) -> float:
    if t < 0.16:
        return 0.02
    if t < 0.23:
        return 0.48
    if t < 0.32:
        return 0.07
    if t < 0.40:
        return 0.82
    if t < 0.47:
        return 0.18
    if t < 0.56:
        return 0.92
    if t < 0.63:
        return 0.34
    if t < 1.06:
        u = max(0.0, min(1.0, (t - 0.63) / 0.43))
        return 0.42 + 0.58 * (u * u * (3.0 - 2.0 * u))
    return min(1.0, 0.97 + 0.03 * math.sin(t * 36.0))


def _write_stereo_wav(output_wav: Path, left: list[float], right: list[float]) -> Path:
    output_wav.parent.mkdir(parents=True, exist_ok=True)
    n = len(left)
    fade_samples = min(n, int(0.18 * SAMPLE_RATE))
    pcm = bytearray()
    for i in range(n):
        fade = (n - i) / max(1, fade_samples) if i >= n - fade_samples else 1.0
        lv = int(max(-0.95, min(0.95, math.tanh(left[i] * fade))) * 32767)
        rv = int(max(-0.95, min(0.95, math.tanh(right[i] * fade))) * 32767)
        pcm.extend(struct.pack("<hh", lv, rv))

    with wave.open(str(output_wav), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(bytes(pcm))
    return output_wav


def synthesize_jingle_wav(output_wav: Path, style: str = "edison") -> Path:
    s = normalize_splash_style(style)
    dur = duration_for_style(s)
    num_samples = max(1, int(dur * SAMPLE_RATE))
    left = [0.0] * num_samples
    right = [0.0] * num_samples

    if s == "edison":
        rng = random.Random(1879)
        for t_start, length_s, gain in ((0.16, 0.065, 0.16), (0.33, 0.070, 0.20), (0.49, 0.075, 0.22)):
            i0 = int(t_start * SAMPLE_RATE)
            i1 = min(num_samples, int((t_start + length_s) * SAMPLE_RATE))
            for i in range(i0, i1):
                dt = (i - i0) / SAMPLE_RATE
                crackle = (rng.random() * 2.0 - 1.0) * math.exp(-dt * 55.0) * 0.45
                hum = (0.6 * math.sin(2.0 * math.pi * 120.0 * dt) + 0.4 * math.sin(2.0 * math.pi * 240.0 * dt)) * gain
                left[i] += (crackle + hum) * 1.1
                right[i] += (crackle + hum) * 0.9

        warm_notes = [
            (87.31, 0.14, 0.0),
            (174.61, 0.13, -0.15),
            (220.00, 0.11, 0.15),
            (293.66, 0.10, -0.22),
            (349.23, 0.10, 0.22),
            (440.00, 0.07, 0.0),
        ]
        for i in range(num_samples):
            t = i / SAMPLE_RATE
            glow = _edison_glow(t)
            env = glow * (min(1.0, (t - 0.50) / 0.65) if t > 0.65 else 0.35)
            ls = rs = 0.0
            for f, amp, pan in warm_notes:
                wow = 1.0 + 0.0018 * math.sin(2.0 * math.pi * 3.8 * t)
                sig = (0.76 * math.sin(2.0 * math.pi * f * wow * t) + 0.24 * math.sin(2.0 * math.pi * f * 2.0 * t)) * amp
                ls += sig * (0.5 - 0.35 * pan)
                rs += sig * (0.5 + 0.35 * pan)
            left[i] += ls * env
            right[i] += rs * env

        clunk0 = int(1.12 * SAMPLE_RATE)
        clunk1 = min(num_samples, int(1.28 * SAMPLE_RATE))
        for i in range(clunk0, clunk1):
            dt = (i - clunk0) / SAMPLE_RATE
            thud = math.sin(2.0 * math.pi * 92.0 * dt) * math.exp(-dt * 28.0) * 0.36
            clank = math.sin(2.0 * math.pi * 680.0 * dt) * math.exp(-dt * 65.0) * 0.16
            left[i] += thud + clank
            right[i] += thud + clank

        click_t = 1.26
        step = 0
        while click_t < 3.46:
            ci0 = int(click_t * SAMPLE_RATE)
            ci1 = min(num_samples, ci0 + int(0.04 * SAMPLE_RATE))
            pan = -0.3 + 0.6 * ((click_t - 1.26) / 2.2)
            for i in range(ci0, ci1):
                dt = (i - ci0) / SAMPLE_RATE
                cenv = math.exp(-dt * 120.0) * 0.13
                metal = math.sin(2.0 * math.pi * 310.0 * dt) + 0.55 * math.sin(2.0 * math.pi * 1180.0 * dt) + 0.35 * (rng.random() * 2.0 - 1.0)
                left[i] += metal * cenv * (0.5 - 0.35 * pan)
                right[i] += metal * cenv * (0.5 + 0.35 * pan)
            click_t += 0.21 if step < 2 else 0.155
            step += 1

    elif s == "arctic_fox":
        rng = random.Random(77)
        aurora = [
            (146.83, 0.13, 0.0),
            (220.00, 0.12, -0.18),
            (369.99, 0.11, 0.18),
            (440.00, 0.10, -0.25),
            (554.37, 0.09, 0.25),
            (659.25, 0.08, 0.0),
        ]
        lp_wind = 0.0
        for i in range(num_samples):
            t = i / SAMPLE_RATE
            env = min(1.0, t / 0.75)
            ls = rs = 0.0
            for f, amp, pan in aurora:
                sh = 1.0 + 0.0022 * math.sin(2.0 * math.pi * 4.4 * t)
                sig = (0.82 * math.sin(2.0 * math.pi * f * sh * t) + 0.18 * math.sin(2.0 * math.pi * f * 2.0 * t)) * amp
                ls += sig * (0.5 - 0.35 * pan)
                rs += sig * (0.5 + 0.35 * pan)
            lp_wind = 0.96 * lp_wind + 0.04 * (rng.random() * 2.0 - 1.0)
            wind = lp_wind * 0.045 * math.sin(min(1.0, t / 3.4) * math.pi)
            left[i] += ls * env + wind
            right[i] += rs * env + wind

        for start_s, freq, pan in ((0.52, 587.33, -0.20), (0.78, 739.99, -0.05), (1.04, 880.00, 0.10), (1.32, 1108.73, 0.20), (1.62, 1174.66, 0.05)):
            i0 = int(start_s * SAMPLE_RATE)
            i1 = min(num_samples, int((start_s + 1.45) * SAMPLE_RATE))
            for i in range(i0, i1):
                dt = (i - i0) / SAMPLE_RATE
                env = min(1.0, dt / 0.006) * math.exp(-dt * 3.2) * 0.18
                bell = math.sin(2.0 * math.pi * freq * dt) + 0.28 * math.sin(2.0 * math.pi * freq * 2.0 * dt) * math.exp(-dt * 6.0)
                left[i] += bell * env * (0.5 - 0.35 * pan)
                right[i] += bell * env * (0.5 + 0.35 * pan)

    elif s == "minimalist":
        for idx, (start_s, freq, pan) in enumerate(((0.16, 349.23, -0.12), (0.48, 523.25, 0.12), (0.48, 880.00, 0.0))):
            gain = 0.08 if idx == 2 else 0.22
            i0 = int(start_s * SAMPLE_RATE)
            i1 = min(num_samples, int((start_s + 2.1) * SAMPLE_RATE))
            for i in range(i0, i1):
                dt = (i - i0) / SAMPLE_RATE
                env = min(1.0, dt / 0.010) * math.exp(-dt * 2.4) * gain
                sig = math.sin(2.0 * math.pi * freq * dt) + 0.16 * math.sin(2.0 * math.pi * freq * 2.0 * dt) * math.exp(-dt * 5.0)
                left[i] += sig * env * (0.5 - 0.3 * pan)
                right[i] += sig * env * (0.5 + 0.3 * pan)

    else:
        rng = random.Random(42)
        choir_freqs = [
            (174.61, 0.11, -0.1), (261.63, 0.11, 0.1), (349.23, 0.13, -0.2),
            (440.00, 0.12, 0.2), (523.25, 0.11, -0.15), (659.25, 0.09, 0.15), (783.99, 0.08, 0.0),
        ]
        swell_end = int(1.86 * SAMPLE_RATE)
        for i in range(min(num_samples, swell_end)):
            t = i / SAMPLE_RATE
            env = min(1.0, t / 0.55) * (min(1.0, (1.86 - t) / 0.03) if t > 1.83 else 1.0) * (0.85 + 0.15 * (t / 1.85))
            l_sum = r_sum = 0.0
            for f, amp, pan in choir_freqs:
                vib = 1.0 + 0.0025 * math.sin(2.0 * math.pi * 5.2 * t)
                sig = (0.70 * math.sin(2.0 * math.pi * f * vib * t) + 0.22 * math.sin(2.0 * math.pi * f * 2.0 * t) + 0.08 * math.sin(2.0 * math.pi * f * 3.0 * t)) * amp
                l_sum += sig * (0.5 - 0.35 * pan)
                r_sum += sig * (0.5 + 0.35 * pan)
            left[i] += l_sum * env
            right[i] += r_sum * env

        fall_start, fall_end = int(1.96 * SAMPLE_RATE), int(2.35 * SAMPLE_RATE)
        phase = 0.0
        for i in range(fall_start, min(num_samples, fall_end)):
            u = (i - fall_start) / max(1, fall_end - fall_start)
            freq = 940.0 * ((230.0 / 940.0) ** (u ** 1.25))
            phase += 2.0 * math.pi * freq / SAMPLE_RATE
            fenv = math.sin(math.pi * min(1.0, u * 1.15)) * 0.22
            w = math.sin(phase)
            left[i] += w * fenv * 0.85
            right[i] += w * fenv * 1.15

        crack_i0, crack_len = int(2.35 * SAMPLE_RATE), int(0.42 * SAMPLE_RATE)
        prev_n = 0.0
        pings = [(0.000, 2480.0, 0.11, 0.24), (0.006, 3720.0, 0.09, 0.20), (0.015, 5180.0, 0.08, 0.16), (0.055, 4250.0, 0.12, 0.13)]
        for k in range(crack_len):
            idx = crack_i0 + k
            if idx >= num_samples:
                break
            dt = k / SAMPLE_RATE
            rn = rng.random() * 2.0 - 1.0
            sig = (rn - prev_n) * math.exp(-dt * 58.0) * 0.55 + math.sin(2.0 * math.pi * 410.0 * dt) * math.exp(-dt * 42.0) * 0.28
            prev_n = rn
            for ds, pf, pd, pa in pings:
                if dt >= ds:
                    pdt = dt - ds
                    sig += math.sin(2.0 * math.pi * pf * pdt) * math.exp(-pdt * (5.0 / pd)) * pa
            left[idx] += sig * 0.80
            right[idx] += sig * 1.20

    return _write_stereo_wav(output_wav, left, right)


ANIMATION_CANVAS_HTML = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  html, body { width: 1920px; height: 1080px; overflow: hidden; background: #07090e; }
  canvas { display: block; width: 1920px; height: 1080px; }
</style>
</head>
<body>
<canvas id="c" width="1920" height="1080"></canvas>
<script>
const canvas = document.getElementById('c');
const ctx = canvas.getContext('2d');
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
  ctx.beginPath(); ctx.arc(0, 0, r * 0.62, 0, Math.PI * 2); ctx.stroke();
  for (let k = 0; k < 4; k++) { ctx.save(); ctx.rotate(k * Math.PI / 4); ctx.beginPath(); ctx.moveTo(-r*0.85,0); ctx.lineTo(r*0.85,0); ctx.stroke(); ctx.restore(); }
  ctx.fillStyle = '#b08442'; ctx.beginPath(); ctx.arc(0, 0, 11, 0, Math.PI * 2); ctx.fill();
  ctx.restore();
}

window.renderFrame = function(style, t) {
  ctx.clearRect(0, 0, 1920, 1080);
  if (style === 'arctic_fox') {
    const sky = ctx.createLinearGradient(960, 0, 960, 920);
    sky.addColorStop(0, '#050a16'); sky.addColorStop(0.58, '#0b182c'); sky.addColorStop(1, '#132844');
    ctx.fillStyle = sky; ctx.fillRect(0, 0, 1920, 1080);
    for (const [sx, sy, sr, ph] of STARS) {
      const tw = 0.45 + 0.55 * (0.5 + 0.5 * Math.sin(t * 3.4 + ph));
      ctx.fillStyle = `rgba(232,244,255,${0.86 * tw})`;
      ctx.beginPath(); ctx.arc(sx, sy, sr, 0, Math.PI * 2); ctx.fill();
    }
    const ag = ctx.createLinearGradient(300, 220, 1650, 420);
    ag.addColorStop(0, 'rgba(45,212,191,0)'); ag.addColorStop(0.35, 'rgba(45,212,191,0.16)');
    ag.addColorStop(0.72, 'rgba(232,168,56,0.19)'); ag.addColorStop(1, 'rgba(56,189,248,0)');
    ctx.fillStyle = ag;
    ctx.beginPath();
    ctx.moveTo(180, 340);
    ctx.bezierCurveTo(620, 180 + Math.sin(t*1.4)*22, 1180, 410 + Math.cos(t*1.2)*24, 1780, 220);
    ctx.lineTo(1780, 380);
    ctx.bezierCurveTo(1180, 530 + Math.cos(t*1.2)*24, 620, 310 + Math.sin(t*1.4)*22, 180, 450);
    ctx.closePath(); ctx.fill();

    const lf = Math.min(1, Math.max(0, (t - 0.32) / 0.95)), le = lf * lf * (3 - 2 * lf), lx = 1080, ly = 258;
    if (le > 0.01) {
      const lg = ctx.createRadialGradient(lx, ly, 10, lx, ly, 420);
      lg.addColorStop(0, `rgba(255,204,102,${0.36 * le})`); lg.addColorStop(1, 'rgba(255,204,102,0)');
      ctx.fillStyle = lg; ctx.beginPath(); ctx.arc(lx, ly, 420, 0, Math.PI * 2); ctx.fill();
      ctx.fillStyle = `rgba(16,28,48,${0.82 * le})`; ctx.strokeStyle = `rgba(232,168,56,${0.95 * le})`; ctx.lineWidth = 3.5;
      ctx.beginPath(); ctx.roundRect(lx - 92, ly - 108, 184, 40, 20); ctx.fill(); ctx.stroke();
      for (let k = 0; k < 3; k++) {
        const u = (t * 0.45 + k / 3) % 1;
        ctx.fillStyle = `rgba(255,224,140,${0.95 * le})`;
        ctx.beginPath(); ctx.arc(lx - 64 + u * 128, ly - 88, 7, 0, Math.PI * 2); ctx.fill();
      }
      ctx.save();
      ctx.font = '900 82px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
      ctx.fillStyle = `rgba(248,251,255,${le})`; ctx.shadowColor = `rgba(232,168,56,${0.55 * le})`; ctx.shadowBlur = 28;
      ctx.fillText('CONVEYOR BELT', lx, ly + 4);
      ctx.shadowBlur = 0;
      ctx.font = '700 19px Inter, sans-serif'; ctx.fillStyle = `rgba(232,168,56,${0.86 * le})`;
      ctx.fillText('IDEAS IN NORTHERN MOTION', lx, ly + 58);
      ctx.restore();
    }
    ctx.fillStyle = '#162842';
    ctx.beginPath(); ctx.moveTo(0,845); ctx.bezierCurveTo(480,770,1120,795,1920,735); ctx.lineTo(1920,1080); ctx.lineTo(0,1080); ctx.closePath(); ctx.fill();
    const sg = ctx.createLinearGradient(960, 760, 960, 1080);
    sg.addColorStop(0, '#d4e4f8'); sg.addColorStop(0.45, '#9ab4d6'); sg.addColorStop(1, '#627ea6');
    ctx.fillStyle = sg;
    ctx.beginPath(); ctx.moveTo(0,805); ctx.bezierCurveTo(420,748,820,818,1340,855); ctx.bezierCurveTo(1580,872,1760,850,1920,838); ctx.lineTo(1920,1080); ctx.lineTo(0,1080); ctx.closePath(); ctx.fill();

    const lp = Math.min(1, Math.max(0, (t - 0.68) / 1.15)), look = lp * lp * (3 - 2 * lp);
    const headRad = (4 - 37 * look) * Math.PI / 180, sway = Math.sin(t * 2.4) * 7;
    ctx.save(); ctx.translate(585, 796);
    ctx.fillStyle = 'rgba(62,88,128,0.34)'; ctx.beginPath(); ctx.ellipse(-10, 4, 125, 18, 0, 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = '#eaf2fe';
    ctx.beginPath(); ctx.moveTo(-58, -12); ctx.bezierCurveTo(-148, -26 + sway*0.4, -210, -92 + sway, -176, -146 + sway);
    ctx.bezierCurveTo(-146, -186 + sway, -72, -162 + sway*0.6, -44, -110); ctx.bezierCurveTo(-28, -78, -32, -34, -58, -12); ctx.fill();
    ctx.fillStyle = '#ffffff'; ctx.beginPath(); ctx.arc(-166, -132 + sway, 24, 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = '#eef5ff';
    ctx.beginPath(); ctx.moveTo(-66, 2); ctx.bezierCurveTo(-82, -58, -56, -142, 4, -166); ctx.bezierCurveTo(42, -180, 68, -148, 66, -92); ctx.lineTo(54, 4); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#f6faff'; ctx.beginPath(); ctx.roundRect(40, -76, 28, 84, 13); ctx.fill();
    ctx.fillStyle = '#ffffff'; ctx.beginPath(); ctx.moveTo(6,-162); ctx.bezierCurveTo(48,-172,84,-142,82,-104); ctx.lineTo(68,-96); ctx.lineTo(76,-82); ctx.bezierCurveTo(54,-64,22,-78,8,-114); ctx.closePath(); ctx.fill();
    ctx.save(); ctx.translate(28, -162); ctx.rotate(headRad);
    ctx.fillStyle = '#d6e4f6'; ctx.beginPath(); ctx.moveTo(-10,-34); ctx.bezierCurveTo(-18,-72,-2,-96,10,-94); ctx.bezierCurveTo(20,-76,22,-50,14,-30); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#f8fbff';
    ctx.beginPath(); ctx.moveTo(-36,-6); ctx.bezierCurveTo(-44,-34,-24,-60,12,-58); ctx.bezierCurveTo(38,-56,54,-38,86,-24);
    ctx.bezierCurveTo(94,-20,94,-10,84,-6); ctx.bezierCurveTo(62,2,44,8,22,12); ctx.lineTo(6,20); ctx.lineTo(-6,12); ctx.lineTo(-22,16); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#f5faff'; ctx.beginPath(); ctx.moveTo(-26,-30); ctx.bezierCurveTo(-34,-68,-18,-96,-2,-92); ctx.bezierCurveTo(10,-72,10,-46,2,-24); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#647692'; ctx.beginPath(); ctx.moveTo(-18,-34); ctx.bezierCurveTo(-22,-60,-12,-78,-3,-76); ctx.bezierCurveTo(4,-62,4,-44,-2,-30); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#141924'; ctx.beginPath(); ctx.ellipse(86, -17, 6.5, 5, 0, 0, Math.PI * 2); ctx.fill();
    ctx.beginPath(); ctx.ellipse(36, -27, 8, 5.5, -0.14, 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = '#ffffff'; ctx.beginPath(); ctx.arc(39, -29, 2.4, 0, Math.PI * 2); ctx.fill();
    ctx.restore(); ctx.restore();
  } else if (style === 'minimalist') {
    ctx.fillStyle = '#0b0d12'; ctx.fillRect(0, 0, 1920, 1080);
    const lu = Math.min(1, t / 0.78), le = 1 - Math.pow(1 - lu, 3), hs = 310 * le;
    ctx.strokeStyle = 'rgba(226,232,240,0.28)'; ctx.lineWidth = 2;
    ctx.beginPath(); ctx.moveTo(960 - hs, 558); ctx.lineTo(960 + hs, 558); ctx.stroke();
    if (le > 0.1) {
      const cu = Math.min(1, Math.max(0, (t - 0.08) / 1.45)), ce = cu * cu * (3 - 2 * cu), cw = 68;
      const cx = (960 - hs + cw/2) + ce * Math.max(0, hs * 2 - cw);
      ctx.fillStyle = '#e8a838'; ctx.beginPath(); ctx.roundRect(cx - cw/2, 555.5, cw, 5, 3); ctx.fill();
    }
    const tu = Math.min(1, Math.max(0, (t - 0.24) / 0.82)), te = 1 - Math.pow(1 - tu, 3);
    if (te > 0.01) {
      ctx.font = '800 62px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
      ctx.fillStyle = `rgba(243,245,248,${te})`;
      ctx.fillText('C O N V E Y O R   B E L T', 960, 508 + (1 - te) * 14);
    }
    [0.68, 0.92, 1.16].forEach((dt, i) => {
      const du = Math.min(1, Math.max(0, (t - dt) / 0.28));
      if (du > 0) {
        ctx.fillStyle = i === 0 ? `rgba(232,168,56,${du})` : `rgba(148,163,184,${(0.55 - i*0.15)*du})`;
        ctx.beginPath(); ctx.arc(936 + i * 24, 594, 4, 0, Math.PI * 2); ctx.fill();
      }
    });
  } else if (style === 'falling_bulb') {
    const impact = 2.35, cracked = t >= impact;
    const flick = (t >= 2.50 && t <= 2.56) || (t >= 2.68 && t <= 2.73);
    const lit = !cracked || flick;
    ctx.fillStyle = '#07090e'; ctx.fillRect(0, 0, 1920, 1080);
    const sg = ctx.createLinearGradient(960, 0, 960, 920);
    sg.addColorStop(0, `rgba(255,220,130,${lit ? 0.25 : 0.08})`); sg.addColorStop(1, 'rgba(7,9,14,0)');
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
    if (t < 1.85) { const u = t/1.85; bx = 510 + u*822; by = 538 + Math.sin(t*7.5)*11; rot = Math.sin(t*5.2)*0.06; }
    else if (t < 1.98) { const u = (t-1.85)/0.13; bx = 1332 + u*26; by = 538 + u*8; rot = u*0.42; }
    else if (t < impact) { const u = (t-1.98)/(impact-1.98); bx = 1358 + u*66; by = 546 + u*u*300; rot = 0.42 + u*1.42; }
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
      for (const [vx, vy] of SHARDS) { ctx.fillRect(1428 + vx*2*dt, Math.min(883, 855 + vy*2*dt + 680*dt*dt), 14, 10); }
    }
  } else {
    const glow = edisonGlow(t), travel = edisonTravel(t);
    ctx.fillStyle = '#0a0908'; ctx.fillRect(0, 0, 1920, 1080);
    const bx = 560 + travel, by = 656 + (bx - 300) * 0.038 - 68;
    if (glow > 0.03) {
      const rg = ctx.createRadialGradient(bx, by, 10, bx, by, 820);
      rg.addColorStop(0, `rgba(255,168,52,${0.46 * glow})`); rg.addColorStop(0.5, `rgba(184,96,24,${0.18 * glow})`); rg.addColorStop(1, 'rgba(10,9,8,0)');
      ctx.fillStyle = rg; ctx.fillRect(0, 0, 1920, 1080);
    }
    const tv = 0.18 + 0.82 * glow;
    ctx.save();
    ctx.font = '900 88px Inter, sans-serif'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
    ctx.fillStyle = `rgba(${Math.round(180+75*glow)},${Math.round(158+78*glow)},${Math.round(126+74*glow)},${tv})`;
    if (glow > 0.2) { ctx.shadowColor = `rgba(255,152,36,${0.6*glow})`; ctx.shadowBlur = 30; }
    ctx.fillText('CONVEYOR BELT', 960, 255);
    ctx.shadowBlur = 0; ctx.font = '700 20px Inter, sans-serif'; ctx.fillStyle = `rgba(232,168,56,${0.85 * tv})`;
    ctx.fillText('VINTAGE CRAFT  •  MECHANICAL PRECISION', 960, 326);
    ctx.restore();

    ctx.save(); ctx.translate(300, 656); ctx.rotate(0.038);
    const span = 1320, gh = 88, lbx = bx - 300;
    ctx.fillStyle = '#181716'; ctx.fillRect(130, gh, 38, 360); ctx.fillRect(span - 168, gh, 38, 360);
    ctx.fillStyle = '#1c1b1a'; ctx.strokeStyle = `rgb(${Math.round(72+110*glow)},${Math.round(64+68*glow)},${Math.round(54+20*glow)})`; ctx.lineWidth = 3.5;
    ctx.beginPath(); ctx.roundRect(-10, 8, span + 20, gh - 8, 18); ctx.fill(); ctx.stroke();
    for (let sx = -38 + (travel % 38); sx < span + 38; sx += 38) {
      if (sx >= 14 && sx <= span - 36) {
        const sh = Math.max(0, 1 - Math.abs(sx + 14 - lbx) / 260) * glow;
        ctx.fillStyle = `rgb(${Math.round(46+145*sh)},${Math.round(44+98*sh)},${Math.round(42+40*sh)})`;
        ctx.beginPath(); ctx.roundRect(sx, -7, 29, 14, 3); ctx.fill();
      }
    }
    const gDeg = travel * 1.15;
    drawSprocket(ctx, 26, gh/2 + 4, 48, 12, gDeg, glow);
    drawSprocket(ctx, span - 26, gh/2 + 4, 48, 12, gDeg, glow);
    for (let rx = 185; rx <= span - 180; rx += 164) {
      ctx.save(); ctx.translate(rx, gh/2 + 4); ctx.rotate(gDeg * Math.PI / 100);
      ctx.fillStyle = '#262422'; ctx.strokeStyle = '#6c6050'; ctx.lineWidth = 2.8;
      ctx.beginPath(); ctx.arc(0, 0, 20, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
      ctx.beginPath(); ctx.moveTo(-14,0); ctx.lineTo(14,0); ctx.moveTo(0,-14); ctx.lineTo(0,14); ctx.stroke();
      ctx.restore();
    }
    const roll = travel / 46;
    ctx.save(); ctx.translate(lbx, -58); ctx.rotate((travel > 0 ? Math.sin(travel * 0.16) * 1.6 : 0) * Math.PI / 180);
    if (glow > 0.02) {
      const hg = ctx.createRadialGradient(18, 0, 8, 18, 0, 230);
      hg.addColorStop(0, `rgba(255,196,92,${0.66 * glow})`); hg.addColorStop(1, 'rgba(210,100,20,0)');
      ctx.fillStyle = hg; ctx.beginPath(); ctx.arc(18, 0, 230, 0, Math.PI * 2); ctx.fill();
    }
    ctx.fillStyle = '#161413'; ctx.beginPath(); ctx.moveTo(-108,-13); ctx.lineTo(-118,-7); ctx.lineTo(-118,7); ctx.lineTo(-108,13); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#a87e3c'; ctx.strokeStyle = '#deb66c'; ctx.lineWidth = 2;
    ctx.beginPath(); ctx.roundRect(-108, -25, 42, 50, 6); ctx.fill(); ctx.stroke();
    ctx.beginPath(); ctx.moveTo(-66, -24); ctx.bezierCurveTo(-28, -28, 4, -52, 44, -52); ctx.bezierCurveTo(82, -52, 106, -28, 107, -5);
    ctx.lineTo(118, 0); ctx.lineTo(107, 5); ctx.bezierCurveTo(106, 28, 82, 52, 44, 52); ctx.bezierCurveTo(4, 52, -28, 28, -66, 24); ctx.closePath();
    ctx.fillStyle = `rgba(245,180,82,${0.14 + 0.34 * glow})`; ctx.strokeStyle = `rgba(245,192,108,${0.48 + 0.44 * glow})`; ctx.lineWidth = 3; ctx.fill(); ctx.stroke();
    ctx.strokeStyle = 'rgba(210,190,160,0.6)'; ctx.lineWidth = 5; ctx.beginPath(); ctx.moveTo(-66, 0); ctx.lineTo(64, 0); ctx.stroke();
    for (let i = 0; i < 6; i++) {
      const th = roll + i * Math.PI / 3, yp = Math.sin(th) * 31;
      ctx.beginPath(); ctx.moveTo(-40, yp * 0.22); ctx.lineTo(-22, yp * 0.78); ctx.bezierCurveTo(8, yp, 40, yp, 64, yp * 0.88); ctx.lineTo(-38, yp * 0.12);
      if (glow > 0.03) {
        ctx.strokeStyle = `rgba(255,142,28,${0.55 * glow})`; ctx.lineWidth = 6; ctx.stroke();
        ctx.strokeStyle = `rgba(255,238,185,${0.92 * glow})`; ctx.lineWidth = 2.3; ctx.stroke();
      } else {
        ctx.strokeStyle = 'rgba(85,72,60,0.7)'; ctx.lineWidth = 2; ctx.stroke();
      }
    }
    ctx.restore(); ctx.restore();
  }
};
</script>
</body>
</html>
"""


async def ensure_intro_splash_mp4(cache_dir: Path, style: str = "edison") -> Path | None:
    """Render and cache the 1920x1080 Conveyor Belt intro MP4 for the chosen splash style."""
    clean_style = normalize_splash_style(style)
    if clean_style == "none":
        return None

    dur = duration_for_style(clean_style)
    cache_dir.mkdir(parents=True, exist_ok=True)
    cached_mp4 = cache_dir / f"conveyor_belt_intro_{clean_style}_v3.mp4"
    if cached_mp4.exists() and cached_mp4.stat().st_size > 20_000:
        return cached_mp4

    jingle_wav = cache_dir / f"jingle_{clean_style}_v3.wav"
    synthesize_jingle_wav(jingle_wav, clean_style)

    frames_dir = cache_dir / f"frames_{clean_style}_v3"
    frames_dir.mkdir(parents=True, exist_ok=True)
    total_frames = int(round(dur * INTRO_FPS))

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
            await page.set_content(ANIMATION_CANVAS_HTML, wait_until="load")
            for idx in range(total_frames):
                t_sec = idx / INTRO_FPS
                await page.evaluate(f"window.renderFrame({clean_style!r}, {t_sec:.4f})")
                frame_png = frames_dir / f"f_{idx:04d}.png"
                await page.screenshot(path=str(frame_png), type="png")
        finally:
            await browser.close()

    proc = await asyncio.create_subprocess_exec(
        "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
        "-framerate", str(INTRO_FPS),
        "-i", str(frames_dir / "f_%04d.png"),
        "-i", str(jingle_wav),
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "19", "-pix_fmt", "yuv420p",
        "-r", "30",
        "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-ac", "2",
        "-t", f"{dur:.2f}",
        "-movflags", "+faststart",
        str(cached_mp4),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    _, stderr = await proc.communicate()
    shutil.rmtree(frames_dir, ignore_errors=True)
    if proc.returncode != 0:
        raise RuntimeError(f"Intro splash FFmpeg failed: {stderr.decode('utf-8', errors='replace')}")

    return cached_mp4


VALID_AHA_SFX_STYLES = ("chime", "bulb_ding", "warm_ding", "off")


def normalize_aha_sfx_style(style: str | None) -> str:
    s = (style or "chime").strip().lower()
    if s in ("off", "none", "false"):
        return "off"
    if s in ("bulb_ding", "lightbulb", "bulb"):
        return "bulb_ding"
    if s in ("warm_ding", "ding", "bell"):
        return "warm_ding"
    return "chime"


def synthesize_aha_sfx_wav(output_wav: Path, style: str = "chime", sample_rate: int = SAMPLE_RATE) -> Path | None:
    """Synthesize a crisp multi-harmonic Aha moment stereo sound effect WAV."""
    clean = normalize_aha_sfx_style(style)
    if clean == "off":
        return None

    dur_sec = 1.35
    n = int(round(dur_sec * sample_rate))
    left = [0.0] * n
    right = [0.0] * n

    def add_tone(start_s: float, freq: float, amp: float, decay: float, pan: float = 0.0) -> None:
        i0 = max(0, int(round(start_s * sample_rate)))
        lg = 1.0 - max(0.0, pan) * 0.25
        rg = 1.0 + min(0.0, pan) * 0.25
        for i in range(i0, n):
            dt = (i - i0) / sample_rate
            env = min(1.0, dt / 0.005) * math.exp(-dt * decay) * amp
            if dt > 0.02 and env < 0.0004:
                break
            sig = math.sin(2.0 * math.pi * freq * dt)
            left[i] += sig * env * lg
            right[i] += sig * env * rg

    if clean == "bulb_ding":
        rng = random.Random(42)
        prev = 0.0
        for i in range(min(n, int(0.065 * sample_rate))):
            dt = i / sample_rate
            r_val = rng.uniform(-1.0, 1.0)
            hp = r_val - prev
            prev = r_val
            snap = (
                hp * 0.42 + math.sin(2.0 * math.pi * 2150.0 * dt) * 0.45 + math.sin(2.0 * math.pi * 4300.0 * dt) * 0.22
            ) * math.exp(-dt * 68.0) * 0.36
            left[i] += snap * 0.95
            right[i] += snap * 1.05
        add_tone(0.045, 880.0, 0.52, 2.8, -0.05)
        add_tone(0.045, 1318.51, 0.44, 3.2, 0.06)
        add_tone(0.045, 1760.0, 0.34, 4.1, 0.0)
        add_tone(0.045, 2637.02, 0.16, 7.5, 0.04)
    elif clean == "warm_ding":
        add_tone(0.0, 659.25, 0.48, 2.6, -0.04)
        add_tone(0.0, 1318.51, 0.54, 3.1, 0.04)
        add_tone(0.0, 1975.53, 0.26, 4.8, 0.0)
        add_tone(0.0, 2637.02, 0.12, 8.0, 0.0)
    else:
        add_tone(0.0, 783.99, 0.44, 2.8, -0.10)
        add_tone(0.065, 1174.66, 0.48, 3.0, 0.05)
        add_tone(0.115, 1567.98, 0.40, 3.4, 0.12)
        add_tone(0.115, 2349.32, 0.14, 5.2, -0.06)

    peak = 0.01
    for l_val, r_val in zip(left, right):
        peak = max(peak, abs(l_val), abs(r_val))
    norm_gain = 1.05 / peak

    output_wav.parent.mkdir(parents=True, exist_ok=True)
    fade_samples = min(n, int(0.14 * sample_rate))
    pcm = bytearray()
    for i in range(n):
        fade = (n - i) / max(1, fade_samples) if i >= n - fade_samples else 1.0
        lv = int(max(-0.95, min(0.95, math.tanh(left[i] * norm_gain * fade))) * 32767)
        rv = int(max(-0.95, min(0.95, math.tanh(right[i] * norm_gain * fade))) * 32767)
        pcm.extend(struct.pack("<hh", lv, rv))

    with wave.open(str(output_wav), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(bytes(pcm))
    return output_wav


"""Conveyor Belt Illumination-style intro bumper (3.60s, 1920x1080):
A glowing floating incandescent lightbulb rides across a conveyor belt beneath
spotlight-lit 'CONVEYOR BELT' lettering, rolls off the edge, falls, and cracks!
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


def synthesize_jingle_wav(output_wav: Path, duration_sec: float = INTRO_DURATION_SEC) -> Path:
    """Synthesize the 3.60s comedic Illumination-style swell -> whistle fall -> bulb crack & zap jingle."""
    output_wav.parent.mkdir(parents=True, exist_ok=True)
    num_samples = int(duration_sec * SAMPLE_RATE)
    left = [0.0] * num_samples
    right = [0.0] * num_samples
    rng = random.Random(42)

    # 1. 0.00s - 1.85s: Grand angelic "Illumination"-style major-9th choir/pad swell (Fmaj9: F3, C4, F4, A4, C5, E5, G5)
    choir_freqs = [
        (174.61, 0.11, -0.1),
        (261.63, 0.11, 0.1),
        (349.23, 0.13, -0.2),
        (440.00, 0.12, 0.2),
        (523.25, 0.11, -0.15),
        (659.25, 0.09, 0.15),
        (783.99, 0.08, 0.0),
    ]
    swell_end = int(1.86 * SAMPLE_RATE)
    for i in range(min(num_samples, swell_end)):
        t = i / SAMPLE_RATE
        # Smooth cinema swell in, then abrupt comedic cut at 1.85s
        attack = min(1.0, t / 0.55)
        cutoff = min(1.0, (1.86 - t) / 0.03) if t > 1.83 else 1.0
        env = attack * cutoff * (0.85 + 0.15 * (t / 1.85))
        l_sum = 0.0
        r_sum = 0.0
        for f, amp, pan in choir_freqs:
            # Slight chorus detune for lush studio pad feel
            vib = 1.0 + 0.0025 * math.sin(2.0 * math.pi * 5.2 * t)
            sig = (
                0.70 * math.sin(2.0 * math.pi * f * vib * t)
                + 0.22 * math.sin(2.0 * math.pi * (f * 2.0) * t)
                + 0.08 * math.sin(2.0 * math.pi * (f * 3.0) * t)
            ) * amp
            l_sum += sig * (0.5 - 0.35 * pan)
            r_sum += sig * (0.5 + 0.35 * pan)
        left[i] += l_sum * env
        right[i] += r_sum * env

    # Subtle rhythmic conveyor belt roller ticks during 0.10s - 1.85s
    tick_t = 0.12
    while tick_t < 1.84:
        ti0 = int(tick_t * SAMPLE_RATE)
        ti1 = min(num_samples, ti0 + int(0.035 * SAMPLE_RATE))
        for i in range(ti0, ti1):
            dt = (i - ti0) / SAMPLE_RATE
            tenv = math.exp(-dt * 110.0) * 0.08
            click = math.sin(2.0 * math.pi * 145.0 * dt) + 0.4 * (rng.random() * 2.0 - 1.0)
            left[i] += click * tenv
            right[i] += click * tenv
        tick_t += 0.16

    # 2. 1.96s - 2.35s: Comedic falling whistle ("whoooop!" pitch drop as bulb plummets off edge)
    fall_start = int(1.96 * SAMPLE_RATE)
    fall_end = int(2.35 * SAMPLE_RATE)
    phase = 0.0
    for i in range(fall_start, min(num_samples, fall_end)):
        u = (i - fall_start) / max(1, fall_end - fall_start)
        freq = 940.0 * ((230.0 / 940.0) ** (u ** 1.25))
        phase += 2.0 * math.pi * freq / SAMPLE_RATE
        fenv = math.sin(math.pi * min(1.0, u * 1.15)) * 0.22
        w = math.sin(phase)
        left[i] += w * fenv * 0.85
        right[i] += w * fenv * 1.15  # Slight pan right where the bulb falls!

    # 3. 2.35s: Glass lightbulb CRACK + crystalline glass shard tinkles!
    crack_i0 = int(2.35 * SAMPLE_RATE)
    crack_len = int(0.42 * SAMPLE_RATE)
    prev_noise = 0.0
    shard_pings = [
        (0.000, 2480.0, 0.11, 0.24),
        (0.006, 3720.0, 0.09, 0.20),
        (0.015, 5180.0, 0.08, 0.16),
        (0.055, 4250.0, 0.12, 0.13),
        (0.110, 3190.0, 0.10, 0.11),
        (0.175, 4860.0, 0.09, 0.09),
        (0.240, 3620.0, 0.08, 0.07),
    ]
    for k in range(crack_len):
        idx = crack_i0 + k
        if idx >= num_samples:
            break
        dt = k / SAMPLE_RATE
        # High-passed crisp glass pop transient + hollow bulb body thud (420 Hz)
        raw_n = rng.random() * 2.0 - 1.0
        hp_n = raw_n - prev_noise
        prev_noise = raw_n
        pop = hp_n * math.exp(-dt * 58.0) * 0.55
        hollow = math.sin(2.0 * math.pi * 410.0 * dt) * math.exp(-dt * 42.0) * 0.28
        sig = pop + hollow
        for delay_s, pfreq, pdur, pamp in shard_pings:
            if dt >= delay_s:
                pdt = dt - delay_s
                sig += math.sin(2.0 * math.pi * pfreq * pdt) * math.exp(-pdt * (5.0 / pdur)) * pamp
        left[idx] += sig * 0.80
        right[idx] += sig * 1.20

    # 4. 2.50s & 2.68s: Two electric tungsten filament zap-flickers + soft comedic pizzicato button at 2.90s
    for zap_start, zap_dur in ((2.50, 0.055), (2.68, 0.048)):
        zi0 = int(zap_start * SAMPLE_RATE)
        zi1 = min(num_samples, int((zap_start + zap_dur) * SAMPLE_RATE))
        for i in range(zi0, zi1):
            dt = (i - zi0) / SAMPLE_RATE
            buzz = (
                0.5 * math.sin(2.0 * math.pi * 120.0 * dt)
                + 0.35 * math.sin(2.0 * math.pi * 360.0 * dt)
                + 0.25 * (1.0 if math.sin(2.0 * math.pi * 980.0 * dt) > 0 else -1.0)
            ) * 0.14
            left[i] += buzz * 0.85
            right[i] += buzz * 1.15

    # Tiny deadpan comedic bass pluck at 2.88s (C3 = 130.81 Hz)
    p0 = int(2.88 * SAMPLE_RATE)
    p1 = min(num_samples, int(3.32 * SAMPLE_RATE))
    for i in range(p0, p1):
        dt = (i - p0) / SAMPLE_RATE
        penv = min(1.0, dt / 0.008) * math.exp(-dt * 9.5) * 0.22
        pluck = math.sin(2.0 * math.pi * 130.81 * dt) + 0.35 * math.sin(2.0 * math.pi * 261.63 * dt)
        left[i] += pluck * penv
        right[i] += pluck * penv

    # Soft limiter & tail fade
    fade_samples = int(0.16 * SAMPLE_RATE)
    pcm_bytes = bytearray()
    for i in range(num_samples):
        fade = (num_samples - i) / max(1, fade_samples) if i >= num_samples - fade_samples else 1.0
        lv = int(max(-0.95, min(0.95, math.tanh(left[i] * fade))) * 32767)
        rv = int(max(-0.95, min(0.95, math.tanh(right[i] * fade))) * 32767)
        pcm_bytes.extend(struct.pack("<hh", lv, rv))

    with wave.open(str(output_wav), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(bytes(pcm_bytes))

    return output_wav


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

const SHARDS = [
  { vx: -260, vy: -320, rot: -5.2, sz: 22 },
  { vx: -175, vy: -410, rot: 6.4,  sz: 18 },
  { vx: -95,  vy: -260, rot: -4.1, sz: 25 },
  { vx: -25,  vy: -450, rot: 7.8,  sz: 16 },
  { vx: 55,   vy: -350, rot: -6.5, sz: 21 },
  { vx: 130,  vy: -290, rot: 5.1,  sz: 24 },
  { vx: 210,  vy: -390, rot: -7.2, sz: 17 },
  { vx: 290,  vy: -240, rot: 4.6,  sz: 20 },
  { vx: -330, vy: -190, rot: -3.8, sz: 15 },
];

function drawBulb(ctx, isLit, isCracked, glowStrength) {
  ctx.save();
  if (glowStrength > 0.01) {
    const g = ctx.createRadialGradient(0, -18, 8, 0, -18, 220);
    g.addColorStop(0, `rgba(255, 244, 196, ${0.72 * glowStrength})`);
    g.addColorStop(0.35, `rgba(255, 200, 75, ${0.34 * glowStrength})`);
    g.addColorStop(1, 'rgba(255, 180, 40, 0)');
    ctx.fillStyle = g;
    ctx.beginPath();
    ctx.arc(0, -18, 220, 0, Math.PI * 2);
    ctx.fill();

    // Light rays
    ctx.strokeStyle = `rgba(255, 218, 110, ${0.85 * glowStrength})`;
    ctx.lineWidth = 4;
    ctx.lineCap = 'round';
    for (let a = -Math.PI * 0.85; a <= Math.PI * 0.85; a += Math.PI * 0.24) {
      const r1 = 68, r2 = 96;
      ctx.beginPath();
      ctx.moveTo(Math.cos(a) * r1, -22 + Math.sin(a) * r1);
      ctx.lineTo(Math.cos(a) * r2, -22 + Math.sin(a) * r2);
      ctx.stroke();
    }
  }

  // Glass bulb globe
  ctx.beginPath();
  if (!isCracked) {
    ctx.arc(0, -24, 48, Math.PI * 0.78, Math.PI * 2.22, false);
    ctx.quadraticCurveTo(24, 18, 20, 34);
    ctx.lineTo(-20, 34);
    ctx.quadraticCurveTo(-24, 18, -37, 7);
    ctx.closePath();
  } else {
    // Cracked open silhouette with jagged fracture along top/side
    ctx.moveTo(-20, 34);
    ctx.quadraticCurveTo(-24, 18, -37, 6);
    ctx.arc(0, -24, 48, Math.PI * 0.78, Math.PI * 1.32, false);
    ctx.lineTo(-10, -48);
    ctx.lineTo(2, -66);
    ctx.lineTo(14, -40);
    ctx.lineTo(34, -52);
    ctx.lineTo(26, -18);
    ctx.lineTo(44, -4);
    ctx.lineTo(22, 12);
    ctx.lineTo(20, 34);
    ctx.closePath();
  }

  if (isLit) {
    const bg = ctx.createRadialGradient(0, -26, 4, 0, -24, 50);
    bg.addColorStop(0, 'rgba(255, 253, 235, 0.98)');
    bg.addColorStop(0.55, 'rgba(255, 212, 102, 0.82)');
    bg.addColorStop(1, 'rgba(232, 158, 36, 0.35)');
    ctx.fillStyle = bg;
    ctx.strokeStyle = '#fbbf24';
  } else {
    ctx.fillStyle = 'rgba(148, 163, 184, 0.10)';
    ctx.strokeStyle = '#64748b';
  }
  ctx.lineWidth = 3.5;
  ctx.fill();
  ctx.stroke();

  // Internal crack lines when broken
  if (isCracked) {
    ctx.strokeStyle = 'rgba(226, 232, 240, 0.65)';
    ctx.lineWidth = 2.2;
    ctx.beginPath();
    ctx.moveTo(-10, -48); ctx.lineTo(-4, -12); ctx.lineTo(-22, 6);
    ctx.moveTo(14, -40); ctx.lineTo(6, -6); ctx.lineTo(18, 14);
    ctx.stroke();
  }

  // Tungsten filament stems & coil
  ctx.strokeStyle = isLit ? '#fffbeb' : '#475569';
  ctx.lineWidth = isLit ? 3.8 : 2.8;
  ctx.beginPath();
  ctx.moveTo(-10, 34);
  ctx.lineTo(-13, -14);
  ctx.lineTo(-6, -26);
  ctx.lineTo(0, -14);
  ctx.lineTo(6, -26);
  ctx.lineTo(13, -12);
  ctx.lineTo(10, 34);
  ctx.stroke();

  // Screw base
  ctx.fillStyle = '#334155';
  ctx.strokeStyle = '#94a3b8';
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.roundRect(-20, 34, 40, 10, 3);
  ctx.roundRect(-18, 45, 36, 9, 3);
  ctx.fill();
  ctx.stroke();
  ctx.fillStyle = '#1e293b';
  ctx.beginPath();
  ctx.moveTo(-11, 54); ctx.lineTo(11, 54); ctx.lineTo(6, 63); ctx.lineTo(-6, 63);
  ctx.closePath();
  ctx.fill();

  ctx.restore();
}

window.renderFrame = function(t) {
  ctx.clearRect(0, 0, 1920, 1080);

  // Determine bulb state
  const impactT = 2.35;
  const isCracked = t >= impactT;
  const flicker1 = (t >= 2.50 && t <= 2.56);
  const flicker2 = (t >= 2.68 && t <= 2.73);
  const isLit = (!isCracked) || flicker1 || flicker2;
  const stageGlow = !isCracked ? Math.min(1, t / 0.5) : (flicker1 || flicker2 ? 0.65 : 0.22);

  // 1. Deep theater background
  ctx.fillStyle = '#07090e';
  ctx.fillRect(0, 0, 1920, 1080);

  // 2. Grand "Illumination"-style overhead spotlight cone
  const spotGrad = ctx.createLinearGradient(960, 0, 960, 920);
  spotGrad.addColorStop(0, `rgba(255, 220, 130, ${0.24 * stageGlow + 0.05})`);
  spotGrad.addColorStop(0.65, `rgba(232, 168, 56, ${0.10 * stageGlow + 0.03})`);
  spotGrad.addColorStop(1, 'rgba(7, 9, 14, 0)');
  ctx.fillStyle = spotGrad;
  ctx.beginPath();
  ctx.moveTo(820, -20);
  ctx.lineTo(1100, -20);
  ctx.lineTo(1620, 900);
  ctx.lineTo(300, 900);
  ctx.closePath();
  ctx.fill();

  // Studio floor line & subtle sheen
  ctx.strokeStyle = 'rgba(148, 163, 184, 0.22)';
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.moveTo(160, 888);
  ctx.lineTo(1760, 888);
  ctx.stroke();

  // 3. "CONVEYOR BELT" Illumination-style bold studio title
  const titleAlpha = Math.min(1, t / 0.55);
  ctx.save();
  ctx.globalAlpha = titleAlpha;
  ctx.font = '900 92px Inter, -apple-system, sans-serif';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  if (isLit) {
    ctx.shadowColor = 'rgba(255, 204, 92, 0.55)';
    ctx.shadowBlur = 36;
    ctx.fillStyle = '#fff9eb';
  } else {
    ctx.shadowColor = 'rgba(0, 0, 0, 0.5)';
    ctx.shadowBlur = 12;
    ctx.fillStyle = '#dce3ee';
  }
  // Draw "CONVEYOR BEL" + slightly tilted "T" after bulb cracks!
  const prefix = 'CONVEYOR BEL';
  const fullText = 'CONVEYOR BELT';
  if (!isCracked) {
    ctx.fillText(fullText, 960, 315);
  } else {
    const fullW = ctx.measureText(fullText).width;
    const prefW = ctx.measureText(prefix).width;
    const tW = ctx.measureText('T').width;
    const startX = 960 - fullW / 2;
    ctx.textAlign = 'left';
    ctx.fillText(prefix, startX, 315);
    ctx.save();
    const tilt = Math.min(1, (t - impactT) / 0.12) * 0.14;
    ctx.translate(startX + prefW + tW / 2, 315);
    ctx.rotate(tilt);
    ctx.textAlign = 'center';
    ctx.fillText('T', 0, 6);
    ctx.restore();
  }

  ctx.shadowBlur = 0;
  ctx.font = '700 21px Inter, sans-serif';
  ctx.textAlign = 'center';
  ctx.fillStyle = isLit ? '#e8a838' : '#64748b';
  ctx.letterSpacing = '8px';
  ctx.fillText('ILLUMINATED STORIES IN MOTION', 960, 392);
  ctx.restore();

  // 4. Industrial Conveyor Belt (x = 430..1310, y = 660..712)
  const beltLeft = 430, beltRight = 1310, beltTop = 660, beltH = 52;
  // Support legs to floor
  ctx.strokeStyle = '#283244';
  ctx.lineWidth = 14;
  ctx.beginPath();
  ctx.moveTo(540, beltTop + beltH); ctx.lineTo(510, 888);
  ctx.moveTo(1190, beltTop + beltH); ctx.lineTo(1220, 888);
  ctx.stroke();

  // Belt frame
  ctx.fillStyle = '#151c27';
  ctx.strokeStyle = isLit ? '#eab308' : '#475569';
  ctx.lineWidth = 4;
  ctx.beginPath();
  ctx.roundRect(beltLeft, beltTop, beltRight - beltLeft, beltH, 26);
  ctx.fill();
  ctx.stroke();

  // Moving top belt treads
  const beltSpeed = t < impactT ? t * 240 : impactT * 240 + (t - impactT) * 40;
  ctx.save();
  ctx.beginPath();
  ctx.roundRect(beltLeft + 16, beltTop - 5, beltRight - beltLeft - 32, 10, 4);
  ctx.clip();
  ctx.fillStyle = isLit ? '#fbbf24' : '#64748b';
  for (let x = beltLeft - 40 + (beltSpeed % 44); x < beltRight + 40; x += 44) {
    ctx.fillRect(x, beltTop - 4, 18, 6);
  }
  ctx.restore();

  // Spinning rollers inside belt
  const rollerAngle = beltSpeed * 0.06;
  for (let rx = beltLeft + 46; rx <= beltRight - 40; rx += 132) {
    ctx.save();
    ctx.translate(rx, beltTop + beltH / 2);
    ctx.rotate(rollerAngle);
    ctx.fillStyle = '#263142';
    ctx.strokeStyle = '#64748b';
    ctx.lineWidth = 2.5;
    ctx.beginPath();
    ctx.arc(0, 0, 15, 0, Math.PI * 2);
    ctx.fill();
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(-11, 0); ctx.lineTo(11, 0);
    ctx.moveTo(0, -11); ctx.lineTo(0, 11);
    ctx.stroke();
    ctx.restore();
  }

  // 5. Floating -> Falling -> Cracked Incandescent Lightbulb!
  let bx, by, rotRad;
  if (t < 1.85) {
    const u = t / 1.85;
    bx = 510 + u * (1332 - 510);
    by = 538 + Math.sin(t * 7.5) * 11;
    rotRad = Math.sin(t * 5.2) * 0.06;

    // Warm floating shadow/reflection on the belt beneath the levitating bulb
    if (bx <= beltRight + 20) {
      const sg = ctx.createRadialGradient(bx, beltTop, 4, bx, beltTop, 95);
      sg.addColorStop(0, 'rgba(255, 210, 90, 0.55)');
      sg.addColorStop(1, 'rgba(255, 210, 90, 0)');
      ctx.fillStyle = sg;
      ctx.fillRect(bx - 100, beltTop - 16, 200, 32);
    }
  } else if (t < 1.98) {
    // Brief Wile-E.-Coyote hang past the right edge of the belt
    const u = (t - 1.85) / 0.13;
    bx = 1332 + u * 26;
    by = 538 + u * 8;
    rotRad = u * 0.42;
  } else if (t < impactT) {
    // Accelerating fall off the edge toward the floor
    const u = (t - 1.98) / (impactT - 1.98);
    bx = 1358 + u * 66;
    by = 546 + (u * u) * (846 - 546);
    rotRad = 0.42 + u * 1.42;
  } else {
    // Cracked on the floor!
    const bounce = Math.max(0, 1 - (t - impactT) / 0.16) * Math.abs(Math.sin((t - impactT) * 28)) * 12;
    bx = 1428;
    by = 852 - bounce;
    rotRad = 1.84;
  }

  ctx.save();
  ctx.translate(bx, by);
  ctx.rotate(rotRad);
  drawBulb(ctx, isLit, isCracked, isLit ? (isCracked ? 0.55 : 1.0) : 0.0);
  ctx.restore();

  // 6. Impact spark flash + flying glass shards + curl of smoke after 2.35s
  if (isCracked) {
    const dt = t - impactT;

    // Electric impact flash (first 0.12s)
    if (dt < 0.13) {
      const fa = 1 - dt / 0.13;
      ctx.save();
      ctx.translate(1428, 860);
      ctx.strokeStyle = `rgba(255, 245, 180, ${fa})`;
      ctx.lineWidth = 4;
      for (let i = 0; i < 10; i++) {
        const ang = (i / 10) * Math.PI * 2;
        const r1 = 18 + dt * 180;
        const r2 = 48 + dt * 360;
        ctx.beginPath();
        ctx.moveTo(Math.cos(ang) * r1, Math.sin(ang) * r1);
        ctx.lineTo(Math.cos(ang) * r2, Math.sin(ang) * r2);
        ctx.stroke();
      }
      ctx.restore();
    }

    // Skittering glass shards with gravity & floor bounce
    for (const s of SHARDS) {
      const physT = Math.min(dt, 0.72);
      const sx = 1428 + s.vx * physT;
      let sy = 855 + s.vy * physT + 0.5 * 1350 * physT * physT;
      if (sy > 882) {
        const over = sy - 882;
        sy = 882 - Math.min(26, over * 0.25) * Math.max(0, 1 - dt * 1.3);
      }
      ctx.save();
      ctx.translate(sx, Math.min(883, sy));
      ctx.rotate(s.rot * physT);
      ctx.fillStyle = 'rgba(226, 240, 255, 0.65)';
      ctx.strokeStyle = 'rgba(251, 191, 36, 0.55)';
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.moveTo(0, -s.sz * 0.5);
      ctx.lineTo(s.sz * 0.45, s.sz * 0.4);
      ctx.lineTo(-s.sz * 0.4, s.sz * 0.3);
      ctx.closePath();
      ctx.fill();
      ctx.stroke();
      ctx.restore();
    }

    // Gentle curl of cartoon smoke rising from broken bulb
    if (dt > 0.08 && dt < 1.25) {
      const su = (dt - 0.08) / 1.17;
      ctx.save();
      ctx.globalAlpha = Math.sin(Math.min(1, su) * Math.PI) * 0.36;
      ctx.fillStyle = '#94a3b8';
      for (let k = 0; k < 3; k++) {
        const py = 830 - su * 110 - k * 24;
        const px = 1424 + Math.sin(su * 6 + k) * 16;
        ctx.beginPath();
        ctx.arc(px, py, 10 + k * 5 + su * 12, 0, Math.PI * 2);
        ctx.fill();
      }
      ctx.restore();
    }
  }
};
</script>
</body>
</html>
"""


async def ensure_intro_splash_mp4(cache_dir: Path) -> Path:
    """Render and cache the 3.60s 24fps 1920x1080 Conveyor Belt Illumination-parody intro MP4."""
    cache_dir.mkdir(parents=True, exist_ok=True)
    cached_mp4 = cache_dir / "conveyor_belt_intro_v2.mp4"
    if cached_mp4.exists() and cached_mp4.stat().st_size > 30_000:
        return cached_mp4

    jingle_wav = cache_dir / "jingle_v2.wav"
    synthesize_jingle_wav(jingle_wav, INTRO_DURATION_SEC)

    frames_dir = cache_dir / "frames_v2"
    frames_dir.mkdir(parents=True, exist_ok=True)
    total_frames = int(round(INTRO_DURATION_SEC * INTRO_FPS))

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
                await page.evaluate(f"window.renderFrame({t_sec:.4f})")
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
        "-t", f"{INTRO_DURATION_SEC:.2f}",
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

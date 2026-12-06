"""Musical MP3 analyzer & dynamic structural slicer ("Smart Fit").

Analyzes incoming background music (RMS energy envelope, beat/tempo via onset
autocorrelation, active intro/outro silence trimming, and chorus/peak detection),
then slices & crossfades segments (Opening -> Peak/Chorus -> Natural Outro, or
phrase-matched groove extension if the song is shorter) so any MP3 fits the
exact presentation duration with a cohesive ending.
"""

from __future__ import annotations

import array
import asyncio
import math
from dataclasses import dataclass
from pathlib import Path
from typing import Sequence

HOP_SEC = 0.05  # 20 Hz envelope resolution
ANALYZE_RATE = 8000


@dataclass(frozen=True)
class BgmSlice:
    src_start_sec: float
    src_end_sec: float
    crossfade_in_sec: float
    role: str  # "opening" | "peak" | "groove" | "outro" | "full"

    @property
    def duration_sec(self) -> float:
        return max(0.0, self.src_end_sec - self.src_start_sec)


@dataclass
class BgmAnalysis:
    duration_sec: float
    effective_start_sec: float
    effective_end_sec: float
    bpm: float
    beat_sec: float
    peak_time_sec: float
    rms_envelope: list[float]
    hop_sec: float = HOP_SEC

    @property
    def active_duration_sec(self) -> float:
        return max(0.0, self.effective_end_sec - self.effective_start_sec)


def normalize_bgm_fit_mode(raw: str | None) -> str:
    val = (raw or "").strip().lower()
    return "loop" if val in ("loop", "standard", "off", "linear") else "smart"


def _percentile(vals: Sequence[float], q: float) -> float:
    if not vals:
        return 0.0
    s = sorted(vals)
    idx = max(0, min(len(s) - 1, int(round(q * (len(s) - 1)))))
    return s[idx]


def _estimate_bpm_and_beat(rms: list[float], hop_sec: float) -> float:
    n = len(rms)
    if n < int(6.0 / hop_sec):
        return 112.0

    # Half-wave rectified novelty / onset envelope
    onset = [0.0] * n
    for i in range(1, n):
        diff = rms[i] - rms[i - 1]
        onset[i] = diff if diff > 0.0 else 0.0

    mean_o = sum(onset) / max(1, n)
    if mean_o <= 1e-7:
        return 112.0
    norm_o = [x - mean_o for x in onset]

    min_bpm, max_bpm = 68, 168
    best_bpm = 112.0
    best_score = -1.0

    # Evaluate lags from 68..168 BPM
    for bpm in range(min_bpm, max_bpm + 1, 2):
        lag = max(2, int(round((60.0 / bpm) / hop_sec)))
        if lag >= n - 4:
            continue
        corr = 0.0
        count = n - lag
        for i in range(count):
            corr += norm_o[i] * norm_o[i + lag]
        # Subtle musical tempo prior peaking around 105-124 BPM avoids half/double-time traps
        prior = 1.0 - 0.14 * abs(bpm - 115) / 55.0
        score = (corr / max(1, count)) * prior
        if score > best_score:
            best_score = score
            best_bpm = float(bpm)

    return best_bpm


def analyze_bgm_pcm(rms_envelope: list[float], duration_sec: float, hop_sec: float = HOP_SEC) -> BgmAnalysis:
    dur = max(0.0, float(duration_sec))
    if not rms_envelope or dur <= 0.1:
        return BgmAnalysis(
            duration_sec=dur,
            effective_start_sec=0.0,
            effective_end_sec=dur,
            bpm=112.0,
            beat_sec=60.0 / 112.0,
            peak_time_sec=dur * 0.5,
            rms_envelope=list(rms_envelope),
            hop_sec=hop_sec,
        )

    p95 = max(1e-6, _percentile(rms_envelope, 0.95))
    start_thresh = p95 * 0.06
    end_thresh = p95 * 0.08

    first_idx = 0
    for i, v in enumerate(rms_envelope):
        if v >= start_thresh:
            first_idx = i
            break

    last_idx = len(rms_envelope) - 1
    for i in range(len(rms_envelope) - 1, -1, -1):
        if rms_envelope[i] >= end_thresh:
            last_idx = i
            break

    eff_start = max(0.0, first_idx * hop_sec - 0.10)
    eff_end = min(dur, (last_idx + 1) * hop_sec + 0.85)
    if eff_end - eff_start < min(3.0, dur * 0.5):
        eff_start = 0.0
        eff_end = dur

    bpm = _estimate_bpm_and_beat(rms_envelope, hop_sec)
    beat_sec = 60.0 / bpm

    # Find center of the strongest ~6-second (or 2-bar) sustained musical window
    win_frames = max(4, int(round(min(max(2.0, 8.0 * beat_sec), eff_end - eff_start) / hop_sec)))
    peak_center = eff_start + (eff_end - eff_start) * 0.5
    if win_frames < len(rms_envelope):
        best_sum = -1.0
        best_start = 0
        running = sum(rms_envelope[:win_frames])
        best_sum = running
        for i in range(1, len(rms_envelope) - win_frames + 1):
            running += rms_envelope[i + win_frames - 1] - rms_envelope[i - 1]
            if running > best_sum:
                best_sum = running
                best_start = i
        peak_center = min(eff_end, max(eff_start, (best_start + win_frames * 0.5) * hop_sec))

    return BgmAnalysis(
        duration_sec=dur,
        effective_start_sec=round(eff_start, 3),
        effective_end_sec=round(eff_end, 3),
        bpm=round(bpm, 1),
        beat_sec=round(beat_sec, 4),
        peak_time_sec=round(peak_center, 3),
        rms_envelope=rms_envelope,
        hop_sec=hop_sec,
    )


async def analyze_bgm_file(bgm_path: Path) -> BgmAnalysis:
    """Fast streaming decode to 8kHz mono s16le via ffmpeg to compute energy envelope & BPM."""
    proc = await asyncio.create_subprocess_exec(
        "ffmpeg",
        "-v",
        "error",
        "-i",
        str(bgm_path.resolve()),
        "-vn",
        "-ac",
        "1",
        "-ar",
        str(ANALYZE_RATE),
        "-f",
        "s16le",
        "-acodec",
        "pcm_s16le",
        "pipe:1",
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    pcm_bytes, stderr = await proc.communicate()
    if proc.returncode != 0:
        err = stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"FFmpeg BGM analysis failed: {err}")

    usable = len(pcm_bytes) - (len(pcm_bytes) % 2)
    samples = array.array("h")
    samples.frombytes(pcm_bytes[:usable])
    total_samples = len(samples)
    duration_sec = total_samples / float(ANALYZE_RATE)

    hop_samples = max(1, int(round(ANALYZE_RATE * HOP_SEC)))
    rms_env: list[float] = []
    for idx in range(0, total_samples, hop_samples):
        end = min(total_samples, idx + hop_samples)
        chunk = samples[idx:end]
        if not chunk:
            break
        acc = 0.0
        for s in chunk:
            f = s / 32768.0
            acc += f * f
        rms_env.append(math.sqrt(acc / len(chunk)))

    return analyze_bgm_pcm(rms_env, duration_sec, HOP_SEC)


def _snap_cut_to_musical_pocket(
    analysis: BgmAnalysis,
    target_t: float,
    lo: float,
    hi: float,
    search_radius: float,
) -> float:
    """Snap a cut timestamp toward a nearby energy valley / beat transition for seamless crossfades."""
    lo_c = max(0.0, lo)
    hi_c = min(analysis.duration_sec, hi)
    if hi_c <= lo_c + 0.05:
        return max(lo_c, min(hi_c, target_t))

    clamped = max(lo_c, min(hi_c, target_t))
    env = analysis.rms_envelope
    if not env:
        return clamped

    s_lo = max(lo_c, clamped - search_radius)
    s_hi = min(hi_c, clamped + search_radius)
    i_lo = max(1, min(len(env) - 2, int(round(s_lo / analysis.hop_sec))))
    i_hi = max(i_lo, min(len(env) - 2, int(round(s_hi / analysis.hop_sec))))

    best_idx = int(round(clamped / analysis.hop_sec))
    best_cost = float("inf")
    beat = max(0.25, analysis.beat_sec)

    for i in range(i_lo, i_hi + 1):
        t = i * analysis.hop_sec
        # Low instantaneous transient jump + small distance from ideal beat grid / target
        transient = abs(env[i + 1] - env[i - 1])
        dist_pen = abs(t - clamped) / max(0.5, search_radius)
        beat_phase = abs(((t - analysis.effective_start_sec) % beat) / beat - 0.5) * 2.0
        beat_pen = 1.0 - beat_phase  # 0 right on beat boundary
        cost = transient * 2.2 + env[i] * 0.45 + dist_pen * 0.25 + beat_pen * 0.22
        if cost < best_cost:
            best_cost = cost
            best_idx = i

    return round(max(lo_c, min(hi_c, best_idx * analysis.hop_sec)), 3)


def _find_highest_energy_window(
    analysis: BgmAnalysis,
    search_lo: float,
    search_hi: float,
    win_dur: float,
) -> float:
    """Find best start time inside [search_lo, search_hi - win_dur] maximizing sustained RMS energy."""
    if search_hi - search_lo <= win_dur + 0.1 or not analysis.rms_envelope:
        return max(search_lo, min(search_hi - win_dur, search_lo))

    hop = analysis.hop_sec
    env = analysis.rms_envelope
    w = max(2, int(round(win_dur / hop)))
    i_min = max(0, min(len(env) - 1, int(round(search_lo / hop))))
    i_max = max(i_min, min(len(env) - w, int(round((search_hi - win_dur) / hop))))
    if i_max <= i_min:
        return round(search_lo, 3)

    cur_sum = sum(env[i_min : i_min + w])
    best_sum = cur_sum
    best_i = i_min
    for i in range(i_min + 1, i_max + 1):
        cur_sum += env[i + w - 1] - env[i - 1]
        if cur_sum > best_sum:
            best_sum = cur_sum
            best_i = i

    raw_start = best_i * hop
    return _snap_cut_to_musical_pocket(
        analysis,
        raw_start,
        search_lo,
        max(search_lo, search_hi - win_dur),
        search_radius=min(1.2, analysis.beat_sec * 2.0),
    )


def _fix_final_slice_duration(slices: list[BgmSlice], target_duration_sec: float, max_src_dur: float) -> list[BgmSlice]:
    """Guarantee sum(slice.duration) - sum(crossfade_in) matches target_duration_sec cleanly."""
    if not slices:
        return slices
    actual = sum(s.duration_sec for s in slices) - sum(s.crossfade_in_sec for s in slices)
    delta = target_duration_sec - actual
    if abs(delta) < 0.002:
        return slices

    last = slices[-1]
    new_start = last.src_start_sec
    new_end = last.src_end_sec + delta
    if new_end > max_src_dur:
        shift = new_end - max_src_dur
        new_end = max_src_dur
        new_start = max(0.0, new_start - shift)
    if new_end - new_start <= last.crossfade_in_sec + 0.25:
        new_start = max(0.0, new_end - (last.crossfade_in_sec + 0.25))

    updated = list(slices[:-1])
    updated.append(
        BgmSlice(
            src_start_sec=round(new_start, 3),
            src_end_sec=round(new_end, 3),
            crossfade_in_sec=round(last.crossfade_in_sec, 3),
            role=last.role,
        )
    )
    return updated


def plan_bgm_slices(
    analysis: BgmAnalysis,
    target_duration_sec: float,
    mode: str = "smart",
) -> list[BgmSlice]:
    """Compute beat-aligned slices that adapt an incoming MP3 to exact presentation duration."""
    target = max(0.5, float(target_duration_sec))
    dur = max(0.5, float(analysis.duration_sec))
    clean_mode = normalize_bgm_fit_mode(mode)

    if clean_mode == "loop" or dur < 4.0:
        # Standard loop from 0:00
        if dur >= target:
            return [BgmSlice(0.0, round(target, 3), 0.0, "full")]
        slices: list[BgmSlice] = []
        covered = 0.0
        while covered < target - 0.01:
            rem = target - covered
            seg = min(dur, rem)
            slices.append(BgmSlice(0.0, round(seg, 3), 0.0, "full"))
            covered += seg
        return slices

    head = analysis.effective_start_sec
    tail = max(head + 2.0, min(dur, analysis.effective_end_sec))
    active = tail - head

    # Case 1: Active track naturally matches presentation duration (within ~2.0s)
    if active >= target and (active - target <= 2.2 or dur <= target + 2.2):
        end_t = min(dur, head + target)
        start_t = max(0.0, end_t - target)
        return [BgmSlice(round(start_t, 3), round(end_t, 3), 0.0, "full")]

    xf = min(1.5, max(0.65, 2.0 * analysis.beat_sec), target * 0.16)

    # Case 2: Song is LONGER than presentation -> Condense musical arc (Opening -> Peak -> Outro)
    if active > target:
        if target <= 20.0 or active < target + 4.5:
            # 2-chapter condense: Peak/Body -> Natural Outro
            outro_len = max(xf + 1.2, min(active * 0.42, target * 0.34 + xf * 0.5))
            outro_start = _snap_cut_to_musical_pocket(
                analysis,
                tail - outro_len,
                lo=head + min(3.0, active * 0.25),
                hi=tail - (xf + 1.0),
                search_radius=min(1.4, analysis.beat_sec * 2.0),
            )
            actual_outro_len = tail - outro_start
            body_len = max(xf + 1.0, target + xf - actual_outro_len)
            if head + body_len <= outro_start + 0.5:
                body_start = _find_highest_energy_window(analysis, head, outro_start, body_len)
                slices = [
                    BgmSlice(round(body_start, 3), round(body_start + body_len, 3), 0.0, "peak"),
                    BgmSlice(round(outro_start, 3), round(tail, 3), round(xf, 3), "outro"),
                ]
                return _fix_final_slice_duration(slices, target, dur)

            end_t = min(dur, head + target)
            return [BgmSlice(round(head, 3), round(end_t, 3), 0.0, "full")]

        # 3-chapter condense: Opening -> Climax/Chorus Peak -> Natural Outro
        total_needed = target + 2.0 * xf
        open_target = max(xf + 1.5, total_needed * 0.27)
        outro_target = max(xf + 1.5, total_needed * 0.27)

        open_end = _snap_cut_to_musical_pocket(
            analysis,
            head + open_target,
            lo=head + xf + 1.2,
            hi=tail - xf * 2.5 - 3.0,
            search_radius=min(1.5, analysis.beat_sec * 2.0),
        )
        outro_start = _snap_cut_to_musical_pocket(
            analysis,
            tail - outro_target,
            lo=open_end + xf + 2.0,
            hi=tail - (xf + 1.2),
            search_radius=min(1.5, analysis.beat_sec * 2.0),
        )

        open_len = open_end - head
        outro_len = tail - outro_start
        peak_len = max(xf * 2.0 + 1.0, target + 2.0 * xf - open_len - outro_len)

        if outro_start - open_end >= peak_len + 0.2:
            peak_start = _find_highest_energy_window(analysis, open_end, outro_start, peak_len)
            slices = [
                BgmSlice(round(head, 3), round(open_end, 3), 0.0, "opening"),
                BgmSlice(round(peak_start, 3), round(peak_start + peak_len, 3), round(xf, 3), "peak"),
                BgmSlice(round(outro_start, 3), round(tail, 3), round(xf, 3), "outro"),
            ]
            return _fix_final_slice_duration(slices, target, dur)

        # Fallback to 2-chapter if middle window is tight
        slices = [
            BgmSlice(round(head, 3), round(min(outro_start + 0.5, head + target + xf - outro_len), 3), 0.0, "opening"),
            BgmSlice(round(outro_start, 3), round(tail, 3), round(xf, 3), "outro"),
        ]
        return _fix_final_slice_duration(slices, target, dur)

    # Case 3: Song is SHORTER than presentation -> Phrase-aligned Groove Extend + Natural Outro
    bar_sec = max(1.2, 4.0 * analysis.beat_sec)
    xf_ext = min(1.1, max(0.45, analysis.beat_sec), active * 0.14)

    outro_len = min(active * 0.35, max(xf_ext + 1.5, min(10.0, target * 0.25)))
    outro_start = _snap_cut_to_musical_pocket(
        analysis,
        tail - outro_len,
        lo=head + max(1.5, active * 0.35),
        hi=tail - xf_ext - 1.0,
        search_radius=min(1.2, analysis.beat_sec * 2.0),
    )
    actual_outro = tail - outro_start

    core_start = _snap_cut_to_musical_pocket(
        analysis,
        head + min(active * 0.22, max(1.5, bar_sec)),
        lo=head + 0.5,
        hi=max(head + 0.8, outro_start - max(2.2, xf_ext * 2.2)),
        search_radius=min(1.2, analysis.beat_sec * 2.0),
    )
    core_end = outro_start
    core_len = core_end - core_start

    # Opening plays from active start all the way through the first core groove
    first_end = core_end
    first_dur = first_end - head
    slices_ext: list[BgmSlice] = [BgmSlice(round(head, 3), round(first_end, 3), 0.0, "opening")]
    covered = first_dur

    # Repeat the core groove until remaining time fits inside the natural Outro
    while (target - covered) > (actual_outro - xf_ext + 0.35):
        remaining_before_outro = (target - covered) - (actual_outro - xf_ext)
        net_step = max(0.8, core_len - xf_ext)
        if remaining_before_outro >= net_step or core_len <= xf_ext + 1.5:
            slices_ext.append(BgmSlice(round(core_start, 3), round(core_end, 3), round(xf_ext, 3), "groove"))
            covered += core_len - xf_ext
        else:
            # Partial groove aligned to remaining gap before Outro lands
            needed_dur = max(xf_ext + 0.8, remaining_before_outro + xf_ext)
            partial_end = min(core_end, core_start + needed_dur)
            slices_ext.append(BgmSlice(round(core_start, 3), round(partial_end, 3), round(xf_ext, 3), "groove"))
            covered += (partial_end - core_start) - xf_ext
            break

    slices_ext.append(BgmSlice(round(outro_start, 3), round(tail, 3), round(xf_ext, 3), "outro"))
    return _fix_final_slice_duration(slices_ext, target, dur)


def describe_bgm_plan(
    analysis: BgmAnalysis,
    slices: Sequence[BgmSlice],
    target_duration_sec: float,
    mode: str = "smart",
) -> str:
    clean_mode = normalize_bgm_fit_mode(mode)
    bpm_tag = f"~{int(round(analysis.bpm))} BPM"
    if clean_mode == "loop":
        return f"Standard mode ({bpm_tag}, plays from 0:00 to {target_duration_sec:.0f}s)"
    if len(slices) == 1:
        return f"Precision trimmed ({bpm_tag}) to {target_duration_sec:.0f}s"
    roles = " -> ".join(s.role.capitalize() for s in slices)
    if analysis.active_duration_sec > target_duration_sec:
        return f"Smart-sliced {len(slices)} chapters ({bpm_tag}: {roles}) -> {target_duration_sec:.0f}s"
    return f"Extended groove + Outro ({bpm_tag}, {len(slices)} sections) -> {target_duration_sec:.0f}s"


async def render_sliced_bgm_wav(
    bgm_path: Path,
    slices: Sequence[BgmSlice],
    target_duration_sec: float,
    bgm_volume: float,
    out_wav: Path,
    sample_rate: int = 48000,
) -> Path:
    """Use FFmpeg to trim, equal-power crossfade (`qsin`), duck-volume, and fade in/out the sliced BGM."""
    target = max(0.5, float(target_duration_sec))
    vol = max(0.0, min(1.0, float(bgm_volume)))
    fade_in = min(0.6, target * 0.1)
    fade_out = min(2.4, max(0.5, target * 0.20))
    fade_start = max(0.0, target - fade_out)

    filters: list[str] = []
    if not slices:
        slices = [BgmSlice(0.0, target, 0.0, "full")]

    for i, s in enumerate(slices):
        filters.append(
            f"[0:a]aresample={sample_rate},aformat=channel_layouts=stereo,"
            f"atrim=start={s.src_start_sec:.4f}:end={s.src_end_sec:.4f},asetpts=PTS-STARTPTS[bs{i}]"
        )

    cur = "bs0"
    for i in range(1, len(slices)):
        xf = max(0.0, slices[i].crossfade_in_sec)
        nxt = f"bx{i}"
        if xf > 0.02:
            filters.append(f"[{cur}][bs{i}]acrossfade=d={xf:.4f}:c1=qsin:c2=qsin[{nxt}]")
        else:
            filters.append(f"[{cur}][bs{i}]concat=n=2:v=0:a=1[{nxt}]")
        cur = nxt

    filters.append(
        f"[{cur}]atrim=0:{target:.4f},asetpts=PTS-STARTPTS,"
        f"afade=t=in:st=0:d={fade_in:.4f},"
        f"afade=t=out:st={fade_start:.4f}:d={fade_out:.4f},"
        f"volume={vol:.4f},apad=whole_dur={target:.4f}[bgm_ready]"
    )

    proc = await asyncio.create_subprocess_exec(
        "ffmpeg",
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        str(bgm_path.resolve()),
        "-filter_complex",
        ";".join(filters),
        "-map",
        "[bgm_ready]",
        "-c:a",
        "pcm_s16le",
        "-ar",
        str(sample_rate),
        "-ac",
        "2",
        str(out_wav.resolve()),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    _, stderr = await proc.communicate()
    if proc.returncode != 0:
        err = stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"FFmpeg sliced BGM render failed: {err}")
    return out_wav

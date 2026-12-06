"""FFmpeg video assembly: slides + crossfades + narration audio + burned-in captions."""

from __future__ import annotations

import asyncio
from pathlib import Path
from typing import Callable, Optional

from app.bgm_slicer import (
    analyze_bgm_file,
    describe_bgm_plan,
    normalize_bgm_fit_mode,
    plan_bgm_slices,
    render_sliced_bgm_wav,
)
from app.intro_splash import normalize_aha_sfx_style, synthesize_aha_sfx_wav
from app.tts_service import SlideAudioResult, probe_audio_duration, write_combined_srt


PADDING_TAIL_SEC = 1.45
POST_SPLASH_PAUSE_SEC = 1.0
SLIDE_LEAD_IN_SEC = 0.65
BEAT_FADE_SEC = 0.35


async def _run_ffmpeg(args: list[str], cwd: Path) -> None:
    proc = await asyncio.create_subprocess_exec(
        "ffmpeg",
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        *args,
        cwd=str(cwd),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    _, stderr = await proc.communicate()
    if proc.returncode != 0:
        err_msg = stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"FFmpeg failed (code {proc.returncode}): {err_msg}")


async def assemble_video(
    slide_pngs: list[Path],
    audio_results: list[SlideAudioResult],
    work_dir: Path,
    output_mp4: Path,
    burn_captions: bool = False,
    crossfade_seconds: float = 0.45,
    intro_mp4: Optional[Path] = None,
    bgm_path: Optional[Path] = None,
    bgm_volume: float = 0.16,
    on_status: Optional[Callable[[str], None]] = None,
    slide_beat_pngs: Optional[list[tuple[Path, Path, Path]]] = None,
    aha_sfx: str = "chime",
    bgm_fit_mode: str = "smart",
) -> Path:
    """Assemble progressive beat PNGs (or static PNGs), narration with SSML breaks, Aha SFX, lead-in/end lull, captions & BGM."""
    if not slide_pngs or len(slide_pngs) != len(audio_results):
        raise ValueError("slide_pngs and audio_results must be non-empty and equal length.")

    work_dir.mkdir(parents=True, exist_ok=True)
    output_mp4.parent.mkdir(parents=True, exist_ok=True)

    num_slides = len(slide_pngs)
    fade = min(crossfade_seconds, 0.75) if num_slides > 1 else 0.0
    fade = max(0.0, fade)
    has_intro = bool(intro_mp4 and intro_mp4.exists())
    clean_aha = normalize_aha_sfx_style(aha_sfx)

    # 1. Build padded audio segments (per-slide lead-in + spoken beats + 1.45s End Lull)
    if on_status:
        on_status("Normalizing and concatenating narration audio tracks...")

    seg_durs: list[float] = []
    pre_rolls: list[float] = []
    start_offsets: list[float] = []
    caption_offsets: list[float] = []
    flip_times_in_slides: list[float] = []
    cursor = 0.0

    audio_inputs: list[str] = []
    audio_filters: list[str] = []
    for idx, res in enumerate(audio_results):
        pre_roll = POST_SPLASH_PAUSE_SEC if (has_intro and idx == 0) else SLIDE_LEAD_IN_SEC
        pre_rolls.append(pre_roll)
        start_offsets.append(cursor)
        caption_offsets.append(cursor + pre_roll)
        seg_dur = pre_roll + res.duration_sec + PADDING_TAIL_SEC
        seg_durs.append(seg_dur)

        break_start = res.break_offsets[0][0] if res.break_offsets else (res.duration_sec * 0.48)
        t_tension = pre_roll + min(0.85, res.duration_sec * 0.22)
        t_flip = max(t_tension + 0.55, min(pre_roll + res.duration_sec - 0.45, pre_roll + break_start + 0.15))
        flip_times_in_slides.append(cursor + t_flip)
        cursor += seg_dur

        audio_inputs.extend(["-i", str(res.audio_path.resolve())])
        delay_ms = int(round(pre_roll * 1000.0))
        delay_filter = f"adelay={delay_ms}|{delay_ms}," if delay_ms > 0 else ""
        audio_filters.append(
            f"[{idx}:a]aresample=48000,aformat=channel_layouts=stereo,"
            f"{delay_filter}apad=whole_dur={seg_dur:.4f}[a{idx}]"
        )

    concat_inputs = "".join(f"[a{i}]" for i in range(num_slides))
    audio_filters.append(
        f"{concat_inputs}concat=n={num_slides}:v=0:a=1,"
        f"highpass=f=70,acompressor=threshold=-22dB:ratio=1.6:attack=20:release=180:makeup=0dB,"
        f"loudnorm=I=-18.5:TP=-2.0:LRA=9[narr_master]"
    )

    aha_wav = work_dir / "aha_sfx.wav"
    if clean_aha != "off" and flip_times_in_slides and synthesize_aha_sfx_wav(aha_wav, clean_aha, sample_rate=48000):
        audio_inputs.extend(["-i", str(aha_wav.resolve())])
        sfx_in_idx = num_slides
        n_flips = len(flip_times_in_slides)
        if n_flips == 1:
            sfx_split_labels = ["sfxs"]
            audio_filters.append(f"[{sfx_in_idx}:a]aresample=48000,aformat=channel_layouts=stereo[sfxs]")
        else:
            sfx_split_labels = [f"sfxs{i}" for i in range(n_flips)]
            split_out = "".join(f"[{lbl}]" for lbl in sfx_split_labels)
            audio_filters.append(f"[{sfx_in_idx}:a]aresample=48000,aformat=channel_layouts=stereo,asplit={n_flips}{split_out}")

        mix_inputs = ["[narr_master]"]
        for i, ft in enumerate(flip_times_in_slides):
            d_ms = max(0, int(round(ft * 1000.0)))
            out_lbl = f"sfx_d{i}"
            audio_filters.append(f"[{sfx_split_labels[i]}]adelay={d_ms}|{d_ms},apad=whole_dur={cursor:.4f}[{out_lbl}]")
            mix_inputs.append(f"[{out_lbl}]")

        audio_filters.append(
            f"{''.join(mix_inputs)}amix=inputs={1 + n_flips}:duration=first:dropout_transition=0:normalize=0,"
            f"alimiter=limit=0.93:attack=5:release=50[aout]"
        )
    else:
        audio_filters.append("[narr_master]alimiter=limit=0.93:attack=5:release=50[aout]")

    # Keep intermediate master audio in lossless 48kHz stereo WAV to prevent multi-generation AAC loss
    combined_audio = work_dir / "narration_full.wav"
    await _run_ffmpeg(
        [
            *audio_inputs,
            "-filter_complex",
            ";".join(audio_filters),
            "-map",
            "[aout]",
            "-c:a",
            "pcm_s16le",
            str(combined_audio.resolve()),
        ],
        cwd=work_dir,
    )

    # 2. Write synchronized deck-wide SRT captions
    srt_path = work_dir / "captions.srt"
    if burn_captions:
        write_combined_srt(audio_results, caption_offsets, srt_path)

    # 3. Build progressive dynamic beat timeline across all slides
    if on_status:
        on_status("Encoding 1080p dynamic beat-synced slides with crossfades...")

    # Each entry: (png_path, effective_duration_on_timeline, xfade_from_prev_duration, slide_idx, offset_within_slide, total_slide_dur)
    visual_clips: list[tuple[Path, float, float, int, float, float]] = []
    use_beats = bool(slide_beat_pngs and len(slide_beat_pngs) == num_slides)
    for idx in range(num_slides):
        seg_dur = seg_durs[idx]
        pre_roll = pre_rolls[idx]
        res = audio_results[idx]
        outer_fade = fade if idx > 0 else 0.0

        if use_beats and slide_beat_pngs is not None:
            p_setup, p_tension, p_flip = slide_beat_pngs[idx]
            speech_dur = res.duration_sec
            break_start = res.break_offsets[0][0] if res.break_offsets else (speech_dur * 0.48)
            t_tension = pre_roll + min(0.85, speech_dur * 0.22)
            t_flip = max(t_tension + 0.55, min(pre_roll + speech_dur - 0.45, pre_roll + break_start + 0.15))

            d1 = max(0.50, t_tension)
            d2 = max(0.50, t_flip - d1)
            d3 = max(0.60, seg_dur - d1 - d2)
            if d1 + d2 + d3 > seg_dur + 0.01:
                scale = seg_dur / (d1 + d2 + d3)
                d1, d2, d3 = d1 * scale, d2 * scale, d3 * scale

            b_fade_12 = min(BEAT_FADE_SEC, max(0.0, d1 - 0.1), max(0.0, d2 - 0.1))
            b_fade_23 = min(BEAT_FADE_SEC, max(0.0, d2 - 0.1), max(0.0, d3 - 0.1))
            visual_clips.append((p_setup, d1, outer_fade, idx, 0.0, seg_dur))
            visual_clips.append((p_tension, d2, b_fade_12, idx, max(0.0, d1 - b_fade_12), seg_dur))
            visual_clips.append((p_flip, d3, b_fade_23, idx, max(0.0, d1 + d2 - b_fade_23), seg_dur))
        else:
            visual_clips.append((slide_pngs[idx], seg_dur, outer_fade, idx, 0.0, seg_dur))

    video_inputs: list[str] = []
    video_filters: list[str] = []

    entry_fade = min(0.35, crossfade_seconds) if (has_intro and crossfade_seconds > 0.0) else 0.0
    for c_idx, (png_path, step_dur, xf_dur, s_idx, s_t0, s_tot) in enumerate(visual_clips):
        clip_dur = step_dur if (c_idx == 0 or xf_dur <= 0.0) else (step_dur + xf_dur)
        frames = max(2, int(round(clip_dur * 30.0)))
        zoom_in = (s_idx % 2 == 0)
        lin_prog = f"min(1,(({s_t0:.4f}+on/30.0)/{max(0.5, s_tot):.4f}))"
        ease_prog = f"(0.5-0.5*cos(PI*{lin_prog}))"
        # Baseline z>=1.02 ensures ample headroom for buttery subpixel panning from frame 0
        z_expr = f"1.02+0.058*{ease_prog}" if zoom_in else f"1.078-0.058*{ease_prog}"
        pan_x_dir = -38 if zoom_in else 38
        pan_y_dir = 14 if zoom_in else -14
        x_expr = f"iw/2-(iw/zoom/2)+{pan_x_dir}*({ease_prog}-0.5)"
        y_expr = f"ih/2-(ih/zoom/2)+{pan_y_dir}*({ease_prog}-0.5)"

        video_inputs.extend(["-i", str(png_path.resolve())])
        entry_filter = f",fade=t=in:st=0:d={entry_fade:.4f}" if (c_idx == 0 and entry_fade > 0.0) else ""
        video_filters.append(
            f"[{c_idx}:v]split=3[raw_h{c_idx}][raw_b{c_idx}][raw_f{c_idx}];"
            f"[raw_h{c_idx}]crop=1920:266:0:0,loop=loop={frames - 1}:size=1:start=0,"
            f"setpts=N/(30*TB),fps=30,setsar=1,format=yuv420p[vh{c_idx}];"
            f"[raw_b{c_idx}]crop=1920:720:0:266,scale=2240:840:flags=lanczos,"
            f"zoompan=z='{z_expr}':x='{x_expr}':y='{y_expr}':d={frames}:s=1920x720:fps=30,"
            f"setpts=N/(30*TB),setsar=1,format=yuv420p[vb{c_idx}];"
            f"[raw_f{c_idx}]crop=1920:94:0:986,loop=loop={frames - 1}:size=1:start=0,"
            f"setpts=N/(30*TB),fps=30,setsar=1,format=yuv420p[vf{c_idx}];"
            f"[vh{c_idx}][vb{c_idx}][vf{c_idx}]vstack=inputs=3:shortest=1,format=yuv420p{entry_filter}[v{c_idx}]"
        )

    if len(visual_clips) == 1:
        last_v = "v0"
    else:
        prev = "v0"
        accumulated = visual_clips[0][1]
        for c_idx in range(1, len(visual_clips)):
            step_dur = visual_clips[c_idx][1]
            xf_dur = visual_clips[c_idx][2]
            is_outer_slide_cut = visual_clips[c_idx][3] != visual_clips[c_idx - 1][3]
            xf_type = "smoothleft" if is_outer_slide_cut else "fade"
            nxt = f"xf{c_idx}"
            if xf_dur > 0.01:
                offset = max(0.0, accumulated - xf_dur)
                video_filters.append(
                    f"[{prev}][v{c_idx}]xfade=transition={xf_type}:duration={xf_dur:.4f}:offset={offset:.4f}[{nxt}]"
                )
            else:
                video_filters.append(f"[{prev}][v{c_idx}]concat=n=2:v=1:a=0[{nxt}]")
            prev = nxt
            accumulated += step_dur
        last_v = prev

    if burn_captions and srt_path.exists() and srt_path.stat().st_size > 0:
        style = (
            "FontName=DejaVu Sans,"
            "FontSize=17,"
            "PrimaryColour=&H00FFFFFF,"
            "OutlineColour=&H000D1015,"
            "BackColour=&H990D1015,"
            "BorderStyle=4,"
            "Outline=1,"
            "Shadow=0,"
            "MarginV=26,"
            "Alignment=2"
        )
        video_filters.append(f"[{last_v}]subtitles='captions.srt':force_style='{style}'[vfinal]")
        last_v = "vfinal"

    audio_input_idx = len(visual_clips)
    has_bgm = bool(bgm_path and bgm_path.exists() and bgm_volume > 0.001)

    if has_intro or has_bgm:
        slides_mp4 = work_dir / "slides_body.mp4"
        await _run_ffmpeg(
            [
                *video_inputs,
                "-filter_complex",
                ";".join(video_filters),
                "-map",
                f"[{last_v}]",
                "-an",
                "-c:v",
                "libx264",
                "-preset",
                "veryfast",
                "-crf",
                "20",
                "-pix_fmt",
                "yuv420p",
                "-movflags",
                "+faststart",
                str(slides_mp4.resolve()),
            ],
            cwd=work_dir,
        )
    else:
        video_inputs.extend(["-i", str(combined_audio.resolve())])
        await _run_ffmpeg(
            [
                *video_inputs,
                "-filter_complex",
                ";".join(video_filters),
                "-map",
                f"[{last_v}]",
                "-map",
                f"{audio_input_idx}:a",
                "-c:v",
                "libx264",
                "-preset",
                "veryfast",
                "-crf",
                "20",
                "-pix_fmt",
                "yuv420p",
                "-c:a",
                "aac",
                "-b:a",
                "192k",
                "-shortest",
                "-movflags",
                "+faststart",
                str(output_mp4.resolve()),
            ],
            cwd=work_dir,
        )

    # 4. Prepend Conveyor Belt intro splash + jingle (keeping audio lossless if BGM follows)
    current_video_mp4 = slides_mp4 if (has_intro or has_bgm) else output_mp4
    current_audio_wav = combined_audio
    if has_intro and intro_mp4 is not None:
        if on_status:
            on_status("Prepending Conveyor Belt intro splash & jingle...")
        if has_bgm:
            with_intro_video = work_dir / "with_intro_video.mp4"
            await _run_ffmpeg(
                [
                    "-i", str(intro_mp4.resolve()),
                    "-i", str(slides_mp4.resolve()),
                    "-filter_complex",
                    "[0:v]fps=30,scale=1920:1080,setsar=1,format=yuv420p[iv];"
                    "[1:v]fps=30,scale=1920:1080,setsar=1,format=yuv420p[sv];"
                    "[iv][sv]concat=n=2:v=1:a=0[vout]",
                    "-map", "[vout]",
                    "-an",
                    "-c:v", "libx264",
                    "-preset", "veryfast",
                    "-crf", "20",
                    "-pix_fmt", "yuv420p",
                    str(with_intro_video.resolve()),
                ],
                cwd=work_dir,
            )
            current_video_mp4 = with_intro_video

            master_wav = work_dir / "master_with_intro.wav"
            await _run_ffmpeg(
                [
                    "-i", str(intro_mp4.resolve()),
                    "-i", str(combined_audio.resolve()),
                    "-filter_complex",
                    "[0:a]aresample=48000,aformat=channel_layouts=stereo[ia];"
                    "[1:a]aresample=48000,aformat=channel_layouts=stereo[sa];"
                    "[ia][sa]concat=n=2:v=0:a=1[aout]",
                    "-map", "[aout]",
                    "-c:a", "pcm_s16le",
                    str(master_wav.resolve()),
                ],
                cwd=work_dir,
            )
            current_audio_wav = master_wav
        else:
            await _run_ffmpeg(
                [
                    "-i", str(intro_mp4.resolve()),
                    "-i", str(slides_mp4.resolve()),
                    "-i", str(combined_audio.resolve()),
                    "-filter_complex",
                    "[0:v]fps=30,scale=1920:1080,setsar=1,format=yuv420p[iv];"
                    "[1:v]fps=30,scale=1920:1080,setsar=1,format=yuv420p[sv];"
                    "[0:a]aresample=48000,aformat=channel_layouts=stereo[ia];"
                    "[2:a]aresample=48000,aformat=channel_layouts=stereo[sa];"
                    "[iv][ia][sv][sa]concat=n=2:v=1:a=1[vout][aout]",
                    "-map", "[vout]",
                    "-map", "[aout]",
                    "-c:v", "libx264",
                    "-preset", "veryfast",
                    "-crf", "20",
                    "-pix_fmt", "yuv420p",
                    "-c:a", "aac",
                    "-b:a", "192k",
                    "-movflags", "+faststart",
                    str(output_mp4.resolve()),
                ],
                cwd=work_dir,
            )

    # 5. Mix optional background MP3 track:
    #    - Never plays during the intro splash (delayed by intro_dur)
    #    - In "smart" mode, analyzes BPM & energy arc and slices/crossfades Opening -> Peak -> Outro
    #    - In "loop" mode, loops/trims linearly from 0:00
    if has_bgm and bgm_path is not None:
        video_dur = probe_audio_duration(current_audio_wav)
        intro_dur = probe_audio_duration(intro_mp4) if (has_intro and intro_mp4 is not None) else 0.0
        slides_dur = max(0.5, video_dur - intro_dur)
        vol = max(0.0, min(1.0, float(bgm_volume)))
        delay_ms = int(round(intro_dur * 1000.0))
        delay_part = f"adelay={delay_ms}|{delay_ms}," if delay_ms > 0 else ""
        fit_mode = normalize_bgm_fit_mode(bgm_fit_mode)

        sliced_wav: Optional[Path] = None
        if fit_mode == "smart":
            try:
                if on_status:
                    on_status("Analyzing incoming MP3 energy arc & BPM for dynamic slicing...")
                analysis = await analyze_bgm_file(bgm_path)
                slices = plan_bgm_slices(analysis, slides_dur, mode="smart")
                summary = describe_bgm_plan(analysis, slices, slides_dur, mode="smart")
                if on_status:
                    on_status(f"{summary} ({int(round(vol * 100))}% vol)...")
                sliced_wav = work_dir / "bgm_fitted.wav"
                await render_sliced_bgm_wav(
                    bgm_path=bgm_path,
                    slices=slices,
                    target_duration_sec=slides_dur,
                    bgm_volume=vol,
                    out_wav=sliced_wav,
                )
            except Exception:
                sliced_wav = None

        if sliced_wav is not None and sliced_wav.exists():
            bgm_input_args = ["-i", str(sliced_wav.resolve())]
            bgm_filter = (
                f"[2:a]aresample=48000,aformat=channel_layouts=stereo,"
                f"{delay_part}apad=whole_dur={video_dur:.4f}[bgm]"
            )
        else:
            fade_in = min(0.6, slides_dur * 0.1)
            fade_out = min(2.5, max(0.5, slides_dur * 0.22))
            fade_start = max(0.0, slides_dur - fade_out)
            if on_status:
                on_status(
                    f"Mixing looped background MP3 after intro ({int(round(vol * 100))}% vol, {fade_out:.1f}s end fade-out)..."
                )
            bgm_input_args = ["-stream_loop", "-1", "-i", str(bgm_path.resolve())]
            bgm_filter = (
                f"[2:a]aresample=48000,aformat=channel_layouts=stereo,"
                f"atrim=0:{slides_dur:.4f},asetpts=PTS-STARTPTS,"
                f"afade=t=in:st=0:d={fade_in:.4f},"
                f"afade=t=out:st={fade_start:.4f}:d={fade_out:.4f},"
                f"volume={vol:.4f}{',' + delay_part.rstrip(',') if delay_part else ''},apad=whole_dur={video_dur:.4f}[bgm]"
            )

        await _run_ffmpeg(
            [
                "-i", str(current_video_mp4.resolve()),
                "-i", str(current_audio_wav.resolve()),
                *bgm_input_args,
                "-filter_complex",
                f"[1:a]aresample=48000,aformat=channel_layouts=stereo,asplit=2[main_mix][main_sc];"
                f"{bgm_filter};"
                f"[bgm][main_sc]sidechaincompress=threshold=0.04:ratio=3.5:attack=25:release=260:makeup=1[bgm_duck];"
                f"[main_mix][bgm_duck]amix=inputs=2:duration=first:dropout_transition=0:normalize=0,"
                f"alimiter=limit=0.94:attack=5:release=50[mixed_a]",
                "-map", "0:v",
                "-map", "[mixed_a]",
                "-c:v", "copy",
                "-c:a", "aac",
                "-b:a", "192k",
                "-shortest",
                "-movflags", "+faststart",
                str(output_mp4.resolve()),
            ],
            cwd=work_dir,
        )

    return output_mp4

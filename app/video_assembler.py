"""FFmpeg video assembly: slides + crossfades + narration audio + burned-in captions."""

from __future__ import annotations

import asyncio
from pathlib import Path
from typing import Callable, Optional

from app.tts_service import SlideAudioResult, probe_audio_duration, write_combined_srt


PADDING_TAIL_SEC = 0.55
POST_SPLASH_PAUSE_SEC = 1.0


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
    burn_captions: bool = True,
    crossfade_seconds: float = 0.45,
    intro_mp4: Optional[Path] = None,
    bgm_path: Optional[Path] = None,
    bgm_volume: float = 0.16,
    on_status: Optional[Callable[[str], None]] = None,
) -> Path:
    """Assemble PNG slides, MP3 narration clips, crossfades, burned-in captions, optional intro, and optional background MP3 with end fade-out."""
    if not slide_pngs or len(slide_pngs) != len(audio_results):
        raise ValueError("slide_pngs and audio_results must be non-empty and equal length.")

    work_dir.mkdir(parents=True, exist_ok=True)
    output_mp4.parent.mkdir(parents=True, exist_ok=True)

    num_slides = len(slide_pngs)
    fade = min(crossfade_seconds, PADDING_TAIL_SEC - 0.05) if num_slides > 1 else 0.0
    fade = max(0.0, fade)
    has_intro = bool(intro_mp4 and intro_mp4.exists())
    post_splash_pause = POST_SPLASH_PAUSE_SEC if has_intro else 0.0

    # 1. Build padded audio segments and calculate exact timeline offsets
    if on_status:
        on_status("Normalizing and concatenating narration audio tracks...")

    seg_durs: list[float] = []
    start_offsets: list[float] = []
    caption_offsets: list[float] = []
    cursor = 0.0

    audio_inputs: list[str] = []
    audio_filters: list[str] = []
    for idx, res in enumerate(audio_results):
        pre_roll = post_splash_pause if idx == 0 else 0.0
        start_offsets.append(cursor)
        caption_offsets.append(cursor + pre_roll)
        seg_dur = pre_roll + res.duration_sec + PADDING_TAIL_SEC
        seg_durs.append(seg_dur)
        cursor += seg_dur

        audio_inputs.extend(["-i", str(res.audio_path.resolve())])
        delay_ms = int(round(pre_roll * 1000.0))
        delay_filter = f"adelay={delay_ms}|{delay_ms}," if delay_ms > 0 else ""
        audio_filters.append(
            f"[{idx}:a]aresample=48000,aformat=channel_layouts=stereo,"
            f"{delay_filter}apad=whole_dur={seg_dur:.4f}[a{idx}]"
        )

    concat_inputs = "".join(f"[a{i}]" for i in range(num_slides))
    audio_filters.append(f"{concat_inputs}concat=n={num_slides}:v=0:a=1[aout]")

    combined_audio = work_dir / "narration_full.m4a"
    await _run_ffmpeg(
        [
            *audio_inputs,
            "-filter_complex",
            ";".join(audio_filters),
            "-map",
            "[aout]",
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            str(combined_audio.resolve()),
        ],
        cwd=work_dir,
    )

    # 2. Write synchronized deck-wide SRT captions
    srt_path = work_dir / "captions.srt"
    if burn_captions:
        write_combined_srt(audio_results, caption_offsets, srt_path)

    # 3. Assemble slides video with xfade transitions + optional burned-in subtitles
    if on_status:
        on_status("Encoding 1080p H.264 slides with crossfades and captions...")

    video_inputs: list[str] = []
    video_filters: list[str] = []

    entry_fade = min(0.35, fade) if (has_intro and fade > 0.0) else 0.0
    for idx, png in enumerate(slide_pngs):
        clip_dur = seg_durs[idx] if (idx == 0 or fade <= 0.0) else (seg_durs[idx] + fade)
        video_inputs.extend(
            ["-loop", "1", "-framerate", "30", "-t", f"{clip_dur:.4f}", "-i", str(png.resolve())]
        )
        entry_filter = f",fade=t=in:st=0:d={entry_fade:.4f}" if (idx == 0 and entry_fade > 0.0) else ""
        video_filters.append(
            f"[{idx}:v]scale=1920:1080:force_original_aspect_ratio=decrease,"
            f"pad=1920:1080:(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p{entry_filter}[v{idx}]"
        )

    if num_slides == 1:
        last_v = "v0"
    elif fade > 0.0:
        prev = "v0"
        accumulated = seg_durs[0]
        for idx in range(1, num_slides):
            offset = max(0.0, accumulated - fade)
            nxt = f"xf{idx}"
            video_filters.append(
                f"[{prev}][v{idx}]xfade=transition=fade:duration={fade:.4f}:offset={offset:.4f}[{nxt}]"
            )
            prev = nxt
            accumulated += seg_durs[idx]
        last_v = prev
    else:
        v_concat = "".join(f"[v{i}]" for i in range(num_slides))
        video_filters.append(f"{v_concat}concat=n={num_slides}:v=1:a=0[vcat]")
        last_v = "vcat"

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

    audio_input_idx = num_slides
    video_inputs.extend(["-i", str(combined_audio.resolve())])

    has_bgm = bool(bgm_path and bgm_path.exists() and bgm_volume > 0.001)

    slides_mp4 = work_dir / "slides_body.mp4" if (has_intro or has_bgm) else output_mp4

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
            "copy",
            "-shortest",
            "-movflags",
            "+faststart",
            str(slides_mp4.resolve()),
        ],
        cwd=work_dir,
    )

    # 4. Prepend Conveyor Belt intro splash + jingle if requested
    current_mp4 = slides_mp4
    if has_intro and intro_mp4 is not None:
        if on_status:
            on_status("Prepending Conveyor Belt intro splash & jingle...")
        pre_bgm_mp4 = work_dir / "with_intro.mp4" if has_bgm else output_mp4
        await _run_ffmpeg(
            [
                "-i", str(intro_mp4.resolve()),
                "-i", str(slides_mp4.resolve()),
                "-filter_complex",
                "[0:v]fps=30,scale=1920:1080,setsar=1,format=yuv420p[iv];"
                "[1:v]fps=30,scale=1920:1080,setsar=1,format=yuv420p[sv];"
                "[0:a]aresample=48000,aformat=channel_layouts=stereo[ia];"
                "[1:a]aresample=48000,aformat=channel_layouts=stereo[sa];"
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
                str(pre_bgm_mp4.resolve()),
            ],
            cwd=work_dir,
        )
        current_mp4 = pre_bgm_mp4

    # 5. Mix optional background MP3 track:
    #    - Never plays during the intro splash (delayed by intro_dur)
    #    - Loops seamlessly if shorter than the slides section
    #    - Fades in gently at Slide 1 and fades out smoothly at the end
    if has_bgm and bgm_path is not None:
        video_dur = probe_audio_duration(current_mp4)
        intro_dur = probe_audio_duration(intro_mp4) if (has_intro and intro_mp4 is not None) else 0.0
        slides_dur = max(0.5, video_dur - intro_dur)
        vol = max(0.0, min(1.0, float(bgm_volume)))
        fade_in = min(0.6, slides_dur * 0.1)
        fade_out = min(2.5, max(0.5, slides_dur * 0.22))
        fade_start = max(0.0, slides_dur - fade_out)
        delay_ms = int(round(intro_dur * 1000.0))

        if on_status:
            on_status(
                f"Mixing looped background MP3 after intro ({int(round(vol * 100))}% vol, {fade_out:.1f}s end fade-out)..."
            )

        delay_part = f",adelay={delay_ms}|{delay_ms}" if delay_ms > 0 else ""
        bgm_filter = (
            f"[1:a]aresample=48000,aformat=channel_layouts=stereo,"
            f"atrim=0:{slides_dur:.4f},asetpts=PTS-STARTPTS,"
            f"afade=t=in:st=0:d={fade_in:.4f},"
            f"afade=t=out:st={fade_start:.4f}:d={fade_out:.4f},"
            f"volume={vol:.4f}{delay_part},apad=whole_dur={video_dur:.4f}[bgm]"
        )

        await _run_ffmpeg(
            [
                "-i", str(current_mp4.resolve()),
                "-stream_loop", "-1",
                "-i", str(bgm_path.resolve()),
                "-filter_complex",
                f"[0:a]aresample=48000,aformat=channel_layouts=stereo[main_a];"
                f"{bgm_filter};"
                f"[main_a][bgm]amix=inputs=2:duration=first:dropout_transition=0:normalize=0[mixed_a]",
                "-map", "0:v",
                "-map", "[mixed_a]",
                "-c:v", "copy",
                "-c:a", "aac",
                "-b:a", "192k",
                "-movflags", "+faststart",
                str(output_mp4.resolve()),
            ],
            cwd=work_dir,
        )

    return output_mp4

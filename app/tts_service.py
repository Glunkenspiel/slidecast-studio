"""Neural Text-to-Speech synthesis with free edge-tts CLI drafting default ('en-US-ChristopherNeural')
and optional Google Cloud TTS premium routing + SRT caption timing.
"""

from __future__ import annotations

import asyncio
import os
import re
import subprocess
from dataclasses import dataclass, field
from pathlib import Path


DEFAULT_DRAFT_VOICE = "en-US-ChristopherNeural"

VOICE_CATALOG: list[dict[str, str]] = [
    {
        "id": "en-US-ChristopherNeural",
        "name": "Christopher",
        "gender": "Male",
        "accent": "US English",
        "style": "Authoritative, natural narrator (Free Drafting Default)",
        "gcp_voice": "en-US-Neural2-D",
    },
    {
        "id": "en-US-AndrewNeural",
        "name": "Andrew",
        "gender": "Male",
        "accent": "US English",
        "style": "Warm, confident narrator",
        "gcp_voice": "en-US-Neural2-D",
    },
    {
        "id": "en-US-AvaNeural",
        "name": "Ava",
        "gender": "Female",
        "accent": "US English",
        "style": "Expressive, clear storyteller",
        "gcp_voice": "en-US-Neural2-F",
    },
    {
        "id": "en-US-BrianNeural",
        "name": "Brian",
        "gender": "Male",
        "accent": "US English",
        "style": "Approachable, conversational",
        "gcp_voice": "en-US-Neural2-J",
    },
    {
        "id": "en-US-EmmaNeural",
        "name": "Emma",
        "gender": "Female",
        "accent": "US English",
        "style": "Bright, articulate presenter",
        "gcp_voice": "en-US-Neural2-C",
    },
    {
        "id": "en-GB-RyanNeural",
        "name": "Ryan",
        "gender": "Male",
        "accent": "UK English",
        "style": "Crisp documentary tone",
        "gcp_voice": "en-GB-Neural2-B",
    },
    {
        "id": "en-GB-SoniaNeural",
        "name": "Sonia",
        "gender": "Female",
        "accent": "UK English",
        "style": "Polished, executive tone",
        "gcp_voice": "en-GB-Neural2-A",
    },
    {
        "id": "en-AU-WilliamNeural",
        "name": "William",
        "gender": "Male",
        "accent": "Australian English",
        "style": "Natural, engaging cadence",
        "gcp_voice": "en-AU-Neural2-B",
    },
    {
        "id": "en-AU-NatashaNeural",
        "name": "Natasha",
        "gender": "Female",
        "accent": "Australian English",
        "style": "Clear, modern presenter",
        "gcp_voice": "en-AU-Neural2-A",
    },
]


@dataclass
class CaptionCue:
    start_sec: float
    end_sec: float
    text: str


@dataclass
class SlideAudioResult:
    audio_path: Path
    duration_sec: float
    cues: list[CaptionCue]
    break_offsets: list[tuple[float, float]] = field(default_factory=list)


def probe_audio_duration(audio_path: Path) -> float:
    """Return exact duration in seconds using ffprobe."""
    cmd = [
        "ffprobe",
        "-v",
        "error",
        "-show_entries",
        "format=duration",
        "-of",
        "default=noprint_wrappers=1:nokey=1",
        str(audio_path),
    ]
    out = subprocess.check_output(cmd, text=True, stderr=subprocess.STDOUT).strip()
    return max(0.5, float(out))


def _group_word_boundaries(boundaries: list[tuple[float, float, str]], max_words: int = 8) -> list[CaptionCue]:
    """Group word-level timestamps into readable caption cues (6-8 words or sentence break)."""
    cues: list[CaptionCue] = []
    buf_words: list[str] = []
    cue_start = 0.0
    cue_end = 0.0

    for start_s, end_s, word in boundaries:
        if not buf_words:
            cue_start = start_s
        buf_words.append(word)
        cue_end = max(end_s, start_s + 0.1)

        ends_sentence = bool(re.search(r"[.!?]$", word))
        ends_clause = bool(re.search(r"[,;:]$", word)) and len(buf_words) >= 5
        if len(buf_words) >= max_words or ends_sentence or ends_clause:
            cues.append(CaptionCue(start_sec=cue_start, end_sec=cue_end, text=" ".join(buf_words)))
            buf_words = []

    if buf_words:
        cues.append(CaptionCue(start_sec=cue_start, end_sec=cue_end, text=" ".join(buf_words)))
    return cues


def _fallback_proportional_cues(text: str, duration_sec: float) -> list[CaptionCue]:
    """Build proportional caption cues from spoken script and probed audio duration."""
    words = text.split()
    if not words:
        return []
    chunk_size = 8
    chunks = [" ".join(words[i : i + chunk_size]) for i in range(0, len(words), chunk_size)]
    total_chars = sum(len(c) for c in chunks) or 1
    cues: list[CaptionCue] = []
    cursor = 0.0
    for chunk in chunks:
        span = (len(chunk) / total_chars) * duration_sec
        cues.append(CaptionCue(start_sec=cursor, end_sec=cursor + span, text=chunk))
        cursor += span
    return cues


_SSML_BREAK_RE = re.compile(r"<break\s+time=[\"']\s*([0-9]+(?:\.[0-9]+)?)\s*(ms|s)?\s*[\"']\s*/?>", re.IGNORECASE)


def _strip_ssml(text: str) -> str:
    return re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", text or "")).strip() or "Thank you for watching."


def _split_ssml_beats(text: str) -> list[tuple[str, float]]:
    """Split narration text on SSML <break time="..."/> tags into (spoken_text, trailing_pause_sec) segments."""
    raw = text or ""
    matches = list(_SSML_BREAK_RE.finditer(raw))
    if not matches:
        return [(_strip_ssml(raw), 0.0)]

    segments: list[tuple[str, float]] = []
    pos = 0
    for m in matches:
        chunk = _strip_ssml(raw[pos : m.start()]) if pos < m.start() else ""
        val = float(m.group(1))
        unit = (m.group(2) or "s").lower()
        pause_sec = val / 1000.0 if unit == "ms" else val
        pause_sec = max(0.05, min(6.0, pause_sec))
        if chunk:
            segments.append((chunk, pause_sec))
        elif segments:
            prev_txt, prev_pause = segments[-1]
            segments[-1] = (prev_txt, min(6.0, prev_pause + pause_sec))
        pos = m.end()

    tail = _strip_ssml(raw[pos:]) if pos < len(raw) else ""
    if tail:
        segments.append((tail, 0.0))

    return segments or [(_strip_ssml(raw), 0.0)]


def _clean_script(text: str) -> str:
    return _strip_ssml(text)


async def _generate_edge_tts_audio(
    text: str,
    output_path: str,
    voice: str = DEFAULT_DRAFT_VOICE,
) -> str:
    """
    Uses Microsoft's free edge-tts neural voices via terminal subprocess CLI.
    Defaults to 'en-US-ChristopherNeural' for zero-cost drafting/dogfooding.
    """
    cleaned = _clean_script(text)
    selected_voice = (voice or "").strip() or DEFAULT_DRAFT_VOICE
    if not selected_voice.endswith("Neural"):
        selected_voice = DEFAULT_DRAFT_VOICE

    Path(output_path).parent.mkdir(parents=True, exist_ok=True)

    process = await asyncio.create_subprocess_exec(
        "edge-tts",
        "--voice",
        selected_voice,
        "--text",
        cleaned,
        "--write-media",
        str(output_path),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )

    _, stderr = await process.communicate()

    if process.returncode != 0:
        error_msg = stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"Edge-TTS failed to generate audio: {error_msg}")

    return str(output_path)


async def _generate_premium_audio(
    text: str,
    output_path: str,
    voice: str = DEFAULT_DRAFT_VOICE,
) -> str:
    """Generate audio via Google Cloud Text-to-Speech when premium voice & credentials are active."""
    res = await asyncio.to_thread(synthesize_with_gcp_tts, text, voice, Path(output_path))
    return str(res.audio_path)


async def _synthesize_audio_beats(
    text: str,
    output_path: str,
    use_premium_voice: bool = False,
    voice: str = DEFAULT_DRAFT_VOICE,
) -> tuple[str, list[tuple[float, float]], list[CaptionCue]]:
    """Synthesize TTS audio honoring SSML <break time="..."/> beats and returning break intervals + cues."""
    segments = _split_ssml_beats(text)
    if len(segments) == 1 and segments[0][1] <= 0.0:
        cleaned = segments[0][0]
        if use_premium_voice and os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"):
            try:
                await _generate_premium_audio(cleaned, output_path, voice=voice)
            except Exception:
                await _generate_edge_tts_audio(cleaned, output_path, voice=DEFAULT_DRAFT_VOICE)
        else:
            await _generate_edge_tts_audio(cleaned, output_path, voice=voice)
        out_file = Path(output_path)
        dur = probe_audio_duration(out_file) if out_file.exists() else 0.5
        return output_path, [], _fallback_proportional_cues(cleaned, dur)

    out_p = Path(output_path)
    out_p.parent.mkdir(parents=True, exist_ok=True)
    part_files: list[Path] = []
    concat_inputs: list[str] = []
    filter_parts: list[str] = []
    break_offsets: list[tuple[float, float]] = []
    cues: list[CaptionCue] = []
    cursor = 0.0

    try:
        for i, (seg_text, pause_sec) in enumerate(segments):
            part_mp3 = out_p.parent / f".{out_p.stem}_part_{i}.mp3"
            part_files.append(part_mp3)
            if use_premium_voice and os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"):
                try:
                    await _generate_premium_audio(seg_text, str(part_mp3), voice=voice)
                except Exception:
                    await _generate_edge_tts_audio(seg_text, str(part_mp3), voice=DEFAULT_DRAFT_VOICE)
            else:
                await _generate_edge_tts_audio(seg_text, str(part_mp3), voice=voice)

            seg_dur = probe_audio_duration(part_mp3) if part_mp3.exists() else 0.5
            for cue in _fallback_proportional_cues(seg_text, seg_dur):
                cues.append(CaptionCue(cursor + cue.start_sec, cursor + cue.end_sec, cue.text))
            cursor += seg_dur

            whole_dur = seg_dur + pause_sec
            concat_inputs.extend(["-i", str(part_mp3.resolve())])
            pad_clause = f",apad=whole_dur={whole_dur:.4f}" if pause_sec > 0.01 else ""
            filter_parts.append(f"[{i}:a]aresample=48000,aformat=channel_layouts=stereo{pad_clause}[p{i}]")

            if pause_sec > 0.02:
                break_offsets.append((cursor, cursor + pause_sec))
                cursor += pause_sec

        concat_str = "".join(f"[p{i}]" for i in range(len(segments)))
        filter_parts.append(f"{concat_str}concat=n={len(segments)}:v=0:a=1[out]")

        proc = await asyncio.create_subprocess_exec(
            "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
            *concat_inputs,
            "-filter_complex", ";".join(filter_parts),
            "-map", "[out]",
            "-c:a", "libmp3lame", "-b:a", "192k",
            str(out_p.resolve()),
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        _, stderr = await proc.communicate()
        if proc.returncode != 0:
            raise RuntimeError(f"FFmpeg SSML pause stitching failed: {stderr.decode('utf-8', errors='replace')}")
    finally:
        for pf in part_files:
            pf.unlink(missing_ok=True)

    return str(out_p), break_offsets, cues


async def generate_audio(
    text: str,
    output_path: str,
    use_premium_voice: bool = False,
    voice: str = DEFAULT_DRAFT_VOICE,
) -> str:
    """
    Routes TTS generation based on available budget/premium flag.
    Honors SSML <break time="1.5s"/> / <break time="2.0s"/> tags by inserting exact
    silence beats between synthesized phrases so every TTS engine delivers the pause.
    """
    out_str, _, _ = await _synthesize_audio_beats(
        text=text,
        output_path=output_path,
        use_premium_voice=use_premium_voice,
        voice=voice,
    )
    return out_str


def synthesize_with_gcp_tts(text: str, voice: str, output_mp3: Path) -> SlideAudioResult:
    """Synthesize speech using Google Cloud Text-to-Speech when GOOGLE_APPLICATION_CREDENTIALS is set."""
    if not os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"):
        raise RuntimeError("GOOGLE_APPLICATION_CREDENTIALS is not set.")

    try:
        from google.cloud import texttospeech  # type: ignore
    except ImportError as exc:
        raise RuntimeError(
            "google-cloud-texttospeech is not installed. Run: pip install google-cloud-texttospeech"
        ) from exc

    gcp_voice_name = voice
    for item in VOICE_CATALOG:
        if item["id"] == voice:
            gcp_voice_name = item["gcp_voice"]
            break

    lang_code = "-".join(gcp_voice_name.split("-")[:2]) or "en-US"
    cleaned = _clean_script(text)

    client = texttospeech.TextToSpeechClient()
    synthesis_input = texttospeech.SynthesisInput(text=cleaned)
    voice_params = texttospeech.VoiceSelectionParams(
        language_code=lang_code,
        name=gcp_voice_name,
    )
    audio_config = texttospeech.AudioConfig(
        audio_encoding=texttospeech.AudioEncoding.MP3,
        speaking_rate=1.0,
    )
    response = client.synthesize_speech(
        input=synthesis_input, voice=voice_params, audio_config=audio_config
    )

    output_mp3.parent.mkdir(parents=True, exist_ok=True)
    output_mp3.write_bytes(response.audio_content)

    duration = probe_audio_duration(output_mp3)
    cues = _fallback_proportional_cues(cleaned, duration)
    return SlideAudioResult(audio_path=output_mp3, duration_sec=duration, cues=cues)


async def synthesize_slide_audio(
    text: str,
    voice: str = DEFAULT_DRAFT_VOICE,
    output_mp3: Path = Path("slide.mp3"),
    provider: str = "edge",
    use_premium_voice: bool = False,
) -> SlideAudioResult:
    """
    Main slide audio generation entrypoint: defaults to free edge-tts CLI subprocess
    ('en-US-ChristopherNeural') for drafting/dogfooding, honors SSML <break time="..."/> beats,
    records exact break timestamps for dynamic visual flips, and strips XML tags from caption cues.
    """
    wants_premium = use_premium_voice or (provider == "gcp")

    _, break_offsets, beat_cues = await _synthesize_audio_beats(
        text=text or "",
        output_path=str(output_mp3),
        use_premium_voice=wants_premium,
        voice=voice or DEFAULT_DRAFT_VOICE,
    )

    duration = probe_audio_duration(output_mp3)
    cues = beat_cues or _fallback_proportional_cues(_strip_ssml(text), duration)
    return SlideAudioResult(
        audio_path=output_mp3,
        duration_sec=duration,
        cues=cues,
        break_offsets=break_offsets,
    )


def format_srt_timestamp(seconds: float) -> str:
    ms_total = max(0, int(round(seconds * 1000)))
    hours = ms_total // 3_600_000
    minutes = (ms_total % 3_600_000) // 60_000
    secs = (ms_total % 60_000) // 1000
    ms = ms_total % 1000
    return f"{hours:02d}:{minutes:02d}:{secs:02d},{ms:03d}"


def write_combined_srt(
    slide_results: list[SlideAudioResult],
    slide_start_offsets: list[float],
    srt_path: Path,
) -> Path:
    """Write a deck-wide SRT file aligned to the exact video timeline offsets."""
    lines: list[str] = []
    cue_idx = 1
    for result, offset in zip(slide_results, slide_start_offsets):
        for cue in result.cues:
            start = offset + cue.start_sec
            end = offset + max(cue.end_sec, cue.start_sec + 0.15)
            lines.append(str(cue_idx))
            lines.append(f"{format_srt_timestamp(start)} --> {format_srt_timestamp(end)}")
            lines.append(cue.text)
            lines.append("")
            cue_idx += 1

    srt_path.write_text("\n".join(lines), encoding="utf-8")
    return srt_path

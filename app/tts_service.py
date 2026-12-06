"""Neural Text-to-Speech synthesis with free edge-tts CLI drafting default ('en-US-ChristopherNeural')
and optional Google Cloud TTS premium routing + SRT caption timing.
"""

from __future__ import annotations

import asyncio
import os
import re
import subprocess
from dataclasses import dataclass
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


def _clean_script(text: str) -> str:
    cleaned = re.sub(r"\s+", " ", text or "").strip()
    return cleaned or "Thank you for watching."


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


async def generate_audio(
    text: str,
    output_path: str,
    use_premium_voice: bool = False,
    voice: str = DEFAULT_DRAFT_VOICE,
) -> str:
    """
    Routes TTS generation based on available budget/premium flag.
    Defaults to free 'edge-tts' ('en-US-ChristopherNeural') for dogfooding/drafting,
    bypassing premium APIs when tokens or credentials are low or unavailable.
    """
    if use_premium_voice and os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"):
        try:
            return await _generate_premium_audio(text, output_path, voice=voice)
        except Exception:
            # Automatically fall back to free edge-tts if premium quota/tokens/credentials fail
            return await _generate_edge_tts_audio(text, output_path, voice=DEFAULT_DRAFT_VOICE)
    return await _generate_edge_tts_audio(text, output_path, voice=voice)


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
    ('en-US-ChristopherNeural') for drafting/dogfooding, bypassing premium APIs unless
    explicitly requested with valid credentials (and falling back to edge-tts on failure).
    """
    cleaned = _clean_script(text)
    wants_premium = use_premium_voice or (provider == "gcp")

    await generate_audio(
        text=cleaned,
        output_path=str(output_mp3),
        use_premium_voice=wants_premium,
        voice=voice or DEFAULT_DRAFT_VOICE,
    )

    duration = probe_audio_duration(output_mp3)
    cues = _fallback_proportional_cues(cleaned, duration)
    return SlideAudioResult(audio_path=output_mp3, duration_sec=duration, cues=cues)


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

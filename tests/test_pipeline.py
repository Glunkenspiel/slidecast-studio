"""End-to-end verification tests for SlideCast Studio."""

from __future__ import annotations

import asyncio
import json
import subprocess
import tempfile
from pathlib import Path

from fastapi.testclient import TestClient

from app.main import SAMPLE_DECK, app
from app.schemas import Slide
from app.slide_renderer import render_slides_to_pngs
from app.tts_service import CaptionCue, SlideAudioResult
from app.video_assembler import assemble_video


def test_api_endpoints() -> None:
    client = TestClient(app)

    r = client.get("/")
    assert r.status_code == 200
    assert "SlideCast Studio" in r.text

    health = client.get("/api/health").json()
    assert health["environment"]["ffmpeg"]["installed"] is True
    assert health["environment"]["playwright"]["chromium_ready"] is True
    assert health["environment"]["tts"]["edge_tts_installed"] is True
    assert len(health["voices"]) >= 6

    preview = client.post(
        "/api/preview-slide",
        json={
            "slide": SAMPLE_DECK.slides[0].model_dump(),
            "deck_title": SAMPLE_DECK.deck_title,
            "total_slides": len(SAMPLE_DECK.slides),
            "slide_theme": "obsidian",
        },
    )
    assert preview.status_code == 200
    assert "1920px" in preview.json()["html"]

    saved = client.post(
        "/api/decks/save",
        json={
            "plan": SAMPLE_DECK.model_dump(),
            "voice": "en-US-AndrewNeural",
            "slide_theme": "obsidian",
        },
    )
    assert saved.status_code == 200
    assert saved.json()["deck_id"]


async def _run_render_pipeline_check() -> None:
    slides = [
        Slide(
            slide_number=1,
            title="Pipeline Verification Title",
            subtitle="Checking Playwright 1080p capture and FFmpeg mastering",
            layout_type="title",
            visual_elements=["1920x1080 PNG", "Crossfade", "Burned-In Captions"],
            narration_script="Slide one verifies crisp slide capture and audio synchronization.",
        ),
        Slide(
            slide_number=2,
            title="Automated Flow Check",
            subtitle="Two-slide end-to-end FFmpeg xfade test",
            layout_type="flowchart",
            visual_elements=[
                "Playwright: Captures 1080p PNG slides",
                "FFmpeg: Applies xfade and burns captions",
            ],
            narration_script="Slide two confirms smooth crossfades and readable burned in captions.",
        ),
    ]

    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        pngs = await render_slides_to_pngs(
            slides=slides,
            deck_title="Verification Deck",
            output_dir=work / "slides",
            slide_theme="obsidian",
        )
        assert len(pngs) == 2
        for p in pngs:
            assert p.exists() and p.stat().st_size > 10_000

        # Generate synthetic 2-second test audio tones via ffmpeg so test works offline too
        audio_results: list[SlideAudioResult] = []
        for idx, slide in enumerate(slides, start=1):
            wav = work / f"tone_{idx}.mp3"
            subprocess.check_call(
                [
                    "ffmpeg",
                    "-y",
                    "-hide_banner",
                    "-loglevel",
                    "error",
                    "-f",
                    "lavfi",
                    "-i",
                    f"sine=frequency={440 + idx * 80}:duration=2.0",
                    "-c:a",
                    "libmp3lame",
                    str(wav),
                ]
            )
            audio_results.append(
                SlideAudioResult(
                    audio_path=wav,
                    duration_sec=2.0,
                    cues=[CaptionCue(0.1, 1.9, slide.narration_script)],
                )
            )

        out_mp4 = work / "final.mp4"
        await assemble_video(
            slide_pngs=pngs,
            audio_results=audio_results,
            work_dir=work,
            output_mp4=out_mp4,
            burn_captions=True,
            crossfade_seconds=0.4,
        )
        assert out_mp4.exists() and out_mp4.stat().st_size > 20_000

        probe = json.loads(
            subprocess.check_output(
                [
                    "ffprobe",
                    "-v",
                    "error",
                    "-print_format",
                    "json",
                    "-show_streams",
                    str(out_mp4),
                ],
                text=True,
            )
        )
        codecs = {s["codec_type"]: s for s in probe["streams"]}
        assert codecs["video"]["width"] == 1920
        assert codecs["video"]["height"] == 1080
        assert codecs["video"]["codec_name"] == "h264"
        assert codecs["audio"]["codec_name"] == "aac"


def test_full_render_pipeline() -> None:
    asyncio.run(_run_render_pipeline_check())


if __name__ == "__main__":
    test_api_endpoints()
    test_full_render_pipeline()
    print("ALL VERIFICATION TESTS PASSED!")

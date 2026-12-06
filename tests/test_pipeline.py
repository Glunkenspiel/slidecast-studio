"""End-to-end verification tests for SlideCast Studio (EpiphanySlide)."""

from __future__ import annotations

import asyncio
import json
import subprocess
import tempfile
from pathlib import Path

from fastapi.testclient import TestClient

from app.intro_splash import ensure_intro_splash_mp4
from app.main import SAMPLE_DECK, app
from app.schemas import EpiphanySlide
from app.slide_renderer import render_slide_beats_to_pngs, render_slide_html, render_slides_to_pngs
from app.tts_service import CaptionCue, SlideAudioResult
from app.video_assembler import assemble_video


def test_api_endpoints_and_all_epiphany_layouts() -> None:
    client = TestClient(app)

    r = client.get("/")
    assert r.status_code == 200
    assert "Conveyor Belt" in r.text

    health = client.get("/api/health").json()
    assert health["environment"]["ffmpeg"]["installed"] is True
    assert health["environment"]["playwright"]["chromium_ready"] is True
    assert health["environment"]["tts"]["edge_tts_installed"] is True

    # Verify all 6 EpiphanySlide layouts render cleanly via /api/preview-slide
    layouts = [
        "title",
        "before-after-flip",
        "threshold-radar",
        "conductor-network",
        "value-inversion",
        "action-roadmap",
    ]
    for idx, layout in enumerate(layouts, start=1):
        slide = EpiphanySlide(
            slide_number=idx,
            title=f"Concept {idx}",
            layout_type=layout,
            familiar_anchor="Everyday habit people assume is normal.",
            cognitive_tension="Hidden bottleneck that breaks under scale.",
            visual_reframe="Stark metaphor that flips the viewer's mental model.",
            screen_headline=f"Flip Your Model ({layout})",
            screen_visual_elements=["Label One", "Label Two", "Label Three"],
            narration_script="Tension builds first, then the aha flip lands cleanly.",
        )
        preview = client.post(
            "/api/preview-slide",
            json={
                "slide": slide.model_dump(),
                "deck_title": "Epiphany Test Deck",
                "total_slides": len(layouts),
                "slide_theme": "obsidian",
            },
        )
        assert preview.status_code == 200
        html_out = preview.json()["html"]
        assert "1920px" in html_out
        assert slide.screen_headline in html_out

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
    slides = SAMPLE_DECK.slides[:2]

    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        beat_pngs = await render_slide_beats_to_pngs(
            slides=slides,
            deck_title=SAMPLE_DECK.deck_title,
            output_dir=work / "slides",
            slide_theme="obsidian",
        )
        assert len(beat_pngs) == 2
        pngs = [b[2] for b in beat_pngs]
        for b in beat_pngs:
            for p in b:
                assert p.exists() and p.stat().st_size > 10_000

        audio_results: list[SlideAudioResult] = []
        for idx, slide in enumerate(slides, start=1):
            mp3 = work / f"tone_{idx}.mp3"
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
                    f"sine=frequency={440 + idx * 80}:duration=2.5",
                    "-c:a",
                    "libmp3lame",
                    str(mp3),
                ]
            )
            audio_results.append(
                SlideAudioResult(
                    audio_path=mp3,
                    duration_sec=2.5,
                    cues=[CaptionCue(0.1, 2.3, slide.screen_headline)],
                    break_offsets=[(1.1, 1.5)] if idx == 1 else [],
                )
            )

        intro_mp4 = await ensure_intro_splash_mp4(work / "intro")
        assert intro_mp4.exists() and intro_mp4.stat().st_size > 20_000

        from app.intro_splash import synthesize_aha_sfx_wav
        aha_wav = synthesize_aha_sfx_wav(work / "test_aha.wav", "bulb_ding")
        assert aha_wav is not None and aha_wav.exists() and aha_wav.stat().st_size > 10_000
        assert synthesize_aha_sfx_wav(work / "test_aha_off.wav", "off") is None

        out_mp4 = work / "final.mp4"
        await assemble_video(
            slide_pngs=pngs,
            audio_results=audio_results,
            work_dir=work,
            output_mp4=out_mp4,
            burn_captions=True,
            crossfade_seconds=0.4,
            intro_mp4=intro_mp4,
            slide_beat_pngs=beat_pngs,
            aha_sfx="bulb_ding",
        )
        assert out_mp4.exists() and out_mp4.stat().st_size > 20_000
        srt_text = (work / "captions.srt").read_text(encoding="utf-8")
        assert "00:00:01,100 -->" in srt_text, f"Expected 1.0s post-splash offset in SRT:\n{srt_text}"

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


def test_split_brain_routing_and_tts_fallback() -> None:
    from unittest.mock import AsyncMock, MagicMock, patch
    from app import gemini_service, tts_service
    from app.schemas import GenerateRequest, RegenerateSlideRequest

    recorded_models: list[str] = []

    class DummyResp:
        def __init__(self, parsed_obj, text_val: str = "{}") -> None:
            self.parsed = parsed_obj
            self.text = text_val

    fake_client = MagicMock()

    def fake_generate_content(*, model: str, contents, config):
        recorded_models.append(model)
        if model == "gemini-1.5-pro":
            return DummyResp(SAMPLE_DECK.model_copy(deep=True), SAMPLE_DECK.model_dump_json())
        return DummyResp(SAMPLE_DECK.slides[0].model_copy(deep=True), SAMPLE_DECK.slides[0].model_dump_json())

    fake_client.models.generate_content.side_effect = fake_generate_content

    with patch.object(gemini_service, "_get_client", return_value=fake_client):
        # Architect routes -> strictly gemini-1.5-pro
        gemini_service.generate_presentation_plan(
            GenerateRequest(theme="Split Brain", story_angle="Save tokens", model="ignored-override")
        )
        gemini_service.generate_storyboard("Split Brain", "Save tokens", 5)

        # Assembly routes -> strictly gemini-1.5-flash
        gemini_service.regenerate_single_slide(
            RegenerateSlideRequest(
                deck_title="Test",
                slide=SAMPLE_DECK.slides[0],
                instructions="Tighten headline",
                model="ignored-override",
            )
        )
        gemini_service.sharpen_slide(SAMPLE_DECK.slides[0].model_dump(), "Tighten headline")

    assert recorded_models == [
        "gemini-1.5-pro",
        "gemini-1.5-pro",
        "gemini-1.5-flash",
        "gemini-1.5-flash",
    ], f"Unexpected model routing: {recorded_models}"

    # Verify TTS fallback invokes edge-tts CLI subprocess with en-US-ChristopherNeural by default
    recorded_cmd: list[tuple] = []

    async def fake_exec(*args, **kwargs):
        recorded_cmd.append(args)
        proc = MagicMock()
        proc.returncode = 0
        proc.communicate = AsyncMock(return_value=(b"", b""))
        return proc

    with patch("asyncio.create_subprocess_exec", side_effect=fake_exec):
        out = asyncio.run(tts_service.generate_audio("Hello from Conveyor Belt.", "/tmp/test_cb_draft.mp3"))
        assert out == "/tmp/test_cb_draft.mp3"

    assert recorded_cmd[0][:4] == ("edge-tts", "--voice", "en-US-ChristopherNeural", "--text")

    # Verify SSML <break time="1.5s"/> / <break time="2.0s"/> beats parse cleanly and strip from captions
    ssml_script = 'We all run into this bottleneck. <break time="1.5s"/> Here is how we flip it. <break time="2.0s"/> Now it runs smoothly.'
    beats = tts_service._split_ssml_beats(ssml_script)
    assert len(beats) == 3 and abs(beats[0][1] - 1.5) < 0.01 and abs(beats[1][1] - 2.0) < 0.01
    assert "<break" not in tts_service._strip_ssml(ssml_script)


if __name__ == "__main__":
    test_split_brain_routing_and_tts_fallback()
    test_api_endpoints_and_all_epiphany_layouts()
    test_full_render_pipeline()
    print("ALL EPIPHANY PIPELINE & SPLIT-BRAIN TESTS PASSED!")


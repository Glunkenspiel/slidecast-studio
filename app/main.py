"""FastAPI backend for SlideCast Studio."""

from __future__ import annotations

import asyncio
import json
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Optional

from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException, Query
from fastapi.responses import FileResponse, HTMLResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles

from app.env_check import get_environment_status
from app.gemini_service import generate_presentation_plan, regenerate_single_slide
from app.schemas import (
    GenerateRequest,
    PresentationPlan,
    RegenerateSlideRequest,
    RenderRequest,
    RenderSlidePreviewRequest,
    SaveDeckRequest,
    Slide,
    VoicePreviewRequest,
)
from app.slide_renderer import render_slide_html, render_slides_to_pngs
from app.tts_service import VOICE_CATALOG, SlideAudioResult, synthesize_slide_audio
from app.video_assembler import assemble_video

load_dotenv()

BASE_DIR = Path(__file__).resolve().parent.parent
STATIC_DIR = BASE_DIR / "static"
WORKSPACE_DIR = BASE_DIR / "workspace"
DECKS_DIR = WORKSPACE_DIR / "decks"
RENDERS_DIR = WORKSPACE_DIR / "renders"
PREVIEWS_DIR = WORKSPACE_DIR / "voice_previews"

for _d in (DECKS_DIR, RENDERS_DIR, PREVIEWS_DIR):
    _d.mkdir(parents=True, exist_ok=True)


SAMPLE_DECK = PresentationPlan(
    deck_title="How Local AI Video Pipelines Replace Manual Editing",
    slides=[
        Slide(
            slide_number=1,
            title="From Story to Broadcast MP4 in Minutes",
            subtitle="Automating narrated presentation videos with Gemini, Neural TTS, Playwright, and FFmpeg",
            layout_type="title",
            visual_elements=[
                "Zero Timeline Editing",
                "1080p HTML/CSS Slides",
                "Synced Neural Narration",
            ],
            narration_script=(
                "Creating a polished presentation video usually means hours of recording audio, "
                "exporting slides, dragging clips onto a timeline, and fixing captions by hand. "
                "In this brief walkthrough, we will see how a self-contained local studio turns a simple "
                "story brief into a crisp, narrated 1080p MP4 in minutes, while keeping you firmly in control "
                "of every word and visual before a single frame is rendered."
            ),
        ),
        Slide(
            slide_number=2,
            title="Manual Video Editing vs. Automated Studio Pipeline",
            subtitle="Why code-driven rendering eliminates tedious rework when scripts change",
            layout_type="split-comparison",
            visual_elements=[
                "Manual recording & retakes | Instant neural voice synthesis in seconds",
                "Static slide exports | Live HTML/CSS templates at native 1080p",
                "Hand-timed timeline clips | Auto-synced crossfades & burned-in captions",
                "Painful late-stage edits | Edit one sentence and re-render cleanly",
            ],
            narration_script=(
                "In a traditional workflow, changing a single talking point late in the process means "
                "re-recording your voiceover, re-aligning slide transitions, and re-checking every subtitle. "
                "With a structured local pipeline, your deck lives as clean data. You tweak a headline or "
                "tighten a paragraph, preview the slide immediately, and let the renderer rebuild the exact "
                "audio timing, smooth crossfades, and captions automatically."
            ),
        ),
        Slide(
            slide_number=3,
            title="Four-Stage Local Production Architecture",
            subtitle="Each tool handles the exact job it does best with zero proprietary lock-in",
            layout_type="flowchart",
            visual_elements=[
                "Structured Brief: Gemini generates JSON slides and natural scripts",
                "Human Review: Edit bullets, layouts, and pacing live in the browser",
                "Asset Synthesis: Edge TTS builds audio & Playwright captures PNGs",
                "FFmpeg Mastering: Crossfades and burned-in captions assemble the MP4",
            ],
            narration_script=(
                "Under the hood, four focused components work in sequence. First, Gemini turns your theme "
                "and story angle into a strict JSON storyboard with varied slide layouts. Next, you review "
                "and refine every slide right in the browser. When you hit render, neural text-to-speech "
                "generates voice tracks and word timings while Playwright captures crisp 1920 by 1080 slides. "
                "Finally, FFmpeg stitches everything into a broadcast-ready MP4."
            ),
        ),
        Slide(
            slide_number=4,
            title="Start Shipping Narrated Decks Today",
            subtitle="Three simple steps to go from rough idea to finished video",
            layout_type="numbered-steps",
            visual_elements=[
                "Define Your Angle: Enter your topic, key points, and target runtime",
                "Refine the Storyboard: Adjust titles, layouts, bullets, and voice pacing",
                "Render & Download: Watch live progress and export your 1080p MP4",
            ],
            narration_script=(
                "Getting started takes less than a minute. Enter your topic and key talking points, "
                "pick a natural voice that fits your audience, and generate your first draft. "
                "Spend your creative energy refining the story rather than fighting video timelines, "
                "then click render to download a ready-to-share HD presentation video."
            ),
        ),
    ],
)


@dataclass
class RenderJob:
    job_id: str
    status: str = "queued"  # queued | running | completed | failed
    percent: int = 0
    stage: str = "Queued"
    message: str = "Waiting to start..."
    logs: list[str] = field(default_factory=list)
    video_url: Optional[str] = None
    duration_sec: Optional[float] = None
    error: Optional[str] = None
    created_at: float = field(default_factory=time.time)

    def log(self, msg: str, percent: Optional[int] = None, stage: Optional[str] = None) -> None:
        self.message = msg
        if percent is not None:
            self.percent = percent
        if stage is not None:
            self.stage = stage
        self.logs.append(f"[{time.strftime('%H:%M:%S')}] {msg}")

    def to_dict(self) -> dict[str, Any]:
        return {
            "job_id": self.job_id,
            "status": self.status,
            "percent": self.percent,
            "stage": self.stage,
            "message": self.message,
            "logs": self.logs[-30:],
            "video_url": self.video_url,
            "duration_sec": self.duration_sec,
            "error": self.error,
        }


JOBS: dict[str, RenderJob] = {}

app = FastAPI(title="SlideCast Studio", version="1.0.0")
app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")


@app.get("/", response_class=HTMLResponse)
async def serve_index() -> HTMLResponse:
    index_path = STATIC_DIR / "index.html"
    return HTMLResponse(index_path.read_text(encoding="utf-8"))


@app.get("/api/health")
async def api_health() -> dict[str, Any]:
    return {
        "environment": get_environment_status(),
        "voices": VOICE_CATALOG,
        "sample_deck": SAMPLE_DECK.model_dump(),
    }


@app.post("/api/generate", response_model=PresentationPlan)
async def api_generate(req: GenerateRequest) -> PresentationPlan:
    try:
        return await asyncio.to_thread(generate_presentation_plan, req)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Gemini generation failed: {exc}") from exc


@app.post("/api/regenerate-slide", response_model=Slide)
async def api_regenerate_slide(req: RegenerateSlideRequest) -> Slide:
    try:
        return await asyncio.to_thread(regenerate_single_slide, req)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Slide regeneration failed: {exc}") from exc


@app.post("/api/preview-slide")
async def api_preview_slide(req: RenderSlidePreviewRequest) -> dict[str, str]:
    html_doc = render_slide_html(
        slide=req.slide,
        deck_title=req.deck_title,
        total_slides=req.total_slides,
        slide_theme=req.slide_theme,
    )
    return {"html": html_doc}


@app.post("/api/preview-voice")
async def api_preview_voice(req: VoicePreviewRequest) -> FileResponse:
    safe_voice = "".join(c for c in req.voice if c.isalnum() or c in ("-", "_"))
    out_mp3 = PREVIEWS_DIR / f"preview_{req.tts_provider}_{safe_voice}.mp3"
    try:
        await synthesize_slide_audio(
            text=req.text,
            voice=req.voice,
            output_mp3=out_mp3,
            provider=req.tts_provider,
        )
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Voice preview failed: {exc}") from exc
    return FileResponse(out_mp3, media_type="audio/mpeg", filename=out_mp3.name)


@app.post("/api/decks/save")
async def api_save_deck(req: SaveDeckRequest) -> dict[str, Any]:
    deck_id = req.deck_id or f"deck_{uuid.uuid4().hex[:8]}"
    safe_id = "".join(c for c in deck_id if c.isalnum() or c in ("-", "_"))
    payload = {
        "deck_id": safe_id,
        "saved_at": time.time(),
        "voice": req.voice,
        "slide_theme": req.slide_theme,
        "plan": req.plan.model_dump(),
    }
    deck_file = DECKS_DIR / f"{safe_id}.json"
    deck_file.write_text(json.dumps(payload, indent=2), encoding="utf-8")
    (DECKS_DIR / "latest.json").write_text(json.dumps(payload, indent=2), encoding="utf-8")
    return {"deck_id": safe_id, "saved_at": payload["saved_at"]}


@app.get("/api/decks/latest")
async def api_latest_deck() -> dict[str, Any]:
    latest = DECKS_DIR / "latest.json"
    if not latest.exists():
        return {"found": False}
    return {"found": True, "data": json.loads(latest.read_text(encoding="utf-8"))}


async def _run_render_job(job: RenderJob, req: RenderRequest) -> None:
    job.status = "running"
    work_dir = RENDERS_DIR / job.job_id
    slides_dir = work_dir / "slides"
    audio_dir = work_dir / "audio"
    output_mp4 = RENDERS_DIR / f"{job.job_id}.mp4"

    try:
        slides = req.plan.slides
        total = len(slides)
        if total == 0:
            raise ValueError("Cannot render an empty presentation.")

        # Re-index sequentially
        for i, s in enumerate(slides, start=1):
            s.slide_number = i

        # Step 1: Synthesize TTS audio (0% -> 45%)
        job.log(f"Synthesizing neural narration for {total} slides ({req.voice})...", 5, "TTS Narration")
        audio_results: list[SlideAudioResult] = []
        for idx, slide in enumerate(slides, start=1):
            mp3_path = audio_dir / f"slide_{idx:03d}.mp3"
            res = await synthesize_slide_audio(
                text=slide.narration_script,
                voice=req.voice,
                output_mp3=mp3_path,
                provider=req.tts_provider,
            )
            audio_results.append(res)
            pct = 5 + int((idx / total) * 40)
            job.log(
                f"Audio ready for Slide {idx}/{total} ({res.duration_sec:.1f}s)",
                pct,
                "TTS Narration",
            )

        # Step 2: Render 1920x1080 PNG slides via Playwright (45% -> 75%)
        job.log("Launching Playwright Chromium to render 1920x1080 slides...", 48, "Slide Capture")

        def _on_slide_png(done: int, count: int) -> None:
            pct = 48 + int((done / count) * 27)
            job.log(f"Captured 1080p PNG for Slide {done}/{count}", pct, "Slide Capture")

        slide_pngs = await render_slides_to_pngs(
            slides=slides,
            deck_title=req.plan.deck_title,
            output_dir=slides_dir,
            slide_theme=req.slide_theme,
            on_slide_done=_on_slide_png,
        )

        # Step 3: Assemble final MP4 via FFmpeg (75% -> 100%)
        job.log("Assembling final MP4 with FFmpeg crossfades and captions...", 78, "FFmpeg Mastering")

        def _on_ffmpeg_status(msg: str) -> None:
            job.log(msg, min(95, job.percent + 6), "FFmpeg Mastering")

        await assemble_video(
            slide_pngs=slide_pngs,
            audio_results=audio_results,
            work_dir=work_dir,
            output_mp4=output_mp4,
            burn_captions=req.burn_captions,
            crossfade_seconds=req.crossfade_seconds,
            on_status=_on_ffmpeg_status,
        )

        total_dur = sum(r.duration_sec + 0.55 for r in audio_results)
        job.duration_sec = round(total_dur, 1)
        job.video_url = f"/api/videos/{job.job_id}.mp4"
        job.status = "completed"
        job.log(f"Render complete! Final MP4 ({job.duration_sec:.1f}s) is ready.", 100, "Completed")

    except Exception as exc:
        job.status = "failed"
        job.error = str(exc)
        job.log(f"Render failed: {exc}", job.percent, "Failed")


@app.post("/api/render")
async def api_render(req: RenderRequest) -> dict[str, Any]:
    env = get_environment_status()
    if not env["ffmpeg"]["installed"]:
        raise HTTPException(
            status_code=503,
            detail=f"FFmpeg is not installed. Run: {env['ffmpeg']['install_cmd']}",
        )
    if not env["playwright"]["chromium_ready"]:
        raise HTTPException(
            status_code=503,
            detail=f"Playwright Chromium is not installed. Run: {env['playwright']['install_cmd']}",
        )

    job_id = uuid.uuid4().hex[:10]
    job = RenderJob(job_id=job_id)
    JOBS[job_id] = job
    asyncio.create_task(_run_render_job(job, req))
    return {"job_id": job_id, "status": job.status}


@app.get("/api/render/{job_id}")
async def api_render_status(job_id: str) -> dict[str, Any]:
    job = JOBS.get(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Render job not found.")
    return job.to_dict()


@app.get("/api/render/{job_id}/events")
async def api_render_events(job_id: str) -> StreamingResponse:
    job = JOBS.get(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Render job not found.")

    async def event_stream():
        last_sent = ""
        while True:
            payload = json.dumps(job.to_dict())
            if payload != last_sent:
                yield f"data: {payload}\n\n"
                last_sent = payload
            if job.status in ("completed", "failed"):
                break
            await asyncio.sleep(0.35)

    return StreamingResponse(
        event_stream(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@app.get("/api/videos/{job_id}.mp4")
async def api_get_video(job_id: str, download: int = Query(default=0)) -> FileResponse:
    safe_id = "".join(c for c in job_id if c.isalnum() or c in ("-", "_"))
    video_path = RENDERS_DIR / f"{safe_id}.mp4"
    if not video_path.exists():
        raise HTTPException(status_code=404, detail="Video file not found.")

    headers = {}
    if download:
        headers["Content-Disposition"] = f'attachment; filename="slidecast_{safe_id}.mp4"'
    return FileResponse(video_path, media_type="video/mp4", headers=headers)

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
from app.intro_splash import INTRO_DURATION_SEC, ensure_intro_splash_mp4
from app.schemas import (
    EpiphanySlide,
    GenerateRequest,
    PresentationPlan,
    RegenerateSlideRequest,
    RenderRequest,
    RenderSlidePreviewRequest,
    SaveDeckRequest,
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
INTRO_DIR = WORKSPACE_DIR / "intro"

for _d in (DECKS_DIR, RENDERS_DIR, PREVIEWS_DIR, INTRO_DIR):
    _d.mkdir(parents=True, exist_ok=True)


SAMPLE_DECK = PresentationPlan(
    deck_title="Stop Editing Timelines: The Conductor Shift in Video Creation",
    slides=[
        EpiphanySlide(
            slide_number=1,
            title="The Opening Mental Shift",
            layout_type="title",
            familiar_anchor="Most creators assume polished presentation videos require hours of recording voiceovers and dragging clips on a timeline.",
            cognitive_tension="Every time a single talking point changes, the entire timeline unravels—forcing retakes, re-timing, and caption fixes.",
            visual_reframe="Treat your video like structured code, not fragile clay: edit the story once and let the studio re-master every frame.",
            screen_headline="Stop Editing Timelines. Direct the Story.",
            screen_visual_elements=[
                "Zero Timeline Dragging",
                "Structured Story Blueprint",
                "Instant 1080p Mastering",
            ],
            narration_script=(
                "If you have ever built a narrated presentation video, you know the routine. You record your "
                "voiceover in takes, export static slides, drag every clip onto a timeline, and manually align "
                "captions. It feels normal—until a stakeholder asks you to change one sentence on slide three. "
                "Suddenly, the timing cascades out of sync and an hour vanishes into tedious cleanup. "
                "Here is the shift: a presentation video is not a fragile timeline to sculpt by hand. "
                "It is a structured story you direct, while a local pipeline renders every voice, slide, and caption on demand."
            ),
        ),
        EpiphanySlide(
            slide_number=2,
            title="The Timeline Trap",
            layout_type="before-after-flip",
            familiar_anchor="We treat video production as linear assembly—recording audio first, then gluing visuals and subtitles underneath.",
            cognitive_tension="Linear assembly couples your thinking to your pixels, so late clarity feels expensive and gets skipped.",
            visual_reframe="Decouple story from rendering: when slides and narration live as JSON, iteration becomes free.",
            screen_headline="Linear Timelines Punish Late Clarity",
            screen_visual_elements=[
                "Edit Text, Not Clips",
                "Auto-Synced Crossfades",
                "Zero Re-Recording Tax",
            ],
            narration_script=(
                "In a traditional video editor, you lock your script before you ever see the final rhythm. "
                "Why? Because once audio is recorded and sliced onto a timeline, changing your mind hurts. "
                "So even when you spot a sharper framing halfway through, you leave the weaker version in place "
                "just to avoid re-recording. That hidden friction quietly caps the quality of every deck you ship. "
                "Now flip the model. When your slides, metaphors, and narration live as editable structured data, "
                "tweaking a headline or rewriting a transition costs seconds—and the renderer recalculates every crossfade automatically."
            ),
        ),
        EpiphanySlide(
            slide_number=3,
            title="The Conductor Architecture",
            layout_type="conductor-network",
            familiar_anchor="Solo creators try to be writer, voice actor, graphic designer, and video editor all at once.",
            cognitive_tension="Context-switching across four manual crafts burns energy on mechanics instead of the audience's insight.",
            visual_reframe="Step off the assembly line and take the podium: you conduct three specialized local engines in concert.",
            screen_headline="You Conduct. Three Engines Execute.",
            screen_visual_elements=[
                "Neural Voice & Captions",
                "1080p HTML/CSS Slides",
                "FFmpeg Broadcast Mastering",
            ],
            narration_script=(
                "Most people think automating video means handing creative control to a black box. "
                "Meanwhile, doing everything manually forces you to juggle writing, voice recording, slide layout, "
                "and video encoding—draining your focus before the message is even sharp. "
                "The real breakthrough sits right in the middle. You act as the conductor. "
                "You decide the tension, the metaphor, and the exact words. On your cue, three focused local engines "
                "execute in harmony: neural speech synthesizes narration and timings, Playwright captures native 1080p slides, "
                "and FFmpeg masters the final MP4."
            ),
        ),
        EpiphanySlide(
            slide_number=4,
            title="Lock In the New Workflow",
            layout_type="action-roadmap",
            familiar_anchor="Teams still default to dense bullet decks that summarize facts instead of shifting how viewers think.",
            cognitive_tension="Information without tension is forgotten within minutes, no matter how polished the video looks.",
            visual_reframe="Lead every slide with tension, flip the mental model visually, and render in one click.",
            screen_headline="Three Steps to Epiphany-Driven Videos",
            screen_visual_elements=[
                "Anchor & Build Tension",
                "Refine the Visual Flip",
                "Render Broadcast MP4",
            ],
            narration_script=(
                "Even with a fast rendering pipeline, it is tempting to fall back into old habits—packing slides "
                "with five generic bullet points that merely summarize what the audience already half-knows. "
                "Summaries inform, but they rarely change behavior. "
                "Instead, put this three-step loop to work on your very next deck. First, anchor your viewer in a "
                "familiar habit and expose its hidden bottleneck. Second, sharpen the single visual flip in the live "
                "editor until the headline hits in under eight words. Third, hit render and share a crisp 1080p MP4."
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


@app.post("/api/regenerate-slide", response_model=EpiphanySlide)
async def api_regenerate_slide(req: RegenerateSlideRequest) -> EpiphanySlide:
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

        # Optional Step 2.5: Prepare cached Conveyor Belt intro splash + jingle
        intro_mp4: Optional[Path] = None
        if req.include_intro:
            job.log("Preparing Conveyor Belt intro splash animation & jingle...", 76, "Intro Splash")
            intro_mp4 = await ensure_intro_splash_mp4(INTRO_DIR)

        # Step 3: Assemble final MP4 via FFmpeg (78% -> 100%)
        job.log("Assembling final MP4 with FFmpeg crossfades and captions...", 80, "FFmpeg Mastering")

        def _on_ffmpeg_status(msg: str) -> None:
            job.log(msg, min(95, job.percent + 5), "FFmpeg Mastering")

        await assemble_video(
            slide_pngs=slide_pngs,
            audio_results=audio_results,
            work_dir=work_dir,
            output_mp4=output_mp4,
            burn_captions=req.burn_captions,
            crossfade_seconds=req.crossfade_seconds,
            intro_mp4=intro_mp4,
            on_status=_on_ffmpeg_status,
        )

        total_dur = sum(r.duration_sec + 0.55 for r in audio_results) + (INTRO_DURATION_SEC if intro_mp4 else 0.0)
        job.duration_sec = round(total_dur, 1)
        job.video_url = f"/api/videos/{job.job_id}.mp4"
        job.status = "completed"
        job.log(f"Render complete! Final MP4 ({job.duration_sec:.1f}s) is ready.", 100, "Completed")

    except Exception as exc:
        job.status = "failed"
        job.error = str(exc)
        job.log(f"Render failed: {exc}", job.percent, "Failed")


@app.get("/api/intro-preview.mp4")
async def api_intro_preview() -> FileResponse:
    try:
        intro_mp4 = await ensure_intro_splash_mp4(INTRO_DIR)
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to build intro splash: {exc}") from exc
    return FileResponse(intro_mp4, media_type="video/mp4", filename="conveyor_belt_intro.mp4")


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
        headers["Content-Disposition"] = f'attachment; filename="conveyor_belt_{safe_id}.mp4"'
    return FileResponse(video_path, media_type="video/mp4", headers=headers)

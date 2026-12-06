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
from fastapi import FastAPI, File, HTTPException, Query, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles

from app.bgm_slicer import (
    BgmAnalysis,
    analyze_bgm_file,
    describe_bgm_plan,
    normalize_bgm_fit_mode,
    plan_bgm_slices,
)
from app.env_check import get_environment_status
from app.gemini_service import generate_presentation_plan, regenerate_single_slide
from app.intro_splash import (
    duration_for_style,
    ensure_intro_splash_mp4,
    normalize_aha_sfx_style,
    normalize_splash_style,
    synthesize_aha_sfx_wav,
)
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
from app.slide_renderer import render_slide_beats_to_pngs, render_slide_html, render_slides_to_pngs
from app.tts_service import VOICE_CATALOG, SlideAudioResult, probe_audio_duration, synthesize_slide_audio
from app.video_assembler import PADDING_TAIL_SEC, POST_SPLASH_PAUSE_SEC, SLIDE_LEAD_IN_SEC, assemble_video

load_dotenv()

BASE_DIR = Path(__file__).resolve().parent.parent
STATIC_DIR = BASE_DIR / "static"
WORKSPACE_DIR = BASE_DIR / "workspace"
DECKS_DIR = WORKSPACE_DIR / "decks"
RENDERS_DIR = WORKSPACE_DIR / "renders"
PREVIEWS_DIR = WORKSPACE_DIR / "voice_previews"
INTRO_DIR = WORKSPACE_DIR / "intro"
BGM_DIR = WORKSPACE_DIR / "bgm"

for _d in (DECKS_DIR, RENDERS_DIR, PREVIEWS_DIR, INTRO_DIR, BGM_DIR):
    _d.mkdir(parents=True, exist_ok=True)


SAMPLE_DECK = PresentationPlan(
    deck_title="The AI Conveyor Belt: Moving from Manual Craftwork to Autonomous Orchestration",
    slides=[
        EpiphanySlide(
            slide_number=1,
            title="The Meta-Hook",
            layout_type="title",
            familiar_anchor="Viewers assume polished executive videos require days of manual slide design, scriptwriting, and timeline editing.",
            cognitive_tension="Hand-assembling every deliverable treats human experts like manual laborers instead of decision-makers.",
            visual_reframe="You are watching the output of an autonomous AI conveyor belt right now.",
            screen_headline="Stop Hand-Building. Start Running the Belt.",
            screen_visual_elements=[
                "Zero manual slide layout",
                "Zero timeline dragging",
                "Built live on this pipeline",
            ],
            narration_script=(
                "Take a close look at the video you are watching right now. Normally, a five-minute presentation "
                "with custom visuals, structured pacing, and synchronized narration takes days of tedious assembly "
                "in slide decks and video editors. You write a draft, format boxes, record audio, and drag clips "
                "onto a timeline. That manual grind feels like real work, so we rarely question it. Here is the twist: "
                "nobody hand-built these slides, recorded this voice, or stitched this video together. A single theme "
                "was dropped onto an AI conveyor belt, and specialized digital stations built the entire presentation "
                "automatically. Today, let’s pull back the curtain on how this conveyor belt works—and how it changes your role forever."
            ),
        ),
        EpiphanySlide(
            slide_number=2,
            title="The Trap of Digital Craftwork",
            layout_type="before-after-flip",
            familiar_anchor="Knowledge workers pride themselves on crafting every report, deck, and email from a blank page.",
            cognitive_tension="Spending eighty percent of your week on formatting and assembly starves you of time for actual strategic judgment.",
            visual_reframe="19th-Century Artisan vs. Modern Industrial Line",
            screen_headline="Escape the Digital Artisan Trap",
            screen_visual_elements=[
                "80% wasted on manual assembly",
                "Blank pages bottleneck human insight",
                "Flip: Automate assembly, keep judgment",
            ],
            narration_script=(
                "Most knowledge workers still operate like nineteenth-century artisans. Every time a new project lands "
                "on your desk, you open a blank screen and hand-carve the deliverable from scratch. Even if you use a "
                "chatbot to brainstorm a few bullet points, you still spend eighty percent of your energy copying, "
                "pasting, formatting, and stitching pieces together. That feels productive because your hands stay busy, "
                "yet it is a massive hidden bottleneck. When you spend all day assembling raw materials, you have zero "
                "bandwidth left for high-level strategy. The moment you separate thinking from assembly, everything flips. "
                "Humans shouldn't be hammering bolts; humans should decide what the factory builds."
            ),
        ),
        EpiphanySlide(
            slide_number=3,
            title="What a Conveyor Belt Actually Is",
            layout_type="conductor-network",
            familiar_anchor="People treat AI like a single chat window where they beg one assistant to do everything at once.",
            cognitive_tension="Monolithic prompts break down on complex workflows, forcing humans back into manual glue work between tools.",
            visual_reframe="Single Chatbot vs. Deterministic Multi-Station Pipeline",
            screen_headline="One Prompt. Four Autonomous Stations.",
            screen_visual_elements=[
                "Station 1: Structured Storyboard",
                "Station 2: Visual & Voice Synthesis",
                "Station 3: Automated Video Assembly",
            ],
            narration_script=(
                "When most people hear AI, they picture a single chat box where you type a prompt and hope for magic. "
                "That approach collapses the moment a task requires multiple steps, forcing you right back into manual "
                "glue work. An AI conveyor belt works completely differently. Instead of one generalist bot, it connects "
                "specialized stations in a deterministic pipeline. For this exact video, Station One converted raw ideas "
                "into a strict data schema. Station Two rendered high-contrast visuals and synthesized natural narration. "
                "Station Three measured the audio length and welded the final video together automatically. Data flows "
                "smoothly from station to station without a single copy-paste."
            ),
        ),
        EpiphanySlide(
            slide_number=4,
            title="Decision Deferral on the Line",
            layout_type="threshold-radar",
            familiar_anchor="Managers and creators feel responsible for inspecting and approving every tiny detail of a deliverable.",
            cognitive_tension="Micro-managing low-risk formatting and pacing decisions slows execution to a crawl without improving quality.",
            visual_reframe="Micromanaging Every Bolt vs. High-Leverage Quality Gates",
            screen_headline="Defer Routine Rules. Guard the Gates.",
            screen_visual_elements=[
                "Defer: Pacing, layout, audio sync",
                "Audit: Strategic framing and truth",
                "Intervene only at quality gates",
            ],
            narration_script=(
                "You would never stand on a modern automotive assembly line inspecting every single screw by hand—you "
                "would halt the entire factory. Yet in office work, we micromanage every font size, transition timing, "
                "and routine approval. A conveyor belt runs on decision deferral. Low-risk, repeatable execution rules—"
                "like matching slide duration to voiceover pacing—are deferred entirely to the pipeline. Human attention "
                "is reserved strictly for high-leverage quality gates. Before this video rendered, a human reviewed the "
                "storyboard cards, sharpened the core metaphors, and clicked approve. You stop being a traffic cop waving "
                "every car through and become the air-traffic controller watching only for collisions."
            ),
        ),
        EpiphanySlide(
            slide_number=5,
            title="From Assembler to Line Architect",
            layout_type="value-inversion",
            familiar_anchor="Career value has long been measured by how fast an individual can personally produce deliverables.",
            cognitive_tension="When automated pipelines produce finished work in minutes, raw execution speed drops to zero marginal value.",
            visual_reframe="Factory Line Worker vs. Industrial Line Architect",
            screen_headline="Your New Title: Line Architect",
            screen_visual_elements=[
                "Declining: Manual formatting & drafting",
                "Rising: Schema & guardrail design",
                "Design the system once, run forever",
            ],
            narration_script=(
                "As conveyor belts take over repetitive cognitive assembly, the value of human skills inverts overnight. "
                "Being the fastest slide builder or quickest copy-paster no longer gives you an edge when an automated "
                "pipeline finishes the job in seconds. What becomes priceless is system design. You shift from being a "
                "worker standing on the line to the industrial architect who designs the line itself. Your job is to "
                "define the structured schemas, set the ethical and quality guardrails, and spot edge cases before they "
                "scale. You design the conveyor belt once, refine its rules, and let it multiply your output indefinitely."
            ),
        ),
        EpiphanySlide(
            slide_number=6,
            title="Your Next Move",
            layout_type="action-roadmap",
            familiar_anchor="Teams wait for massive enterprise software rollouts before changing how they handle daily work.",
            cognitive_tension="Waiting for permission leaves your team trapped in manual busywork while agile competitors automate.",
            visual_reframe="Audit One Hand-Built Workflow This Week",
            screen_headline="Build Your First Conveyor Belt",
            screen_visual_elements=[
                "1. Spot one repetitive hand-built task",
                "2. Define strict inputs and guardrails",
                "3. Automate assembly, keep the gate",
            ],
            narration_script=(
                "Remember: this entire five-minute briefing—from storyboard logic to visual layout and voice synthesis—"
                "came off an AI conveyor belt in minutes rather than days. Not because the technology is magic, but "
                "because the workflow was engineered to pass structured work forward without human friction. You do not "
                "need a massive corporate overhaul to start. Look at your calendar this week and pick one recurring "
                "deliverable you still build by hand—whether it is status reports, client briefs, or training decks. "
                "Map out the repeatable steps, defer the routine assembly to an automated pipeline, and keep your energy "
                "for the final quality gate. Which workflow on your desk will you put on the belt first?"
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
    download_filename: Optional[str] = None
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
            "download_filename": self.download_filename,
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
    safe_voice = "".join(c for c in req.voice if c.isalnum() or c in ("-", "_")) or "en-US-ChristopherNeural"
    use_premium = req.use_premium_voice or (req.tts_provider == "gcp")
    out_mp3 = PREVIEWS_DIR / f"preview_{'gcp' if use_premium else 'edge'}_{safe_voice}.mp3"
    try:
        await synthesize_slide_audio(
            text=req.text,
            voice=req.voice,
            output_mp3=out_mp3,
            provider="gcp" if use_premium else "edge",
            use_premium_voice=use_premium,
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

        # Step 1: Synthesize TTS audio with strict voice consistency
        # If premium TTS fails mid-deck, notify in logs, switch to free edge-tts, and restart from Slide 1
        use_premium = req.use_premium_voice or (req.tts_provider == "gcp")
        active_voice = req.voice or "en-US-ChristopherNeural"
        fallback_applied = False
        audio_results: list[SlideAudioResult] = []

        while True:
            audio_results.clear()
            mode_label = "Premium GCP TTS" if use_premium else "Free Edge-TTS Drafting"
            job.log(f"Synthesizing narration for {total} slides ({mode_label} · {active_voice})...", 5, "TTS Narration")
            failed_idx = -1
            fail_err = ""
            for idx, slide in enumerate(slides, start=1):
                mp3_path = audio_dir / f"slide_{idx:03d}.mp3"
                try:
                    res = await synthesize_slide_audio(
                        text=slide.narration_script,
                        voice=active_voice,
                        output_mp3=mp3_path,
                        provider="gcp" if use_premium else "edge",
                        use_premium_voice=use_premium,
                    )
                except Exception as exc:
                    failed_idx = idx
                    fail_err = str(exc)
                    break
                audio_results.append(res)
                pct = 5 + int((idx / total) * 40)
                job.log(
                    f"Audio ready for Slide {idx}/{total} ({res.duration_sec:.1f}s)",
                    pct,
                    "TTS Narration",
                )

            if failed_idx == -1:
                break
            if not fallback_applied and (use_premium or active_voice != "en-US-ChristopherNeural"):
                fallback_applied = True
                use_premium = False
                active_voice = "en-US-ChristopherNeural"
                job.log(
                    f"Voice failed on Slide {failed_idx} ({fail_err}). Switching to {active_voice} and restarting from Slide 1 so all slides match.",
                    5,
                    "Voice Fallback (Restarting)",
                )
            else:
                raise RuntimeError(f"TTS failed on Slide {failed_idx}: {fail_err}")

        # Step 2: Render 1920x1080 progressive 3-beat slide PNGs via Playwright (45% -> 75%)
        job.log("Capturing dynamic Setup / Tension / Flip slide states...", 48, "Slide Capture")

        def _on_slide_png(done: int, count: int) -> None:
            pct = 48 + int((done / count) * 27)
            job.log(f"Captured 3 dynamic beats for Slide {done}/{count}", pct, "Slide Capture")

        beat_pngs = await render_slide_beats_to_pngs(
            slides=slides,
            deck_title=req.plan.deck_title,
            output_dir=slides_dir,
            slide_theme=req.slide_theme,
            on_slide_done=_on_slide_png,
        )
        slide_pngs = [b[2] for b in beat_pngs]

        # Optional Step 2.5: Prepare cached Conveyor Belt intro splash + jingle
        effective_style = normalize_splash_style(req.splash_style) if req.include_intro else "none"
        intro_mp4: Optional[Path] = None
        if effective_style != "none":
            job.log(f"Preparing '{effective_style}' splash animation & jingle...", 76, "Intro Splash")
            intro_mp4 = await ensure_intro_splash_mp4(INTRO_DIR, style=effective_style)

        # Step 3: Assemble final MP4 via FFmpeg (78% -> 100%)
        bgm_path: Optional[Path] = None
        if req.bgm_id:
            safe_bgm = "".join(c for c in req.bgm_id if c.isalnum() or c in ("-", "_"))
            candidate = BGM_DIR / f"{safe_bgm}.mp3"
            if candidate.exists():
                bgm_path = candidate

        job.log("Assembling dynamic beat-synced MP4 with FFmpeg crossfades...", 80, "FFmpeg Mastering")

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
            bgm_path=bgm_path,
            bgm_volume=req.bgm_volume,
            on_status=_on_ffmpeg_status,
            slide_beat_pngs=beat_pngs,
            aha_sfx=req.aha_sfx,
            bgm_fit_mode=req.bgm_fit_mode,
        )

        intro_dur = duration_for_style(effective_style) if intro_mp4 else 0.0
        lead_ins = (POST_SPLASH_PAUSE_SEC if intro_mp4 else SLIDE_LEAD_IN_SEC) + max(0, len(audio_results) - 1) * SLIDE_LEAD_IN_SEC
        total_dur = sum(r.duration_sec + PADDING_TAIL_SEC for r in audio_results) + intro_dur + lead_ins
        job.duration_sec = round(total_dur, 1)
        job.download_filename = _build_video_filename(req.plan.deck_title)
        job.video_url = f"/api/videos/{job.job_id}.mp4"
        job.status = "completed"
        job.log(f"Render complete! Final MP4 ({job.duration_sec:.1f}s) is ready.", 100, "Completed")

    except Exception as exc:
        job.status = "failed"
        job.error = str(exc)
        job.log(f"Render failed: {exc}", job.percent, "Failed")


@app.post("/api/upload-bgm")
async def api_upload_bgm(file: UploadFile = File(...)) -> dict[str, Any]:
    """Upload and musically analyze an MP3 file for dynamic presentation-fit slicing."""
    filename = file.filename or "background.mp3"
    if not filename.lower().endswith(".mp3") and (file.content_type or "") not in ("audio/mpeg", "audio/mp3"):
        raise HTTPException(status_code=400, detail="Please upload an .mp3 audio file.")

    bgm_id = f"bgm_{uuid.uuid4().hex[:8]}"
    dest = BGM_DIR / f"{bgm_id}.mp3"
    data = await file.read()
    if not data:
        raise HTTPException(status_code=400, detail="Uploaded MP3 file is empty.")
    dest.write_bytes(data)

    try:
        dur = probe_audio_duration(dest)
        analysis = await analyze_bgm_file(dest)
    except Exception as exc:
        dest.unlink(missing_ok=True)
        raise HTTPException(status_code=400, detail=f"Invalid MP3 audio file: {exc}") from exc

    sidecar = BGM_DIR / f"{bgm_id}.analysis.json"
    sidecar.write_text(
        json.dumps(
            {
                "duration_sec": analysis.duration_sec,
                "effective_start_sec": analysis.effective_start_sec,
                "effective_end_sec": analysis.effective_end_sec,
                "bpm": analysis.bpm,
                "beat_sec": analysis.beat_sec,
                "peak_time_sec": analysis.peak_time_sec,
                "rms_envelope": analysis.rms_envelope,
                "hop_sec": analysis.hop_sec,
            }
        ),
        encoding="utf-8",
    )

    return {
        "bgm_id": bgm_id,
        "filename": filename,
        "duration_sec": round(dur, 1),
        "bpm": int(round(analysis.bpm)),
        "effective_start_sec": analysis.effective_start_sec,
        "effective_end_sec": analysis.effective_end_sec,
        "peak_time_sec": analysis.peak_time_sec,
    }


@app.get("/api/bgm-plan")
async def api_bgm_plan(
    bgm_id: str = Query(...),
    target_sec: float = Query(..., gt=0.5),
    mode: str = Query(default="smart"),
) -> dict[str, Any]:
    """Preview how an uploaded MP3 will be dynamically sliced for a target music bed duration."""
    safe_bgm = Path(bgm_id).name
    mp3_path = BGM_DIR / f"{safe_bgm}.mp3"
    if not mp3_path.exists():
        raise HTTPException(status_code=404, detail="Background MP3 not found.")

    sidecar = BGM_DIR / f"{safe_bgm}.analysis.json"
    if sidecar.exists():
        raw = json.loads(sidecar.read_text(encoding="utf-8"))
        analysis = BgmAnalysis(
            duration_sec=float(raw["duration_sec"]),
            effective_start_sec=float(raw["effective_start_sec"]),
            effective_end_sec=float(raw["effective_end_sec"]),
            bpm=float(raw["bpm"]),
            beat_sec=float(raw["beat_sec"]),
            peak_time_sec=float(raw["peak_time_sec"]),
            rms_envelope=list(raw["rms_envelope"]),
            hop_sec=float(raw.get("hop_sec", 0.05)),
        )
    else:
        analysis = await analyze_bgm_file(mp3_path)

    clean_mode = normalize_bgm_fit_mode(mode)
    slices = plan_bgm_slices(analysis, target_sec, mode=clean_mode)
    summary = describe_bgm_plan(analysis, slices, target_sec, mode=clean_mode)
    return {
        "bgm_id": safe_bgm,
        "mode": clean_mode,
        "bpm": int(round(analysis.bpm)),
        "duration_sec": round(analysis.duration_sec, 1),
        "peak_time_sec": round(analysis.peak_time_sec, 1),
        "summary": summary,
        "slices": [
            {
                "start_sec": s.src_start_sec,
                "end_sec": s.src_end_sec,
                "crossfade_in_sec": s.crossfade_in_sec,
                "role": s.role,
            }
            for s in slices
        ],
    }


@app.get("/api/intro-preview.mp4")
async def api_intro_preview(style: str = Query(default="edison")) -> FileResponse:
    clean = normalize_splash_style(style)
    if clean == "none":
        raise HTTPException(status_code=400, detail="Splash style is set to 'none'.")
    try:
        intro_mp4 = await ensure_intro_splash_mp4(INTRO_DIR, style=clean)
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to build intro splash: {exc}") from exc
    if not intro_mp4:
        raise HTTPException(status_code=400, detail="No intro splash generated.")
    return FileResponse(intro_mp4, media_type="video/mp4", filename=f"conveyor_belt_intro_{clean}.mp4")


@app.get("/api/aha-preview.wav")
async def api_aha_preview(style: str = Query(default="chime")) -> FileResponse:
    clean = normalize_aha_sfx_style(style)
    if clean == "off":
        raise HTTPException(status_code=400, detail="Aha moment sound effect is turned off.")
    out_wav = INTRO_DIR / f"aha_preview_{clean}.wav"
    if not out_wav.exists():
        synthesize_aha_sfx_wav(out_wav, clean)
    if not out_wav.exists():
        raise HTTPException(status_code=400, detail="No Aha SFX generated.")
    return FileResponse(out_wav, media_type="audio/wav", filename=f"aha_sfx_{clean}.wav")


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


def _build_video_filename(deck_title: str) -> str:
    cleaned = "".join(" " if (c in '\\/:*?"<>|' or ord(c) < 32) else c for c in (deck_title or ""))
    cleaned = " ".join(cleaned.split()).strip(" .")[:64].strip(" .") or "Conveyor Belt"
    stamp = time.strftime("%Y %m %d %H %M")
    return f"{cleaned} {stamp}.mp4"


@app.get("/api/videos/{job_id}.mp4")
async def api_get_video(
    job_id: str,
    download: int = Query(default=0),
    filename: str = Query(default=""),
) -> FileResponse:
    safe_id = "".join(c for c in job_id if c.isalnum() or c in ("-", "_"))
    video_path = RENDERS_DIR / f"{safe_id}.mp4"
    if not video_path.exists():
        raise HTTPException(status_code=404, detail="Video file not found.")

    job = JOBS.get(safe_id)
    raw_name = filename.strip() or (job.download_filename if job and job.download_filename else f"Conveyor Belt {time.strftime('%Y %m %d %H %M')}.mp4")
    safe_name = "".join(" " if (c in '\\/:*?"<>|\r\n\t' or ord(c) < 32) else c for c in raw_name)
    safe_name = " ".join(safe_name.split()).strip(" .")
    if not safe_name.lower().endswith(".mp4"):
        safe_name = f"{safe_name}.mp4"

    headers = {}
    if download:
        headers["Content-Disposition"] = f'attachment; filename="{safe_name}"'
    return FileResponse(video_path, media_type="video/mp4", headers=headers)

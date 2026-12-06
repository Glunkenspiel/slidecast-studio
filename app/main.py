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
from app.tts_service import GEMINI_VOICES, VOICE_CATALOG, SlideAudioResult, probe_audio_duration, synthesize_slide_audio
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
    deck_title="Conveyor Belt: Translating Raw Ideas into Shared Understanding",
    slides=[
        EpiphanySlide(
            slide_number=1,
            title="The Meta-Demonstration",
            layout_type="title",
            familiar_anchor="We assume a good idea will naturally speak for itself.",
            cognitive_tension="Without a shared starting point, our best ideas get lost in translation.",
            visual_reframe="From broadcasting raw messages to building a shared understanding.",
            screen_headline="From Raw Thought to Shared Understanding",
            screen_visual_elements=[
                "Input: A rough concept",
                "Translation: Finding common ground",
                "Output: Shared clarity",
            ],
            narration_script=(
                "We've all been there. We share a concept we're incredibly excited about, but the conversation just stalls. "
                "It makes complete sense that we do this—we're so steeped in the context that we assume a good idea will naturally speak for itself. "
                "But it's not because the idea is bad, or the audience isn't paying attention. It's the translation gap. "
                "Everyone brings their own unique lens, and pushing facts across the table just creates friction. "
                "Have you ever noticed how the hardest part isn't having the idea, but aligning on the starting line? "
                "<break time='1.5s'/> To truly connect, we have to turn our presentation into a bridge."
            ),
        ),
        EpiphanySlide(
            slide_number=2,
            title="The Data Trap",
            layout_type="before-after-flip",
            familiar_anchor="When seeking buy-in, our logical first instinct is to share every single detail.",
            cognitive_tension="This flood of disconnected information accidentally overwhelms people and creates distance.",
            visual_reframe="We shift from pushing data to inviting them into the story.",
            screen_headline="Stop Pushing Data, Start Building Bridges",
            screen_visual_elements=[
                "Data dumps create distance",
                "Alignment needs a shared lens",
                "Invite them into the story",
            ],
            narration_script=(
                "When we're deeply passionate about a project, our very rational first instinct is to show our work. "
                "We put all our data on the table because, historically, thoroughness kept us safe. We hope everyone instantly sees the same exciting picture we do. "
                "But think about what happens when someone hands you a massive spreadsheet you didn't ask for. It feels like a chore, right? "
                "The friction isn't your team's inability to grasp the numbers; it's the sheer cognitive load of unstructured data draining their energy before they even start. "
                "<break time='1.5s'/> Real alignment doesn't come from proving we are right; it comes from inviting them into a shared narrative."
            ),
        ),
        EpiphanySlide(
            slide_number=3,
            title="Decoding the Audience",
            layout_type="conductor-network",
            familiar_anchor="We naturally pour our energy into perfecting exactly what we want to say.",
            cognitive_tension="A one-way pitch ignores the valuable context and valid hesitations of our partners.",
            visual_reframe="From polishing the perfect pitch to deeply understanding their starting perspective.",
            screen_headline="Start Where They Are Standing",
            screen_visual_elements=[
                "Listen to the hesitations",
                "Acknowledge the friction",
                "Build a shared vision",
            ],
            narration_script=(
                "We spend so much time alone with our ideas, perfecting the exact sequence of what we want to say. "
                "And of course we do—we want to be precise. But this hyper-focus on our own script accidentally turns us into a radio station broadcasting into the void. "
                "We miss the subtle signals coming back. Have you ever pitched a brilliant solution, only to realize the room was quietly worrying about a completely different problem? "
                "The bottleneck is our rigid attachment to the script. What if we paused our pitch? "
                "<break time='2.0s'/> When we start where they are standing, their friction becomes the exact fuel we need to connect."
            ),
        ),
        EpiphanySlide(
            slide_number=4,
            title="The Concrete Bridge",
            layout_type="value-inversion",
            familiar_anchor="We often use abstract professional language to signal our expertise and competence.",
            cognitive_tension="Abstract jargon forces their brains to burn energy just translating the words.",
            visual_reframe="Anchor complex ideas inside everyday physical metaphors to grant instant clarity.",
            screen_headline="Concrete Metaphors Unlock Instant Understanding",
            screen_visual_elements=[
                "Drop the abstract jargon",
                "Use physical anchors",
                "Create cognitive fluency",
            ],
            narration_script=(
                "As professionals, we are trained to use sophisticated, abstract language. It's how we've always proven our competence and expertise in meetings. "
                "But here is the hidden trap we all fall into: abstract concepts force the listener's brain to work in overdrive. "
                "They are burning mental calories just trying to decode what we mean, leaving zero energy to actually agree with us. "
                "It's like handing someone a map written in a language they don't speak. What happens if we bypass that entirely? "
                "<break time='1.5s'/> By anchoring our complex ideas into simple, everyday physical metaphors, we make the idea feel instantly familiar before it's even fully explained."
            ),
        ),
        EpiphanySlide(
            slide_number=5,
            title="The Tension Loop",
            layout_type="threshold-radar",
            familiar_anchor="We typically rush to the solution because we want to be helpful immediately.",
            cognitive_tension="Giving the answer before they feel the problem makes the solution seem irrelevant.",
            visual_reframe="Hold the silence, let the curiosity gap build, then deliver the relief.",
            screen_headline="Let Them Feel the Problem First",
            screen_visual_elements=[
                "Hold the silence",
                "Build the curiosity gap",
                "Deliver the relief",
            ],
            narration_script=(
                "Because we want to be helpful, our default mode is to rush straight to the punchline. We spot the fix and immediately hand it over. "
                "It's a generous instinct! But handing someone a solution before they've truly felt the weight of the problem is like giving them medicine when they don't think they're sick. "
                "They just push it away. The bottleneck is our own discomfort with silence and unresolved tension. "
                "Have you noticed how we tend to fill quiet moments with more talking? "
                "<break time='2.0s'/> If we simply hold the gap, the audience will actively lean in and pull the answer from us."
            ),
        ),
        EpiphanySlide(
            slide_number=6,
            title="The Shared Reality",
            layout_type="action-roadmap",
            familiar_anchor="We often measure success by how flawlessly we delivered our own information.",
            cognitive_tension="Judging the broadcast instead of the reception leaves us wondering why nothing changes.",
            visual_reframe="True success is measured by the effortless momentum we create in our listeners.",
            screen_headline="Measure Alignment, Not Just Delivery",
            screen_visual_elements=[
                "Ask a collaborative question",
                "Listen for shared relief",
                "Move forward together",
            ],
            narration_script=(
                "We usually measure the success of a pitch by how flawlessly we delivered our own information. "
                "And it makes perfect sense—we worked hard on the material, so we want to hit every mark. "
                "But when we only judge our broadcast, we completely ignore the reception, leaving us wondering weeks later why nothing actually changed. "
                "The friction isn't the audience resisting; it's that we forgot to check if the conveyor belt actually connected our minds to theirs. "
                "Have you ever noticed the palpable relief in a room when everyone finally clicks onto the exact same wavelength? "
                "<break time='2.0s'/> For your very next conversation, simply ask one curious question to confirm their alignment, and step confidently into that shared reality together."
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
        "gemini_voices": GEMINI_VOICES,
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
    is_gemini = req.tts_provider == "gemini" or (req.voice or "").strip().startswith("gemini:")
    use_premium = (not is_gemini) and (req.use_premium_voice or (req.tts_provider == "gcp"))
    provider = "gemini" if is_gemini else ("gcp" if use_premium else "edge")
    out_mp3 = PREVIEWS_DIR / f"preview_{provider}_{safe_voice}.mp3"
    try:
        await synthesize_slide_audio(
            text=req.text,
            voice=req.voice,
            output_mp3=out_mp3,
            provider=provider,
            use_premium_voice=use_premium,
            api_key=req.api_key,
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
        # If premium/Gemini TTS fails mid-deck, notify in logs, switch to free edge-tts, and restart from Slide 1
        is_gemini = req.tts_provider == "gemini" or (req.voice or "").strip().startswith("gemini:")
        use_premium = (not is_gemini) and (req.use_premium_voice or (req.tts_provider == "gcp"))
        active_provider = "gemini" if is_gemini else ("gcp" if use_premium else "edge")
        active_voice = req.voice or ("gemini:Kore" if is_gemini else "en-US-ChristopherNeural")
        fallback_applied = False
        audio_results: list[SlideAudioResult] = []

        while True:
            audio_results.clear()
            mode_label = (
                "Gemini Studio AI TTS"
                if active_provider == "gemini"
                else ("Premium GCP TTS" if active_provider == "gcp" else "Free Edge-TTS Drafting")
            )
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
                        provider=active_provider,
                        use_premium_voice=(active_provider == "gcp"),
                        api_key=req.api_key,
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
            if not fallback_applied and (active_provider != "edge" or active_voice != "en-US-ChristopherNeural"):
                fallback_applied = True
                active_provider = "edge"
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

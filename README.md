# Conveyor Belt

A complete, self-contained local web app and 100% on-device Android APK that turns a theme and story into a narrated **1920×1080 MP4 epiphany presentation video** — complete with an animated incandescent light bulb intro splash and studio jingle.

## Architecture & Tech Stack

- **Backend**: Python 3 + FastAPI + Uvicorn
- **Frontend**: Single-page dark-mode Studio UI (HTML / CSS / Vanilla JS) served directly by FastAPI
- **Storyboard & Script AI**: `google-genai` SDK (`gemini-3.5-flash`) with strict `EpiphanySlide` Pydantic Structured Outputs engineered around a 4-step **Tension-to-Flip** framework (`familiar_anchor` → `cognitive_tension` → `visual_reframe` → `screen_headline` + `narration_script`)
- **Neural Text-to-Speech**: `edge-tts` (free, instant neural voices + word-level SRT captions) with optional Google Cloud TTS when `GOOGLE_APPLICATION_CREDENTIALS` is set
- **Slide Rendering**: `playwright` Chromium capturing crisp 1920×1080 HTML/CSS slides across 6 epiphany layouts (`title`, `before-after-flip`, `threshold-radar`, `conductor-network`, `value-inversion`, `action-roadmap`)
- **Video Mastering**: `ffmpeg` assembling slides, smooth crossfades (`xfade`), normalized AAC narration, and burned-in captions into a web-ready H.264 MP4

## Quick Start

### 1. Install System Dependencies (`ffmpeg` + Playwright Chromium)

**Ubuntu / Debian:**
```bash
sudo apt-get update && sudo apt-get install -y ffmpeg && pip install -r requirements.txt && python3 -m playwright install chromium
```

**macOS (Homebrew):**
```bash
brew install ffmpeg && pip install -r requirements.txt && python3 -m playwright install chromium
```

### 2. Configure Your Gemini API Key

Export your API key in the terminal (or paste it into the **Settings** modal inside the web UI):

```bash
export GEMINI_API_KEY="your-gemini-api-key"
```

*(Optional)* To enable Google Cloud Text-to-Speech in addition to `edge-tts`:

```bash
pip install google-cloud-texttospeech
export GOOGLE_APPLICATION_CREDENTIALS="/path/to/service-account.json"
```

### 3. Run the Studio

```bash
uvicorn app.main:app --reload --host 127.0.0.1 --port 8000
```

Open `http://127.0.0.1:8000` in your browser.

## 3-Stage Workflow

1. **Brief & Generate**: Enter your theme, story angle, target duration (default 5 minutes), slide visual theme, and narrator voice (with instant voice auditioning). Click **Generate Storyboard & Script** (or **Load Sample Deck** to test rendering immediately).
2. **Review & Tweak (Human-in-the-Loop)**: Edit deck title, slide titles, subtitles, layout types, on-screen visual items, and TTS narration scripts (with live word count & 140 WPM speaking duration). Inspect live 1920×1080 slide previews, reorder slides, add/delete slides, regenerate individual slides with Gemini, and save edits locally.
3. **Render Final Video**: Click **Generate MP4 Video** to watch live Server-Sent Events (SSE) progress through TTS synthesis, Playwright 1080p capture, and FFmpeg mastering. Preview the finished MP4 directly in the embedded player and download it.

## API Endpoints

| Method | Endpoint | Description |
| --- | --- | --- |
| `GET` | `/api/health` | Environment diagnostics (`ffmpeg`, `playwright`, API keys), voice catalog, and sample deck |
| `POST` | `/api/generate` | Generates a `PresentationPlan` using Gemini Structured Outputs |
| `POST` | `/api/regenerate-slide` | Regenerates a single `Slide` in context |
| `POST` | `/api/preview-slide` | Renders the exact 1920×1080 HTML/CSS slide used by Playwright |
| `POST` | `/api/preview-voice` | Synthesizes a short MP3 voice audition clip |
| `POST` | `/api/decks/save` | Saves deck edits to `workspace/decks/` |
| `POST` | `/api/render` | Starts an async MP4 render job and returns `job_id` |
| `GET` | `/api/render/{job_id}/events` | SSE stream of live render progress and logs |
| `GET` | `/api/videos/{job_id}.mp4` | Streams (or downloads with `?download=1`) the rendered MP4 |

## Selectable Opening Splash Screens & Bumpers

Choose any of the 5 built-in splash styles (or skip straight to Slide 1) from **Settings** or **Stage 3**:
- **`edison`** — *Vintage Edison Bulb & Mechanical Belt* (`3.6s`): Antique ST64 squirrel-cage filament bulb stutters to warm 2200K life and rolls down a geared steel-slat conveyor belt.
- **`arctic_fox`** — *Arctic Fox Looking Up at Logo* (`3.6s`): Moonlit polar ridge where a snowy white Arctic Fox perks its ears and tilts its gaze up toward the glowing Conveyor Belt emblem under Northern Lights.
- **`minimalist`** — *Minimalist Precision Track* (`2.8s`): Hairline architectural rule, gliding amber capsule, and clean geometric typography.
- **`falling_bulb`** — *Parody Gag: Falling & Cracking Bulb* (`3.6s`): Floating incandescent bulb glides off the belt edge, whistles down, and cracks on the floor.
- **`none`** — *None*: Skips launch splash and starts rendered MP4s directly on Slide 1.

## Android APK (100% On-Device)

The `android/` folder contains a standalone Kotlin Android app (`com.slidecast.studio`, label **Conveyor Belt**) that renders 1920×1080 MP4 presentation videos **completely on-device** with zero server required:

- **Two Storyboard Input Modes**:
  1. **Embedded Gemini API**: Save your `GEMINI_API_KEY` in Settings and generate `EpiphanySlide` decks directly inside the app.
  2. **Standalone Gemini App (Zero API Key)**: Tap **Copy Epiphany Prompt**, paste it into the standalone Gemini app/web, and paste the JSON response back into **Import Storyboard JSON**.
- **On-Device Mastering Pipeline**:
  - **Voiceover**: Gemini Studio AI TTS (`gemini-2.5-flash-preview-tts`: `Kore`, `Charon`, `Fenrir`, `Aoede`, `Puck`, `Orus`) + Google Speech Services (`com.google.android.tts`) HD WaveNet neural voices + offline device neural fallback.
  - **1080p Slides**: Deterministic native Android `Canvas` renderer (`NativeSlideRenderer.kt`) across all 6 Epiphany layouts and 4 visual themes.
  - **Video Mastering**: Hardware-accelerated `MediaCodec` (H.264 + AAC) + `EGL14` (`texSubImage2D`) + `MediaMuxer`, with selectable splash bumpers, smooth crossfades, and burned-in captions, saved directly to `Movies/ConveyorBelt/` with native Android Share.

### Build the APK

```bash
cd android
gradle assembleDebug --no-daemon
# Output: android/app/build/outputs/apk/debug/app-debug.apk
```



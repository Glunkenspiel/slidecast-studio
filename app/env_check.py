"""Environment health checks for SlideCast Studio."""

from __future__ import annotations

import importlib.util
import os
import shutil
import subprocess
from pathlib import Path
from typing import Any


def _check_ffmpeg() -> dict[str, Any]:
    ffmpeg_path = shutil.which("ffmpeg")
    ffprobe_path = shutil.which("ffprobe")
    version = None
    if ffmpeg_path:
        try:
            out = subprocess.check_output(
                [ffmpeg_path, "-version"], stderr=subprocess.STDOUT, text=True, timeout=5
            )
            version = out.splitlines()[0].strip() if out else "installed"
        except Exception:
            version = "installed"
    return {
        "installed": bool(ffmpeg_path and ffprobe_path),
        "path": ffmpeg_path,
        "version": version,
        "install_cmd": "sudo apt-get update && sudo apt-get install -y ffmpeg",
    }


def _check_playwright_chromium() -> dict[str, Any]:
    pw_installed = importlib.util.find_spec("playwright") is not None
    chromium_ready = False
    executable = None

    if pw_installed:
        cache_dir = Path(os.environ.get("PLAYWRIGHT_BROWSERS_PATH", Path.home() / ".cache" / "ms-playwright"))
        if cache_dir.exists():
            matches = list(cache_dir.glob("chromium*/chrome-linux*/chrome")) + list(
                cache_dir.glob("chromium*/chrome-mac*/Chromium.app/Contents/MacOS/Chromium")
            )
            if matches:
                chromium_ready = True
                executable = str(matches[0])

    if not chromium_ready:
        for candidate in ("google-chrome", "chromium", "chromium-browser"):
            found = shutil.which(candidate)
            if found:
                chromium_ready = True
                executable = found
                break

    return {
        "playwright_installed": pw_installed,
        "chromium_ready": chromium_ready,
        "executable": executable,
        "install_cmd": "python3 -m playwright install chromium",
    }


def _has_module(name: str) -> bool:
    try:
        return importlib.util.find_spec(name) is not None
    except (ModuleNotFoundError, ValueError):
        return False


def _check_gcp_tts() -> dict[str, Any]:
    creds = os.environ.get("GOOGLE_APPLICATION_CREDENTIALS", "").strip()
    creds_exists = bool(creds and Path(creds).is_file())
    sdk_installed = _has_module("google.cloud.texttospeech")
    return {
        "credentials_set": creds_exists,
        "sdk_installed": sdk_installed,
        "available": creds_exists and sdk_installed,
    }


def get_environment_status() -> dict[str, Any]:
    ffmpeg = _check_ffmpeg()
    playwright = _check_playwright_chromium()
    gcp_tts = _check_gcp_tts()
    gemini_key_env = bool(os.environ.get("GEMINI_API_KEY", "").strip())
    edge_tts_installed = _has_module("edge_tts")
    genai_installed = _has_module("google.genai")

    return {
        "ffmpeg": ffmpeg,
        "playwright": playwright,
        "gemini": {
            "sdk_installed": genai_installed,
            "api_key_in_env": gemini_key_env,
        },
        "tts": {
            "edge_tts_installed": edge_tts_installed,
            "gcp_tts": gcp_tts,
        },
        "ready_to_render": ffmpeg["installed"] and playwright["chromium_ready"] and edge_tts_installed,
    }

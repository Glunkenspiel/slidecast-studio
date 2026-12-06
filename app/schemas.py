"""Pydantic schemas for Conveyor Belt (Epiphany Tension-to-Flip + Split-Brain Routing)."""

from __future__ import annotations

from typing import Literal, Optional
from pydantic import BaseModel, Field


LayoutType = Literal[
    "title",
    "before-after-flip",
    "threshold-radar",
    "conductor-network",
    "value-inversion",
    "action-roadmap",
]

SplashStyle = Literal["edison", "arctic_fox", "minimalist", "falling_bulb", "none"]


class EpiphanySlide(BaseModel):
    slide_number: int
    title: str
    layout_type: LayoutType
    familiar_anchor: str        # Step 1: The everyday habit/belief the viewer thinks is normal
    cognitive_tension: str      # Step 2: The hidden bottleneck, flaw, or contradiction in that habit
    visual_reframe: str         # Step 3: The single stark metaphor or contrast that flips their mental model
    screen_headline: str        # Max 8 words displayed prominently on the slide
    screen_visual_elements: list[str]  # Max 3 ultra-concise visual labels (under 6 words each)
    narration_script: str       # ~115 words written to build tension first, then deliver the "aha" flip


class PresentationPlan(BaseModel):
    deck_title: str
    slides: list[EpiphanySlide]


class GenerateRequest(BaseModel):
    theme: str = Field(..., min_length=2, description="Main topic or theme of the presentation")
    story_angle: str = Field(..., min_length=2, description="Narrative angle, audience, and key points")
    target_duration_minutes: float = Field(default=5.0, ge=1.0, le=20.0)
    voice: str = Field(default="en-US-ChristopherNeural")
    api_key: Optional[str] = Field(default=None, description="Optional Gemini API key override")
    model: str = Field(default="gemini-1.5-pro")


class RegenerateSlideRequest(BaseModel):
    deck_title: str
    theme: str = ""
    story_angle: str = ""
    slide: EpiphanySlide
    all_slide_titles: list[str] = Field(default_factory=list)
    instructions: str = Field(default="", description="Optional user guidance for regeneration")
    api_key: Optional[str] = Field(default=None)
    model: str = Field(default="gemini-1.5-flash")


class SaveDeckRequest(BaseModel):
    deck_id: Optional[str] = None
    plan: PresentationPlan
    voice: str = "en-US-ChristopherNeural"
    slide_theme: str = "obsidian"


class RenderRequest(BaseModel):
    plan: PresentationPlan
    voice: str = Field(default="en-US-ChristopherNeural")
    tts_provider: Literal["edge", "gemini", "gcp"] = Field(default="edge")
    api_key: Optional[str] = Field(default=None)
    use_premium_voice: bool = Field(default=False)
    slide_theme: Literal["obsidian", "slate", "ivory", "emerald"] = Field(default="obsidian")
    burn_captions: bool = Field(default=False)
    crossfade_seconds: float = Field(default=0.45, ge=0.0, le=1.5)
    include_intro: bool = Field(default=True)
    splash_style: SplashStyle = Field(default="edison")
    aha_sfx: Literal["chime", "bulb_ding", "warm_ding", "off"] = Field(default="chime")
    bgm_id: Optional[str] = Field(default=None, description="Optional uploaded background MP3 ID")
    bgm_volume: float = Field(default=0.16, ge=0.0, le=1.0, description="Background music mix level (0.0 - 1.0)")
    bgm_fit_mode: Literal["smart", "loop"] = Field(
        default="smart",
        description="Smart dynamic MP3 analysis & structural slicing vs linear start/loop",
    )


class VoicePreviewRequest(BaseModel):
    voice: str = Field(default="en-US-ChristopherNeural")
    tts_provider: Literal["edge", "gemini", "gcp"] = Field(default="edge")
    api_key: Optional[str] = Field(default=None)
    use_premium_voice: bool = Field(default=False)
    text: str = Field(
        default="Welcome to Conveyor Belt. Your story, engineered for clarity and narrated in crisp HD."
    )


class RenderSlidePreviewRequest(BaseModel):
    slide: EpiphanySlide
    deck_title: str = "Presentation"
    total_slides: int = 1
    slide_theme: Literal["obsidian", "slate", "ivory", "emerald"] = "obsidian"

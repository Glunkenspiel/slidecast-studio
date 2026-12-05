"""Pydantic schemas for SlideCast Studio."""

from __future__ import annotations

from typing import Literal, Optional
from pydantic import BaseModel, Field


LayoutType = Literal[
    "title",
    "split-comparison",
    "flowchart",
    "two-column-table",
    "numbered-steps",
]


class Slide(BaseModel):
    slide_number: int
    title: str
    subtitle: str
    layout_type: LayoutType
    visual_elements: list[str]  # Concise on-screen bullets, comparison pairs, or steps
    narration_script: str       # Conversational TTS script (~110-130 words per slide for a 5-min deck)


class PresentationPlan(BaseModel):
    deck_title: str
    slides: list[Slide]


class GenerateRequest(BaseModel):
    theme: str = Field(..., min_length=2, description="Main topic or theme of the presentation")
    story_angle: str = Field(..., min_length=2, description="Narrative angle, audience, and key points")
    target_duration_minutes: float = Field(default=5.0, ge=1.0, le=20.0)
    voice: str = Field(default="en-US-AndrewNeural")
    api_key: Optional[str] = Field(default=None, description="Optional Gemini API key override")
    model: str = Field(default="gemini-3.5-flash")


class RegenerateSlideRequest(BaseModel):
    deck_title: str
    theme: str = ""
    story_angle: str = ""
    slide: Slide
    all_slide_titles: list[str] = Field(default_factory=list)
    instructions: str = Field(default="", description="Optional user guidance for regeneration")
    api_key: Optional[str] = Field(default=None)
    model: str = Field(default="gemini-3.5-flash")


class SaveDeckRequest(BaseModel):
    deck_id: Optional[str] = None
    plan: PresentationPlan
    voice: str = "en-US-AndrewNeural"
    slide_theme: str = "obsidian"


class RenderRequest(BaseModel):
    plan: PresentationPlan
    voice: str = Field(default="en-US-AndrewNeural")
    tts_provider: Literal["edge", "gcp"] = Field(default="edge")
    slide_theme: Literal["obsidian", "slate", "ivory", "emerald"] = Field(default="obsidian")
    burn_captions: bool = Field(default=True)
    crossfade_seconds: float = Field(default=0.45, ge=0.0, le=1.5)


class VoicePreviewRequest(BaseModel):
    voice: str = Field(default="en-US-AndrewNeural")
    tts_provider: Literal["edge", "gcp"] = Field(default="edge")
    text: str = Field(
        default="Welcome to SlideCast Studio. Your story, narrated and rendered in crisp HD."
    )


class RenderSlidePreviewRequest(BaseModel):
    slide: Slide
    deck_title: str = "Presentation"
    total_slides: int = 1
    slide_theme: Literal["obsidian", "slate", "ivory", "emerald"] = "obsidian"

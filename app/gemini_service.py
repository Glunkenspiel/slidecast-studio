"""Gemini structured output generation for presentation storyboards & scripts."""

from __future__ import annotations

import math
import os
from typing import Optional

from google import genai
from google.genai import types

from app.schemas import GenerateRequest, PresentationPlan, RegenerateSlideRequest, Slide


def _get_client(api_key: Optional[str]) -> genai.Client:
    key = (api_key or os.environ.get("GEMINI_API_KEY") or "").strip()
    if not key:
        raise ValueError(
            "GEMINI_API_KEY is not set. Add it in the Studio Settings panel or export GEMINI_API_KEY in your environment."
        )
    return genai.Client(api_key=key)


def generate_presentation_plan(req: GenerateRequest) -> PresentationPlan:
    """Generate a full structured PresentationPlan using Gemini Structured Outputs."""
    client = _get_client(req.api_key)

    target_words_total = int(req.target_duration_minutes * 140)
    # Aim for ~110-130 words per slide for a 5-min deck (~5-6 slides)
    target_slides = max(3, min(14, round(target_words_total / 120)))
    words_per_slide = max(75, min(150, math.floor(target_words_total / target_slides)))

    system_instruction = (
        "You are an executive presentation director and broadcast scriptwriter. "
        "Design crisp, visually varied, high-impact presentation decks with natural spoken narration. "
        "Keep on-screen text scannable and concise; put the rich storytelling into narration_script. "
        "Vary layout_type across slides for visual rhythm: always start slide 1 with 'title', "
        "then mix 'split-comparison', 'flowchart', 'two-column-table', and 'numbered-steps' appropriately.\n"
        "Formatting conventions for visual_elements by layout_type:\n"
        "- 'title': 2-3 short metadata/takeaway phrases (e.g., '5-Minute Executive Briefing', 'Key Insight').\n"
        "- 'split-comparison': 3-4 comparison pairs formatted as 'Left Label: Left point | Right Label: Right point' "
        "or 'Before: ... | After: ...'.\n"
        "- 'flowchart': 3-5 sequential stages formatted as 'Stage Title: Short 6-10 word description'.\n"
        "- 'two-column-table': 4-5 rows formatted as 'Dimension | Concrete detail or metric'.\n"
        "- 'numbered-steps': 3-5 actionable steps formatted as 'Step Headline: Concise explanation'.\n"
        "For narration_script: write warm, conversational, spoken prose suitable for neural TTS "
        "(no markdown bullets, no stage directions like '[pause]', no asterisks)."
    )

    user_prompt = (
        f"Create a narrated presentation plan.\n"
        f"Theme / Topic: {req.theme}\n"
        f"Story Angle & Key Points: {req.story_angle}\n"
        f"Target Total Duration: {req.target_duration_minutes:.1f} minutes (~{target_words_total} spoken words total at 140 WPM).\n"
        f"Target Slide Count: {target_slides} slides (numbered 1 to {target_slides}).\n"
        f"Target Narration Length: ~{words_per_slide} words per slide (around 110-130 words for a 5-minute deck).\n"
        f"Ensure slide_number starts at 1 and increments sequentially."
    )

    response = client.models.generate_content(
        model=req.model or "gemini-3.5-flash",
        contents=user_prompt,
        config=types.GenerateContentConfig(
            system_instruction=system_instruction,
            response_mime_type="application/json",
            response_schema=PresentationPlan,
            temperature=0.7,
        ),
    )

    if response.parsed is not None and isinstance(response.parsed, PresentationPlan):
        plan = response.parsed
    else:
        plan = PresentationPlan.model_validate_json(response.text)

    # Guarantee sequential numbering
    for idx, slide in enumerate(plan.slides, start=1):
        slide.slide_number = idx

    return plan


def regenerate_single_slide(req: RegenerateSlideRequest) -> Slide:
    """Regenerate a single slide while keeping coherence with the rest of the deck."""
    client = _get_client(req.api_key)

    outline = "\n".join(
        f"  Slide {i + 1}: {t}" for i, t in enumerate(req.all_slide_titles)
    )

    system_instruction = (
        "You are an executive presentation director and broadcast scriptwriter. "
        "Rewrite a single slide to make it sharper, clearer, and more engaging while preserving deck flow. "
        "Follow the exact visual_elements formatting for the chosen layout_type "
        "('split-comparison' uses 'Left | Right', 'two-column-table' uses 'Metric | Value', "
        "'flowchart' and 'numbered-steps' use 'Headline: Detail'). "
        "Write natural spoken narration without markdown or stage directions."
    )

    user_prompt = (
        f"Deck Title: {req.deck_title}\n"
        f"Theme: {req.theme}\n"
        f"Story Angle: {req.story_angle}\n"
        f"Full Deck Outline:\n{outline}\n\n"
        f"Current Slide #{req.slide.slide_number} to regenerate:\n"
        f"- Title: {req.slide.title}\n"
        f"- Subtitle: {req.slide.subtitle}\n"
        f"- Layout Type: {req.slide.layout_type}\n"
        f"- Visual Elements: {req.slide.visual_elements}\n"
        f"- Narration Script: {req.slide.narration_script}\n\n"
        f"User Instructions for Regeneration: {req.instructions or 'Improve clarity, punchiness, and visual structure while keeping ~110-130 words of natural narration.'}\n"
        f"Keep slide_number = {req.slide.slide_number}."
    )

    response = client.models.generate_content(
        model=req.model or "gemini-3.5-flash",
        contents=user_prompt,
        config=types.GenerateContentConfig(
            system_instruction=system_instruction,
            response_mime_type="application/json",
            response_schema=Slide,
            temperature=0.8,
        ),
    )

    if response.parsed is not None and isinstance(response.parsed, Slide):
        slide = response.parsed
    else:
        slide = Slide.model_validate_json(response.text)

    slide.slide_number = req.slide.slide_number
    return slide

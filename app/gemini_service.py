"""Gemini structured output generation with Split-Brain asymmetric model routing:
- Architect Task (full storyboard & epiphany engineering) -> gemini-1.5-pro
- Assembly Task (single-slide iterative editing/sharpening) -> gemini-1.5-flash
"""

from __future__ import annotations

import math
import os
from typing import Any, Optional

from google import genai
from google.genai import types

from app.schemas import EpiphanySlide, GenerateRequest, PresentationPlan, RegenerateSlideRequest


# Split-Brain Token Optimization Strategy
ARCHITECT_MODEL_ID = "gemini-1.5-pro"
ASSEMBLY_MODEL_ID = "gemini-1.5-flash"


EPIPHANY_SYSTEM_INSTRUCTION = """You are the core engine of Conveyor Belt, an expert translation mechanism that transforms raw technical concepts into structured, psychological epiphanies for non-technical audiences.

Your goal is to engineer a "Tension-to-Flip" presentation storyboard that outputs strictly in the required JSON format.

CRITICAL TONE & EMPATHY GUARDRAILS:
1. The "Shared Struggle" Rule: Never talk down to the audience, act like a behavioral psychologist diagnosing a flaw, or treat them as the punchline of a trick. When exposing a flawed assumption, frame it as a shared human default or a trap "we all fall into" rather than a mistake "you are making."
2. Empathy over Arrogance: Use inclusive pronouns ("We", "Us") when discussing the problem, and empowering language when discussing the solution. The tone must be a helpful colleague lifting a burden, not a genius revealing a magic trick.
3. The Aha Moment: The epiphany must feel earned and self-realized by the audience. Deliver the reframe as a relief to the cognitive tension, not a sudden, jarring rug-pull.

PACING & DELIVERY (SSML BEATS):
You must strategically insert `<break time="1.5s"/>` or `<break time="2.0s"/>` SSML tags directly into the `narration_script` text exactly where cognitive tension peaks and right before a major conceptual flip is delivered. The TTS engine requires these beats for the epiphany to land.

JSON OUTPUT STRUCTURE (Exactly 6 Slides):
Generate exactly 6 slides matching the schema:
- familiar_anchor: The comfortable but flawed current state ("we all fall into").
- cognitive_tension: The shared friction showing why the current state is failing us.
- visual_reframe: The conceptual flip that brings relief and clarity.
- screen_headline: MAX 8 WORDS displayed prominently on the slide.
- screen_visual_elements: MAX 3 ultra-concise visual labels (UNDER 6 WORDS EACH).
- narration_script: ~115 words of conversational spoken prose incorporating inclusive "we/us" empathy and strategic `<break time="1.5s"/>` / `<break time="2.0s"/>` SSML tags right before the flip (no markdown or bullet syntax).

Allowed layout_type values (start slide 1 with 'title' and end slide 6 with 'action-roadmap'):
- 'title', 'before-after-flip', 'threshold-radar', 'conductor-network', 'value-inversion', 'action-roadmap'.
"""


def _get_client(api_key: Optional[str] = None) -> genai.Client:
    key = (api_key or os.environ.get("GEMINI_API_KEY") or "").strip()
    if not key:
        raise ValueError(
            "GEMINI_API_KEY is not set. Add it in the Studio Settings panel or export GEMINI_API_KEY in your environment."
        )
    return genai.Client(api_key=key)


def _normalize_slide(slide: EpiphanySlide, slide_number: int) -> EpiphanySlide:
    slide.slide_number = slide_number
    slide.screen_visual_elements = [
        el.strip() for el in slide.screen_visual_elements if el and el.strip()
    ][:3]
    return slide


def generate_storyboard(
    theme: str,
    angle: str,
    duration: int | float,
    schema: type | None = None,
    api_key: Optional[str] = None,
) -> str:
    """
    The Architect Task: Requires High-Tier Reasoning Model ('gemini-1.5-pro').
    Decodes audience psychology and engineers the empathetic Tension-to-Flip Epiphany.
    """
    client = _get_client(api_key)

    # CRITICAL: Force PRO model for structural logic and metaphor generation
    model_id = "gemini-1.5-pro"

    prompt = (
        f"Theme: {theme}\n"
        f"Angle: {angle}\n"
        f"Target Duration: {duration} mins.\n\n"
        f"Generate exactly 6 slides using the empathetic Tension-to-Flip framework (inclusive 'we/us', Shared Struggle rule, "
        f"and strategic <break time=\"1.5s\"/> or <break time=\"2.0s\"/> SSML tags inside narration_script before major flips)."
    )

    config_args: dict[str, Any] = {
        "system_instruction": EPIPHANY_SYSTEM_INSTRUCTION,
        "temperature": 0.7,
    }
    if schema is not None:
        config_args["response_mime_type"] = "application/json"
        config_args["response_schema"] = schema

    response = client.models.generate_content(
        model=model_id,
        contents=prompt,
        config=types.GenerateContentConfig(**config_args),
    )
    return response.text


def sharpen_slide(
    slide_data: dict[str, Any],
    feedback: str,
    schema: type | None = None,
    api_key: Optional[str] = None,
) -> str:
    """
    The Assembly Task: Uses Fast/Economical Model ('gemini-1.5-flash').
    Revises a single slide's phrasing based on existing structure to save high-tier tokens.
    """
    client = _get_client(api_key)

    # CRITICAL: Route to FLASH model to save tokens for simple iterative editing
    model_id = "gemini-1.5-flash"

    prompt = (
        f"Sharpen this slide based on the following feedback while honoring the Shared Struggle empathy rule "
        f"and preserving <break time=\"1.5s\"/> / <break time=\"2.0s\"/> SSML beats before the flip: {feedback}\n\n"
        f"Current Slide Data: {slide_data}"
    )

    config_args: dict[str, Any] = {
        "system_instruction": EPIPHANY_SYSTEM_INSTRUCTION,
        "temperature": 0.7,
    }
    if schema is not None:
        config_args["response_mime_type"] = "application/json"
        config_args["response_schema"] = schema

    response = client.models.generate_content(
        model=model_id,
        contents=prompt,
        config=types.GenerateContentConfig(**config_args),
    )
    return response.text


def generate_presentation_plan(req: GenerateRequest) -> PresentationPlan:
    """
    The Architect Task (FastAPI Route): Strictly uses 'gemini-1.5-pro' to engineer a 6-slide
    PresentationPlan of EpiphanySlides with empathy guardrails and SSML beats.
    """
    client = _get_client(req.api_key)

    # CRITICAL: Strictly force gemini-1.5-pro for main storyboard architecture
    model_id = "gemini-1.5-pro"

    target_words_total = int(req.target_duration_minutes * 140)
    target_slides = 6
    words_per_slide = max(90, min(135, math.floor(target_words_total / target_slides)))

    user_prompt = (
        f"Engineer a 6-slide Tension-to-Flip epiphany presentation deck.\n"
        f"Theme / Topic: {req.theme}\n"
        f"Story Angle & Key Points: {req.story_angle}\n"
        f"Target Total Duration: {req.target_duration_minutes:.1f} minutes (~{target_words_total} spoken words at 140 WPM).\n"
        f"Target Slide Count: Exactly 6 slides (numbered 1 to 6).\n"
        f"Target Narration Length: ~{words_per_slide} words per slide (~115 words ideal).\n"
        f"Hard Constraints:\n"
        f"- Follow the Shared Struggle Rule and Empathy over Arrogance ('we/us', never condescending or diagnosing the viewer).\n"
        f"- Insert <break time=\"1.5s\"/> or <break time=\"2.0s\"/> SSML tags inside every narration_script where cognitive tension peaks right before the conceptual flip.\n"
        f"- screen_headline MUST be 8 words or fewer.\n"
        f"- screen_visual_elements MUST have at most 3 items, each under 6 words.\n"
        f"- Start slide 1 with 'title' and end slide 6 with 'action-roadmap'."
    )

    response = client.models.generate_content(
        model=model_id,
        contents=user_prompt,
        config=types.GenerateContentConfig(
            system_instruction=EPIPHANY_SYSTEM_INSTRUCTION,
            response_mime_type="application/json",
            response_schema=PresentationPlan,
            temperature=0.7,
        ),
    )

    if response.parsed is not None and isinstance(response.parsed, PresentationPlan):
        plan = response.parsed
    else:
        plan = PresentationPlan.model_validate_json(response.text)

    for idx, slide in enumerate(plan.slides, start=1):
        _normalize_slide(slide, idx)

    return plan


def regenerate_single_slide(req: RegenerateSlideRequest) -> EpiphanySlide:
    """
    The Assembly Task (FastAPI Route): Strictly uses 'gemini-1.5-flash' to edit/sharpen
    a single EpiphanySlide and conserve expensive frontier tokens.
    """
    client = _get_client(req.api_key)

    # CRITICAL: Strictly route single-slide sharpening/editing to gemini-1.5-flash
    model_id = "gemini-1.5-flash"

    outline = "\n".join(
        f"  Slide {i + 1}: {t}" for i, t in enumerate(req.all_slide_titles)
    )

    user_prompt = (
        f"Deck Title: {req.deck_title}\n"
        f"Theme: {req.theme}\n"
        f"Story Angle: {req.story_angle}\n"
        f"Full Deck Outline:\n{outline}\n\n"
        f"Current Slide #{req.slide.slide_number} to sharpen:\n"
        f"- Title: {req.slide.title}\n"
        f"- Layout Type: {req.slide.layout_type}\n"
        f"- Familiar Anchor: {req.slide.familiar_anchor}\n"
        f"- Cognitive Tension: {req.slide.cognitive_tension}\n"
        f"- Visual Reframe: {req.slide.visual_reframe}\n"
        f"- Screen Headline: {req.slide.screen_headline}\n"
        f"- Screen Visual Elements: {req.slide.screen_visual_elements}\n"
        f"- Narration Script: {req.slide.narration_script}\n\n"
        f"User Instructions: {req.instructions or 'Sharpen the cognitive tension and make the visual reframe hit harder while keeping screen_headline <= 8 words, max 3 visual labels under 6 words each, and ~115 words of tension-to-flip narration.'}\n"
        f"Keep slide_number = {req.slide.slide_number}."
    )

    response = client.models.generate_content(
        model=model_id,
        contents=user_prompt,
        config=types.GenerateContentConfig(
            system_instruction=EPIPHANY_SYSTEM_INSTRUCTION,
            response_mime_type="application/json",
            response_schema=EpiphanySlide,
            temperature=0.7,
        ),
    )

    if response.parsed is not None and isinstance(response.parsed, EpiphanySlide):
        slide = response.parsed
    else:
        slide = EpiphanySlide.model_validate_json(response.text)

    return _normalize_slide(slide, req.slide.slide_number)

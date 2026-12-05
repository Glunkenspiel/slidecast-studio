package com.slidecast.studio

import org.json.JSONArray
import org.json.JSONObject

data class EpiphanySlide(
    val slideNumber: Int,
    val title: String,
    val layoutType: String,
    val familiarAnchor: String,
    val cognitiveTension: String,
    val visualReframe: String,
    val screenHeadline: String,
    val screenVisualElements: List<String>,
    val narrationScript: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("slide_number", slideNumber)
        put("title", title)
        put("layout_type", layoutType)
        put("familiar_anchor", familiarAnchor)
        put("cognitive_tension", cognitiveTension)
        put("visual_reframe", visualReframe)
        put("screen_headline", screenHeadline)
        put("screen_visual_elements", JSONArray(screenVisualElements.take(3)))
        put("narration_script", narrationScript)
    }

    companion object {
        val VALID_LAYOUTS = setOf(
            "title",
            "before-after-flip",
            "threshold-radar",
            "conductor-network",
            "value-inversion",
            "action-roadmap"
        )

        fun fromJson(obj: JSONObject, fallbackNumber: Int): EpiphanySlide {
            val rawLayout = obj.optString("layout_type", "before-after-flip").trim()
            val layout = if (rawLayout in VALID_LAYOUTS) rawLayout else "before-after-flip"
            val visuals = mutableListOf<String>()
            val arr = obj.optJSONArray("screen_visual_elements")
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 3)) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty()) visuals.add(v)
                }
            }
            return EpiphanySlide(
                slideNumber = obj.optInt("slide_number", fallbackNumber),
                title = obj.optString("title", "Slide $fallbackNumber"),
                layoutType = layout,
                familiarAnchor = obj.optString("familiar_anchor", ""),
                cognitiveTension = obj.optString("cognitive_tension", ""),
                visualReframe = obj.optString("visual_reframe", ""),
                screenHeadline = obj.optString("screen_headline", obj.optString("title", "Slide $fallbackNumber")),
                screenVisualElements = visuals,
                narrationScript = obj.optString("narration_script", "")
            )
        }
    }
}

data class PresentationPlan(
    val deckTitle: String,
    val slides: List<EpiphanySlide>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("deck_title", deckTitle)
        put("slides", JSONArray(slides.mapIndexed { idx, s ->
            s.copy(slideNumber = idx + 1).toJson()
        }))
    }

    companion object {
        fun stripCodeFences(raw: String): String {
            var s = raw.trim()
            if (s.startsWith("```")) {
                val firstNewline = s.indexOf('\n')
                if (firstNewline != -1) {
                    s = s.substring(firstNewline + 1)
                }
                if (s.endsWith("```")) {
                    s = s.substring(0, s.length - 3)
                }
            }
            val startIdx = s.indexOf('{')
            val endIdx = s.lastIndexOf('}')
            if (startIdx != -1 && endIdx > startIdx) {
                s = s.substring(startIdx, endIdx + 1)
            }
            return s.trim()
        }

        fun parseJson(raw: String): PresentationPlan {
            val cleaned = stripCodeFences(raw)
            val root = JSONObject(cleaned)
            val deckTitle = root.optString("deck_title", "Untitled Presentation")
            val slidesArr = root.optJSONArray("slides")
                ?: throw IllegalArgumentException("JSON must contain a 'slides' array.")
            if (slidesArr.length() == 0) {
                throw IllegalArgumentException("The 'slides' array cannot be empty.")
            }
            val slides = mutableListOf<EpiphanySlide>()
            for (i in 0 until slidesArr.length()) {
                slides.add(EpiphanySlide.fromJson(slidesArr.getJSONObject(i), i + 1))
            }
            return PresentationPlan(deckTitle = deckTitle, slides = slides)
        }

        val SAMPLE_DECK = PresentationPlan(
            deckTitle = "Stop Editing Timelines: On-Device Epiphany Videos",
            slides = listOf(
                EpiphanySlide(
                    slideNumber = 1,
                    title = "The Opening Mental Shift",
                    layoutType = "title",
                    familiarAnchor = "Most creators assume narrated presentation videos require desktop timelines and hours of manual syncing.",
                    cognitiveTension = "Every late script tweak breaks the timeline, forcing retakes, re-timing, and caption repairs.",
                    visualReframe = "Treat your presentation like structured code—edit the story on your phone and render 1080p MP4 on device.",
                    screenHeadline = "Stop Editing Timelines. Direct the Story.",
                    screenVisualElements = listOf(
                        "100% On-Device Mastering",
                        "Tension-to-Flip Blueprint",
                        "Zero Desktop Required"
                    ),
                    narrationScript = "If you have ever built a narrated presentation video, you know the routine. You record voice takes, export static slides, drag clips onto a timeline, and manually align captions. It feels normal until one sentence changes and the whole timeline unravels. Here is the shift: treat your video like a structured story blueprint. Direct the tension and the metaphor, and let your phone render every slide, voiceover, crossfade, and caption natively."
                ),
                EpiphanySlide(
                    slideNumber = 2,
                    title = "The Timeline Trap",
                    layoutType = "before-after-flip",
                    familiarAnchor = "Linear editors force you to lock your script before you ever hear the pacing or see the visuals together.",
                    cognitiveTension = "Because late edits feel painful, you ship your first rough framing instead of your sharpest insight.",
                    visualReframe = "Decouple thinking from rendering: when slides live as JSON, rewriting an epiphany takes ten seconds.",
                    screenHeadline = "Linear Timelines Punish Late Clarity",
                    screenVisualElements = listOf(
                        "Edit Words, Not Clips",
                        "Auto-Synced Crossfades",
                        "Burned-In Captions"
                    ),
                    narrationScript = "In a traditional editor, once audio is recorded and sliced onto a timeline, changing your mind hurts. So even when a sharper framing hits you halfway through, you leave the weaker version alone just to avoid re-recording. Now flip the model. When every slide, metaphor, and script lives as clean structured data, late clarity becomes free—edit one line and re-render cleanly in seconds."
                ),
                EpiphanySlide(
                    slideNumber = 3,
                    title = "The Pocket Conductor",
                    layoutType = "conductor-network",
                    familiarAnchor = "Creators bounce between four separate apps for scripting, voiceovers, slide design, and video export.",
                    cognitiveTension = "Context switching drains your creative focus on mechanics instead of the viewer's aha moment.",
                    visualReframe = "Step off the assembly line: your phone conducts three native engines in concert.",
                    screenHeadline = "You Conduct. Three Engines Execute.",
                    screenVisualElements = listOf(
                        "On-Device Neural TTS",
                        "1080p HTML/CSS Slides",
                        "Hardware H.264 Muxer"
                    ),
                    narrationScript = "Doing everything manually forces you to juggle writing, voice acting, slide design, and encoding all at once. The real breakthrough is stepping into the conductor role. You own the tension, the metaphor, and the final words. On your tap, Android text-to-speech synthesizes narration, offscreen WebView captures crisp 1080p slides, and hardware MediaCodec masters your share-ready MP4."
                ),
                EpiphanySlide(
                    slideNumber = 4,
                    title = "Ship Your First Deck",
                    layoutType = "action-roadmap",
                    familiarAnchor = "Teams default to flat bullet summaries that inform briefly but never shift how viewers think.",
                    cognitiveTension = "Information without tension is forgotten in minutes, no matter how clean the slides look.",
                    visualReframe = "Anchor the habit, expose the hidden trap, flip the mental model visually, and hit render.",
                    screenHeadline = "Three Steps to Epiphany Videos",
                    screenVisualElements = listOf(
                        "Import or Generate JSON",
                        "Sharpen Each Visual Flip",
                        "Render & Share MP4"
                    ),
                    narrationScript = "Put this three-step loop to work right now. Generate a storyboard with your Gemini API key—or paste JSON straight from the standalone Gemini app. Review and sharpen each tension-to-flip card with live 1080p previews. Then tap Render to build a crisp, narrated, captioned MP4 right on your device."
                )
            )
        )
    }
}

data class CaptionCue(
    val startSec: Double,
    val endSec: Double,
    val text: String
)

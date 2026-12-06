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

        fun repairExternalJson(raw: String): String {
            var s = stripCodeFences(raw)
                .replace('\u201C', '"')
                .replace('\u201D', '"')
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
            // If LLM returned a bare [...] array of slides, wrap it in the expected root object
            if (s.startsWith("[") && s.endsWith("]")) {
                s = """{"deck_title": "Imported Presentation", "slides": $s}"""
            }
            // Repair unescaped double quotes inside SSML <break time="1.5s"/> tags within JSON strings
            s = s.replace(
                Regex("""(?i)<break\s+time=(?<!\\)"([^"\\]+)(?<!\\)"\s*/?>"""),
                "<break time='$1'/>"
            )
            // Also fix partially escaped forms like <break time=\"1.5s"/>
            s = s.replace(
                Regex("""(?i)<break\s+time=\\?"([^"\\]+)\\?"\s*/?>"""),
                "<break time='$1'/>"
            )
            // Strip trailing commas before } or ]
            s = s.replace(Regex(""",(\s*[}\]])"""), "$1")
            return s
        }

        fun parseJson(raw: String): PresentationPlan {
            val cleaned = stripCodeFences(raw)
            val root = try {
                JSONObject(cleaned)
            } catch (_: Exception) {
                JSONObject(repairExternalJson(raw))
            }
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
            deckTitle = "Conveyor Belt: Translating Raw Ideas into Shared Understanding",
            slides = listOf(
                EpiphanySlide(
                    slideNumber = 1,
                    title = "The Meta-Demonstration",
                    layoutType = "title",
                    familiarAnchor = "We assume a good idea will naturally speak for itself.",
                    cognitiveTension = "Without a shared starting point, our best ideas get lost in translation.",
                    visualReframe = "From broadcasting raw messages to building a shared understanding.",
                    screenHeadline = "From Raw Thought to Shared Understanding",
                    screenVisualElements = listOf(
                        "Input: A rough concept",
                        "Translation: Finding common ground",
                        "Output: Shared clarity"
                    ),
                    narrationScript = "We've all been there. We share a concept we're incredibly excited about, but the conversation just stalls. It makes complete sense that we do this—we're so steeped in the context that we assume a good idea will naturally speak for itself. But it's not because the idea is bad, or the audience isn't paying attention. It's the translation gap. Everyone brings their own unique lens, and pushing facts across the table just creates friction. Have you ever noticed how the hardest part isn't having the idea, but aligning on the starting line? <break time='1.5s'/> To truly connect, we have to turn our presentation into a bridge."
                ),
                EpiphanySlide(
                    slideNumber = 2,
                    title = "The Data Trap",
                    layoutType = "before-after-flip",
                    familiarAnchor = "When seeking buy-in, our logical first instinct is to share every single detail.",
                    cognitiveTension = "This flood of disconnected information accidentally overwhelms people and creates distance.",
                    visualReframe = "We shift from pushing data to inviting them into the story.",
                    screenHeadline = "Stop Pushing Data, Start Building Bridges",
                    screenVisualElements = listOf(
                        "Data dumps create distance",
                        "Alignment needs a shared lens",
                        "Invite them into the story"
                    ),
                    narrationScript = "When we're deeply passionate about a project, our very rational first instinct is to show our work. We put all our data on the table because, historically, thoroughness kept us safe. We hope everyone instantly sees the same exciting picture we do. But think about what happens when someone hands you a massive spreadsheet you didn't ask for. It feels like a chore, right? The friction isn't your team's inability to grasp the numbers; it's the sheer cognitive load of unstructured data draining their energy before they even start. <break time='1.5s'/> Real alignment doesn't come from proving we are right; it comes from inviting them into a shared narrative."
                ),
                EpiphanySlide(
                    slideNumber = 3,
                    title = "Decoding the Audience",
                    layoutType = "conductor-network",
                    familiarAnchor = "We naturally pour our energy into perfecting exactly what we want to say.",
                    cognitiveTension = "A one-way pitch ignores the valuable context and valid hesitations of our partners.",
                    visualReframe = "From polishing the perfect pitch to deeply understanding their starting perspective.",
                    screenHeadline = "Start Where They Are Standing",
                    screenVisualElements = listOf(
                        "Listen to the hesitations",
                        "Acknowledge the friction",
                        "Build a shared vision"
                    ),
                    narrationScript = "We spend so much time alone with our ideas, perfecting the exact sequence of what we want to say. And of course we do—we want to be precise. But this hyper-focus on our own script accidentally turns us into a radio station broadcasting into the void. We miss the subtle signals coming back. Have you ever pitched a brilliant solution, only to realize the room was quietly worrying about a completely different problem? The bottleneck is our rigid attachment to the script. What if we paused our pitch? <break time='2.0s'/> When we start where they are standing, their friction becomes the exact fuel we need to connect."
                ),
                EpiphanySlide(
                    slideNumber = 4,
                    title = "The Concrete Bridge",
                    layoutType = "value-inversion",
                    familiarAnchor = "We often use abstract professional language to signal our expertise and competence.",
                    cognitiveTension = "Abstract jargon forces their brains to burn energy just translating the words.",
                    visualReframe = "Anchor complex ideas inside everyday physical metaphors to grant instant clarity.",
                    screenHeadline = "Concrete Metaphors Unlock Instant Understanding",
                    screenVisualElements = listOf(
                        "Drop the abstract jargon",
                        "Use physical anchors",
                        "Create cognitive fluency"
                    ),
                    narrationScript = "As professionals, we are trained to use sophisticated, abstract language. It's how we've always proven our competence and expertise in meetings. But here is the hidden trap we all fall into: abstract concepts force the listener's brain to work in overdrive. They are burning mental calories just trying to decode what we mean, leaving zero energy to actually agree with us. It's like handing someone a map written in a language they don't speak. What happens if we bypass that entirely? <break time='1.5s'/> By anchoring our complex ideas into simple, everyday physical metaphors, we make the idea feel instantly familiar before it's even fully explained."
                ),
                EpiphanySlide(
                    slideNumber = 5,
                    title = "The Tension Loop",
                    layoutType = "threshold-radar",
                    familiarAnchor = "We typically rush to the solution because we want to be helpful immediately.",
                    cognitiveTension = "Giving the answer before they feel the problem makes the solution seem irrelevant.",
                    visualReframe = "Hold the silence, let the curiosity gap build, then deliver the relief.",
                    screenHeadline = "Let Them Feel the Problem First",
                    screenVisualElements = listOf(
                        "Hold the silence",
                        "Build the curiosity gap",
                        "Deliver the relief"
                    ),
                    narrationScript = "Because we want to be helpful, our default mode is to rush straight to the punchline. We spot the fix and immediately hand it over. It's a generous instinct! But handing someone a solution before they've truly felt the weight of the problem is like giving them medicine when they don't think they're sick. They just push it away. The bottleneck is our own discomfort with silence and unresolved tension. Have you noticed how we tend to fill quiet moments with more talking? <break time='2.0s'/> If we simply hold the gap, the audience will actively lean in and pull the answer from us."
                ),
                EpiphanySlide(
                    slideNumber = 6,
                    title = "The Shared Reality",
                    layoutType = "action-roadmap",
                    familiarAnchor = "We often measure success by how flawlessly we delivered our own information.",
                    cognitiveTension = "Judging the broadcast instead of the reception leaves us wondering why nothing changes.",
                    visualReframe = "True success is measured by the effortless momentum we create in our listeners.",
                    screenHeadline = "Measure Alignment, Not Just Delivery",
                    screenVisualElements = listOf(
                        "Ask a collaborative question",
                        "Listen for shared relief",
                        "Move forward together"
                    ),
                    narrationScript = "We usually measure the success of a pitch by how flawlessly we delivered our own information. And it makes perfect sense—we worked hard on the material, so we want to hit every mark. But when we only judge our broadcast, we completely ignore the reception, leaving us wondering weeks later why nothing actually changed. The friction isn't the audience resisting; it's that we forgot to check if the conveyor belt actually connected our minds to theirs. Have you ever noticed the palpable relief in a room when everyone finally clicks onto the exact same wavelength? <break time='2.0s'/> For your very next conversation, simply ask one curious question to confirm their alignment, and step confidently into that shared reality together."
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

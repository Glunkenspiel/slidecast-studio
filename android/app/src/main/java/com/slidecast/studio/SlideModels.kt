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
            deckTitle = "The AI Conveyor Belt: Moving from Manual Craftwork to Autonomous Orchestration",
            slides = listOf(
                EpiphanySlide(
                    slideNumber = 1,
                    title = "The Meta-Hook",
                    layoutType = "title",
                    familiarAnchor = "Viewers assume polished executive videos require days of manual slide design, scriptwriting, and timeline editing.",
                    cognitiveTension = "Hand-assembling every deliverable treats human experts like manual laborers instead of decision-makers.",
                    visualReframe = "You are watching the output of an autonomous AI conveyor belt right now.",
                    screenHeadline = "Stop Hand-Building. Start Running the Belt.",
                    screenVisualElements = listOf(
                        "Zero manual slide layout",
                        "Zero timeline dragging",
                        "Built live on this pipeline"
                    ),
                    narrationScript = "Take a close look at the video you are watching right now. Normally, a five-minute presentation with custom visuals, structured pacing, and synchronized narration takes days of tedious assembly in slide decks and video editors. You write a draft, format boxes, record audio, and drag clips onto a timeline. That manual grind feels like real work, so we rarely question it. Here is the twist: nobody hand-built these slides, recorded this voice, or stitched this video together. A single theme was dropped onto an AI conveyor belt, and specialized digital stations built the entire presentation automatically. Today, let’s pull back the curtain on how this conveyor belt works—and how it changes your role forever."
                ),
                EpiphanySlide(
                    slideNumber = 2,
                    title = "The Trap of Digital Craftwork",
                    layoutType = "before-after-flip",
                    familiarAnchor = "Knowledge workers pride themselves on crafting every report, deck, and email from a blank page.",
                    cognitiveTension = "Spending eighty percent of your week on formatting and assembly starves you of time for actual strategic judgment.",
                    visualReframe = "19th-Century Artisan vs. Modern Industrial Line",
                    screenHeadline = "Escape the Digital Artisan Trap",
                    screenVisualElements = listOf(
                        "80% wasted on manual assembly",
                        "Blank pages bottleneck human insight",
                        "Flip: Automate assembly, keep judgment"
                    ),
                    narrationScript = "Most knowledge workers still operate like nineteenth-century artisans. Every time a new project lands on your desk, you open a blank screen and hand-carve the deliverable from scratch. Even if you use a chatbot to brainstorm a few bullet points, you still spend eighty percent of your energy copying, pasting, formatting, and stitching pieces together. That feels productive because your hands stay busy, yet it is a massive hidden bottleneck. When you spend all day assembling raw materials, you have zero bandwidth left for high-level strategy. The moment you separate thinking from assembly, everything flips. Humans shouldn't be hammering bolts; humans should decide what the factory builds."
                ),
                EpiphanySlide(
                    slideNumber = 3,
                    title = "What a Conveyor Belt Actually Is",
                    layoutType = "conductor-network",
                    familiarAnchor = "People treat AI like a single chat window where they beg one assistant to do everything at once.",
                    cognitiveTension = "Monolithic prompts break down on complex workflows, forcing humans back into manual glue work between tools.",
                    visualReframe = "Single Chatbot vs. Deterministic Multi-Station Pipeline",
                    screenHeadline = "One Prompt. Four Autonomous Stations.",
                    screenVisualElements = listOf(
                        "Station 1: Structured Storyboard",
                        "Station 2: Visual & Voice Synthesis",
                        "Station 3: Automated Video Assembly"
                    ),
                    narrationScript = "When most people hear AI, they picture a single chat box where you type a prompt and hope for magic. That approach collapses the moment a task requires multiple steps, forcing you right back into manual glue work. An AI conveyor belt works completely differently. Instead of one generalist bot, it connects specialized stations in a deterministic pipeline. For this exact video, Station One converted raw ideas into a strict data schema. Station Two rendered high-contrast visuals and synthesized natural narration. Station Three measured the audio length and welded the final video together automatically. Data flows smoothly from station to station without a single copy-paste."
                ),
                EpiphanySlide(
                    slideNumber = 4,
                    title = "Decision Deferral on the Line",
                    layoutType = "threshold-radar",
                    familiarAnchor = "Managers and creators feel responsible for inspecting and approving every tiny detail of a deliverable.",
                    cognitiveTension = "Micro-managing low-risk formatting and pacing decisions slows execution to a crawl without improving quality.",
                    visualReframe = "Micromanaging Every Bolt vs. High-Leverage Quality Gates",
                    screenHeadline = "Defer Routine Rules. Guard the Gates.",
                    screenVisualElements = listOf(
                        "Defer: Pacing, layout, audio sync",
                        "Audit: Strategic framing and truth",
                        "Intervene only at quality gates"
                    ),
                    narrationScript = "You would never stand on a modern automotive assembly line inspecting every single screw by hand—you would halt the entire factory. Yet in office work, we micromanage every font size, transition timing, and routine approval. A conveyor belt runs on decision deferral. Low-risk, repeatable execution rules—like matching slide duration to voiceover pacing—are deferred entirely to the pipeline. Human attention is reserved strictly for high-leverage quality gates. Before this video rendered, a human reviewed the storyboard cards, sharpened the core metaphors, and clicked approve. You stop being a traffic cop waving every car through and become the air-traffic controller watching only for collisions."
                ),
                EpiphanySlide(
                    slideNumber = 5,
                    title = "From Assembler to Line Architect",
                    layoutType = "value-inversion",
                    familiarAnchor = "Career value has long been measured by how fast an individual can personally produce deliverables.",
                    cognitiveTension = "When automated pipelines produce finished work in minutes, raw execution speed drops to zero marginal value.",
                    visualReframe = "Factory Line Worker vs. Industrial Line Architect",
                    screenHeadline = "Your New Title: Line Architect",
                    screenVisualElements = listOf(
                        "Declining: Manual formatting & drafting",
                        "Rising: Schema & guardrail design",
                        "Design the system once, run forever"
                    ),
                    narrationScript = "As conveyor belts take over repetitive cognitive assembly, the value of human skills inverts overnight. Being the fastest slide builder or quickest copy-paster no longer gives you an edge when an automated pipeline finishes the job in seconds. What becomes priceless is system design. You shift from being a worker standing on the line to the industrial architect who designs the line itself. Your job is to define the structured schemas, set the ethical and quality guardrails, and spot edge cases before they scale. You design the conveyor belt once, refine its rules, and let it multiply your output indefinitely."
                ),
                EpiphanySlide(
                    slideNumber = 6,
                    title = "Your Next Move",
                    layoutType = "action-roadmap",
                    familiarAnchor = "Teams wait for massive enterprise software rollouts before changing how they handle daily work.",
                    cognitiveTension = "Waiting for permission leaves your team trapped in manual busywork while agile competitors automate.",
                    visualReframe = "Audit One Hand-Built Workflow This Week",
                    screenHeadline = "Build Your First Conveyor Belt",
                    screenVisualElements = listOf(
                        "1. Spot one repetitive hand-built task",
                        "2. Define strict inputs and guardrails",
                        "3. Automate assembly, keep the gate"
                    ),
                    narrationScript = "Remember: this entire five-minute briefing—from storyboard logic to visual layout and voice synthesis—came off an AI conveyor belt in minutes rather than days. Not because the technology is magic, but because the workflow was engineered to pass structured work forward without human friction. You do not need a massive corporate overhaul to start. Look at your calendar this week and pick one recurring deliverable you still build by hand—whether it is status reports, client briefs, or training decks. Map out the repeatable steps, defer the routine assembly to an automated pipeline, and keep your energy for the final quality gate. Which workflow on your desk will you put on the belt first?"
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

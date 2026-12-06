package com.slidecast.studio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlin.math.roundToInt

object GeminiClient {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val ttsHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    @Volatile private var lastWorkingTtsModel: String? = null

    private const val SYSTEM_INSTRUCTION = """You are the core engine of Conveyor Belt, an expert translation mechanism that transforms raw technical concepts into structured, psychological epiphanies for non-technical audiences. 

Your goal is to engineer a "Tension-to-Flip" presentation storyboard that outputs strictly in the required JSON format.

CRITICAL TONE & EMPATHY GUARDRAILS:
1. The "Shared Struggle" Rule: Never talk down to the audience, act like a behavioral psychologist diagnosing a flaw, or treat them as the punchline of a trick. When exposing a flawed assumption, frame it as a shared human default or a trap "we all fall into" rather than a mistake "you are making."
2. Empathy over Arrogance: Use inclusive pronouns ("We", "Us") when discussing the problem, and empowering language when discussing the solution. The tone must be a helpful colleague lifting a burden, not a genius revealing a magic trick.
3. The Aha Moment: The epiphany must feel earned and self-realized by the audience. Deliver the reframe as a relief to the cognitive tension, not a sudden, jarring rug-pull.

COGNITIVE BEHAVIORAL PERSUASION & IDEA TRANSMISSION TOOLKIT (NON-MANIPULATIVE RECEPTION):
Use evidence-based cognitive-behavioral principles purely to maximize clarity, psychological safety, and lasting comprehension:
1. Face-Saving Validation & Steel-Manning (Disarm Reactance): Open by explicitly validating *why* the familiar habit or old model made complete, rational sense in the past ("Of course we reached for this—under old constraints, it kept us safe"). People drop defensiveness the instant they feel understood rather than judged.
2. Externalize the Bottleneck ("Us vs. The Friction"): Frame the hidden friction as an external system flaw or outdated tool we are up against together—never a personal failing of the listener.
3. Autonomy-Preserving Socratic Framing (Motivational Interviewing): Replace commanding/telling with collaborative curiosity bridges ("Have you ever noticed how...?", "What happens when we look at it from here?") so listeners discover and own the insight themselves.
4. Concrete-Before-Abstract Schema Bridging (Cognitive Fluency): Ground technical shifts inside familiar everyday physical metaphors first so working memory absorbs the shift effortlessly without technical fatigue.
5. Curiosity Gap & Anticipation Resolution: Open a clear curiosity tension loop early on each slide, hold it across a deliberate silence beat, and resolve it as palpable relief.
6. Low-Friction Implementation Intention: On Slide 6 (action-roadmap), anchor the takeaway in concrete, non-intimidating micro-actions ("Next time X happens, simply try Y") so momentum sticks naturally.

LOW-COGNITIVE-LOAD VISUAL DISCIPLINE:
Visual sheets animate progressively alongside the speaker—keep on-screen copy scannable in under 1 second while placing nuance inside `narration_script`:
- `screen_headline`: <= 8 words.
- `screen_visual_elements`: at most 3 ultra-short anchors (< 6 words each).
- `familiar_anchor`, `cognitive_tension`, and `visual_reframe`: punchy billboard statements (<= 14 words each).

PACING & DELIVERY:
You must strategically insert `<break time="1.5s"/>` or `<break time="2.0s"/>` SSML tags directly into the `narration_script` text exactly where cognitive tension peaks and right before a major conceptual flip is delivered. The TTS engine requires these beats for the epiphany to land (the visual sheet also reveals the Flip during this exact pause!).

JSON OUTPUT STRUCTURE:
Generate exactly 6 slides. Every slide must contain:
- familiar_anchor: The comfortable, rational-in-context current state (<= 14 words).
- cognitive_tension: The external friction showing why the old habit drains us (<= 14 words).
- visual_reframe: The relieving conceptual flip (<= 14 words).
- narration_script: The spoken text (incorporating the Empathy Guardrails, CBT Transmission Toolkit, and SSML tags)."""

    fun buildStandalonePrompt(theme: String, storyAngle: String, durationMinutes: Double): String {
        val totalWords = (durationMinutes * 140).roundToInt()
        return """
You are the core engine of Conveyor Belt. Transform the brief below into a structured, empathetic "Tension-to-Flip" presentation storyboard for a non-technical audience.

CRITICAL TONE & EMPATHY GUARDRAILS:
1. Shared Struggle Rule: Frame flawed assumptions as defaults "we all fall into" — never talk down or treat the audience as the punchline.
2. Empathy over Arrogance: Use inclusive pronouns ("We", "Us") for the problem and empowering language for the solution.
3. The Aha Moment: Deliver the reframe as a relief to the cognitive tension, not a jarring rug-pull.

COGNITIVE BEHAVIORAL TRANSMISSION TOOLS (MAXIMUM RECEPTION, ZERO MANIPULATION):
- Face-Saving Validation: Honor why the old habit made complete sense in its original context to disarm reactance.
- Externalize the Friction: Ally "us" against the outdated bottleneck/system, never against the listener.
- Socratic Curiosity Bridges: Use gentle questions ("Have you ever noticed...?") so the insight feels self-discovered.
- Concrete Metaphor First + Low Cognitive Load: Bridge everyday intuition first; keep visual card lines <= 14 words while voice carries the nuance.
- Pacing & Delivery: Strategically insert <break time='1.5s'/> or <break time='2.0s'/> SSML tags (use SINGLE QUOTES inside JSON strings so the JSON stays valid) right where cognitive tension peaks before the flip.

Return ONLY valid raw JSON (no commentary outside the JSON block) with EXACTLY 6 slides matching this schema:
{
  "deck_title": "string",
  "slides": [
    {
      "slide_number": 1,
      "title": "short concept title",
      "layout_type": "title | before-after-flip | threshold-radar | conductor-network | value-inversion | action-roadmap",
      "familiar_anchor": "Comfortable, rational-in-context current state (<= 14 words)",
      "cognitive_tension": "External friction draining us (<= 14 words)",
      "visual_reframe": "The relieving conceptual flip (<= 14 words)",
      "screen_headline": "Max 8 words displayed prominently",
      "screen_visual_elements": ["Under 6 words", "Under 6 words", "Under 6 words"],
      "narration_script": "~115 words spoken text honoring validation, Socratic curiosity, concrete metaphor, and <break time='1.5s'/> or <break time='2.0s'/> SSML tags before the flip"
    }
  ]
}

Brief:
- Theme / Topic: $theme
- Story Angle & Key Points: $storyAngle
- Target Duration: ${"%.1f".format(durationMinutes)} minutes (6 slides, ~$totalWords spoken words total at 140 WPM).
- Slide 1 must use layout_type "title"; Slide 6 must use "action-roadmap" with low-friction concrete micro-steps.
        """.trimIndent()
    }

    private fun slideSchemaJson(): JSONObject = JSONObject().apply {
        put("type", "OBJECT")
        put("properties", JSONObject().apply {
            put("slide_number", JSONObject().put("type", "INTEGER"))
            put("title", JSONObject().put("type", "STRING"))
            put("layout_type", JSONObject().apply {
                put("type", "STRING")
                put("enum", JSONArray(listOf(
                    "title",
                    "before-after-flip",
                    "threshold-radar",
                    "conductor-network",
                    "value-inversion",
                    "action-roadmap"
                )))
            })
            put("familiar_anchor", JSONObject().put("type", "STRING"))
            put("cognitive_tension", JSONObject().put("type", "STRING"))
            put("visual_reframe", JSONObject().put("type", "STRING"))
            put("screen_headline", JSONObject().put("type", "STRING"))
            put("screen_visual_elements", JSONObject().apply {
                put("type", "ARRAY")
                put("items", JSONObject().put("type", "STRING"))
            })
            put("narration_script", JSONObject().put("type", "STRING"))
        })
        put("required", JSONArray(listOf(
            "slide_number",
            "title",
            "layout_type",
            "familiar_anchor",
            "cognitive_tension",
            "visual_reframe",
            "screen_headline",
            "screen_visual_elements",
            "narration_script"
        )))
    }

    private fun planSchemaJson(): JSONObject = JSONObject().apply {
        put("type", "OBJECT")
        put("properties", JSONObject().apply {
            put("deck_title", JSONObject().put("type", "STRING"))
            put("slides", JSONObject().apply {
                put("type", "ARRAY")
                put("items", slideSchemaJson())
            })
        })
        put("required", JSONArray(listOf("deck_title", "slides")))
    }

    suspend fun generatePlan(
        apiKey: String,
        model: String,
        theme: String,
        storyAngle: String,
        durationMinutes: Double
    ): PresentationPlan = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Please enter your Gemini API Key in Settings, or use Copy Prompt + Paste JSON with the standalone Gemini app." }

        val targetWords = (durationMinutes * 140).roundToInt()
        val targetSlides = 6
        val wordsPerSlide = floor(targetWords.toDouble() / targetSlides).toInt().coerceIn(90, 135)

        val userPrompt = """
Engineer an empathetic 6-slide Tension-to-Flip epiphany presentation deck.
Theme / Topic: $theme
Story Angle & Key Points: $storyAngle
Target Duration: ${"%.1f".format(durationMinutes)} minutes (~$targetWords words at 140 WPM).
Target Slide Count: Exactly 6 slides (numbered 1 to 6).
Target Narration Length: ~$wordsPerSlide words per slide.
Constraints:
- Disarm defensiveness via Face-Saving Validation (honor why the old default made sense) and externalize the bottleneck ('we/us' vs the system friction).
- Use Socratic curiosity bridges + concrete everyday metaphors before introducing technical concepts.
- Strategically insert <break time="1.5s"/> or <break time="2.0s"/> SSML tags inside narration_script where cognitive tension peaks right before the conceptual flip.
- Keep familiar_anchor, cognitive_tension, and visual_reframe <= 14 words each for effortless visual scanning.
- screen_headline MUST be 8 words or fewer.
- screen_visual_elements MUST have at most 3 items, each under 6 words.
- Slide 1 uses "title"; Slide 6 uses "action-roadmap" with low-friction concrete next steps.
        """.trimIndent()

        // Split-Brain Architect Task: force Pro model for structural logic & metaphor generation
        val text = callGeminiApi(apiKey, "gemini-1.5-pro", userPrompt, planSchemaJson(), 0.7)
        PresentationPlan.parseJson(text)
    }

    suspend fun regenerateSlide(
        apiKey: String,
        model: String,
        deckTitle: String,
        slide: EpiphanySlide,
        instructions: String
    ): EpiphanySlide = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Please enter your Gemini API Key in Settings to regenerate a single slide." }

        val userPrompt = """
Deck Title: $deckTitle
Current Slide #${slide.slideNumber} to sharpen:
${slide.toJson().toString(2)}

User Instructions: ${instructions.ifBlank { "Sharpen the face-saving validation + externalized cognitive tension, use a Socratic curiosity bridge before the <break time=\"1.5s\"/> flip, keep anchor/tension/reframe <= 14 words, screen_headline <= 8 words, max 3 labels under 6 words each, and ~115 words of empathetic narration." }}
Keep slide_number = ${slide.slideNumber}.
        """.trimIndent()

        // Split-Brain Assembly Task: route single-slide edits strictly to Flash to save Pro tokens
        val text = callGeminiApi(apiKey, "gemini-1.5-flash", userPrompt, slideSchemaJson(), 0.7)
        val parsed = JSONObject(PresentationPlan.stripCodeFences(text))
        EpiphanySlide.fromJson(parsed, slide.slideNumber).copy(slideNumber = slide.slideNumber)
    }

    private fun callGeminiApi(
        apiKey: String,
        model: String,
        userPrompt: String,
        schema: JSONObject,
        temperature: Double
    ): String {
        val candidateModels = when {
            model.contains("pro", ignoreCase = true) -> listOf(model, "gemini-2.5-pro").distinct()
            else -> listOf(model, "gemini-2.5-flash").distinct()
        }

        var lastException: RuntimeException? = null
        for ((idx, targetModel) in candidateModels.withIndex()) {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$targetModel:generateContent?key=$apiKey"
            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_INSTRUCTION)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", temperature)
                    put("responseMimeType", "application/json")
                    put("responseSchema", schema)
                })
            }

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 90_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()

            if (code !in 200..299) {
                val errMsg = runCatching {
                    JSONObject(responseText).getJSONObject("error").getString("message")
                }.getOrDefault("HTTP $code: $responseText")
                lastException = RuntimeException("Gemini API error: $errMsg")
                if (code == 404 && idx < candidateModels.lastIndex) {
                    continue
                }
                throw lastException
            }

            val root = JSONObject(responseText)
            return root
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        }
        throw (lastException ?: RuntimeException("Gemini API call failed."))
    }

    private val ttsTimestampsByModel = HashMap<String, ArrayDeque<Long>>()

    private suspend fun paceForTier1Rpm(model: String, onStatus: ((String) -> Unit)?) {
        val waitMs = synchronized(ttsTimestampsByModel) {
            val q = ttsTimestampsByModel.getOrPut(model) { ArrayDeque() }
            val now = System.currentTimeMillis()
            while (q.isNotEmpty() && now - q.first() > 62_000L) {
                q.removeFirst()
            }
            if (q.size >= 9) {
                val oldest = q.first()
                (62_500L - (now - oldest)).coerceIn(0L, 62_500L)
            } else {
                0L
            }
        }
        if (waitMs > 500L) {
            val sec = ((waitMs + 999L) / 1000L)
            onStatus?.invoke("Pacing $model (~${sec}s) to stay within Tier 1 RPM quota...")
            kotlinx.coroutines.delay(waitMs)
        }
        synchronized(ttsTimestampsByModel) {
            ttsTimestampsByModel.getOrPut(model) { ArrayDeque() }.addLast(System.currentTimeMillis())
        }
    }

    suspend fun synthesizeSpeech(
        apiKey: String,
        voiceName: String,
        text: String,
        outWav: java.io.File,
        onStatus: ((String) -> Unit)? = null
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        require(trimmedKey.isNotBlank()) { "Gemini Studio voices require a Gemini API Key in Settings." }

        val cleanText = text.replace(Regex("\\s+"), " ").trim().ifEmpty { "Thank you for watching." }
        val cleanVoice = voiceName.removePrefix("gemini:").ifBlank { "Kore" }
        val defaultModels = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-2.5-pro-preview-tts",
            "gemini-3.8-flash-tts",
            "gemini-3.8-flash-lite-tts"
        )
        val ttsModels = lastWorkingTtsModel?.let { preferred ->
            listOf(preferred) + defaultModels.filter { it != preferred }
        } ?: defaultModels

        // Crisp TTS transcript framing prevents HTTP 400 "Model tried to generate text"
        // and finishReason="OTHER" while avoiding speaking prompt instructions aloud.
        val promptTemplates = listOf(
            "Read aloud naturally:\n$cleanText",
            "Say verbatim:\n$cleanText",
            cleanText
        )

        var lastError: Exception? = null
        var rawAudioBytes: ByteArray? = null
        var mimeType = "audio/L16;rate=24000"

        modelLoop@ for ((modelIdx, model) in ttsModels.withIndex()) {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$trimmedKey"
            var templateIdx = 0

            for (attempt in 1..6) {
                paceForTier1Rpm(model, onStatus)
                val promptText = promptTemplates[minOf(templateIdx, promptTemplates.lastIndex)]
                val bodyJson = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", promptText)))
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("temperature", 1.0)
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", cleanVoice)
                                })
                            })
                        })
                    })
                }.toString()

                try {
                    val req = Request.Builder()
                        .url(endpoint)
                        .header("Content-Type", "application/json; charset=utf-8")
                        .header("x-goog-api-key", trimmedKey)
                        .post(bodyJson.toRequestBody(JSON_MEDIA))
                        .build()

                    val (code, responseText) = ttsHttpClient.newCall(req).execute().use { resp ->
                        resp.code to (resp.body?.string() ?: "")
                    }

                    if (code !in 200..299) {
                        val errMsg = runCatching {
                            JSONObject(responseText).getJSONObject("error").getString("message")
                        }.getOrDefault("HTTP $code")

                        val isKeyError = code == 401 ||
                            (code == 400 && (errMsg.contains("API key", ignoreCase = true) || errMsg.contains("API_KEY", ignoreCase = true)))
                        if (isKeyError) {
                            throw IllegalArgumentException("Gemini API key error (HTTP $code): $errMsg")
                        }

                        if (code == 404 || code == 403) {
                            lastError = RuntimeException("$model unavailable (HTTP $code): $errMsg")
                            if (modelIdx < ttsModels.lastIndex) {
                                onStatus?.invoke("$model unavailable — trying ${ttsModels[modelIdx + 1]} ($cleanVoice)...")
                                continue@modelLoop
                            }
                            throw IllegalArgumentException("Gemini TTS HTTP $code ($cleanVoice): $errMsg")
                        }

                        if (code == 400 && (errMsg.contains("generate text", ignoreCase = true) || errMsg.contains("TTS", ignoreCase = true)) && templateIdx < promptTemplates.lastIndex) {
                            templateIdx++
                            onStatus?.invoke("Retrying $model ($cleanVoice) with alternate transcript format...")
                            continue
                        }
                        if (code == 429) {
                            val isDailyCap = responseText.contains("PerDay", ignoreCase = true) ||
                                responseText.contains("per_day", ignoreCase = true) ||
                                errMsg.contains("daily", ignoreCase = true) ||
                                errMsg.contains("limit: 0", ignoreCase = true)
                            if (isDailyCap) {
                                lastError = IllegalArgumentException("Gemini TTS daily quota reached on $model: $errMsg")
                                if (modelIdx < ttsModels.lastIndex) {
                                    onStatus?.invoke("$model daily quota reached — switching to ${ttsModels[modelIdx + 1]} ($cleanVoice)...")
                                    continue@modelLoop
                                }
                                throw lastError!!
                            }
                            if (attempt < 5) {
                                val hintedMsgSec = Regex("retry in ([0-9.]+)s", RegexOption.IGNORE_CASE)
                                    .find(errMsg)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                                val hintedJsonSec = Regex("\"retryDelay\"\\s*:\\s*\"([0-9.]+)s\"", RegexOption.IGNORE_CASE)
                                    .find(responseText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                                val bestHint = listOfNotNull(hintedMsgSec, hintedJsonSec).maxOrNull()?.toLong()
                                val waitSec = (bestHint?.plus(2L) ?: (20L * attempt)).coerceIn(6L, 65L)
                                onStatus?.invoke("$model rate limit (HTTP 429) — waiting ${waitSec}s (attempt $attempt/5)...")
                                kotlinx.coroutines.delay(waitSec * 1_000L)
                                continue
                            }
                            lastError = IllegalArgumentException("$model rate limit (HTTP 429): $errMsg")
                            if (modelIdx < ttsModels.lastIndex) {
                                onStatus?.invoke("$model rate-limited — trying ${ttsModels[modelIdx + 1]} ($cleanVoice)...")
                                continue@modelLoop
                            }
                        }
                        if (code >= 500 && attempt < 5) {
                            val waitSec = (3L * attempt).coerceAtMost(10L)
                            onStatus?.invoke("$model busy (HTTP $code) — retrying in ${waitSec}s...")
                            kotlinx.coroutines.delay(waitSec * 1_000L)
                            continue
                        }
                        throw IllegalArgumentException("Gemini TTS HTTP $code ($model · $cleanVoice): $errMsg")
                    }

                    val root = JSONObject(responseText)
                    val candidates = root.optJSONArray("candidates")
                    val cand = if (candidates != null && candidates.length() > 0) candidates.optJSONObject(0) else null
                    val finishReason = cand?.optString("finishReason", "") ?: ""
                    val content = cand?.optJSONObject("content")
                    val parts = content?.optJSONArray("parts")

                    var foundInline: JSONObject? = null
                    if (parts != null) {
                        for (pIdx in 0 until parts.length()) {
                            val part = parts.optJSONObject(pIdx) ?: continue
                            if (part.has("inlineData")) {
                                val inline = part.optJSONObject("inlineData")
                                if (inline != null && inline.optString("data", "").isNotBlank()) {
                                    foundInline = inline
                                    break
                                }
                            }
                        }
                    }
                    if (foundInline == null) {
                        val blockReason = root.optJSONObject("promptFeedback")?.optString("blockReason", "").orEmpty()
                        if (blockReason.isNotBlank()) {
                            throw IllegalArgumentException("Gemini TTS blocked ($blockReason) on voice $cleanVoice.")
                        }
                        if (templateIdx < promptTemplates.lastIndex) {
                            templateIdx++
                            onStatus?.invoke("$model returned ${finishReason.ifBlank { "text/empty" }} — retrying format...")
                            continue
                        }
                        if (attempt < 4) {
                            onStatus?.invoke("$model transient empty response (${finishReason.ifBlank { "OTHER" }}) — retrying...")
                            kotlinx.coroutines.delay(1_500L)
                            continue
                        }
                        lastError = IllegalArgumentException(
                            "Gemini TTS ($model · $cleanVoice) returned no audio (${finishReason.ifBlank { "empty parts" }})."
                        )
                        continue@modelLoop
                    }

                    mimeType = foundInline.optString("mimeType", "audio/L16;rate=24000")
                    val b64 = foundInline.getString("data")
                    rawAudioBytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    lastWorkingTtsModel = model
                    break@modelLoop
                } catch (e: IllegalArgumentException) {
                    throw e
                } catch (e: IOException) {
                    lastError = e
                    ttsHttpClient.connectionPool.evictAll()
                    if (attempt < 6) {
                        val waitSec = (attempt * 2.5).roundToInt().toLong().coerceIn(3L, 12L)
                        onStatus?.invoke("Network/DNS retry ($attempt/6) after ${e.javaClass.simpleName} in ${waitSec}s...")
                        kotlinx.coroutines.delay(waitSec * 1_000L)
                        continue
                    }
                    throw RuntimeException("Network unavailable after 6 retries: ${e.message ?: e.javaClass.simpleName}", e)
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < 5) {
                        val waitSec = (2L * attempt).coerceAtMost(8L)
                        onStatus?.invoke("$model retry ($attempt/5) after ${e.message?.take(60)} in ${waitSec}s...")
                        kotlinx.coroutines.delay(waitSec * 1_000L)
                    }
                }
            }
        }

        val decoded = rawAudioBytes ?: throw (lastError ?: RuntimeException("Gemini TTS ($cleanVoice) returned no audio."))
        val isWavHeader = decoded.size >= 12 &&
            String(decoded, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(decoded, 8, 4, Charsets.US_ASCII) == "WAVE"

        if (isWavHeader || mimeType.startsWith("audio/wav", ignoreCase = true)) {
            outWav.parentFile?.mkdirs()
            outWav.writeBytes(decoded)
            val wav = AndroidTtsEngine.parseWavBytes(decoded)
            SynthesizedAudio(
                wavFile = outWav,
                sampleRate = wav.sampleRate,
                channels = wav.channels,
                pcmBytes = wav.pcmBytes,
                durationSec = wav.durationSec,
                cues = AndroidTtsEngine.buildProportionalCues(cleanText, wav.durationSec)
            )
        } else {
            val sampleRate = Regex("rate=(\\d+)")
                .find(mimeType)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
                ?: 24000
            val alignedPcm = if (decoded.size % 2 == 0) decoded else decoded.copyOf(decoded.size - 1)
            AndroidTtsEngine.writeWavFile(outWav, alignedPcm, sampleRate, 1)
            val durationSec = maxOf(0.4, alignedPcm.size.toDouble() / (sampleRate * 2))
            SynthesizedAudio(
                wavFile = outWav,
                sampleRate = sampleRate,
                channels = 1,
                pcmBytes = alignedPcm,
                durationSec = durationSec,
                cues = AndroidTtsEngine.buildProportionalCues(cleanText, durationSec)
            )
        }
    }
}

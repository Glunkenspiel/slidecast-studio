package com.slidecast.studio

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SynthesizedAudio(
    val wavFile: File,
    val sampleRate: Int,
    val channels: Int,
    val pcmBytes: ByteArray,
    val durationSec: Double,
    val cues: List<CaptionCue>,
    val breakOffsetsSec: List<Pair<Double, Double>> = emptyList()
)

class AndroidTtsEngine(context: Context) {

    companion object {
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"

        val GEMINI_VOICES = listOf(
            "gemini:Kore" to "Gemini Studio AI — Kore (Warm & Articulate)",
            "gemini:Charon" to "Gemini Studio AI — Charon (Deep Executive)",
            "gemini:Fenrir" to "Gemini Studio AI — Fenrir (Dynamic Storyteller)",
            "gemini:Aoede" to "Gemini Studio AI — Aoede (Expressive Natural)",
            "gemini:Puck" to "Gemini Studio AI — Puck (Crisp & Modern)",
            "gemini:Orus" to "Gemini Studio AI — Orus (Calm Baritone)"
        )

        private val SSML_BREAK_REGEX = Regex(
            """<break\s+time=["']\s*([0-9]+(?:\.[0-9]+)?)\s*(ms|s)?\s*["']\s*/?>""",
            RegexOption.IGNORE_CASE
        )

        fun stripSsmlTags(raw: String): String {
            return raw.replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifEmpty { "Thank you for watching." }
        }

        fun splitSsmlBeats(raw: String): List<Pair<String, Double>> {
            val matches = SSML_BREAK_REGEX.findAll(raw).toList()
            if (matches.isEmpty()) {
                return listOf(stripSsmlTags(raw) to 0.0)
            }
            val segments = mutableListOf<Pair<String, Double>>()
            var pos = 0
            for (m in matches) {
                val chunk = if (pos < m.range.first) stripSsmlTags(raw.substring(pos, m.range.first)) else ""
                val num = m.groupValues[1].toDoubleOrNull() ?: 1.5
                val unit = m.groupValues[2].lowercase()
                val pauseSec = (if (unit == "ms") num / 1000.0 else num).coerceIn(0.05, 6.0)
                if (chunk.isNotEmpty() && chunk != "Thank you for watching.") {
                    segments.add(chunk to pauseSec)
                } else if (segments.isNotEmpty()) {
                    val last = segments.last()
                    segments[segments.lastIndex] = last.first to minOf(6.0, last.second + pauseSec)
                }
                pos = m.range.last + 1
            }
            if (pos < raw.length) {
                val tail = stripSsmlTags(raw.substring(pos))
                if (tail.isNotEmpty() && tail != "Thank you for watching.") {
                    segments.add(tail to 0.0)
                }
            }
            return segments.ifEmpty { listOf(stripSsmlTags(raw) to 0.0) }
        }

        suspend fun synthesizeWithBreakBeats(
            rawText: String,
            outWav: File,
            synthesizeSegment: suspend (segmentText: String, segWav: File) -> SynthesizedAudio
        ): SynthesizedAudio {
            val segments = splitSsmlBeats(rawText)
            if (segments.size == 1 && segments[0].second <= 0.0) {
                return synthesizeSegment(segments[0].first, outWav)
            }

            val segResults = mutableListOf<Pair<SynthesizedAudio, Double>>()
            val tempFiles = mutableListOf<File>()
            try {
                for ((idx, pair) in segments.withIndex()) {
                    val segFile = File(outWav.parentFile, "${outWav.nameWithoutExtension}_seg_$idx.wav")
                    tempFiles.add(segFile)
                    val res = synthesizeSegment(pair.first, segFile)
                    segResults.add(res to pair.second)
                }

                val targetRate = segResults.first().first.sampleRate
                val targetCh = segResults.first().first.channels
                val combinedPcm = java.io.ByteArrayOutputStream()
                val cues = mutableListOf<CaptionCue>()
                val breakOffsets = mutableListOf<Pair<Double, Double>>()
                var cursorSec = 0.0

                for ((res, pauseSec) in segResults) {
                    val aligned = if (res.sampleRate == targetRate && res.channels == targetCh) {
                        res.pcmBytes
                    } else {
                        resamplePcm(res.pcmBytes, res.sampleRate, res.channels, targetRate, targetCh)
                    }
                    combinedPcm.write(aligned)
                    val segDur = aligned.size.toDouble() / maxOf(1, targetRate * targetCh * 2)
                    cues.addAll(buildProportionalCues(res.cues.joinToString(" ") { it.text }.ifEmpty { " " }, segDur)
                        .map { CaptionCue(cursorSec + it.startSec, cursorSec + it.endSec, it.text) })
                    cursorSec += segDur

                    if (pauseSec > 0.02) {
                        val silenceBytes = ((pauseSec * targetRate).toInt() * targetCh * 2).coerceAtLeast(0)
                        combinedPcm.write(ByteArray(silenceBytes))
                        breakOffsets.add(cursorSec to (cursorSec + pauseSec))
                        cursorSec += pauseSec
                    }
                }

                val finalPcm = combinedPcm.toByteArray()
                writeWavFile(outWav, finalPcm, targetRate, targetCh)
                val totalDur = maxOf(0.4, finalPcm.size.toDouble() / maxOf(1, targetRate * targetCh * 2))
                return SynthesizedAudio(
                    wavFile = outWav,
                    sampleRate = targetRate,
                    channels = targetCh,
                    pcmBytes = finalPcm,
                    durationSec = totalDur,
                    cues = cues,
                    breakOffsetsSec = breakOffsets
                )
            } finally {
                tempFiles.forEach { it.delete() }
            }
        }

        /**
         * Synthesizes the entire slide in ONE single TTS request (used for strict-RPM engines like
         * Gemini Studio TTS Tier 1) and locates the best natural pause valley near the <break> ratio
         * so the Flip animation & Aha sound cue stay tightly synced with only half the API calls.
         */
        suspend fun synthesizeSinglePassWithPauseDetection(
            rawText: String,
            outWav: File,
            synthesizeWhole: suspend (combinedText: String, wavFile: File) -> SynthesizedAudio
        ): SynthesizedAudio {
            val segments = splitSsmlBeats(rawText)
            if (segments.size <= 1) {
                return synthesizeWhole(segments.firstOrNull()?.first ?: stripSsmlTags(rawText), outWav)
            }
            val firstChars = segments[0].first.length.toDouble()
            val totalChars = segments.sumOf { it.first.length }.toDouble().coerceAtLeast(1.0)
            val expectedRatio = (firstChars / totalChars).coerceIn(0.22, 0.78)
            val promptText = segments.joinToString(" ... ") { it.first }
            val res = synthesizeWhole(promptText, outWav)
            val pauseWindow = locateQuietPauseNearRatio(
                pcm = res.pcmBytes,
                sampleRate = res.sampleRate,
                channels = res.channels,
                expectedRatio = expectedRatio,
                durationSec = res.durationSec
            )
            return res.copy(
                cues = buildProportionalCues(stripSsmlTags(rawText), res.durationSec),
                breakOffsetsSec = listOf(pauseWindow)
            )
        }

        fun locateQuietPauseNearRatio(
            pcm: ByteArray,
            sampleRate: Int,
            channels: Int,
            expectedRatio: Double,
            durationSec: Double
        ): Pair<Double, Double> {
            val safeRate = maxOf(8000, sampleRate)
            val safeCh = maxOf(1, channels)
            val frameBytes = safeCh * 2
            val totalFrames = pcm.size / frameBytes
            val fallbackStart = (durationSec * expectedRatio).coerceIn(0.4, maxOf(0.5, durationSec - 0.5))
            if (totalFrames < safeRate / 2) return fallbackStart to (fallbackStart + 0.6)

            val winFrames = maxOf(1, (safeRate * 0.05).toInt())
            val numBins = totalFrames / winFrames
            if (numBins < 6) return fallbackStart to (fallbackStart + 0.6)

            val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            val rms = DoubleArray(numBins)
            for (b in 0 until numBins) {
                var acc = 0.0
                val f0 = b * winFrames
                for (f in 0 until winFrames) {
                    val byteOff = (f0 + f) * frameBytes
                    val s = bb.getShort(byteOff).toDouble() / 32768.0
                    acc += s * s
                }
                rms[b] = kotlin.math.sqrt(acc / winFrames)
            }

            val sorted = rms.sortedArray()
            val medianSpeech = sorted[(sorted.size * 0.65).toInt().coerceIn(0, sorted.size - 1)].coerceAtLeast(0.005)
            val targetBin = (expectedRatio * numBins).toInt().coerceIn(2, numBins - 3)
            val searchRadius = maxOf(4, (1.8 / 0.05).toInt())
            val lo = (targetBin - searchRadius).coerceIn(1, numBins - 2)
            val hi = (targetBin + searchRadius).coerceIn(lo, numBins - 2)

            var bestBin = targetBin
            var bestScore = Double.POSITIVE_INFINITY
            for (b in lo..hi) {
                val valley = (rms[b - 1] + rms[b] + rms[b + 1]) / (3.0 * medianSpeech)
                val distPen = kotlin.math.abs(b - targetBin).toDouble() / searchRadius * 0.35
                val score = valley + distPen
                if (score < bestScore) {
                    bestScore = score
                    bestBin = b
                }
            }
            val startSec = (bestBin * 0.05).coerceIn(0.4, maxOf(0.5, durationSec - 0.4))
            return startSec to (startSec + 0.8)
        }

        private fun resamplePcm(pcm: ByteArray, srcRate: Int, srcCh: Int, dstRate: Int, dstCh: Int): ByteArray {
            val sRate = if (srcRate > 0) srcRate else 24000
            val sCh = if (srcCh >= 2) 2 else 1
            val sFrames = pcm.size / (sCh * 2)
            if (sFrames <= 0) return ByteArray(0)
            val dFrames = maxOf(1, ((sFrames.toLong() * dstRate) / sRate).toInt())
            val srcBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            val dst = ByteArray(dFrames * dstCh * 2)
            val dstBuf = ByteBuffer.wrap(dst).order(ByteOrder.LITTLE_ENDIAN)
            val ratio = sRate.toDouble() / dstRate.toDouble()
            for (i in 0 until dFrames) {
                val pos = i * ratio
                val i0 = pos.toInt().coerceIn(0, sFrames - 1)
                val i1 = (i0 + 1).coerceIn(0, sFrames - 1)
                val frac = pos - i0
                val l0 = srcBuf.getShort(i0 * sCh * 2).toInt()
                val l1 = srcBuf.getShort(i1 * sCh * 2).toInt()
                val l = (l0 + (l1 - l0) * frac).toInt().coerceIn(-32768, 32767).toShort()
                dstBuf.putShort(l)
                if (dstCh >= 2) {
                    val r0 = if (sCh >= 2) srcBuf.getShort(i0 * 4 + 2).toInt() else l0
                    val r1 = if (sCh >= 2) srcBuf.getShort(i1 * 4 + 2).toInt() else l1
                    val r = (r0 + (r1 - r0) * frac).toInt().coerceIn(-32768, 32767).toShort()
                    dstBuf.putShort(r)
                }
            }
            return dst
        }

        fun buildProportionalCues(text: String, durationSec: Double): List<CaptionCue> {
            val clean = stripSsmlTags(text)
            val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.isEmpty()) return emptyList()
            val chunks = words.chunked(8).map { it.joinToString(" ") }
            val totalChars = chunks.sumOf { it.length }.coerceAtLeast(1)
            val cues = mutableListOf<CaptionCue>()
            var cursor = 0.0
            for (chunk in chunks) {
                val span = (chunk.length.toDouble() / totalChars) * durationSec
                cues.add(CaptionCue(cursor, cursor + span, chunk))
                cursor += span
            }
            return cues
        }

        fun parseWavBytes(bytes: ByteArray): WavData {
            if (bytes.size < 44) {
                throw RuntimeException("Generated WAV data is too small (${bytes.size} bytes).")
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 12
            var sampleRate = 24000
            var channels = 1
            var bitsPerSample = 16
            var pcmStart = 44
            var pcmLength = bytes.size - 44

            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = buf.getInt(offset + 4)
                if (chunkId == "fmt " && offset + 24 <= bytes.size) {
                    channels = buf.getShort(offset + 10).toInt()
                    sampleRate = buf.getInt(offset + 12)
                    bitsPerSample = buf.getShort(offset + 22).toInt()
                } else if (chunkId == "data") {
                    pcmStart = offset + 8
                    pcmLength = minOf(maxOf(0, chunkSize), bytes.size - pcmStart)
                    break
                }
                if (chunkSize < 0) break
                offset += 8 + chunkSize + (chunkSize and 1)
            }

            val pcm = bytes.copyOfRange(pcmStart, pcmStart + pcmLength)
            val bytesPerSec = sampleRate * channels * (bitsPerSample / 8)
            val duration = if (bytesPerSec > 0) pcm.size.toDouble() / bytesPerSec else 1.0
            return WavData(sampleRate, channels, pcm, maxOf(0.4, duration))
        }

        fun writeWavFile(outFile: File, pcmBytes: ByteArray, sampleRate: Int, channels: Int) {
            outFile.parentFile?.mkdirs()
            val byteRate = sampleRate * channels * 2
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + pcmBytes.size)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort((channels * 2).toShort())
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmBytes.size)
            }
            FileOutputStream(outFile).use { fos ->
                fos.write(header.array())
                fos.write(pcmBytes)
            }
        }
    }

    data class WavData(
        val sampleRate: Int,
        val channels: Int,
        val pcmBytes: ByteArray,
        val durationSec: Double
    )

    private val appContext = context.applicationContext
    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val tts: TextToSpeech

    init {
        val preferredEngine = if (isGoogleTtsInstalled(appContext)) GOOGLE_TTS_PACKAGE else null
        tts = TextToSpeech(
            appContext,
            { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts.language = Locale.US
                    tts.setSpeechRate(0.97f)
                    tts.setPitch(1.0f)
                    ready.complete(true)
                } else {
                    ready.complete(false)
                }
            },
            preferredEngine
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                utteranceId?.let { pending.remove(it)?.complete(Unit) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                utteranceId?.let {
                    pending.remove(it)?.completeExceptionally(RuntimeException("TTS synthesis failed"))
                }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                utteranceId?.let {
                    pending.remove(it)?.completeExceptionally(RuntimeException("TTS error code $errorCode"))
                }
            }
        })
    }

    private fun isGoogleTtsInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(GOOGLE_TTS_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun rankedEnglishVoices(): List<Voice> {
        val raw = tts.voices?.filter { v ->
            v.locale.language.equals("en", ignoreCase = true) &&
                v.locale.country.uppercase() in setOf("US", "GB", "AU", "")
        }.orEmpty()

        // Drop robotic legacy "*-language" aliases when real neural/wavenet voices exist
        val modern = raw.filterNot { it.name.endsWith("-language", ignoreCase = true) }.ifEmpty { raw }

        return modern.sortedWith(
            compareByDescending<Voice> { it.locale.country.equals("US", ignoreCase = true) }
                .thenByDescending { it.isNetworkConnectionRequired } // Google HD WaveNet *-network voices first!
                .thenByDescending { it.quality }
                .thenBy { it.name }
        )
    }

    private fun friendlyVoiceLabel(v: Voice, index: Int): String {
        val country = v.locale.country.uppercase().ifBlank { "EN" }
        val tier = if (v.isNetworkConnectionRequired) "Google HD WaveNet" else "Device Neural"
        val shortCode = v.name
            .removePrefix("en-us-x-")
            .removePrefix("en-gb-x-")
            .removePrefix("en-au-x-")
            .removeSuffix("-network")
            .removeSuffix("-local")
            .uppercase()
        return "$tier ($country) #${index + 1} · $shortCode"
    }

    suspend fun listVoicesJson(hasApiKey: Boolean): JSONObject {
        val ok = ready.await()
        val arr = JSONArray()

        // 1. Free Microsoft Edge Neural voices (native Kotlin WebSocket, zero API key!)
        for ((id, label) in EdgeTtsClient.EDGE_VOICES) {
            arr.put(JSONObject().apply {
                put("id", id)
                put("engine", "edge")
                put("label", "★ $label")
            })
        }

        // 2. Gemini Studio AI Neural voices (uses GEMINI_API_KEY)
        for ((id, label) in GEMINI_VOICES) {
            arr.put(JSONObject().apply {
                put("id", id)
                put("engine", "gemini")
                put("label", "✦ $label")
            })
        }

        var bestAndroidVoiceId = "default"
        if (ok) {
            val ranked = rankedEnglishVoices().take(16)
            if (ranked.isNotEmpty()) {
                bestAndroidVoiceId = ranked.first().name
            }
            for ((idx, v) in ranked.withIndex()) {
                arr.put(JSONObject().apply {
                    put("id", v.name)
                    put("engine", "google")
                    put("label", friendlyVoiceLabel(v, idx))
                })
            }
        }

        arr.put(JSONObject().apply {
            put("id", "default")
            put("engine", "google")
            put("label", "System Default Voice")
        })

        // Default to free Edge Neural Christopher (zero rate limit, unlimited HD)
        val recommended = "edge:en-US-ChristopherNeural"
        return JSONObject().apply {
            put("voices", arr)
            put("recommended", recommended)
            put("recommended_engine", "edge")
        }
    }

    suspend fun synthesizeSlide(
        text: String,
        voiceId: String,
        outWav: File
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        check(ready.await()) { "Android Text-to-Speech engine failed to initialize on this device." }

        val ranked = rankedEnglishVoices()
        val explicitRequested = voiceId.isNotBlank() && voiceId != "default"
        val requestedVoice = when {
            explicitRequested -> tts.voices?.firstOrNull { it.name == voiceId }
                ?: ranked.firstOrNull()
            else -> ranked.firstOrNull()
        }

        val cleaned = normalizeForSpeech(text)
        outWav.parentFile?.mkdirs()

        val primaryAttempt = runCatching {
            synthesizeWithVoice(cleaned, requestedVoice, outWav)
        }
        val wav = if (explicitRequested && requestedVoice != null && requestedVoice.name == voiceId) {
            primaryAttempt.getOrElse { err ->
                throw RuntimeException(
                    "Selected Google/Android voice '${requestedVoice.name}' failed (${err.message ?: "unavailable"})."
                )
            }
        } else {
            primaryAttempt.getOrElse {
                val offlineFallback = ranked.firstOrNull { !it.isNetworkConnectionRequired }
                synthesizeWithVoice(cleaned, offlineFallback, outWav)
            }
        }

        val cues = buildProportionalCues(text.replace(Regex("\\s+"), " ").trim(), wav.durationSec)
        SynthesizedAudio(
            wavFile = outWav,
            sampleRate = wav.sampleRate,
            channels = wav.channels,
            pcmBytes = wav.pcmBytes,
            durationSec = wav.durationSec,
            cues = cues
        )
    }

    private suspend fun synthesizeWithVoice(
        cleanedText: String,
        voice: Voice?,
        outWav: File
    ): WavData {
        if (voice != null) {
            tts.voice = voice
        } else {
            tts.language = Locale.US
        }
        tts.setSpeechRate(0.97f)

        val utteranceId = "utt_${UUID.randomUUID()}"
        val deferred = CompletableDeferred<Unit>()
        pending[utteranceId] = deferred

        val params = Bundle()
        val res = tts.synthesizeToFile(cleanedText, params, outWav, utteranceId)
        if (res != TextToSpeech.SUCCESS) {
            pending.remove(utteranceId)
            throw RuntimeException("Android TTS synthesizeToFile returned error $res")
        }

        withTimeoutOrNull(45_000) { deferred.await() }
            ?: run {
                pending.remove(utteranceId)
                throw RuntimeException("TTS synthesis timed out")
            }

        return parseWavBytes(outWav.readBytes())
    }

    private fun normalizeForSpeech(raw: String): String {
        return raw
            .replace("—", ", ")
            .replace("–", ", ")
            .replace("’", "'")
            .replace("“", "\"")
            .replace("”", "\"")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifEmpty { "Thank you for watching." }
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }
}

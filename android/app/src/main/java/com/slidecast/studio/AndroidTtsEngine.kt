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
    val cues: List<CaptionCue>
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

        fun buildProportionalCues(text: String, durationSec: Double): List<CaptionCue> {
            val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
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
                put("label", "★ $label")
            })
        }

        // 2. Gemini Studio AI Neural voices (uses GEMINI_API_KEY)
        for ((id, label) in GEMINI_VOICES) {
            arr.put(JSONObject().apply {
                put("id", id)
                put("label", if (hasApiKey) "✦ $label" else "✦ $label [Requires API Key]")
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
                    put("label", friendlyVoiceLabel(v, idx))
                })
            }
        }

        arr.put(JSONObject().apply {
            put("id", "default")
            put("label", "System Default Voice")
        })

        // Default to free Edge Neural Christopher (auto-falls back to free Google Neural if offline)
        val recommended = "edge:en-US-ChristopherNeural"
        return JSONObject().apply {
            put("voices", arr)
            put("recommended", recommended)
        }
    }

    suspend fun synthesizeSlide(
        text: String,
        voiceId: String,
        outWav: File
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        check(ready.await()) { "Android Text-to-Speech engine failed to initialize on this device." }

        val ranked = rankedEnglishVoices()
        val requestedVoice = when {
            voiceId.isNotBlank() && voiceId != "default" -> tts.voices?.firstOrNull { it.name == voiceId }
            else -> ranked.firstOrNull()
        }

        val cleaned = normalizeForSpeech(text)
        outWav.parentFile?.mkdirs()

        // Try requested voice first (e.g. Google HD WaveNet *-network); if offline/timeout, auto-fallback to best local voice
        val primaryAttempt = runCatching {
            synthesizeWithVoice(cleaned, requestedVoice, outWav)
        }
        val wav = primaryAttempt.getOrElse {
            val offlineFallback = ranked.firstOrNull { !it.isNetworkConnectionRequired }
            synthesizeWithVoice(cleaned, offlineFallback, outWav)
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

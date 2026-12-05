package com.slidecast.studio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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

    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val tts: TextToSpeech

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.US
                ready.complete(true)
            } else {
                ready.complete(false)
            }
        }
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

    suspend fun listVoicesJson(): JSONArray {
        val ok = ready.await()
        val arr = JSONArray()
        arr.put(JSONObject().apply {
            put("id", "default")
            put("label", "System Default Neural Voice")
        })
        if (!ok) return arr

        val voices = tts.voices
            ?.filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
            ?.sortedBy { it.name }
            ?.take(20)
            ?: emptyList()

        for (v in voices) {
            val region = v.locale.country.ifBlank { "EN" }
            arr.put(JSONObject().apply {
                put("id", v.name)
                put("label", "${v.locale.displayLanguage} ($region) — ${v.name}")
            })
        }
        return arr
    }

    suspend fun synthesizeSlide(
        text: String,
        voiceId: String,
        outWav: File
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        check(ready.await()) { "Android Text-to-Speech engine failed to initialize on this device." }

        if (voiceId.isNotBlank() && voiceId != "default") {
            val match = tts.voices?.firstOrNull { it.name == voiceId }
            if (match != null) {
                tts.voice = match
            }
        } else {
            tts.language = Locale.US
        }

        val cleaned = text.replace(Regex("\\s+"), " ").trim().ifEmpty { "Thank you for watching." }
        outWav.parentFile?.mkdirs()

        val utteranceId = "utt_${UUID.randomUUID()}"
        val deferred = CompletableDeferred<Unit>()
        pending[utteranceId] = deferred

        val params = Bundle()
        val res = tts.synthesizeToFile(cleaned, params, outWav, utteranceId)
        if (res != TextToSpeech.SUCCESS) {
            pending.remove(utteranceId)
            throw RuntimeException("Android TTS synthesizeToFile returned error $res")
        }

        deferred.await()
        val wav = parseWavFile(outWav)
        val cues = buildProportionalCues(cleaned, wav.durationSec)
        SynthesizedAudio(
            wavFile = outWav,
            sampleRate = wav.sampleRate,
            channels = wav.channels,
            pcmBytes = wav.pcmBytes,
            durationSec = wav.durationSec,
            cues = cues
        )
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    private data class WavData(
        val sampleRate: Int,
        val channels: Int,
        val pcmBytes: ByteArray,
        val durationSec: Double
    )

    private fun parseWavFile(file: File): WavData {
        val bytes = file.readBytes()
        if (bytes.size < 44) {
            throw RuntimeException("Generated WAV file is too small (${bytes.size} bytes).")
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var sampleRate = 22050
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
                pcmLength = minOf(chunkSize, bytes.size - pcmStart)
                break
            }
            offset += 8 + chunkSize + (chunkSize and 1)
        }

        val pcm = bytes.copyOfRange(pcmStart, pcmStart + pcmLength)
        val bytesPerSec = sampleRate * channels * (bitsPerSample / 8)
        val duration = if (bytesPerSec > 0) pcm.size.toDouble() / bytesPerSec else 1.0
        return WavData(sampleRate, channels, pcm, maxOf(0.5, duration))
    }

    private fun buildProportionalCues(text: String, durationSec: Double): List<CaptionCue> {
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
}

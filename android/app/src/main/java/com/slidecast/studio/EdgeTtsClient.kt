package com.slidecast.studio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 100% Native Kotlin Microsoft Edge Neural TTS WebSocket client + MediaCodec MP3-to-PCM decoder.
 * Implements the exact v2 Sec-MS-GEC token (CS64 + custom-init SHA-256) used by edge-tts.
 */
object EdgeTtsClient {

    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
    private const val CHROMIUM_MAJOR_VERSION = "143"
    private const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
    private const val WSS_BASE =
        "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1?TrustedClientToken=$TRUSTED_CLIENT_TOKEN"

    val EDGE_VOICES: List<Pair<String, String>> = listOf(
        "edge:en-US-ChristopherNeural" to "Edge Neural (Free) — Christopher (US Male · Authoritative)",
        "edge:en-US-AndrewNeural" to "Edge Neural (Free) — Andrew (US Male · Warm Narrator)",
        "edge:en-US-AvaNeural" to "Edge Neural (Free) — Ava (US Female · Expressive)",
        "edge:en-US-BrianNeural" to "Edge Neural (Free) — Brian (US Male · Conversational)",
        "edge:en-US-EmmaNeural" to "Edge Neural (Free) — Emma (US Female · Articulate)",
        "edge:en-GB-RyanNeural" to "Edge Neural (Free) — Ryan (UK Male · Documentary)",
        "edge:en-GB-SoniaNeural" to "Edge Neural (Free) — Sonia (UK Female · Executive)",
        "edge:en-AU-WilliamNeural" to "Edge Neural (Free) — William (AU Male · Natural)",
        "edge:en-AU-NatashaNeural" to "Edge Neural (Free) — Natasha (AU Female · Modern)"
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val rng = SecureRandom()

    data class DecodedAudio(
        val sampleRate: Int,
        val channels: Int,
        val pcmBytes: ByteArray,
        val decodedDurationSec: Double,
        val sourceFullDurationSec: Double
    )

    suspend fun synthesizeSpeech(
        voiceId: String,
        text: String,
        outWav: File
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        val cleanText = text.replace(Regex("\\s+"), " ").trim().ifEmpty { "Thank you for watching." }
        val cleanVoice = voiceId.removePrefix("edge:").ifBlank { "en-US-ChristopherNeural" }

        val mp3Bytes = fetchEdgeMp3(cleanVoice, cleanText)
        val tmpMp3 = File(outWav.parentFile, "${outWav.nameWithoutExtension}_edge.mp3")
        tmpMp3.parentFile?.mkdirs()
        tmpMp3.writeBytes(mp3Bytes)

        val decoded = try {
            decodeAudioFileToPcm(tmpMp3)
        } finally {
            tmpMp3.delete()
        }

        AndroidTtsEngine.writeWavFile(outWav, decoded.pcmBytes, decoded.sampleRate, decoded.channels)
        val dur = maxOf(0.4, decoded.decodedDurationSec)
        SynthesizedAudio(
            wavFile = outWav,
            sampleRate = decoded.sampleRate,
            channels = decoded.channels,
            pcmBytes = decoded.pcmBytes,
            durationSec = dur,
            cues = AndroidTtsEngine.buildProportionalCues(cleanText, dur)
        )
    }

    private suspend fun fetchEdgeMp3(voiceName: String, text: String): ByteArray {
        val connId = UUID.randomUUID().toString().replace("-", "")
        val reqId = UUID.randomUUID().toString().replace("-", "")
        val gec = generateSecMsGecV2()
        val url = "$WSS_BASE&ConnectionId=$connId&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"

        val muidBytes = ByteArray(16).also { rng.nextBytes(it) }
        val muid = muidBytes.joinToString("") { "%02X".format(it) }

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 " +
                    "Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
            )
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val result = CompletableDeferred<ByteArray>()
        val audioOut = ByteArrayOutputStream()
        val timestamp = formatEdgeTimestamp()

        val configMsg = "X-Timestamp:$timestamp\r\n" +
            "Content-Type:application/json; charset=utf-8\r\n" +
            "Path:speech.config\r\n\r\n" +
            """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}""" +
            "\r\n"

        val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$voiceName'>" +
            "<prosody pitch='+0Hz' rate='+0%' volume='+0%'>${escapeXml(text)}</prosody>" +
            "</voice></speak>"

        val ssmlMsg = "X-RequestId:$reqId\r\n" +
            "Content-Type:application/ssml+xml\r\n" +
            "X-Timestamp:${timestamp}Z\r\n" +
            "Path:ssml\r\n\r\n" +
            ssml

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(configMsg)
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, textMsg: String) {
                if (textMsg.contains("Path:turn.end")) {
                    val bytes = audioOut.toByteArray()
                    webSocket.close(1000, "done")
                    if (!result.isCompleted) {
                        if (bytes.isEmpty()) {
                            result.completeExceptionally(RuntimeException("Edge TTS returned empty audio."))
                        } else {
                            result.complete(bytes)
                        }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val arr = bytes.toByteArray()
                if (arr.size < 2) return
                val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                val dataStart = 2 + headerLen
                if (dataStart < arr.size) {
                    val headerStr = String(arr, 2, minOf(headerLen, arr.size - 2), Charsets.UTF_8)
                    if (headerStr.contains("Path:audio")) {
                        audioOut.write(arr, dataStart, arr.size - dataStart)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val codeInfo = response?.let { " (HTTP ${it.code})" } ?: ""
                if (!result.isCompleted) {
                    result.completeExceptionally(
                        RuntimeException("Edge TTS connection failed$codeInfo: ${t.message ?: t.javaClass.simpleName}")
                    )
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) {
                    val bytes = audioOut.toByteArray()
                    if (bytes.isNotEmpty()) {
                        result.complete(bytes)
                    } else {
                        result.completeExceptionally(RuntimeException("Edge TTS closed ($code): $reason"))
                    }
                }
            }
        })

        return try {
            withTimeout(30_000L) { result.await() }
        } finally {
            ws.cancel()
        }
    }

    /**
     * Native Android MediaExtractor + MediaCodec decoder (MP3 / M4A / AAC / WAV -> 16-bit PCM).
     * Optionally caps decoding at [maxDecodeSec] to save memory when mixing long background MP3s.
     */
    fun decodeAudioFileToPcm(audioFile: File, maxDecodeSec: Double? = null): DecodedAudio {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var audioTrackIdx = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || inputFormat == null) {
                throw RuntimeException("No audio track found in ${audioFile.name}.")
            }

            extractor.selectTrack(audioTrackIdx)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val reportedDurSec = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
            } else {
                0.0
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            codecStarted = true

            val outPcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleRetries = 0
            val maxBytes = if (maxDecodeSec != null && maxDecodeSec > 0.0) {
                ((maxDecodeSec + 0.5) * sampleRate * channels * 2).toLong()
            } else {
                Long.MAX_VALUE
            }

            while (!outputDone) {
                var didWork = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        didWork = true
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            didWork = true
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            didWork = true
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            if (info.size > 0) {
                                val chunk = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.get(chunk)
                                outPcm.write(chunk)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                                outPcm.size().toLong() >= maxBytes
                            ) {
                                outputDone = true
                                break
                            }
                        }
                        else -> break
                    }
                }

                if (!didWork) {
                    idleRetries++
                    if (idleRetries > 120) outputDone = true
                } else {
                    idleRetries = 0
                }
            }

            val pcm = outPcm.toByteArray()
            val bytesPerSec = maxOf(1, sampleRate * channels * 2)
            val decodedDur = pcm.size.toDouble() / bytesPerSec
            val fullDur = maxOf(reportedDurSec, decodedDur)
            return DecodedAudio(sampleRate, channels, pcm, decodedDur, fullDur)
        } finally {
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun formatEdgeTimestamp(): String {
        val sdf = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    // =========================================================================
    // Exact Port of edge_tts.drm.generate_sec_ms_gec_v2 (CS64 + custom SHA-256)
    // =========================================================================
    private val SHA256_INITIAL = uintArrayOf(
        0x6A09E667u, 0xBB67AE85u, 0x3C6EF372u, 0xA54FF53Au,
        0x510E527Fu, 0x9B05688Cu, 0x1F83D9ABu, 0x5BE0CD19u
    )
    private val SHA256_STATE = uintArrayOf(
        0xFD9FBEA2u, 0x91243CE7u, 0xBE499094u, 0xCD2E1E0Au,
        0x6C006F49u, 0x04BD35ABu, 0xFEB0A7E4u, 0x03EFFBD2u
    )
    private val SHA256_SCHEDULE = uintArrayOf(
        0xEB24BF9Eu, 0x1558691Fu, 0xA0C09EE2u, 0x0CFA32BAu,
        0xA622EE8Cu, 0xD1DD9491u, 0xC0DD25A0u, 0xF9E70AB6u,
        0xF0C31573u, 0x7058CE4Eu, 0x7188E606u, 0x00E5AB33u,
        0xD258B060u, 0x72766564u
    )
    private val SHA256_K = uintArrayOf(
        0x428A2F98u, 0x71374491u, 0xB5C0FBCFu, 0xE9B5DBA5u, 0x3956C25Bu, 0x59F111F1u, 0x923F82A4u, 0xAB1C5ED5u,
        0xD807AA98u, 0x12835B01u, 0x243185BEu, 0x550C7DC3u, 0x72BE5D74u, 0x80DEB1FEu, 0x9BDC06A7u, 0xC19BF174u,
        0xE49B69C1u, 0xEFBE4786u, 0x0FC19DC6u, 0x240CA1CCu, 0x2DE92C6Fu, 0x4A7484AAu, 0x5CB0A9DCu, 0x76F988DAu,
        0x983E5152u, 0xA831C66Du, 0xB00327C8u, 0xBF597FC7u, 0xC6E00BF3u, 0xD5A79147u, 0x06CA6351u, 0x14292967u,
        0x27B70A85u, 0x2E1B2138u, 0x4D2C6DFCu, 0x53380D13u, 0x650A7354u, 0x766A0ABBu, 0x81C2C92Eu, 0x92722C85u,
        0xA2BFE8A1u, 0xA81A664Bu, 0xC24B8B70u, 0xC76C51A3u, 0xD192E819u, 0xD6990624u, 0xF40E3585u, 0x106AA070u,
        0x19A4C116u, 0x1E376C08u, 0x2748774Cu, 0x34B0BCB5u, 0x391C0CB3u, 0x4ED8AA4Au, 0x5B9CCA4Fu, 0x682E6FF3u,
        0x748F82EEu, 0x78A5636Fu, 0x84C87814u, 0x8CC70208u, 0x90BEFFFAu, 0xA4506CEBu, 0xBEF9A3F7u, 0xC67178F2u
    )
    private const val SHA256_ADJ = 0xC9DC06A7u
    private const val SHA256_SIGMA0_ADJ = 0x059C0B80u
    private const val SHA256_SIGMA1_ADJ = 0x000B92C0u
    private const val CS64_FACTOR = 0x82893933u
    private const val CS64_ADJ0 = 0xF2F90B1Au
    private const val CS64_ADJ1 = 0x0B1A0000u

    private val CS64_COEFFS = arrayOf(
        0xE82E91B1u to 0xB32700D0u, 0x44DE24C6u to 0x88DFF51Du,
        0x3BEB65BCu to 0x29514038u, 0xC89C5933u to 0xB328CBDFu,
        0x8D1EC211u to 0xD405B4D5u, 0x314EF5D5u to 0x26E55F3Cu,
        0xE92491B1u to 0x607801C6u, 0xF0A5B9D5u to 0x82B2C1FBu,
        0x06064CF3u to 0xFA51A3DAu, 0xDA79FA60u to 0x207CC464u,
        0xBED20560u to 0x3C3C74F3u, 0x89F9C9F8u to 0xD2D14B61u,
        0x35FA38C6u to 0xBB04A2C1u, 0xCB49E3C6u to 0xC5626167u
    )

    private fun rotr(v: UInt, n: Int): UInt = (v shr n) or (v shl (32 - n))
    private fun rol16(v: UInt): UInt = (v shl 16) or (v shr 16)
    private fun sigma0(v: UInt): UInt = rotr(v, 7) xor rotr(v, 18) xor (v shr 3)
    private fun sigma1(v: UInt): UInt = rotr(v, 17) xor rotr(v, 19) xor (v shr 10)

    private fun sha256Rounds(state: UIntArray, words: UIntArray, firstRound: Int = 0): UIntArray {
        var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
        var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
        for (i in firstRound until 64) {
            val k = if (firstRound == 14 && i == 14) SHA256_ADJ else SHA256_K[i]
            val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
            val ch = g xor (e and (f xor g))
            val t1 = h + s1 + ch + k + words[i]
            val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
            val maj = (a and b) or (c and (a or b))
            val t2 = s0 + maj
            h = g; g = f; f = e; e = d + t1
            d = c; c = b; b = a; a = t1 + t2
        }
        return uintArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun sha256Init(salt: ByteArray): UIntArray {
        val w = UIntArray(64)
        // words[0..13] are 0u; words[14] = big-endian 3 bytes salt[0..2]; words[15] = big-endian 4 bytes salt[3..6]
        w[14] = ((salt[0].toUInt() and 0xFFu) shl 16) or
            ((salt[1].toUInt() and 0xFFu) shl 8) or
            (salt[2].toUInt() and 0xFFu)
        w[15] = ((salt[3].toUInt() and 0xFFu) shl 24) or
            ((salt[4].toUInt() and 0xFFu) shl 16) or
            ((salt[5].toUInt() and 0xFFu) shl 8) or
            (salt[6].toUInt() and 0xFFu)
        for (i in 16 until 30) {
            var value = SHA256_SCHEDULE[i - 16]
            if (i - 2 >= 14) {
                value += if (i == 16) (sigma1(w[i - 2]) xor SHA256_SIGMA1_ADJ) else sigma1(w[i - 2])
            }
            if (i - 7 >= 14) {
                value += w[i - 7]
            }
            if (i - 15 >= 14) {
                value += if (i == 29) (sigma0(w[i - 15]) xor SHA256_SIGMA0_ADJ) else sigma0(w[i - 15])
            }
            w[i] = value
        }
        w[30] = sigma1(w[28]) + w[23] + sigma0(w[15]) + w[14] + SHA256_ADJ - SHA256_K[14]
        for (i in 31 until 64) {
            w[i] = sigma1(w[i - 2]) + w[i - 7] + sigma0(w[i - 15]) + w[i - 16]
        }
        val working = sha256Rounds(SHA256_STATE, w, 14)
        return UIntArray(8) { SHA256_INITIAL[it] + working[it] }
    }

    private fun customSha256(data: ByteArray): ByteArray {
        val len = 57L + data.size.toLong()
        val tail = data.copyOfRange(7, data.size)
        val padZeros = ((55 - (len % 64)).toInt() + 64) % 64
        val padded = ByteArray(tail.size + 1 + padZeros + 8)
        System.arraycopy(tail, 0, padded, 0, tail.size)
        padded[tail.size] = 0x80.toByte()
        val bitLen = len * 8L
        for (b in 0 until 8) {
            padded[padded.size - 1 - b] = ((bitLen ushr (b * 8)) and 0xFFL).toByte()
        }

        var state = sha256Init(data.copyOfRange(0, 7))
        val w = UIntArray(64)
        var off = 0
        while (off < padded.size) {
            for (i in 0 until 16) {
                val p = off + i * 4
                w[i] = ((padded[p].toUInt() and 0xFFu) shl 24) or
                    ((padded[p + 1].toUInt() and 0xFFu) shl 16) or
                    ((padded[p + 2].toUInt() and 0xFFu) shl 8) or
                    (padded[p + 3].toUInt() and 0xFFu)
            }
            for (i in 16 until 64) {
                w[i] = sigma1(w[i - 2]) + w[i - 7] + sigma0(w[i - 15]) + w[i - 16]
            }
            val working = sha256Rounds(state, w, 0)
            for (i in 0 until 8) state[i] = state[i] + working[i]
            off += 64
        }

        val out = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
        for (v in state) out.putInt(v.toInt())
        return out.array()
    }

    private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<UInt, UInt> {
        val db = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN)
        val keyA = db.int.toUInt() or 1u
        val keyB = db.int.toUInt() or 1u
        val f0 = keyA * CS64_FACTOR
        val f1 = keyB * CS64_FACTOR

        val terms = ArrayList<UInt>(64)
        val offsets = ArrayList<UInt>(64)
        for ((idx, pair) in CS64_COEFFS.withIndex()) {
            terms.add(pair.first * if (idx % 2 == 0) f0 else f1)
            offsets.add(pair.second)
        }

        val prefixed = ByteArray(1 + data.size)
        System.arraycopy(data, 0, prefixed, 1, data.size)
        val padLen = (4 - (prefixed.size % 4)) % 4
        val padded = prefixed.copyOf(prefixed.size + padLen)
        val wordCount = padded.size / 4
        val words = ArrayList<UInt>(wordCount + 1)
        val wb = ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until wordCount) words.add(wb.int.toUInt())
        if (words.size % 2 != 0) words.add(0u)

        for ((idx, word) in words.withIndex()) {
            var term = word * if (idx % 2 == 0) keyA else keyB
            var off = rol16(word) * if (idx % 2 == 0) 0xEF0569FBu else 0xC31713DBu
            if (idx == 0) {
                term += CS64_ADJ0 * f0
                off += CS64_ADJ1
            }
            terms.add(term)
            offsets.add(off)
        }

        var swapAcc = 0u
        var swapLast = 0u
        var state = 0u
        var acc = 0u
        var idx = 0
        while (idx < terms.size) {
            val x = terms[idx]
            val y = terms[idx + 1]
            var t = rol16(offsets[idx] + x)
            var q = t * 0x76F50F34u
            swapAcc += rol16(q) * 0xC3EFEA97u + q
            t = rol16(offsets[idx + 1] + y)
            q = t * 0x1881CE3Cu
            swapLast = rol16(q) * 0x35BD1EC9u + q
            swapAcc += swapLast

            state = state * keyA + x
            state = rol16(state) * 0xCF98B111u
            state = rol16(state) * 0x87085B9Fu
            state = rol16(state) * 0x12CEB96Du
            state = rol16(state) * 0x257E1D83u
            acc += state
            t = state * keyB + y
            t = rol16(t) * 0xA27416F5u
            t = rol16(t) * 0xD38396FFu
            state = rol16(rol16(t) * 0x7C932B89u) * 0xBFA49F69u
            acc += state
            idx += 2
        }
        return (swapLast xor state) to (swapAcc xor acc)
    }

    fun generateSecMsGecV2(unixSec: Long = System.currentTimeMillis() / 1000L): String {
        var ticks = unixSec + 11644473600L
        ticks -= ticks % 300L
        val ticks100ns = ticks * 10_000_000L
        val payload = "${ticks100ns}$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)
        val digest = customSha256(payload)
        val (c0, c1) = cs64Digest(payload, digest)
        val csBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(c0.toInt())
            .putInt(c1.toInt())
            .array()
        val csHex = csBuf.joinToString("") { "%02X".format(it) }
        val shaHex = digest.joinToString("") { "%02X".format(it) }
        return "$csHex-$shaHex"
    }
}

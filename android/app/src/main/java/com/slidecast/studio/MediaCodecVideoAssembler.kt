package com.slidecast.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * 100% on-device hardware-accelerated H.264 + AAC MP4 assembler using Android MediaCodec,
 * EGL14 exact-PTS presentation timestamps, smooth crossfades, and burned-in captions.
 */
object MediaCodecVideoAssembler {

    private const val WIDTH = 1920
    private const val HEIGHT = 1080
    private const val FPS = 20
    private const val VIDEO_BITRATE = 6_000_000
    private const val AUDIO_BITRATE = 128_000
    private const val TAIL_PAD_SEC = 0.55

    suspend fun assembleMp4(
        slideBitmaps: List<Bitmap>,
        audioClips: List<SynthesizedAudio>,
        workDir: File,
        outputMp4: File,
        burnCaptions: Boolean,
        crossfadeSec: Double,
        introClipCount: Int = 0,
        onProgress: (Int, String) -> Unit
    ): Double = withContext(Dispatchers.Default) {
        require(slideBitmaps.isNotEmpty() && slideBitmaps.size == audioClips.size)

        workDir.mkdirs()
        outputMp4.parentFile?.mkdirs()

        val sampleRate = audioClips.first().sampleRate
        val channels = audioClips.first().channels
        val fade = if (slideBitmaps.size > 1) crossfadeSec.coerceIn(0.0, TAIL_PAD_SEC - 0.05) else 0.0

        // 1. Concatenate PCM audio with tail silence (only after slide clips, not mid-intro)
        onProgress(55, "Concatenating jingle and narration audio tracks...")
        val pcmStream = ByteArrayOutputStream()
        val startOffsets = mutableListOf<Double>()
        val segDurs = mutableListOf<Double>()
        val allCues = mutableListOf<CaptionCue>()
        var cursor = 0.0
        val padBytes = ((TAIL_PAD_SEC * sampleRate).roundToInt() * channels * 2)
        val silenceBuf = ByteArray(padBytes)

        for ((idx, clip) in audioClips.withIndex()) {
            startOffsets.add(cursor)
            val normPcm = normalizeChannels(clip.pcmBytes, clip.channels, channels)
            pcmStream.write(normPcm)
            val isMidIntro = idx < introClipCount - 1
            val padDur = if (isMidIntro) 0.0 else TAIL_PAD_SEC
            if (!isMidIntro) {
                pcmStream.write(silenceBuf)
            }
            val segDur = clip.durationSec + padDur
            segDurs.add(segDur)
            for (cue in clip.cues) {
                allCues.add(CaptionCue(cursor + cue.startSec, cursor + cue.endSec, cue.text))
            }
            cursor += segDur
        }
        val totalDurationSec = cursor
        val fullPcm = pcmStream.toByteArray()

        // 2. Encode AAC audio track to temp file
        onProgress(64, "Encoding AAC narration track...")
        val tempAudio = File(workDir, "audio_only.m4a")
        encodeAacAudio(fullPcm, sampleRate, channels, tempAudio) { ratio ->
            val pct = 64 + (ratio * 7).roundToInt()
            onProgress(pct.coerceIn(64, 71), "Encoding AAC narration (${(ratio * 100).roundToInt()}%)...")
        }

        // 3. Encode 1920x1080 H.264 video track with crossfades & burned-in captions
        onProgress(72, "Encoding 1080p H.264 video with crossfades & captions...")
        val tempVideo = File(workDir, "video_only.mp4")
        encodeH264Video(
            bitmaps = slideBitmaps,
            startOffsets = startOffsets,
            segDurs = segDurs,
            totalDurationSec = totalDurationSec,
            cues = if (burnCaptions) allCues else emptyList(),
            fadeSec = fade,
            outputFile = tempVideo
        ) { ratio ->
            val pct = 72 + (ratio * 22).roundToInt()
            onProgress(pct.coerceIn(72, 94), "Encoding 1080p frames (${(ratio * 100).roundToInt()}%)...")
        }

        // 4. Mux video + audio tracks into final MP4
        onProgress(96, "Muxing final 1080p MP4...")
        muxVideoAndAudio(tempVideo, tempAudio, outputMp4)
        tempVideo.delete()
        tempAudio.delete()

        totalDurationSec
    }

    private fun normalizeChannels(pcm: ByteArray, fromCh: Int, toCh: Int): ByteArray {
        if (fromCh == toCh) return pcm
        val out = ByteArrayOutputStream()
        if (fromCh == 1 && toCh == 2) {
            var i = 0
            while (i + 1 < pcm.size) {
                out.write(pcm[i].toInt()); out.write(pcm[i + 1].toInt())
                out.write(pcm[i].toInt()); out.write(pcm[i + 1].toInt())
                i += 2
            }
            return out.toByteArray()
        }
        return pcm
    }

    private fun encodeAacAudio(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        outFile: File,
        onAudioProgress: (Double) -> Unit = {}
    ) {
        val bytesPerFrame = maxOf(2, channels * 2)
        val alignedSize = pcm.size - (pcm.size % bytesPerFrame)
        val maxChunkBytes = 4096 - (4096 % bytesPerFrame)

        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxChunkBytes * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()
        var offset = 0
        var totalSamples = 0L
        var inputDone = false
        var outputDone = false
        var eosWaitRetries = 0
        var lastReportedStep = -1

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        if (offset >= alignedSize) {
                            codec.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                (totalSamples * 1_000_000L) / sampleRate,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val rawChunk = minOf(inBuf.remaining(), minOf(maxChunkBytes, alignedSize - offset))
                            val chunk = rawChunk - (rawChunk % bytesPerFrame)
                            if (chunk <= 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    (totalSamples * 1_000_000L) / sampleRate,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                inBuf.put(pcm, offset, chunk)
                                val ptsUs = (totalSamples * 1_000_000L) / sampleRate
                                codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                                offset += chunk
                                totalSamples += (chunk / bytesPerFrame)
                                val step = if (alignedSize > 0) ((offset * 10L) / alignedSize).toInt() else 10
                                if (step != lastReportedStep) {
                                    lastReportedStep = step
                                    onAudioProgress(offset.toDouble() / maxOf(1, alignedSize))
                                }
                            }
                        }
                    }
                }

                // Drain all available encoded AAC packets on each pass
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (inputDone) 10_000 else 0)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                eosWaitRetries++
                                if (eosWaitRetries > 60) {
                                    outputDone = true
                                }
                            }
                            break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                trackIndex = muxer.addTrack(codec.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            eosWaitRetries = 0
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                bufferInfo.size > 0 &&
                                muxerStarted
                            ) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                                break
                            }
                        }
                        else -> break
                    }
                }
            }
        } finally {
            codec.stop()
            codec.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
    }

    private fun encodeH264Video(
        bitmaps: List<Bitmap>,
        startOffsets: List<Double>,
        segDurs: List<Double>,
        totalDurationSec: Double,
        cues: List<CaptionCue>,
        fadeSec: Double,
        outputFile: File,
        onFrameProgress: (Double) -> Unit
    ) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = codec.createInputSurface()
        codec.start()

        val egl = EglBitmapSurface(inputSurface, WIDTH, HEIGHT)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        val compositeBmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(compositeBmp)
        val blendPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        val captionTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 38f
            isFakeBoldText = false
        }
        val captionBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(195, 13, 16, 21)
        }

        val totalFrames = maxOf(1, (totalDurationSec * FPS).roundToInt())

        fun drainEncoder(endOfStream: Boolean) {
            if (endOfStream) codec.signalEndOfInputStream()
            var eosRetries = 0
            while (true) {
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000 else 0)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return
                        eosRetries++
                        if (eosRetries > 100) return
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        eosRetries = 0
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                    }
                    else -> return
                }
            }
        }

        try {
            var lastSlideIdx = -1
            var lastFadeAlpha = -1
            var lastCaption: String? = null

            for (frame in 0 until totalFrames) {
                val tSec = frame.toDouble() / FPS
                val slideIdx = findSlideIndex(tSec, startOffsets)
                val segEnd = startOffsets[slideIdx] + segDurs[slideIdx]
                val fadeAlpha = if (fadeSec > 0.0 && slideIdx < bitmaps.lastIndex && tSec >= segEnd - fadeSec) {
                    (((tSec - (segEnd - fadeSec)) / fadeSec).coerceIn(0.0, 1.0) * 255.0).roundToInt()
                } else {
                    0
                }
                val activeCaption = cues.firstOrNull { tSec >= it.startSec && tSec <= it.endSec }?.text

                val needsRedraw = (slideIdx != lastSlideIdx) || (fadeAlpha != lastFadeAlpha) || (activeCaption != lastCaption)
                if (needsRedraw) {
                    blendPaint.alpha = 255
                    canvas.drawBitmap(bitmaps[slideIdx], 0f, 0f, blendPaint)
                    if (fadeAlpha > 0 && slideIdx + 1 < bitmaps.size) {
                        blendPaint.alpha = fadeAlpha
                        canvas.drawBitmap(bitmaps[slideIdx + 1], 0f, 0f, blendPaint)
                    }
                    if (!activeCaption.isNullOrBlank()) {
                        drawCaptionBar(canvas, activeCaption, captionTextPaint, captionBgPaint)
                    }
                    egl.uploadBitmap(compositeBmp)
                    lastSlideIdx = slideIdx
                    lastFadeAlpha = fadeAlpha
                    lastCaption = activeCaption
                }

                val ptsNs = (frame * 1_000_000_000L) / FPS
                egl.drawFrame(ptsNs)
                drainEncoder(false)

                if (frame % FPS == 0) {
                    onFrameProgress(frame.toDouble() / totalFrames)
                }
            }
            drainEncoder(true)
        } finally {
            compositeBmp.recycle()
            egl.release()
            codec.stop()
            codec.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
    }

    private fun findSlideIndex(tSec: Double, startOffsets: List<Double>): Int {
        var idx = 0
        for (i in startOffsets.indices) {
            if (tSec >= startOffsets[i]) idx = i else break
        }
        return idx
    }

    private fun drawCaptionBar(
        canvas: Canvas,
        text: String,
        textPaint: TextPaint,
        bgPaint: Paint
    ) {
        val maxWidth = WIDTH - 320
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, maxWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()

        val textWidth = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: 0f
        val padX = 36f
        val padY = 18f
        val boxW = textWidth + padX * 2
        val boxH = layout.height + padY * 2
        val left = (WIDTH - boxW) / 2f
        val bottom = HEIGHT - 34f
        val top = bottom - boxH

        canvas.drawRoundRect(RectF(left, top, left + boxW, bottom), 14f, 14f, bgPaint)
        canvas.save()
        canvas.translate((WIDTH - maxWidth) / 2f, top + padY)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun muxVideoAndAudio(videoFile: File, audioFile: File, outputMp4: File) {
        val muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vExt = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
        val aExt = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }

        try {
            vExt.selectTrack(0)
            aExt.selectTrack(0)
            val vTrack = muxer.addTrack(vExt.getTrackFormat(0))
            val aTrack = muxer.addTrack(aExt.getTrackFormat(0))
            muxer.start()

            val buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()

            fun copyTrack(ext: MediaExtractor, dstTrack: Int) {
                while (true) {
                    val size = ext.readSampleData(buf, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = ext.sampleTime
                    info.flags = ext.sampleFlags
                    muxer.writeSampleData(dstTrack, buf, info)
                    ext.advance()
                }
            }

            copyTrack(vExt, vTrack)
            copyTrack(aExt, aTrack)
        } finally {
            vExt.release()
            aExt.release()
            muxer.stop()
            muxer.release()
        }
    }

    /** Minimal OpenGL ES 2.0 + EGL14 helper for submitting Bitmap frames with exact PTS to MediaCodec Surface. */
    private class EglBitmapSurface(private val surface: Surface, width: Int, height: Int) {
        private val display: EGLDisplay
        private val context: EGLContext
        private val eglSurface: EGLSurface
        private val program: Int
        private val textureId: Int
        private val posLoc: Int
        private val texLoc: Int
        private val vertexBuffer: FloatBuffer

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)

            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)

            GLES20.glViewport(0, 0, width, height)

            val vs = compileShader(
                GLES20.GL_VERTEX_SHADER,
                """
                attribute vec2 aPos;
                attribute vec2 aTex;
                varying vec2 vTex;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vTex = aTex;
                }
                """.trimIndent()
            )
            val fs = compileShader(
                GLES20.GL_FRAGMENT_SHADER,
                """
                precision mediump float;
                uniform sampler2D uTex;
                varying vec2 vTex;
                void main() {
                    gl_FragColor = texture2D(uTex, vTex);
                }
                """.trimIndent()
            )
            program = GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, vs)
                GLES20.glAttachShader(it, fs)
                GLES20.glLinkProgram(it)
            }
            posLoc = GLES20.glGetAttribLocation(program, "aPos")
            texLoc = GLES20.glGetAttribLocation(program, "aTex")

            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            textureId = texIds[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            // Fullscreen quad (x, y, u, v) with Y-flipped texture coords for Bitmap
            val quad = floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f
            )
            vertexBuffer = ByteBuffer.allocateDirect(quad.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(quad)
            vertexBuffer.position(0)
        }

        fun uploadBitmap(bitmap: Bitmap) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        }

        fun drawFrame(ptsNs: Long) {
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)

            vertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

            vertexBuffer.position(2)
            GLES20.glEnableVertexAttribArray(texLoc)
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(display, eglSurface, ptsNs)
            EGL14.eglSwapBuffers(display, eglSurface)
        }

        fun release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            surface.release()
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            return shader
        }
    }
}

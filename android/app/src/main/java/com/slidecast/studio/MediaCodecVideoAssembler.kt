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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * 100% on-device hardware-accelerated H.264 + AAC MP4 assembler using Android MediaCodec,
 * NativeSlideRenderer 1080p Canvas slides, EGL14 exact-PTS presentation timestamps,
 * selectable studio splash bumpers, smooth crossfades, and burned-in captions.
 */
object MediaCodecVideoAssembler {

    private const val WIDTH = 1920
    private const val HEIGHT = 1080
    private const val FPS = 20
    private const val VIDEO_BITRATE = 6_000_000
    private const val TARGET_SAMPLE_RATE = 48000
    private const val TARGET_CHANNELS = 2
    private const val AUDIO_BITRATE = 192_000
    private const val TAIL_PAD_SEC = 1.45
    internal const val POST_SPLASH_PAUSE_SEC = 1.0
    internal const val SLIDE_LEAD_IN_SEC = 0.65

    private data class SlideTimeline(
        val preRollSec: Double,
        val speechDurSec: Double,
        val segDurSec: Double,
        val flipTriggerSec: Double
    )

    suspend fun assembleIntroOnlyMp4(
        workDir: File,
        outputMp4: File,
        splashStyle: String = IntroSplashGenerator.DEFAULT_STYLE
    ): Double = withContext(Dispatchers.Default) {
        val style = IntroSplashGenerator.normalizeStyle(splashStyle)
        val dur = IntroSplashGenerator.durationForStyle(style)
        require(dur > 0.0) { "Splash style is set to None — pick a splash style above to preview." }

        workDir.mkdirs()
        outputMp4.parentFile?.mkdirs()
        val rawPcmFile = File(workDir, "intro_pcm.raw")
        val introPcm = IntroSplashGenerator.synthesizeIntroStereo44k(style, TARGET_SAMPLE_RATE)
        rawPcmFile.writeBytes(introPcm)

        val tempAudio = File(workDir, "intro_audio.m4a")
        encodeAacAudioFromFile(rawPcmFile, TARGET_SAMPLE_RATE, TARGET_CHANNELS, tempAudio)
        rawPcmFile.delete()

        val tempVideo = File(workDir, "intro_video.mp4")
        encodeH264Video(
            slides = emptyList(),
            deckTitle = "",
            slideTheme = "obsidian",
            startOffsets = emptyList(),
            segDurs = emptyList(),
            totalDurationSec = dur,
            cues = emptyList(),
            fadeSec = 0.0,
            splashStyle = style,
            introDurationSec = dur,
            outputFile = tempVideo,
            onSlideEntered = { _, _ -> },
            onFrameProgress = {}
        )

        muxVideoAndAudio(tempVideo, tempAudio, outputMp4)
        tempVideo.delete()
        tempAudio.delete()
        dur
    }

    suspend fun assembleMp4(
        slides: List<EpiphanySlide>,
        deckTitle: String,
        slideTheme: String,
        audioClips: List<SynthesizedAudio>,
        workDir: File,
        outputMp4: File,
        burnCaptions: Boolean,
        crossfadeSec: Double,
        splashStyle: String = IntroSplashGenerator.DEFAULT_STYLE,
        bgmFile: File? = null,
        bgmVolume: Float = 0.16f,
        ahaSfxStyle: String = "chime",
        bgmFitMode: String = "smart",
        onProgress: (Int, String) -> Unit
    ): Double = withContext(Dispatchers.Default) {
        require(slides.isNotEmpty() && slides.size == audioClips.size) {
            "Slide count (${slides.size}) must match narration clip count (${audioClips.size})."
        }

        workDir.mkdirs()
        outputMp4.parentFile?.mkdirs()

        val style = IntroSplashGenerator.normalizeStyle(splashStyle)
        val cleanAhaSfx = IntroSplashGenerator.normalizeAhaSfxStyle(ahaSfxStyle)
        val includeIntro = style != IntroSplashGenerator.STYLE_NONE
        val fade = crossfadeSec.coerceIn(0.0, 0.75)

        // 1. Master + resample jingle & all slide narration clips to 48 kHz Stereo PCM
        onProgress(42, "Mastering ${slides.size} narration tracks (48kHz stereo · loudness normalized)...")
        val rawPcmFile = File(workDir, "full_pcm.raw")
        val startOffsets = mutableListOf<Double>()
        val segDurs = mutableListOf<Double>()
        val timelines = mutableListOf<SlideTimeline>()
        val flipAbsoluteTimes = mutableListOf<Double>()
        val allCues = mutableListOf<CaptionCue>()
        var cursor = 0.0
        val padBytes = ((TAIL_PAD_SEC * TARGET_SAMPLE_RATE).roundToInt() * TARGET_CHANNELS * 2)
        val silenceBuf = ByteArray(padBytes)
        val firstLeadBuf = ByteArray(((if (includeIntro) POST_SPLASH_PAUSE_SEC else SLIDE_LEAD_IN_SEC) * TARGET_SAMPLE_RATE).roundToInt() * TARGET_CHANNELS * 2)
        val slideLeadBuf = ByteArray((SLIDE_LEAD_IN_SEC * TARGET_SAMPLE_RATE).roundToInt() * TARGET_CHANNELS * 2)
        var introDur = 0.0

        rawPcmFile.outputStream().buffered().use { out ->
            if (includeIntro) {
                val introPcm = IntroSplashGenerator.synthesizeIntroStereo44k(style, TARGET_SAMPLE_RATE)
                if (introPcm.isNotEmpty()) {
                    out.write(introPcm)
                    introDur = introPcm.size.toDouble() / (TARGET_SAMPLE_RATE * TARGET_CHANNELS * 2)
                    cursor = introDur
                }
            }
            for ((idx, clip) in audioClips.withIndex()) {
                val slidePreRoll = if (idx == 0 && includeIntro) POST_SPLASH_PAUSE_SEC else SLIDE_LEAD_IN_SEC
                val leadBuf = if (idx == 0) firstLeadBuf else slideLeadBuf
                startOffsets.add(cursor)
                val resampled = masterNarrationClipToTargetStereo(clip.pcmBytes, clip.sampleRate, clip.channels)
                if (leadBuf.isNotEmpty()) {
                    out.write(leadBuf)
                }
                out.write(resampled)
                out.write(silenceBuf)

                val actualDur = resampled.size.toDouble() / (TARGET_SAMPLE_RATE * TARGET_CHANNELS * 2)
                val segDur = slidePreRoll + actualDur + TAIL_PAD_SEC
                val rawBreakStart = clip.breakOffsetsSec.firstOrNull()?.first
                    ?: (actualDur * 0.48)
                val flipRel = (slidePreRoll + rawBreakStart + 0.16)
                    .coerceIn(slidePreRoll + 0.65, slidePreRoll + maxOf(0.85, actualDur - 0.65))

                timelines.add(SlideTimeline(slidePreRoll, actualDur, segDur, flipRel))
                flipAbsoluteTimes.add(cursor + flipRel)
                segDurs.add(segDur)
                for (cue in clip.cues) {
                    allCues.add(
                        CaptionCue(
                            cursor + slidePreRoll + cue.startSec,
                            cursor + slidePreRoll + cue.endSec,
                            cue.text
                        )
                    )
                }
                cursor += segDur
            }
        }
        val totalDurationSec = cursor

        // 1a. Mix optional Aha Moment SFX at every slide's Flip beat
        val afterSfxPcmFile = if (cleanAhaSfx != "off" && flipAbsoluteTimes.isNotEmpty()) {
            onProgress(46, "Layering Aha Moment '$cleanAhaSfx' chime at slide flips...")
            val sfxMixedFile = File(workDir, "full_pcm_sfx.raw")
            mixAhaSfxIntoPcm(
                srcPcmFile = rawPcmFile,
                outMixedPcmFile = sfxMixedFile,
                ahaStyle = cleanAhaSfx,
                flipTimesSec = flipAbsoluteTimes
            )
            rawPcmFile.delete()
            sfxMixedFile
        } else {
            rawPcmFile
        }

        // 1b. Mix optional background MP3 after intro splash (smart dynamic slice or loop)
        val effectivePcmFile = if (bgmFile != null && bgmFile.exists() && bgmVolume > 0.005f) {
            onProgress(48, "Analyzing & mixing background MP3 (${(bgmVolume * 100).roundToInt()}% vol)...")
            val mixedFile = File(workDir, "full_pcm_mixed.raw")
            mixBackgroundMp3IntoPcm(
                narrationPcmFile = afterSfxPcmFile,
                bgmFile = bgmFile,
                bgmVolume = bgmVolume.coerceIn(0f, 1f),
                introDurationSec = introDur,
                totalDurationSec = totalDurationSec,
                outMixedPcmFile = mixedFile,
                bgmFitMode = bgmFitMode,
                onStatus = { msg -> onProgress(49, msg) }
            )
            afterSfxPcmFile.delete()
            mixedFile
        } else {
            afterSfxPcmFile
        }

        // 2. Encode AAC audio track from disk-backed PCM to temp file
        onProgress(52, "Encoding AAC narration (${slides.size} slides, ${"%.1f".format(totalDurationSec)}s)...")
        val tempAudio = File(workDir, "audio_only.m4a")
        encodeAacAudioFromFile(effectivePcmFile, TARGET_SAMPLE_RATE, TARGET_CHANNELS, tempAudio) { ratio ->
            val pct = 52 + (ratio * 10).roundToInt()
            onProgress(pct.coerceIn(52, 62), "Encoding AAC narration (${(ratio * 100).roundToInt()}%)...")
        }
        effectivePcmFile.delete()

        // 3. Encode 1920x1080 H.264 video track with dynamic beat-synced Canvas slides, crossfades & captions
        onProgress(64, "Encoding 1080p dynamic beat-synced video across ${slides.size} slides (${"%.1f".format(totalDurationSec)}s)...")
        val tempVideo = File(workDir, "video_only.mp4")
        var currentSlideMsg = "Encoding intro bumper..."
        encodeH264Video(
            slides = slides,
            deckTitle = deckTitle,
            slideTheme = slideTheme,
            startOffsets = startOffsets,
            segDurs = segDurs,
            totalDurationSec = totalDurationSec,
            cues = if (burnCaptions) allCues else emptyList(),
            fadeSec = fade,
            splashStyle = style,
            introDurationSec = introDur,
            outputFile = tempVideo,
            slideTimelines = timelines,
            onSlideEntered = { idx, total ->
                val sTitle = slides[idx].title
                val t0 = startOffsets[idx]
                val t1 = t0 + segDurs[idx]
                currentSlideMsg = "Mastering Slide ${idx + 1}/$total: $sTitle (${"%.1f".format(t0)}s–${"%.1f".format(t1)}s)"
                val pct = 64 + ((idx * 30) / maxOf(1, total))
                onProgress(pct.coerceIn(64, 94), currentSlideMsg)
            },
            onFrameProgress = { ratio ->
                val pct = 64 + (ratio * 30).roundToInt()
                onProgress(pct.coerceIn(64, 94), "$currentSlideMsg · ${(ratio * 100).roundToInt()}%")
            }
        )

        // 4. Mux full video + audio tracks into final MP4
        onProgress(96, "Muxing all ${slides.size} slides + AAC audio into final 1080p MP4...")
        val muxSummary = muxVideoAndAudio(tempVideo, tempAudio, outputMp4)
        tempVideo.delete()
        tempAudio.delete()
        onProgress(99, muxSummary)

        totalDurationSec
    }

    private fun mixAhaSfxIntoPcm(
        srcPcmFile: File,
        outMixedPcmFile: File,
        ahaStyle: String,
        flipTimesSec: List<Double>
    ) {
        val sfxPcm = IntroSplashGenerator.synthesizeAhaSfxStereo44k(ahaStyle, TARGET_SAMPLE_RATE)
        val sfxFrames = sfxPcm.size / 4
        if (sfxFrames <= 0 || flipTimesSec.isEmpty()) {
            srcPcmFile.copyTo(outMixedPcmFile, overwrite = true)
            return
        }
        val sfxBuf = ByteBuffer.wrap(sfxPcm).order(ByteOrder.LITTLE_ENDIAN)
        val startFrames = flipTimesSec.map { (it * TARGET_SAMPLE_RATE).roundToInt().coerceAtLeast(0) }

        val chunkBytes = ByteArray(16384)
        var frameIdx = 0
        var limGain = 1.0
        val limRelease = kotlin.math.exp(-1.0 / (0.080 * TARGET_SAMPLE_RATE))
        val ceiling = 28180.0 // 0.86 full scale — completely linear below this!
        srcPcmFile.inputStream().buffered().use { inp ->
            outMixedPcmFile.outputStream().buffered().use { out ->
                while (true) {
                    val read = inp.read(chunkBytes)
                    if (read <= 0) break
                    val validBytes = read - (read % 4)
                    val bb = ByteBuffer.wrap(chunkBytes, 0, validBytes).order(ByteOrder.LITTLE_ENDIAN)
                    var pos = 0
                    while (pos < validBytes) {
                        var addL = 0
                        var addR = 0
                        var minOff = Int.MAX_VALUE
                        for (sf in startFrames) {
                            val off = frameIdx - sf
                            if (off in 0 until sfxFrames) {
                                addL += sfxBuf.getShort(off * 4).toInt()
                                addR += sfxBuf.getShort(off * 4 + 2).toInt()
                                if (off < minOff) minOff = off
                            }
                        }
                        if (addL != 0 || addR != 0) {
                            val duck = if (minOff < (0.35 * TARGET_SAMPLE_RATE)) 0.90 else 1.0
                            val sumL = bb.getShort(pos).toDouble() * duck + addL.toDouble()
                            val sumR = bb.getShort(pos + 2).toDouble() * duck + addR.toDouble()
                            val peak = kotlin.math.max(kotlin.math.abs(sumL), kotlin.math.abs(sumR))
                            val targetGain = if (peak > ceiling) ceiling / peak else 1.0
                            limGain = if (targetGain < limGain) targetGain else (limRelease * limGain + (1.0 - limRelease) * targetGain)
                            val l = (sumL * limGain).roundToInt().coerceIn(-32768, 32767)
                            val r = (sumR * limGain).roundToInt().coerceIn(-32768, 32767)
                            bb.putShort(pos, l.toShort())
                            bb.putShort(pos + 2, r.toShort())
                        }
                        pos += 4
                        frameIdx++
                    }
                    out.write(chunkBytes, 0, validBytes)
                }
            }
        }
    }

    /**
     * Decodes an uploaded MP3/audio file natively via MediaCodec, resamples to 44.1kHz stereo,
     * and mixes it under the slides narration:
     *  - Silent during the intro splash (0 .. introDurationSec)
     *  - In "smart" mode: analyzes BPM & energy arc, dynamically slices Opening -> Peak -> Outro
     *    (or phrase-extends + Outro if short) to fit exact presentation length
     *  - In "loop" mode: loops/trims linearly from 0:00
     *  - Fades in gently at Slide 1 and fades out smoothly over the final 2.5 seconds
     */
    private fun mixBackgroundMp3IntoPcm(
        narrationPcmFile: File,
        bgmFile: File,
        bgmVolume: Float,
        introDurationSec: Double,
        totalDurationSec: Double,
        outMixedPcmFile: File,
        bgmFitMode: String = "smart",
        onStatus: (String) -> Unit = {}
    ) {
        val slidesDurationSec = maxOf(0.5, totalDurationSec - introDurationSec)
        val fitMode = BgmSmartSlicer.normalizeFitMode(bgmFitMode)

        val bgmStereo = if (fitMode == "smart") {
            runCatching {
                val analysis = BgmSmartSlicer.analyzeAudioFile(bgmFile)
                val slices = BgmSmartSlicer.planSlices(analysis, slidesDurationSec, "smart")
                onStatus(BgmSmartSlicer.describePlan(analysis, slices, slidesDurationSec, "smart"))
                BgmSmartSlicer.decodeAndAssembleSlicedStereo44k(
                    audioFile = bgmFile,
                    slices = slices,
                    targetDurationSec = slidesDurationSec,
                    targetSampleRate = TARGET_SAMPLE_RATE
                )
            }.getOrElse { ByteArray(0) }
        } else {
            ByteArray(0)
        }.let { smartPcm ->
            if (smartPcm.isNotEmpty()) {
                smartPcm
            } else {
                val decoded = EdgeTtsClient.decodeAudioFileToPcm(bgmFile, maxDecodeSec = slidesDurationSec + 0.5)
                resampleToTargetStereo(decoded.pcmBytes, decoded.sampleRate, decoded.channels)
            }
        }

        val bgmFrames = bgmStereo.size / 4
        if (bgmFrames <= 0) {
            narrationPcmFile.copyTo(outMixedPcmFile, overwrite = true)
            return
        }
        val bgmBuf = ByteBuffer.wrap(bgmStereo).order(ByteOrder.LITTLE_ENDIAN)

        val introFrames = (introDurationSec * TARGET_SAMPLE_RATE).roundToInt().coerceAtLeast(0)
        val totalVideoFrames = (totalDurationSec * TARGET_SAMPLE_RATE).roundToInt().coerceAtLeast(1)
        val fadeInFrames = (minOf(0.6, slidesDurationSec * 0.1) * TARGET_SAMPLE_RATE).roundToInt().coerceAtLeast(1)
        val fadeOutFrames = (minOf(2.5, maxOf(0.5, slidesDurationSec * 0.22)) * TARGET_SAMPLE_RATE).roundToInt().coerceAtLeast(1)
        val fadeOutStartFrame = (totalVideoFrames - fadeOutFrames).coerceAtLeast(introFrames)

        val chunkBytes = ByteArray(16384)
        var frameIdx = 0
        // Smooth envelope follower for speech-aware BGM ducking (~15ms attack, ~240ms release @ 48kHz)
        var speechEnv = 0.0
        val attackCoef = kotlin.math.exp(-1.0 / (0.015 * TARGET_SAMPLE_RATE))
        val releaseCoef = kotlin.math.exp(-1.0 / (0.240 * TARGET_SAMPLE_RATE))
        var limGain = 1.0
        val limRelease = kotlin.math.exp(-1.0 / (0.080 * TARGET_SAMPLE_RATE))
        val ceiling = 28180.0 // Linear below 0.86 full scale — zero waveshaping distortion!

        narrationPcmFile.inputStream().buffered().use { inp ->
            outMixedPcmFile.outputStream().buffered().use { out ->
                while (true) {
                    val read = inp.read(chunkBytes)
                    if (read <= 0) break
                    val validBytes = read - (read % 4)
                    val bb = ByteBuffer.wrap(chunkBytes, 0, validBytes).order(ByteOrder.LITTLE_ENDIAN)
                    var pos = 0
                    while (pos < validBytes) {
                        if (frameIdx >= introFrames) {
                            val nl = bb.getShort(pos).toDouble()
                            val nr = bb.getShort(pos + 2).toDouble()
                            val mag = kotlin.math.max(kotlin.math.abs(nl), kotlin.math.abs(nr)) / 32768.0
                            speechEnv = if (mag > speechEnv) {
                                attackCoef * speechEnv + (1.0 - attackCoef) * mag
                            } else {
                                releaseCoef * speechEnv + (1.0 - releaseCoef) * mag
                            }
                            // Duck BGM smoothly by up to ~4.8 dB when active narration speaks; bloom cleanly on pauses
                            val speechActivity = ((speechEnv - 0.015) / 0.05).coerceIn(0.0, 1.0)
                            val duckMult = 1.0 - 0.44 * speechActivity

                            val bgmOffset = frameIdx - introFrames
                            val loopedFrame = bgmOffset % bgmFrames
                            var gain = bgmVolume.toDouble() * duckMult
                            if (bgmOffset < fadeInFrames) {
                                gain *= bgmOffset.toDouble() / fadeInFrames.toDouble()
                            }
                            if (frameIdx >= fadeOutStartFrame) {
                                val rem = (totalVideoFrames - frameIdx).coerceAtLeast(0)
                                gain *= rem.toDouble() / fadeOutFrames.toDouble()
                            }
                            val bl = bgmBuf.getShort(loopedFrame * 4).toDouble()
                            val br = bgmBuf.getShort(loopedFrame * 4 + 2).toDouble()
                            val mixL = nl + bl * gain
                            val mixR = nr + br * gain
                            val peak = kotlin.math.max(kotlin.math.abs(mixL), kotlin.math.abs(mixR))
                            val targetGain = if (peak > ceiling) ceiling / peak else 1.0
                            limGain = if (targetGain < limGain) targetGain else (limRelease * limGain + (1.0 - limRelease) * targetGain)
                            val outL = (mixL * limGain).roundToInt().coerceIn(-32768, 32767)
                            val outR = (mixR * limGain).roundToInt().coerceIn(-32768, 32767)
                            bb.putShort(pos, outL.toShort())
                            bb.putShort(pos + 2, outR.toShort())
                        }
                        pos += 4
                        frameIdx++
                    }
                    out.write(chunkBytes, 0, validBytes)
                }
            }
        }
    }

    /**
     * Studio narration conditioning pipeline (zero-saturation linear path):
     *  1) Cubic Catmull-Rom resample to 48kHz stereo
     *  2) 65Hz 1st-order high-pass filter (removes DC offset & sub-bass rumble)
     *  3) Active-speech RMS loudness normalization to -19 dBFS, strictly peak-capped
     *     at 0.78 (-2.1 dBFS) so speech transients never saturate or clip
     *  4) 10ms fade-in / 14ms fade-out micro-declick (100% linear, zero waveshaping)
     */
    private fun masterNarrationClipToTargetStereo(pcm: ByteArray, srcRate: Int, srcChannels: Int): ByteArray {
        val stereo = resampleToTargetStereo(pcm, srcRate, srcChannels)
        val numFrames = stereo.size / 4
        if (numFrames <= 0) return stereo

        val bb = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN)
        val lArr = DoubleArray(numFrames)
        val rArr = DoubleArray(numFrames)

        // 1st-order ~65Hz high-pass @ 48kHz
        val hpAlpha = 0.9915
        var prevInL = 0.0
        var prevOutL = 0.0
        var prevInR = 0.0
        var prevOutR = 0.0
        var activeEnergy = 0.0
        var activeCount = 0
        var maxPeak = 0.01

        for (i in 0 until numFrames) {
            val inL = bb.getShort(i * 4).toDouble() / 32768.0
            val inR = bb.getShort(i * 4 + 2).toDouble() / 32768.0
            val hpL = hpAlpha * (prevOutL + inL - prevInL)
            val hpR = hpAlpha * (prevOutR + inR - prevInR)
            prevInL = inL
            prevOutL = hpL
            prevInR = inR
            prevOutR = hpR
            lArr[i] = hpL
            rArr[i] = hpR

            val p = kotlin.math.max(kotlin.math.abs(hpL), kotlin.math.abs(hpR))
            if (p > maxPeak) maxPeak = p

            val mono = 0.5 * (hpL + hpR)
            if (kotlin.math.abs(mono) > 0.014) {
                activeEnergy += mono * mono
                activeCount++
            }
        }

        val targetRms = 0.112 // ~ -19 dBFS clean spoken headroom
        val rawGain = if (activeCount > (TARGET_SAMPLE_RATE / 10)) {
            val activeRms = kotlin.math.sqrt(activeEnergy / activeCount).coerceAtLeast(0.008)
            (targetRms / activeRms).coerceIn(0.60, 1.85)
        } else {
            1.0
        }
        // Strictly cap gain so the loudest spoken plosive stays <= 0.78 (-2.1 dBFS): zero clipping
        val gain = minOf(rawGain, 0.78 / maxPeak)

        val fadeInFrames = minOf(numFrames / 4, (0.010 * TARGET_SAMPLE_RATE).roundToInt())
        val fadeOutFrames = minOf(numFrames / 4, (0.014 * TARGET_SAMPLE_RATE).roundToInt())

        for (i in 0 until numFrames) {
            var env = 1.0
            if (fadeInFrames > 0 && i < fadeInFrames) {
                env *= 0.5 * (1.0 - kotlin.math.cos(Math.PI * i / fadeInFrames))
            }
            if (fadeOutFrames > 0 && i >= numFrames - fadeOutFrames) {
                val rem = (numFrames - 1 - i).coerceAtLeast(0)
                env *= 0.5 * (1.0 - kotlin.math.cos(Math.PI * rem / fadeOutFrames))
            }
            val sL = (lArr[i] * gain * env * 32767.0).roundToInt().coerceIn(-32768, 32767)
            val sR = (rArr[i] * gain * env * 32767.0).roundToInt().coerceIn(-32768, 32767)
            bb.putShort(i * 4, sL.toShort())
            bb.putShort(i * 4 + 2, sR.toShort())
        }
        return stereo
    }

    /** 4-point Catmull-Rom cubic resample 16-bit PCM (mono or stereo, any rate) to target Stereo. */
    private fun resampleToTargetStereo(pcm: ByteArray, srcRate: Int, srcChannels: Int): ByteArray {
        val safeCh = if (srcChannels >= 2) 2 else 1
        val srcFrames = pcm.size / (safeCh * 2)
        return resampleChunkToTargetStereo(pcm, srcFrames, srcRate, safeCh, TARGET_SAMPLE_RATE)
    }

    private fun cubicHermite(y0: Double, y1: Double, y2: Double, y3: Double, mu: Double): Double {
        val mu2 = mu * mu
        val a0 = -0.5 * y0 + 1.5 * y1 - 1.5 * y2 + 0.5 * y3
        val a1 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3
        val a2 = -0.5 * y0 + 0.5 * y2
        val a3 = y1
        return a0 * mu * mu2 + a1 * mu2 + a2 * mu + a3
    }

    internal fun resampleChunkToTargetStereo(
        pcm: ByteArray,
        srcFrames: Int,
        srcRate: Int,
        srcChannels: Int,
        targetRate: Int = TARGET_SAMPLE_RATE
    ): ByteArray {
        val safeRate = if (srcRate > 0) srcRate else 22050
        val safeCh = if (srcChannels >= 2) 2 else 1
        val srcFrameBytes = safeCh * 2
        if (srcFrames <= 0) return ByteArray(0)

        if (safeRate == targetRate && safeCh == TARGET_CHANNELS) {
            return pcm.copyOf(srcFrames * srcFrameBytes)
        }

        val srcBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val dstFrames = maxOf(1, ((srcFrames.toLong() * targetRate) / safeRate).toInt())
        val dst = ByteArray(dstFrames * TARGET_CHANNELS * 2)
        val dstBuf = ByteBuffer.wrap(dst).order(ByteOrder.LITTLE_ENDIAN)
        val ratio = safeRate.toDouble() / targetRate.toDouble()

        for (i in 0 until dstFrames) {
            val pos = i * ratio
            val idx1 = pos.toInt().coerceIn(0, srcFrames - 1)
            val idx0 = (idx1 - 1).coerceIn(0, srcFrames - 1)
            val idx2 = (idx1 + 1).coerceIn(0, srcFrames - 1)
            val idx3 = (idx1 + 2).coerceIn(0, srcFrames - 1)
            val frac = pos - idx1

            if (safeCh == 1) {
                val v = cubicHermite(
                    srcBuf.getShort(idx0 * 2).toDouble(),
                    srcBuf.getShort(idx1 * 2).toDouble(),
                    srcBuf.getShort(idx2 * 2).toDouble(),
                    srcBuf.getShort(idx3 * 2).toDouble(),
                    frac
                ).roundToInt().coerceIn(-32768, 32767).toShort()
                dstBuf.putShort(v)
                dstBuf.putShort(v)
            } else {
                val l = cubicHermite(
                    srcBuf.getShort(idx0 * 4).toDouble(),
                    srcBuf.getShort(idx1 * 4).toDouble(),
                    srcBuf.getShort(idx2 * 4).toDouble(),
                    srcBuf.getShort(idx3 * 4).toDouble(),
                    frac
                ).roundToInt().coerceIn(-32768, 32767).toShort()
                val r = cubicHermite(
                    srcBuf.getShort(idx0 * 4 + 2).toDouble(),
                    srcBuf.getShort(idx1 * 4 + 2).toDouble(),
                    srcBuf.getShort(idx2 * 4 + 2).toDouble(),
                    srcBuf.getShort(idx3 * 4 + 2).toDouble(),
                    frac
                ).roundToInt().coerceIn(-32768, 32767).toShort()
                dstBuf.putShort(l)
                dstBuf.putShort(r)
            }
        }
        return dst
    }

    private fun encodeAacAudioFromFile(
        pcmFile: File,
        sampleRate: Int,
        channels: Int,
        outFile: File,
        onAudioProgress: (Double) -> Unit = {}
    ) {
        val bytesPerFrame = maxOf(2, channels * 2)
        val totalBytes = pcmFile.length() - (pcmFile.length() % bytesPerFrame)
        val chunkBuf = ByteArray(4096)

        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var codecStarted = false
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            codecStarted = true

            val bufferInfo = MediaCodec.BufferInfo()
            var bytesReadTotal = 0L
            var totalSamples = 0L
            var inputDone = false
            var outputDone = false
            var idleRetries = 0
            var lastReportedStep = -1

            pcmFile.inputStream().buffered().use { input ->
                while (!outputDone) {
                    var didWork = false
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(5_000)
                        if (inIdx >= 0) {
                            didWork = true
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val remainingFile = totalBytes - bytesReadTotal
                            if (remainingFile <= 0L) {
                                codec.queueInputBuffer(
                                    inIdx, 0, 0,
                                    (totalSamples * 1_000_000L) / sampleRate,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val maxToRead = minOf(inBuf.remaining(), minOf(chunkBuf.size, remainingFile.toInt()))
                                val alignedToRead = maxToRead - (maxToRead % bytesPerFrame)
                                val n = if (alignedToRead > 0) input.read(chunkBuf, 0, alignedToRead) else -1
                                if (n <= 0) {
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0,
                                        (totalSamples * 1_000_000L) / sampleRate,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    val validN = n - (n % bytesPerFrame)
                                    inBuf.put(chunkBuf, 0, validN)
                                    val ptsUs = (totalSamples * 1_000_000L) / sampleRate
                                    codec.queueInputBuffer(inIdx, 0, validN, ptsUs, 0)
                                    bytesReadTotal += validN
                                    totalSamples += (validN / bytesPerFrame)
                                    val step = if (totalBytes > 0) ((bytesReadTotal * 10L) / totalBytes).toInt() else 10
                                    if (step != lastReportedStep) {
                                        lastReportedStep = step
                                        onAudioProgress(bytesReadTotal.toDouble() / maxOf(1L, totalBytes))
                                    }
                                }
                            }
                        }
                    }

                    while (true) {
                        val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (inputDone) 10_000 else 0)
                        when {
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                didWork = true
                                if (!muxerStarted) {
                                    trackIndex = muxer.addTrack(codec.outputFormat)
                                    muxer.start()
                                    muxerStarted = true
                                }
                            }
                            outIdx >= 0 -> {
                                didWork = true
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

                    if (!didWork) {
                        idleRetries++
                        if (inputDone && idleRetries > 60) {
                            outputDone = true
                        } else if (!inputDone && idleRetries > 400) {
                            throw RuntimeException("AAC encoder stalled without accepting input buffers.")
                        }
                    } else {
                        idleRetries = 0
                    }
                }
            }
        } finally {
            if (codecStarted) runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun quantize(v: Float): Float = (v.coerceIn(0f, 1f) * 25f).roundToInt() / 25f

    private fun computeSlideBeatState(
        tSec: Double,
        tInSlide: Double,
        tl: SlideTimeline?,
        slideIdx: Int
    ): SlideBeatState {
        if (tl == null) return SlideBeatState.FULL

        val leadEnd = tl.preRollSec
        // Tension rises cleanly right after narration begins and before the anticipation flip
        val tensionStart = leadEnd + 0.15
        val tensionDur = 0.55
        val rawTension = ((tInSlide - tensionStart) / tensionDur).toFloat().coerceIn(0f, 1f)

        // Dynamic Flip reveal triggers right at the SSML anticipation break (or ~48% speech)
        val flipStart = tl.flipTriggerSec
        val flipDur = 0.48
        val rawFlip = ((tInSlide - flipStart) / flipDur).toFloat().coerceIn(0f, 1f)

        // Staggered station/pillar/step reveals follow along across the second half of speech
        val postFlipEnd = maxOf(flipStart + 0.85, leadEnd + tl.speechDurSec - 0.35)
        val span = maxOf(0.6, postFlipEnd - (flipStart + 0.12))
        val d1 = ((tInSlide - (flipStart + 0.12)) / 0.38).toFloat().coerceIn(0f, 1f)
        val d2 = ((tInSlide - (flipStart + 0.12 + span * 0.36)) / 0.38).toFloat().coerceIn(0f, 1f)
        val d3 = ((tInSlide - (flipStart + 0.12 + span * 0.72)) / 0.38).toFloat().coerceIn(0f, 1f)

        // Gentle reflective glow ramps in as voice finishes into the 1.45s End Lull
        val lullStart = leadEnd + tl.speechDurSec
        val rawSettle = ((tInSlide - lullStart) / 0.50).toFloat().coerceIn(0f, 1f)

        val oldDim = 1f - 0.46f * SlideBeatState.easeOutCubic(rawFlip)
        val slideProg = (tInSlide / maxOf(0.5, tl.segDurSec)).toFloat().coerceIn(0f, 1f)

        return SlideBeatState(
            setupAlpha = 1f,
            tensionFocus = quantize(rawTension),
            flipProgress = quantize(rawFlip),
            detail1Alpha = quantize(d1),
            detail2Alpha = quantize(d2),
            detail3Alpha = quantize(d3),
            oldDimFactor = quantize(oldDim),
            settleGlow = quantize(rawSettle),
            slideProgress = slideProg,
            ambientTimeSec = tSec.toFloat(),
            kenBurnsZoomIn = (slideIdx % 2 == 0),
            isAnimatedFrame = true
        )
    }

    private fun encodeH264Video(
        slides: List<EpiphanySlide>,
        deckTitle: String,
        slideTheme: String,
        startOffsets: List<Double>,
        segDurs: List<Double>,
        totalDurationSec: Double,
        cues: List<CaptionCue>,
        fadeSec: Double,
        splashStyle: String,
        introDurationSec: Double = 0.0,
        outputFile: File,
        slideTimelines: List<SlideTimeline> = emptyList(),
        onSlideEntered: (Int, Int) -> Unit,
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
        val crossfadePaint = Paint(Paint.FILTER_BITMAP_FLAG)

        // Incoming slide initial Lead-In beat cache (max 2 bitmaps so crossfades are zero-jank)
        val incomingCache = LinkedHashMap<Int, Bitmap>(4, 0.75f, true)
        fun getIncomingLeadBitmap(idx: Int): Bitmap {
            incomingCache[idx]?.let { return it }
            val leadInBeat = SlideBeatState(
                setupAlpha = 1f,
                tensionFocus = 0f,
                flipProgress = 0f,
                detail1Alpha = 0f,
                detail2Alpha = 0f,
                detail3Alpha = 0f,
                oldDimFactor = 1f,
                settleGlow = 0f,
                slideProgress = 0f,
                kenBurnsZoomIn = (idx % 2 == 0),
                isAnimatedFrame = true
            )
            val rendered = NativeSlideRenderer.renderSlideBitmap(
                slide = slides[idx],
                slideIndexOneBased = idx + 1,
                totalSlides = slides.size,
                deckTitle = deckTitle,
                slideTheme = slideTheme,
                beatState = leadInBeat
            )
            incomingCache[idx] = rendered
            while (incomingCache.size > 2) {
                val eldestKey = incomingCache.entries.first().key
                incomingCache.remove(eldestKey)?.recycle()
            }
            return rendered
        }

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
                        if (eosRetries > 120) return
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
            var lastEntryAlpha = -1
            var lastCaption: String? = null
            var lastBeatState: SlideBeatState? = null
            var highestReportedSlide = -1

            for (frame in 0 until totalFrames) {
                val tSec = frame.toDouble() / FPS

                if (tSec < introDurationSec || slides.isEmpty()) {
                    IntroSplashGenerator.drawIntroFrame(canvas, splashStyle, tSec)
                    egl.uploadBitmap(compositeBmp)
                    lastSlideIdx = -1
                    lastEntryAlpha = -1
                    lastBeatState = null
                } else {
                    val slideIdx = findSlideIndex(tSec, startOffsets)
                    if (slideIdx > highestReportedSlide) {
                        highestReportedSlide = slideIdx
                        onSlideEntered(slideIdx, slides.size)
                    }

                    val segStart = startOffsets[slideIdx]
                    val segEnd = segStart + segDurs[slideIdx]
                    val fadeAlpha = if (fadeSec > 0.0 && slideIdx < slides.lastIndex && tSec >= segEnd - fadeSec) {
                        (((tSec - (segEnd - fadeSec)) / fadeSec).coerceIn(0.0, 1.0) * 255.0).roundToInt()
                    } else {
                        0
                    }
                    val entryFadeDur = minOf(0.35, fadeSec)
                    val entryAlpha = if (introDurationSec > 0.0 && entryFadeDur > 0.0 && slideIdx == 0 && tSec < introDurationSec + entryFadeDur) {
                        (((tSec - introDurationSec) / entryFadeDur).coerceIn(0.0, 1.0) * 255.0).roundToInt()
                    } else {
                        255
                    }
                    val beatState = computeSlideBeatState(tSec, tSec - segStart, slideTimelines.getOrNull(slideIdx), slideIdx)
                    val activeCaption = cues.firstOrNull { tSec >= it.startSec && tSec <= it.endSec }?.text

                    val needsRedraw = (slideIdx != lastSlideIdx) ||
                        (fadeAlpha != lastFadeAlpha) ||
                        (entryAlpha != lastEntryAlpha) ||
                        (beatState != lastBeatState) ||
                        (activeCaption != lastCaption)

                    if (needsRedraw) {
                        canvas.drawColor(Color.BLACK)
                        val pTrans = fadeAlpha / 255f
                        val pEase = 0.5f - 0.5f * kotlin.math.cos(kotlin.math.PI.toFloat() * pTrans)
                        if (entryAlpha > 0) {
                            canvas.save()
                            if (fadeAlpha > 0 && slideIdx + 1 < slides.size) {
                                // Smooth documentary exit glide & subtle zoom-out
                                val outScale = 1.0f + 0.032f * pEase
                                canvas.translate(-68f * pEase, 0f)
                                canvas.scale(outScale, outScale, WIDTH * 0.5f, HEIGHT * 0.5f)
                            }
                            NativeSlideRenderer.drawSlide(
                                canvas = canvas,
                                slide = slides[slideIdx].copy(slideNumber = slideIdx + 1),
                                totalSlides = slides.size,
                                deckTitle = deckTitle,
                                slideTheme = slideTheme,
                                beatState = beatState
                            )
                            canvas.restore()
                            if (fadeAlpha > 0 && slideIdx + 1 < slides.size) {
                                canvas.drawColor(Color.argb((pEase * 170f).roundToInt().coerceIn(0, 255), 8, 10, 14))
                            }
                            if (entryAlpha < 255) {
                                // Smooth dark veil fade-in right after opening splash
                                canvas.drawColor(Color.argb(255 - entryAlpha, 0, 0, 0))
                            }
                        }
                        if (fadeAlpha > 0 && slideIdx + 1 < slides.size) {
                            // Incoming slide glides cleanly from right with subtle settle zoom
                            crossfadePaint.alpha = (pEase * 255f).roundToInt().coerceIn(0, 255)
                            canvas.save()
                            val inScale = 1.048f - 0.048f * pEase
                            canvas.translate(68f * (1f - pEase), 0f)
                            canvas.scale(inScale, inScale, WIDTH * 0.5f, HEIGHT * 0.5f)
                            canvas.drawBitmap(getIncomingLeadBitmap(slideIdx + 1), 0f, 0f, crossfadePaint)
                            canvas.restore()

                            // Warm documentary film light-leak sweep peaking mid-transition
                            val sweepAlpha = (kotlin.math.sin(kotlin.math.PI.toFloat() * pTrans) * 58f).roundToInt().coerceIn(0, 90)
                            if (sweepAlpha > 2) {
                                val sweepX = -260f + pTrans * (WIDTH + 520f)
                                val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    shader = android.graphics.LinearGradient(
                                        sweepX - 240f, 0f, sweepX + 240f, HEIGHT.toFloat(),
                                        intArrayOf(Color.TRANSPARENT, Color.argb(sweepAlpha, 245, 185, 86), Color.TRANSPARENT),
                                        floatArrayOf(0f, 0.5f, 1f),
                                        android.graphics.Shader.TileMode.CLAMP
                                    )
                                }
                                canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), sweepPaint)
                            }
                        }
                        if (!activeCaption.isNullOrBlank()) {
                            drawCaptionBar(canvas, activeCaption, captionTextPaint, captionBgPaint)
                        }
                        egl.uploadBitmap(compositeBmp)
                        lastSlideIdx = slideIdx
                        lastFadeAlpha = fadeAlpha
                        lastEntryAlpha = entryAlpha
                        lastBeatState = beatState
                        lastCaption = activeCaption
                    } else if (frame % (FPS * 2) == 0) {
                        // Refresh texture at every I-frame boundary using zero-alloc texSubImage2D
                        egl.uploadBitmap(compositeBmp)
                    }
                }

                val ptsNs = (frame * 1_000_000_000L) / FPS
                egl.drawFrame(ptsNs)
                drainEncoder(false)

                if (frame % (FPS * 2) == 0) {
                    onFrameProgress(frame.toDouble() / totalFrames)
                }
            }
            drainEncoder(true)
        } finally {
            incomingCache.values.forEach { it.recycle() }
            incomingCache.clear()
            compositeBmp.recycle()
            egl.release()
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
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

    private fun muxVideoAndAudio(videoFile: File, audioFile: File, outputMp4: File): String {
        val muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vExt = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
        val aExt = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }

        try {
            vExt.selectTrack(0)
            aExt.selectTrack(0)
            val vFmt = vExt.getTrackFormat(0)
            val aFmt = aExt.getTrackFormat(0)
            val vTrack = muxer.addTrack(vFmt)
            val aTrack = muxer.addTrack(aFmt)
            muxer.start()

            // 4 MB direct ByteBuffer ensures crisp 1920x1080 H.264 IDR keyframes NEVER exceed capacity
            // (previously 512 KB caused MediaExtractor.readSampleData to return -1 on Slide 2's keyframe!)
            val vMaxHint = if (vFmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) vFmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val bufCapacity = maxOf(4 * 1024 * 1024, vMaxHint + 65536)
            val buf = ByteBuffer.allocateDirect(bufCapacity)
            val info = MediaCodec.BufferInfo()

            fun copyTrack(ext: MediaExtractor, dstTrack: Int): Pair<Int, Long> {
                var count = 0
                var lastPtsUs = 0L
                while (true) {
                    buf.clear()
                    val size = ext.readSampleData(buf, 0)
                    if (size < 0) break
                    val samplePts = ext.sampleTime
                    if (samplePts < 0) break
                    buf.position(0)
                    buf.limit(size)
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = maxOf(lastPtsUs, samplePts)
                    info.flags = ext.sampleFlags
                    muxer.writeSampleData(dstTrack, buf, info)
                    lastPtsUs = info.presentationTimeUs
                    count++
                    if (!ext.advance()) break
                }
                return count to lastPtsUs
            }

            val (vFrames, vDurUs) = copyTrack(vExt, vTrack)
            val (aFrames, aDurUs) = copyTrack(aExt, aTrack)
            return "Muxed $vFrames video frames (${"%.1f".format(vDurUs / 1_000_000.0)}s) + $aFrames audio packets (${"%.1f".format(aDurUs / 1_000_000.0)}s)."
        } finally {
            vExt.release()
            aExt.release()
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    /**
     * OpenGL ES 2.0 + EGL14 surface uploader using initial texImage2D + zero-reallocation texSubImage2D
     * so 6,000+ 1080p frames never exhaust mobile GPU texture descriptors.
     */
    private class EglBitmapSurface(private val surface: Surface, width: Int, height: Int) {
        private val display: EGLDisplay
        private val context: EGLContext
        private val eglSurface: EGLSurface
        private val program: Int
        private val textureId: Int
        private val posLoc: Int
        private val texLoc: Int
        private val vertexBuffer: FloatBuffer
        private var textureInitialized = false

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
            if (!textureInitialized) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                textureInitialized = true
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            }
        }

        fun drawFrame(ptsNs: Long) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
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
            GLES20.glFlush()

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

package com.slidecast.studio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Musical MP3 Analyzer & Dynamic Structural Slicer ("Smart Fit") for Android.
 *
 * Mirrors app/bgm_slicer.py cleanly:
 *  - Streams MediaExtractor + MediaCodec in a single pass with tiny RAM (~20 floats/sec)
 *    to extract the RMS energy envelope, estimate BPM via onset autocorrelation,
 *    trim dead silence heads/tails, and locate the song's chorus/peak energy window.
 *  - Slices and equal-power crossfades segments (Opening -> Peak -> Natural Outro when longer,
 *    or Phrase-Matched Groove Extend + Natural Outro when shorter) so any track fits any
 *    presentation duration cohesively.
 */
object BgmSmartSlicer {

    const val HOP_SEC = 0.05
    const val TARGET_SAMPLE_RATE = 44100

    data class BgmSlice(
        val srcStartSec: Double,
        val srcEndSec: Double,
        val crossfadeInSec: Double,
        val role: String
    ) {
        val durationSec: Double get() = max(0.0, srcEndSec - srcStartSec)
    }

    data class BgmAnalysis(
        val durationSec: Double,
        val effectiveStartSec: Double,
        val effectiveEndSec: Double,
        val bpm: Double,
        val beatSec: Double,
        val peakTimeSec: Double,
        val rmsEnvelope: FloatArray,
        val hopSec: Double = HOP_SEC
    ) {
        val activeDurationSec: Double get() = max(0.0, effectiveEndSec - effectiveStartSec)
    }

    fun normalizeFitMode(raw: String?): String {
        val clean = raw?.trim()?.lowercase() ?: ""
        return if (clean in listOf("loop", "standard", "off", "linear")) "loop" else "smart"
    }

    private fun percentile(vals: FloatArray, q: Double): Double {
        if (vals.isEmpty()) return 0.0
        val sorted = vals.sortedArray()
        val idx = (q * (sorted.size - 1)).roundToInt().coerceIn(0, sorted.size - 1)
        return sorted[idx].toDouble()
    }

    private fun estimateBpm(rms: FloatArray, hopSec: Double): Double {
        val n = rms.size
        if (n < (6.0 / hopSec).roundToInt()) return 112.0

        val onset = DoubleArray(n)
        var sumO = 0.0
        for (i in 1 until n) {
            val d = (rms[i] - rms[i - 1]).toDouble()
            val v = if (d > 0.0) d else 0.0
            onset[i] = v
            sumO += v
        }
        val meanO = sumO / max(1, n)
        if (meanO <= 1e-7) return 112.0

        var bestBpm = 112.0
        var bestScore = -1.0
        var bpm = 68
        while (bpm <= 168) {
            val lag = max(2, ((60.0 / bpm) / hopSec).roundToInt())
            if (lag < n - 4) {
                var corr = 0.0
                val count = n - lag
                for (i in 0 until count) {
                    corr += (onset[i] - meanO) * (onset[i + lag] - meanO)
                }
                val prior = 1.0 - 0.14 * abs(bpm - 115.0) / 55.0
                val score = (corr / max(1, count)) * prior
                if (score > bestScore) {
                    bestScore = score
                    bestBpm = bpm.toDouble()
                }
            }
            bpm += 2
        }
        return bestBpm
    }

    fun analyzeRmsEnvelope(rmsEnvelope: FloatArray, durationSec: Double, hopSec: Double = HOP_SEC): BgmAnalysis {
        val dur = max(0.0, durationSec)
        if (rmsEnvelope.isEmpty() || dur <= 0.1) {
            return BgmAnalysis(dur, 0.0, dur, 112.0, 60.0 / 112.0, dur * 0.5, rmsEnvelope, hopSec)
        }

        val p95 = max(1e-6, percentile(rmsEnvelope, 0.95))
        val startThresh = p95 * 0.06
        val endThresh = p95 * 0.08

        var firstIdx = 0
        for (i in rmsEnvelope.indices) {
            if (rmsEnvelope[i] >= startThresh) {
                firstIdx = i
                break
            }
        }
        var lastIdx = rmsEnvelope.size - 1
        for (i in rmsEnvelope.indices.reversed()) {
            if (rmsEnvelope[i] >= endThresh) {
                lastIdx = i
                break
            }
        }

        var effStart = max(0.0, firstIdx * hopSec - 0.10)
        var effEnd = min(dur, (lastIdx + 1) * hopSec + 0.85)
        if (effEnd - effStart < min(3.0, dur * 0.5)) {
            effStart = 0.0
            effEnd = dur
        }

        val bpm = estimateBpm(rmsEnvelope, hopSec)
        val beatSec = 60.0 / bpm

        val winFrames = max(
            4,
            (min(max(2.0, 8.0 * beatSec), max(0.5, effEnd - effStart)) / hopSec).roundToInt()
        )
        var peakCenter = effStart + (effEnd - effStart) * 0.5
        if (winFrames < rmsEnvelope.size) {
            var running = 0.0
            for (i in 0 until winFrames) running += rmsEnvelope[i]
            var bestSum = running
            var bestStart = 0
            for (i in 1..(rmsEnvelope.size - winFrames)) {
                running += rmsEnvelope[i + winFrames - 1] - rmsEnvelope[i - 1]
                if (running > bestSum) {
                    bestSum = running
                    bestStart = i
                }
            }
            peakCenter = ((bestStart + winFrames * 0.5) * hopSec).coerceIn(effStart, effEnd)
        }

        return BgmAnalysis(
            durationSec = dur,
            effectiveStartSec = (effStart * 1000.0).roundToInt() / 1000.0,
            effectiveEndSec = (effEnd * 1000.0).roundToInt() / 1000.0,
            bpm = (bpm * 10.0).roundToInt() / 10.0,
            beatSec = (beatSec * 10000.0).roundToInt() / 10000.0,
            peakTimeSec = (peakCenter * 1000.0).roundToInt() / 1000.0,
            rmsEnvelope = rmsEnvelope,
            hopSec = hopSec
        )
    }

    /**
     * Streams any MP3/AAC/M4A/WAV through MediaExtractor + MediaCodec and builds the 50ms RMS envelope
     * in-flight with minimal heap usage.
     */
    fun analyzeAudioFile(audioFile: File): BgmAnalysis {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var trackIdx = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    trackIdx = i
                    inputFormat = fmt
                    break
                }
            }
            require(trackIdx >= 0 && inputFormat != null) { "No audio track found in ${audioFile.name}." }
            extractor.selectTrack(trackIdx)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val reportedDurSec = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
            } else 0.0

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            codecStarted = true

            val rmsBuckets = ArrayList<Float>(4096)
            var hopFrames = max(1, (sampleRate * HOP_SEC).roundToInt())
            var curFramesInHop = 0
            var curEnergyAcc = 0.0
            var totalFramesDecoded = 0L

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleRetries = 0
            var tempChunk = ByteArray(16384)

            while (!outputDone) {
                var didWork = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        didWork = true
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sz = extractor.readSampleData(inBuf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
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
                                hopFrames = max(1, (sampleRate * HOP_SEC).roundToInt())
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            didWork = true
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            if (info.size > 0) {
                                if (tempChunk.size < info.size) tempChunk = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.get(tempChunk, 0, info.size)
                                val safeCh = max(1, channels)
                                val frameBytes = safeCh * 2
                                val frames = info.size / frameBytes
                                val bb = ByteBuffer.wrap(tempChunk, 0, frames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
                                for (f in 0 until frames) {
                                    var mono = 0.0
                                    for (c in 0 until safeCh) {
                                        mono += bb.getShort().toInt() / 32768.0
                                    }
                                    mono /= safeCh
                                    curEnergyAcc += mono * mono
                                    curFramesInHop++
                                    totalFramesDecoded++
                                    if (curFramesInHop >= hopFrames) {
                                        rmsBuckets.add(sqrt(curEnergyAcc / curFramesInHop).toFloat())
                                        curEnergyAcc = 0.0
                                        curFramesInHop = 0
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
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
            if (curFramesInHop > 0) {
                rmsBuckets.add(sqrt(curEnergyAcc / curFramesInHop).toFloat())
            }
            val actualDur = max(reportedDurSec, totalFramesDecoded.toDouble() / max(1, sampleRate))
            return analyzeRmsEnvelope(rmsBuckets.toFloatArray(), actualDur, HOP_SEC)
        } finally {
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun snapCutToMusicalPocket(
        analysis: BgmAnalysis,
        targetT: Double,
        lo: Double,
        hi: Double,
        searchRadius: Double
    ): Double {
        val loC = max(0.0, lo)
        val hiC = min(analysis.durationSec, hi)
        if (hiC <= loC + 0.05) return targetT.coerceIn(min(loC, hiC), max(loC, hiC))
        val clamped = targetT.coerceIn(loC, hiC)
        val env = analysis.rmsEnvelope
        if (env.size < 4) return clamped

        val sLo = max(loC, clamped - searchRadius)
        val sHi = min(hiC, clamped + searchRadius)
        val iLo = (sLo / analysis.hopSec).roundToInt().coerceIn(1, env.size - 2)
        val iHi = (sHi / analysis.hopSec).roundToInt().coerceIn(iLo, env.size - 2)

        var bestIdx = (clamped / analysis.hopSec).roundToInt().coerceIn(iLo, iHi)
        var bestCost = Double.POSITIVE_INFINITY
        val beat = max(0.25, analysis.beatSec)

        for (i in iLo..iHi) {
            val t = i * analysis.hopSec
            val transient = abs(env[i + 1] - env[i - 1]).toDouble()
            val distPen = abs(t - clamped) / max(0.5, searchRadius)
            val beatPhase = abs(((t - analysis.effectiveStartSec) % beat) / beat - 0.5) * 2.0
            val beatPen = 1.0 - beatPhase
            val cost = transient * 2.2 + env[i] * 0.45 + distPen * 0.25 + beatPen * 0.22
            if (cost < bestCost) {
                bestCost = cost
                bestIdx = i
            }
        }
        return ((bestIdx * analysis.hopSec).coerceIn(loC, hiC) * 1000.0).roundToInt() / 1000.0
    }

    private fun findHighestEnergyWindow(
        analysis: BgmAnalysis,
        searchLo: Double,
        searchHi: Double,
        winDur: Double
    ): Double {
        if (searchHi - searchLo <= winDur + 0.1 || analysis.rmsEnvelope.isEmpty()) {
            return searchLo.coerceAtMost(max(searchLo, searchHi - winDur))
        }
        val hop = analysis.hopSec
        val env = analysis.rmsEnvelope
        val w = max(2, (winDur / hop).roundToInt())
        val iMin = (searchLo / hop).roundToInt().coerceIn(0, env.size - 1)
        val iMax = ((searchHi - winDur) / hop).roundToInt().coerceIn(iMin, max(iMin, env.size - w))
        if (iMax <= iMin) return (searchLo * 1000.0).roundToInt() / 1000.0

        var curSum = 0.0
        for (i in iMin until (iMin + w)) curSum += env[i]
        var bestSum = curSum
        var bestI = iMin
        for (i in (iMin + 1)..iMax) {
            curSum += env[i + w - 1] - env[i - 1]
            if (curSum > bestSum) {
                bestSum = curSum
                bestI = i
            }
        }
        val rawStart = bestI * hop
        return snapCutToMusicalPocket(
            analysis,
            rawStart,
            searchLo,
            max(searchLo, searchHi - winDur),
            min(1.2, analysis.beatSec * 2.0)
        )
    }

    private fun fixFinalSliceDuration(
        slices: List<BgmSlice>,
        targetDurationSec: Double,
        maxSrcDur: Double
    ): List<BgmSlice> {
        if (slices.isEmpty()) return slices
        val actual = slices.sumOf { it.durationSec } - slices.sumOf { it.crossfadeInSec }
        val delta = targetDurationSec - actual
        if (abs(delta) < 0.002) return slices

        val last = slices.last()
        var newStart = last.srcStartSec
        var newEnd = last.srcEndSec + delta
        if (newEnd > maxSrcDur) {
            val shift = newEnd - maxSrcDur
            newEnd = maxSrcDur
            newStart = max(0.0, newStart - shift)
        }
        if (newEnd - newStart <= last.crossfadeInSec + 0.25) {
            newStart = max(0.0, newEnd - (last.crossfadeInSec + 0.25))
        }
        val updated = slices.dropLast(1).toMutableList()
        updated.add(
            BgmSlice(
                srcStartSec = (newStart * 1000.0).roundToInt() / 1000.0,
                srcEndSec = (newEnd * 1000.0).roundToInt() / 1000.0,
                crossfadeInSec = (last.crossfadeInSec * 1000.0).roundToInt() / 1000.0,
                role = last.role
            )
        )
        return updated
    }

    fun planSlices(
        analysis: BgmAnalysis,
        targetDurationSec: Double,
        mode: String = "smart"
    ): List<BgmSlice> {
        val target = max(0.5, targetDurationSec)
        val dur = max(0.5, analysis.durationSec)
        val cleanMode = normalizeFitMode(mode)

        if (cleanMode == "loop" || dur < 4.0) {
            if (dur >= target) {
                return listOf(BgmSlice(0.0, (target * 1000.0).roundToInt() / 1000.0, 0.0, "full"))
            }
            val list = mutableListOf<BgmSlice>()
            var covered = 0.0
            while (covered < target - 0.01) {
                val seg = min(dur, target - covered)
                list.add(BgmSlice(0.0, (seg * 1000.0).roundToInt() / 1000.0, 0.0, "full"))
                covered += seg
            }
            return list
        }

        val head = analysis.effectiveStartSec
        val tail = max(head + 2.0, min(dur, analysis.effectiveEndSec))
        val active = tail - head

        if (active >= target && (active - target <= 2.2 || dur <= target + 2.2)) {
            val endT = min(dur, head + target)
            val startT = max(0.0, endT - target)
            return listOf(
                BgmSlice(
                    (startT * 1000.0).roundToInt() / 1000.0,
                    (endT * 1000.0).roundToInt() / 1000.0,
                    0.0,
                    "full"
                )
            )
        }

        val xf = minOf(1.5, max(0.65, 2.0 * analysis.beatSec), target * 0.16)

        if (active > target) {
            if (target <= 20.0 || active < target + 4.5) {
                val outroLen = max(xf + 1.2, min(active * 0.42, target * 0.34 + xf * 0.5))
                val outroStart = snapCutToMusicalPocket(
                    analysis,
                    tail - outroLen,
                    head + min(3.0, active * 0.25),
                    tail - (xf + 1.0),
                    min(1.4, analysis.beatSec * 2.0)
                )
                val actualOutroLen = tail - outroStart
                val bodyLen = max(xf + 1.0, target + xf - actualOutroLen)
                if (head + bodyLen <= outroStart + 0.5) {
                    val bodyStart = findHighestEnergyWindow(analysis, head, outroStart, bodyLen)
                    val list = listOf(
                        BgmSlice(roundMs(bodyStart), roundMs(bodyStart + bodyLen), 0.0, "peak"),
                        BgmSlice(roundMs(outroStart), roundMs(tail), roundMs(xf), "outro")
                    )
                    return fixFinalSliceDuration(list, target, dur)
                }
                return listOf(BgmSlice(roundMs(head), roundMs(min(dur, head + target)), 0.0, "full"))
            }

            // 3-chapter condense: Opening -> Climax Peak -> Natural Outro
            val totalNeeded = target + 2.0 * xf
            val openTarget = max(xf + 1.5, totalNeeded * 0.27)
            val outroTarget = max(xf + 1.5, totalNeeded * 0.27)

            val openEnd = snapCutToMusicalPocket(
                analysis,
                head + openTarget,
                head + xf + 1.2,
                tail - xf * 2.5 - 3.0,
                min(1.5, analysis.beatSec * 2.0)
            )
            val outroStart = snapCutToMusicalPocket(
                analysis,
                tail - outroTarget,
                openEnd + xf + 2.0,
                tail - (xf + 1.2),
                min(1.5, analysis.beatSec * 2.0)
            )

            val openLen = openEnd - head
            val outroLen = tail - outroStart
            val peakLen = max(xf * 2.0 + 1.0, target + 2.0 * xf - openLen - outroLen)

            if (outroStart - openEnd >= peakLen + 0.2) {
                val peakStart = findHighestEnergyWindow(analysis, openEnd, outroStart, peakLen)
                val list = listOf(
                    BgmSlice(roundMs(head), roundMs(openEnd), 0.0, "opening"),
                    BgmSlice(roundMs(peakStart), roundMs(peakStart + peakLen), roundMs(xf), "peak"),
                    BgmSlice(roundMs(outroStart), roundMs(tail), roundMs(xf), "outro")
                )
                return fixFinalSliceDuration(list, target, dur)
            }

            val list = listOf(
                BgmSlice(roundMs(head), roundMs(min(outroStart + 0.5, head + target + xf - outroLen)), 0.0, "opening"),
                BgmSlice(roundMs(outroStart), roundMs(tail), roundMs(xf), "outro")
            )
            return fixFinalSliceDuration(list, target, dur)
        }

        // Song is SHORTER than presentation: Phrase-matched groove extend + Natural Outro
        val barSec = max(1.2, 4.0 * analysis.beatSec)
        val xfExt = minOf(1.1, max(0.45, analysis.beatSec), active * 0.14)
        val outroLen = min(active * 0.35, max(xfExt + 1.5, min(10.0, target * 0.25)))
        val outroStart = snapCutToMusicalPocket(
            analysis,
            tail - outroLen,
            head + max(1.5, active * 0.35),
            tail - xfExt - 1.0,
            min(1.2, analysis.beatSec * 2.0)
        )
        val actualOutro = tail - outroStart
        val coreStart = snapCutToMusicalPocket(
            analysis,
            head + min(active * 0.22, max(1.5, barSec)),
            head + 0.5,
            max(head + 0.8, outroStart - max(2.2, xfExt * 2.2)),
            min(1.2, analysis.beatSec * 2.0)
        )
        val coreEnd = outroStart
        val coreLen = coreEnd - coreStart

        val slicesExt = mutableListOf(BgmSlice(roundMs(head), roundMs(coreEnd), 0.0, "opening"))
        var covered = coreEnd - head

        while ((target - covered) > (actualOutro - xfExt + 0.35)) {
            val remainingBeforeOutro = (target - covered) - (actualOutro - xfExt)
            val netStep = max(0.8, coreLen - xfExt)
            if (remainingBeforeOutro >= netStep || coreLen <= xfExt + 1.5) {
                slicesExt.add(BgmSlice(roundMs(coreStart), roundMs(coreEnd), roundMs(xfExt), "groove"))
                covered += coreLen - xfExt
            } else {
                val neededDur = max(xfExt + 0.8, remainingBeforeOutro + xfExt)
                val partialEnd = min(coreEnd, coreStart + neededDur)
                slicesExt.add(BgmSlice(roundMs(coreStart), roundMs(partialEnd), roundMs(xfExt), "groove"))
                covered += (partialEnd - coreStart) - xfExt
                break
            }
        }
        slicesExt.add(BgmSlice(roundMs(outroStart), roundMs(tail), roundMs(xfExt), "outro"))
        return fixFinalSliceDuration(slicesExt, target, dur)
    }

    fun describePlan(
        analysis: BgmAnalysis,
        slices: List<BgmSlice>,
        targetDurationSec: Double,
        mode: String = "smart"
    ): String {
        val clean = normalizeFitMode(mode)
        val bpmTag = "~${analysis.bpm.roundToInt()} BPM"
        if (clean == "loop") {
            return "Standard mode ($bpmTag, plays from 0:00 to ${targetDurationSec.roundToInt()}s)"
        }
        if (slices.size <= 1) {
            return "Precision trimmed ($bpmTag) to ${targetDurationSec.roundToInt()}s"
        }
        val roles = slices.joinToString(" -> ") {
            it.role.replaceFirstChar { ch -> ch.uppercaseChar() }
        }
        return if (analysis.activeDurationSec > targetDurationSec) {
            "Smart-sliced ${slices.size} chapters ($bpmTag: $roles) -> ${targetDurationSec.roundToInt()}s"
        } else {
            "Extended groove + Outro ($bpmTag, ${slices.size} sections) -> ${targetDurationSec.roundToInt()}s"
        }
    }

    /**
     * Stitches pre-decoded 44.1kHz stereo slice PCM buffers together using equal-power (cos/sin)
     * crossfades so the final stereo buffer matches [targetDurationSec] to the exact sample.
     */
    fun stitchSlicedStereo44k(
        slicePcms: List<ByteArray>,
        slices: List<BgmSlice>,
        targetDurationSec: Double,
        sampleRate: Int = TARGET_SAMPLE_RATE
    ): ByteArray {
        val totalFrames = max(1, (targetDurationSec * sampleRate).roundToInt())
        if (slicePcms.isEmpty() || slices.isEmpty()) return ByteArray(0)

        val outL = DoubleArray(totalFrames)
        val outR = DoubleArray(totalFrames)
        var cursorFrame = 0

        for (idx in slices.indices) {
            val pcm = slicePcms.getOrNull(idx) ?: continue
            val sFrames = pcm.size / 4
            if (sFrames <= 0) continue
            val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            val xfFrames = if (idx == 0) 0 else minOf(
                (slices[idx].crossfadeInSec * sampleRate).roundToInt().coerceAtLeast(0),
                sFrames / 2,
                cursorFrame
            )
            val writeStart = max(0, cursorFrame - xfFrames)
            for (i in 0 until sFrames) {
                val dst = writeStart + i
                if (dst >= totalFrames) break
                val sl = bb.getShort(i * 4).toDouble()
                val sr = bb.getShort(i * 4 + 2).toDouble()
                if (xfFrames > 0 && i < xfFrames) {
                    val u = i.toDouble() / xfFrames.toDouble()
                    val fadeOutPrev = cos(u * PI * 0.5)
                    val fadeInNext = sin(u * PI * 0.5)
                    outL[dst] = outL[dst] * fadeOutPrev + sl * fadeInNext
                    outR[dst] = outR[dst] * fadeOutPrev + sr * fadeInNext
                } else {
                    outL[dst] = sl
                    outR[dst] = sr
                }
            }
            cursorFrame = min(totalFrames, writeStart + sFrames)
        }

        val outBytes = ByteArray(totalFrames * 4)
        val outBb = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            outBb.putShort(outL[i].roundToInt().coerceIn(-32768, 32767).toShort())
            outBb.putShort(outR[i].roundToInt().coerceIn(-32768, 32767).toShort())
        }
        return outBytes
    }

    /**
     * Single-pass streaming decode of ONLY the chosen [slices] intervals from [audioFile] into
     * 44.1kHz stereo PCM, then crossfades them together cleanly into [targetDurationSec].
     */
    fun decodeAndAssembleSlicedStereo44k(
        audioFile: File,
        slices: List<BgmSlice>,
        targetDurationSec: Double,
        targetSampleRate: Int = TARGET_SAMPLE_RATE
    ): ByteArray {
        if (slices.isEmpty()) return ByteArray(0)
        val maxNeededEndSec = slices.maxOf { it.srcEndSec } + 0.15

        val sliceStreams = Array(slices.size) { ByteArrayOutputStream() }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var trackIdx = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    trackIdx = i
                    inputFormat = fmt
                    break
                }
            }
            if (trackIdx < 0 || inputFormat == null) return ByteArray(0)
            extractor.selectTrack(trackIdx)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            codecStarted = true

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleRetries = 0
            var totalSrcFrames = 0L
            var chunkBuf = ByteArray(16384)

            while (!outputDone) {
                var didWork = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        didWork = true
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sz = extractor.readSampleData(inBuf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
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
                                val safeRate = max(8000, sampleRate)
                                val safeCh = if (channels >= 2) 2 else 1
                                val frameBytes = safeCh * 2
                                val framesInChunk = info.size / frameBytes
                                val chunkStartSec = totalSrcFrames.toDouble() / safeRate
                                val chunkEndSec = (totalSrcFrames + framesInChunk).toDouble() / safeRate

                                if (chunkStartSec <= maxNeededEndSec) {
                                    // Check if ANY slice wants part of [chunkStartSec, chunkEndSec]
                                    var anyOverlap = false
                                    for (s in slices) {
                                        if (chunkEndSec > s.srcStartSec && chunkStartSec < s.srcEndSec) {
                                            anyOverlap = true
                                            break
                                        }
                                    }
                                    if (anyOverlap) {
                                        if (chunkBuf.size < info.size) chunkBuf = ByteArray(info.size)
                                        outBuf.position(info.offset)
                                        outBuf.get(chunkBuf, 0, info.size)
                                        val resampled = MediaCodecVideoAssembler.resampleChunkToTargetStereo(
                                            chunkBuf, framesInChunk, safeRate, safeCh, targetSampleRate
                                        )
                                        val resampledFrames = resampled.size / 4
                                        val chunkDur = framesInChunk.toDouble() / safeRate
                                        for (sIdx in slices.indices) {
                                            val s = slices[sIdx]
                                            if (chunkEndSec <= s.srcStartSec || chunkStartSec >= s.srcEndSec) continue
                                            val ovStart = max(chunkStartSec, s.srcStartSec)
                                            val ovEnd = min(chunkEndSec, s.srcEndSec)
                                            val f0 = (((ovStart - chunkStartSec) / max(1e-6, chunkDur)) * resampledFrames)
                                                .roundToInt().coerceIn(0, resampledFrames)
                                            val f1 = (((ovEnd - chunkStartSec) / max(1e-6, chunkDur)) * resampledFrames)
                                                .roundToInt().coerceIn(f0, resampledFrames)
                                            if (f1 > f0) {
                                                sliceStreams[sIdx].write(resampled, f0 * 4, (f1 - f0) * 4)
                                            }
                                        }
                                    }
                                }
                                totalSrcFrames += framesInChunk
                                if (chunkStartSec > maxNeededEndSec) {
                                    outputDone = true
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                                break
                            }
                            if (outputDone) break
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
        } finally {
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }

        val pcms = sliceStreams.map { it.toByteArray() }
        return stitchSlicedStereo44k(pcms, slices, targetDurationSec, targetSampleRate)
    }

    private fun roundMs(v: Double): Double = (v * 1000.0).roundToInt() / 1000.0
}

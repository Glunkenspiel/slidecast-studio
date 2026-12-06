package com.slidecast.studio

import org.junit.Assert.assertEquals
import org.junit.Test

class EdgeTtsTokenTest {
    @Test
    fun secMsGecV2MatchesEdgeTtsReference() {
        val actual = EdgeTtsClient.generateSecMsGecV2(1700000000L)
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            actual
        )
    }

    @Test
    fun ssmlBreakBeatsAreParsedAndStrippedFromCaptions() {
        val raw = "We all fall into this habit. <break time=\"1.5s\"/> What if we flipped it? <break time='2.0s'/> Everything gets lighter."
        val beats = AndroidTtsEngine.splitSsmlBeats(raw)
        assertEquals(3, beats.size)
        assertEquals("We all fall into this habit.", beats[0].first)
        assertEquals(1.5, beats[0].second, 0.001)
        assertEquals("What if we flipped it?", beats[1].first)
        assertEquals(2.0, beats[1].second, 0.001)
        assertEquals("Everything gets lighter.", beats[2].first)

        val cues = AndroidTtsEngine.buildProportionalCues(raw, 10.0)
        assert(cues.none { it.text.contains("<break") })
    }

    @Test
    fun videoFileNameMatchesTitleFollowedByTimestamp() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 6, 9, 5, 42)
        }
        val actual = MainActivity.buildVideoFileName("AI Conveyor Belt: Flip?", cal.time)
        assertEquals("AI Conveyor Belt Flip 2026 12 06 09 05.mp4", actual)

        val fallback = MainActivity.buildVideoFileName("   ***   ", cal.time)
        assertEquals("Conveyor Belt 2026 12 06 09 05.mp4", fallback)
    }

    @Test
    fun parseJsonRepairsUnescapedSsmlBreakQuotes() {
        val raw = """
            {
              "deck_title": "External Gemini Deck",
              "slides": [
                {
                  "slide_number": 1,
                  "title": "One",
                  "layout_type": "title",
                  "familiar_anchor": "Anchor 1",
                  "cognitive_tension": "Tension 1",
                  "visual_reframe": "Reframe 1",
                  "screen_headline": "Headline One",
                  "screen_visual_elements": ["A", "B", "C"],
                  "narration_script": "Line one. <break time="1.5s"/> After pause."
                },
                {
                  "slide_number": 2,
                  "title": "Two",
                  "layout_type": "before-after-flip",
                  "familiar_anchor": "Anchor 2",
                  "cognitive_tension": "Tension 2",
                  "visual_reframe": "Reframe 2",
                  "screen_headline": "Headline Two",
                  "screen_visual_elements": ["D", "E", "F"],
                  "narration_script": "Line two. <break time="2.0s"/> Flip lands."
                }
              ]
            }
        """.trimIndent()
        val plan = PresentationPlan.parseJson(raw)
        assertEquals(2, plan.slides.size)
        assertEquals("Line one. <break time='1.5s'/> After pause.", plan.slides[0].narrationScript)
        assertEquals(1.5, AndroidTtsEngine.splitSsmlBeats(plan.slides[0].narrationScript)[0].second, 0.01)
    }

    @Test
    fun ahaSfxSynthesisGeneratesAudioOrSilenceForOff() {
        for (style in listOf("chime", "bulb_ding", "warm_ding")) {
            val pcm = IntroSplashGenerator.synthesizeAhaSfxStereo44k(style)
            assert(pcm.isNotEmpty())
            val bb = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var peak = 0
            for (i in 0 until (pcm.size / 2)) {
                val amp = kotlin.math.abs(bb.getShort(i * 2).toInt())
                if (amp > peak) peak = amp
            }
            assert(peak in 7_500..16_500) { "Expected gentle notification-level peak for $style, got $peak" }
        }
        assertEquals(0, IntroSplashGenerator.synthesizeAhaSfxStereo44k("off").size)
        assertEquals("off", IntroSplashGenerator.normalizeAhaSfxStyle("none"))
    }

    @Test
    fun bgmSmartSlicerCondensesLongTracksAndExtendsShortTracks() {
        val env120 = FloatArray(2400) { idx ->
            val t = idx * 0.05
            when {
                t < 1.2 || t > 117.5 -> 0.0f
                t in 52.0..73.0 -> 0.90f
                else -> 0.25f
            }
        }
        val a120 = BgmSmartSlicer.analyzeRmsEnvelope(env120, 120.0)
        assert(a120.effectiveStartSec >= 0.9)
        assert(a120.effectiveEndSec <= 119.0)
        assert(a120.peakTimeSec in 52.0..74.0)

        val condSlices = BgmSmartSlicer.planSlices(a120, 45.0, "smart")
        assertEquals(listOf("opening", "peak", "outro"), condSlices.map { it.role })
        val condEff = condSlices.sumOf { it.durationSec } - condSlices.sumOf { it.crossfadeInSec }
        assertEquals(45.0, condEff, 0.05)

        val env18 = FloatArray(360) { idx ->
            val t = idx * 0.05
            if (t in 0.4..17.2) 0.45f else 0.0f
        }
        val a18 = BgmSmartSlicer.analyzeRmsEnvelope(env18, 18.0)
        val extSlices = BgmSmartSlicer.planSlices(a18, 50.0, "smart")
        assert(extSlices.size >= 3)
        assertEquals("opening", extSlices.first().role)
        assertEquals("outro", extSlices.last().role)
        val extEff = extSlices.sumOf { it.durationSec } - extSlices.sumOf { it.crossfadeInSec }
        assertEquals(50.0, extEff, 0.05)

        val dummyPcms = condSlices.map { s ->
            ByteArray((s.durationSec * 44100).toInt() * 4) { 0x10 }
        }
        val stitched = BgmSmartSlicer.stitchSlicedStereo44k(dummyPcms, condSlices, 45.0, 44100)
        assertEquals(45 * 44100 * 4, stitched.size)
    }

    @Test
    fun locateQuietPauseNearRatioFindsBreathGap() {
        val sr = 24000
        val dur = 6.0
        val total = (dur * sr).toInt()
        val pcm = ByteArray(total * 2)
        val bb = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until total) {
            val t = i.toDouble() / sr
            val amp = if (t in 2.7..3.6) 40 else 12000
            val s = (kotlin.math.sin(2.0 * Math.PI * 220.0 * t) * amp).toInt().toShort()
            bb.putShort(i * 2, s)
        }
        val pause = AndroidTtsEngine.locateQuietPauseNearRatio(pcm, sr, 1, 0.48, dur)
        assert(pause.first in 2.5..3.7) { "Expected pause inside breath gap, got ${pause.first}" }
    }
}

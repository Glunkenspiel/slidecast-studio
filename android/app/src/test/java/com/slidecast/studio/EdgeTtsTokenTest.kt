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
        assert(IntroSplashGenerator.synthesizeAhaSfxStereo44k("chime").isNotEmpty())
        assert(IntroSplashGenerator.synthesizeAhaSfxStereo44k("bulb_ding").isNotEmpty())
        assert(IntroSplashGenerator.synthesizeAhaSfxStereo44k("warm_ding").isNotEmpty())
        assertEquals(0, IntroSplashGenerator.synthesizeAhaSfxStereo44k("off").size)
        assertEquals("off", IntroSplashGenerator.normalizeAhaSfxStyle("none"))
    }
}

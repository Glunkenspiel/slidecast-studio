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
}

package com.music.bitchord.playback

import com.music.bitchord.playback.smart.FilterTransitionVariant
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalTransitionTest {
    private fun djPlan() = TransitionPlan(
        shouldStart = true,
        markerVisible = true,
        transitionStart = 210.0,
        transitionEnd = 220.0,
        fadeSeconds = 10.0,
        transitionStyle = TransitionStyle.DJ_FILTER,
        incomingCueTime = 45.0,
        incomingPlaybackRate = 1.12,
        outgoingPlaybackRate = 1.05,
        bassSwap = true,
        filterSweep = 1.0,
        filterVariant = FilterTransitionVariant.ECHO_RIDE,
        vocalOverlap = 0.0,
        phaseLock = true,
        echoSeconds = 0.5,
        beatSeconds = 0.5,
    )

    private fun naturalize(
        plan: TransitionPlan = djPlan(),
        duration: Double = 225.0,
        nextDuration: Double = 210.0,
        analysis: TrackAnalysis = TrackAnalysis(),
        nextAnalysis: TrackAnalysis = TrackAnalysis(),
        playbackTime: Double = 0.0,
    ) = NaturalTransition.naturalize(plan, duration, nextDuration, analysis, nextAnalysis, playbackTime)

    @Test
    fun `strips every DJ gesture and keeps a short equal-power blend at the song end`() {
        val out = naturalize()
        assertEquals(TransitionStyle.EQUAL_POWER, out.transitionStyle)
        assertEquals(1.5, out.fadeSeconds, 1e-6)
        assertEquals(223.5, out.transitionStart, 1e-6)
        assertEquals(225.0, out.transitionEnd, 1e-6)
        assertEquals(0.0, out.incomingCueTime, 1e-6)
        assertEquals(1.0, out.incomingPlaybackRate, 1e-6)
        assertEquals(1.0, out.outgoingPlaybackRate, 1e-6)
        assertFalse(out.bassSwap)
        assertFalse(out.phaseLock)
        assertEquals(0.0, out.filterSweep, 1e-6)
        assertEquals(0.0, out.vocalOverlap, 1e-6)
        assertEquals(0.0, out.echoSeconds, 1e-6)
        assertEquals(0.0, out.beatSeconds, 1e-6)
        assertTrue(out.markerVisible)
        assertFalse(out.shouldStart)
    }

    @Test
    fun `vocal collision shortens the overlap instead of filtering it`() {
        val out = naturalize(plan = djPlan().copy(vocalOverlap = 0.6), playbackTime = 224.5)
        assertEquals(NaturalTransition.VOCAL_CLASH_SECONDS, out.fadeSeconds, 1e-6)
        assertTrue(out.shouldStart)
        assertTrue("natural-transition" in out.policyReasons)
        assertTrue("vocal-clash" in out.policyReasons)
    }

    @Test
    fun `mask-less high vocal probability on both tracks also shortens the overlap`() {
        val out = naturalize(
            plan = djPlan().copy(vocalOverlap = 0.0),
            analysis = TrackAnalysis(vocalProbability = 0.8),
            nextAnalysis = TrackAnalysis(vocalProbability = 0.8),
        )
        assertEquals(NaturalTransition.VOCAL_CLASH_SECONDS, out.fadeSeconds, 1e-6)
    }

    @Test
    fun `snaps the fade start to a nearby trusted downbeat`() {
        val out = naturalize(
            plan = djPlan().copy(vocalOverlap = 0.0),
            analysis = TrackAnalysis(beatConfidence = 0.8, downbeats = listOf(223.2, 227.2)),
        )
        assertEquals(223.2, out.transitionStart, 1e-6)
        assertEquals(1.8, out.fadeSeconds, 1e-6)
    }

    @Test
    fun `does not snap to a distant downbeat or stretch past the cap`() {
        val out = naturalize(
            plan = djPlan().copy(vocalOverlap = 0.0),
            analysis = TrackAnalysis(beatConfidence = 0.8, downbeats = listOf(220.0, 224.0)),
        )
        assertEquals(223.5, out.transitionStart, 1e-6)
        assertEquals(1.5, out.fadeSeconds, 1e-6)
    }

    @Test
    fun `short tracks cap the blend to a quarter of their length`() {
        val out = naturalize(duration = 4.0, nextDuration = 4.0)
        assertEquals(1.0, out.fadeSeconds, 1e-6)
        assertEquals(3.0, out.transitionStart, 1e-6)
        assertEquals(4.0, out.transitionEnd, 1e-6)
    }

    @Test
    fun `blocked plans stay blocked`() {
        val blocked = TransitionPlan(blocked = true, reason = "blocked-speech-or-live")
        assertEquals(blocked, naturalize(plan = blocked))
    }
}

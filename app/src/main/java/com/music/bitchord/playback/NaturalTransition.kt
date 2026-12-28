package com.music.bitchord.playback

import com.music.bitchord.playback.smart.MIN_DJ_CONFIDENCE
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import kotlin.math.abs
import kotlin.math.min

/**
 * [REBITCHORD-PATCH] Neri-style restrained, natural song transition.
 *
 * Automix's analysis is still useful for *where* a clean join is and *whether*
 * two songs are singing over each other, but the DJ gestures built on top of
 * it — tempo stretch, phase lock, filter sweeps, echo outs, deep cue-ins into
 * the next song's drop and mix-out anchors that cut the outgoing song short —
 * sound like a DJ set rather than a playlist. This normalises whatever
 * [com.music.bitchord.playback.smart.planTransition] decided into a short,
 * equal-power crossfade at the outgoing song's natural end:
 *
 *  - no tempo change, no phase lock, no ramp-out;
 *  - no filters and no echo;
 *  - the incoming song starts from its first sample (0 ms), never jumped into
 *    its chorus;
 *  - the outgoing song plays to its real end — nothing is trimmed early;
 *  - a trusted downbeat near the fade start is preferred so the fade does not
 *    begin halfway through a phrase;
 *  - measured vocal collisions shorten the overlap instead of filtering it,
 *    so two lead vocals never sit on top of each other for seconds.
 *
 * Pure and self-contained so it can be unit-tested without an ExoPlayer.
 */
internal object NaturalTransition {
    /** Default blend length, long enough to be seamless and short enough to stay out of the way. */
    const val DEFAULT_SECONDS = 1.5

    /** Shorter overlap when both sides are singing — a clean handoff beats two choruses. */
    const val VOCAL_CLASH_SECONDS = 0.7

    /** Hard bounds, whatever the pair's tempo or structure analysis claims. */
    const val MIN_SECONDS = 0.6
    const val MAX_SECONDS = 3.0

    /** How close a downbeat has to be to the ideal fade start before we snap to it. */
    private const val DOWNBEAT_TOLERANCE_SECONDS = 0.35

    /** Mirrors TransitionPlanner.VOCAL_CONFLICT_PROBABILITY for the mask-less fallback. */
    private const val VOCAL_CONFLICT_PROBABILITY = 0.62

    /** Overlap fraction above which the planned mix is considered a vocal collision. */
    private const val VOCAL_OVERLAP_CLASH = 0.25

    /** How much of a track a blend may cover at most. */
    private const val MAX_DURATION_FRACTION = 4.0

    /**
     * Returns [plan] unchanged when it is blocked; otherwise replaces all of
     * its DJ geometry and rendering with a restrained natural crossfade.
     *
     * @param duration outgoing track length in seconds (Media3's own duration);
     *   the fade always ends here so the song is never cut short.
     * @param nextDuration incoming track length in seconds, 0 when unknown.
     * @param playbackTime outgoing playhead in seconds, for [TransitionPlan.shouldStart].
     */
    fun naturalize(
        plan: TransitionPlan,
        duration: Double,
        nextDuration: Double,
        analysis: TrackAnalysis,
        nextAnalysis: TrackAnalysis,
        playbackTime: Double,
    ): TransitionPlan {
        if (plan.blocked || !duration.isFinite() || duration <= 0.0) return plan

        val minFade = min(MIN_SECONDS, duration / MAX_DURATION_FRACTION)
        val maxFade = minOf(
            MAX_SECONDS,
            duration / MAX_DURATION_FRACTION,
            if (nextDuration.isFinite() && nextDuration > 0.0) nextDuration / MAX_DURATION_FRACTION else MAX_SECONDS,
        ).coerceAtLeast(minFade)

        val vocalClash = plan.vocalOverlap > VOCAL_OVERLAP_CLASH ||
            (analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
                nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY)
        val idealFade = (if (vocalClash) VOCAL_CLASH_SECONDS else DEFAULT_SECONDS)
            .coerceIn(minFade, maxFade)

        var start = (duration - idealFade).coerceAtLeast(0.0)
        // Landing the fade on a downbeat keeps it out of the middle of a phrase,
        // but never at the cost of stretching the blend past [maxFade].
        if (analysis.beatConfidence >= MIN_DJ_CONFIDENCE && analysis.downbeats.isNotEmpty()) {
            val lower = duration - maxFade
            val upper = duration - minFade
            val nearest = analysis.downbeats
                .filter { it.isFinite() && it in lower..upper && abs(it - start) <= DOWNBEAT_TOLERANCE_SECONDS }
                .minByOrNull { abs(it - start) }
            if (nearest != null) start = nearest
        }
        val fade = (duration - start).coerceIn(minFade, maxFade)
        start = duration - fade

        return plan.copy(
            shouldStart = playbackTime >= start,
            markerVisible = true,
            transitionStart = start,
            transitionEnd = duration,
            fadeSeconds = fade,
            incomingCueTime = 0.0,
            incomingHandoffTime = 0.0,
            incomingPlaybackRate = 1.0,
            outgoingPlaybackRate = 1.0,
            transitionStyle = TransitionStyle.EQUAL_POWER,
            bassSwap = false,
            filterSweep = 0.0,
            vocalOverlap = 0.0,
            beatSeconds = 0.0,
            phaseLock = false,
            echoSeconds = 0.0,
            reason = "natural-transition",
            policyReasons = plan.policyReasons + listOfNotNull(
                "natural-transition",
                "vocal-clash".takeIf { vocalClash },
            ),
        )
    }
}

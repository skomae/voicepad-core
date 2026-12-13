package com.voicepad.recorder

/**
 * Whether another app is using the microphone, and why we think so.
 *
 * Every input is a fact some Android API reported; the rules that turn them into
 * one verdict live in [decide], which is pure — no microphone, no second app, and
 * no phone needed to test what it makes of each combination (or to check which
 * signal wins when two arrive at once).
 *
 * The signals are not equally strong. Android silencing our capture, or refusing
 * to open the microphone at all, is near certain. "More than one recording is
 * active" usually means the other one has it. A missing routed device is the
 * weakest. The caller that gathers them decides how long a weak one must persist
 * before it counts; this file only orders them.
 */
object MicBusy {
    /** What Android reported, in the terms the decision needs. */
    data class Signals(
        /** A recording is meant to be under way (running, not paused). */
        val recording: Boolean,
        /** AudioRecord could not be opened at all. */
        val openFailed: Boolean = false,
        /** The read loop kept getting errors (~2 s), the reactive backstop. */
        val readStalled: Boolean = false,
        /** Android says it is silencing our capture (concurrent capture policy). */
        val silenced: Boolean = false,
        /** The capture path now belongs to a call, not to us. */
        val diverted: Boolean = false,
        /** More than one app is recording. */
        val othersRecording: Boolean = false,
        /** The system-wide microphone mute is on. */
        val micMuted: Boolean = false,
        /** AudioRecord no longer claims to be recording. */
        val stateInvalid: Boolean = false,
        /** AudioRecord reports no routed input device. */
        val routedDeviceMissing: Boolean = false,
    )

    /** Busy, with something to show the user; [reason] is null when all is well. */
    data class Verdict(val busy: Boolean, val reason: String?) {
        companion object {
            val Clear = Verdict(busy = false, reason = null)
        }
    }

    fun decide(s: Signals): Verdict {
        if (!s.recording) return Verdict.Clear
        val reason = when {
            s.silenced -> "Another app is using the microphone, so Android is muting this recording."
            s.openFailed -> "The microphone is in use by another app."
            s.readStalled -> "The microphone stopped delivering audio — another app may have taken it."
            s.diverted -> "Another app has taken over the microphone (a call, or another recording)."
            s.othersRecording -> "Another app is recording from the microphone."
            s.micMuted -> "The microphone is muted."
            s.stateInvalid -> "The system stopped this app's recording stream."
            s.routedDeviceMissing -> "The microphone is no longer routed to this app — another app may be using it."
            else -> null
        }
        return Verdict(busy = reason != null, reason = reason)
    }

    /**
     * Whether the active-recording list holds somebody else's recording.
     *
     * When our own entry can be found (by [matchedOurs]) any extra entry is
     * another app. When it can't — Android may hide or anonymise entries — one
     * entry might be ours, so only two or more count. That is deliberately
     * timid: a wrong "another app has the mic" banner is worse than a late one,
     * and the read-stall backstop covers what this misses.
     */
    fun othersRecording(activeRecordings: Int, matchedOurs: Int): Boolean =
        if (matchedOurs > 0) activeRecordings > matchedOurs else activeRecordings > 1

    /** `MediaRecorder.AudioSource.VOICE_COMMUNICATION`, as a literal so this file stays Android-free. */
    const val VOICE_COMMUNICATION = 7

    /**
     * A call on the capture path shows up as the path's source changing to
     * voice-communication while we asked for something else. The reverse
     * mismatch is common and harmless (phones map sources freely), so only this
     * direction counts.
     */
    fun divertedToCall(pathSource: Int, requestedSource: Int): Boolean =
        pathSource != requestedSource && pathSource == VOICE_COMMUNICATION
}

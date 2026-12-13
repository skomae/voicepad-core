package com.voicepad.capability

/**
 * Is the recogniser keeping up?
 *
 * Two ways to ask, and they answer different questions. [realTimeFactor] and
 * [tooSlow] are the speed verdict — how long a turn took against its own audio,
 * over a window of turns, which is Universal's rule. [behindSeconds] is the
 * backlog verdict — how much finished speech is still waiting for a model call,
 * which is VoicePad's. A turn can be slower than real time for a while before
 * anyone is waiting; a backlog can build while every single turn looks fast.
 *
 * The window and the notice are each app's numbers, so both are parameters. The
 * state that belongs with them — which engine the samples came from, whether the
 * verdict was already acted on — stays in the app: this is a list in, a boolean
 * out.
 */
object Speed {
    /** elapsed / audio, both in milliseconds. 0 when there is no audio to divide by. */
    fun realTimeFactor(audioMs: Long, elapsedMs: Long): Double =
        if (audioMs <= 0) 0.0 else elapsedMs.toDouble() / audioMs

    /** [turns] completed turns averaged against [threshold]: 3 turns at or under 1.5× real time. */
    data class Window(val turns: Int = 3, val threshold: Double = 1.5)

    /**
     * The last [Window.turns] samples of one engine average above [Window.threshold].
     *
     * Fewer samples than the window is not slow yet — one long turn is not a slow
     * phone — and a mean exactly at the threshold is not above it. The list is the
     * app's; it has to clear it when the engine changes, since one model's slowness
     * says nothing about another's.
     */
    fun tooSlow(recent: List<Double>, w: Window = Window()): Boolean {
        if (w.turns <= 0 || recent.size < w.turns) return false
        return recent.takeLast(w.turns).average() > w.threshold
    }

    /**
     * Seconds of finished speech waiting for a model call, 0 while the recogniser
     * keeps up.
     *
     * [oldestPendingEnd] is the position, in samples, where the oldest utterance
     * still waiting for a model call ended — null when nothing waits. Anything
     * under [noticeSeconds] is not a backlog: Whisper deliberately batches up to
     * fifteen seconds before it decodes, and the notice must not call that "behind".
     */
    fun behindSeconds(
        audioEnd: Int,
        oldestPendingEnd: Int?,
        sampleRate: Int,
        noticeSeconds: Int = 20,
    ): Int {
        if (oldestPendingEnd == null || sampleRate <= 0) return 0
        val waiting = audioEnd - oldestPendingEnd
        if (waiting <= 0) return 0
        val seconds = waiting / sampleRate
        return if (seconds < noticeSeconds) 0 else seconds
    }
}

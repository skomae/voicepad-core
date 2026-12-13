package com.voicepad.recorder

/**
 * Which action makes sense right now, and what it leaves behind — the recorder's
 * guards as plain arithmetic. Each call returns the state to adopt, or null when
 * there is nothing to do (pausing twice, resuming while running, restarting a
 * paused microphone). Pure, so those rules are unit-tested rather than
 * discovered on a phone.
 */
internal data class SessionState(val running: Boolean = false, val paused: Boolean = false) {
    /** A recording may begin only when none is running. */
    fun start(): SessionState? = if (running) null else SessionState(running = true)

    /** Pausing means: running, and the microphone not open. */
    fun pause(): SessionState? = if (running && !paused) copy(paused = true) else null

    /** Resuming only applies to a paused recording. */
    fun resume(): SessionState? = if (running && paused) copy(paused = false) else null

    /** Rebuilding the microphone needs one that is open, so not while paused or stopped. */
    fun restart(): SessionState? = if (running && !paused) this else null

    /** Stopping ends any recording, paused or not. */
    fun stop(): SessionState? = if (running) SessionState() else null

    companion object {
        val Idle = SessionState()
    }
}

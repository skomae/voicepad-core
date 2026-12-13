package com.voicepad.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateTest {
    @Test fun `a recording starts from idle only`() {
        assertEquals(SessionState(running = true), SessionState.Idle.start())
        assertNull(SessionState(running = true).start())
        assertNull(SessionState(running = true, paused = true).start())
    }

    @Test fun `pausing needs a running, open recording`() {
        assertEquals(SessionState(running = true, paused = true), SessionState(running = true).pause())
        assertNull(SessionState(running = true, paused = true).pause()) // twice is nothing
        assertNull(SessionState.Idle.pause())
    }

    @Test fun `resuming needs a pause, and keeps the same recording`() {
        assertEquals(SessionState(running = true), SessionState(running = true, paused = true).resume())
        assertNull(SessionState(running = true).resume())
        assertNull(SessionState.Idle.resume())
    }

    @Test fun `restarting applies to an open microphone only`() {
        val running = SessionState(running = true)
        assertSame(running, running.restart())
        assertNull(running.copy(paused = true).restart()) // paused: there is no microphone to rebuild
        assertNull(SessionState.Idle.restart())
    }

    @Test fun `stopping ends it, paused or not`() {
        assertEquals(SessionState.Idle, SessionState(running = true).stop())
        assertEquals(SessionState.Idle, SessionState(running = true, paused = true).stop())
        assertNull(SessionState.Idle.stop())
    }

    @Test fun `only a running, unpaused session has a microphone open`() {
        assertFalse(SessionState.Idle.running)
        assertTrue(SessionState(running = true).running && !SessionState(running = true).paused)
        assertTrue(SessionState(running = true, paused = true).paused)
    }
}

package com.voicepad.recorder

import com.voicepad.recorder.MicBusy.Signals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicBusyTest {
    private val fine = Signals(recording = true)
    private val none = MicBusy.Verdict.Clear

    @Test fun `nothing to report while not recording`() {
        val everything = Signals(
            recording = false,
            openFailed = true,
            readStalled = true,
            silenced = true,
            diverted = true,
            othersRecording = true,
            micMuted = true,
            stateInvalid = true,
            routedDeviceMissing = true,
        )
        assertEquals(none, MicBusy.decide(everything))
        assertEquals(none, MicBusy.decide(fine))
        assertFalse(MicBusy.decide(fine).busy)
        assertNull(MicBusy.decide(fine).reason)
    }

    @Test fun `a microphone that would not open blames the other app`() {
        val verdict = MicBusy.decide(fine.copy(openFailed = true))
        assertTrue(verdict.busy)
        assertEquals("The microphone is in use by another app.", verdict.reason)
    }

    @Test fun `errors in the read loop say another app may have it`() {
        val verdict = MicBusy.decide(fine.copy(readStalled = true))
        assertTrue(verdict.busy)
        assertTrue(verdict.reason!!.contains("another app may have taken it"))
    }

    @Test fun `android silencing us is the most confident signal`() {
        val everything = fine.copy(
            silenced = true,
            openFailed = true,
            readStalled = true,
            diverted = true,
            othersRecording = true,
            micMuted = true,
        )
        assertEquals("Another app is using the microphone, so Android is muting this recording.", MicBusy.decide(everything).reason)
    }

    @Test fun `the strongest signal available wins`() {
        // No silencing, but the stream is dead and another app is recording: the dead stream is the concrete fact.
        val stalled = fine.copy(readStalled = true, othersRecording = true, micMuted = true)
        assertTrue(MicBusy.decide(stalled).reason!!.startsWith("The microphone stopped delivering audio"))
        // No silencing or stall: a second recording is more telling than the mute being on.
        assertEquals(
            "Another app is recording from the microphone.",
            MicBusy.decide(fine.copy(othersRecording = true, micMuted = true)).reason,
        )
    }

    @Test fun `a call on the capture path is reported`() {
        assertTrue(MicBusy.decide(fine.copy(diverted = true)).busy)
        assertTrue(MicBusy.decide(fine.copy(diverted = true)).reason!!.contains("taken over the microphone"))
    }

    @Test fun `muting on its own is reported`() {
        val verdict = MicBusy.decide(fine.copy(micMuted = true))
        assertTrue(verdict.busy)
        assertEquals("The microphone is muted.", verdict.reason)
    }

    @Test fun `a stopped stream and a missing device each count on their own`() {
        assertTrue(MicBusy.decide(fine.copy(stateInvalid = true)).busy)
        assertTrue(MicBusy.decide(fine.copy(routedDeviceMissing = true)).busy)
        assertTrue(MicBusy.decide(fine.copy(routedDeviceMissing = true)).reason!!.contains("may be using it"))
    }

    @Test fun `other recordings are told apart from our own`() {
        // Only our own entry: fine.
        assertFalse(MicBusy.othersRecording(activeRecordings = 1, matchedOurs = 1))
        // Ours plus one more: somebody else.
        assertTrue(MicBusy.othersRecording(activeRecordings = 2, matchedOurs = 1))
        // Ours twice (two streams) plus one: still somebody else.
        assertTrue(MicBusy.othersRecording(activeRecordings = 3, matchedOurs = 2))
        // We can't find ourselves, and only one recording is listed: could be us, so say nothing.
        assertFalse(MicBusy.othersRecording(activeRecordings = 1, matchedOurs = 0))
        assertFalse(MicBusy.othersRecording(activeRecordings = 0, matchedOurs = 0))
        // We can't find ourselves, but two are listed: at least one is somebody else.
        assertTrue(MicBusy.othersRecording(activeRecordings = 2, matchedOurs = 0))
    }

    @Test fun `the capture path is only called taken when a call has it`() {
        val ours = AudioSources.NEAR_FIELD
        assertFalse(MicBusy.divertedToCall(ours, ours))
        // A phone mapping our source to something else is ordinary (1 = MIC, 9 = UNPROCESSED).
        assertFalse(MicBusy.divertedToCall(1, ours))
        assertFalse(MicBusy.divertedToCall(9, ours))
        // A call on the capture path is not.
        assertTrue(MicBusy.divertedToCall(MicBusy.VOICE_COMMUNICATION, ours))
        // Voice-communication is what we asked for: not a takeover.
        assertFalse(MicBusy.divertedToCall(MicBusy.VOICE_COMMUNICATION, MicBusy.VOICE_COMMUNICATION))
    }
}

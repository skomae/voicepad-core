package com.voicepad.models

import com.voicepad.models.MobileDataGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class MobileDataGateTest {
    private fun decide(metered: Boolean, policy: MobileData, approved: Boolean = false) = MobileDataGate.decide(metered, policy, approved)

    @Test fun `Wi-Fi always goes ahead`() =
        MobileData.entries.forEach { assertEquals(Decision.GO, decide(metered = false, it)) }

    @Test fun `mobile data follows the setting`() {
        assertEquals(Decision.ASK, decide(metered = true, MobileData.ASK))
        assertEquals(Decision.GO, decide(metered = true, MobileData.ALWAYS))
        assertEquals(Decision.WAIT, decide(metered = true, MobileData.WIFI_ONLY))
    }

    @Test fun `a yes counts until the app closes`() = assertEquals(Decision.GO, decide(metered = true, MobileData.ASK, approved = true))
}

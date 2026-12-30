package dev.nuvioremote.sync

import dev.nuvioremote.party.Power
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerTest {
    @Test
    fun macForms() {
        assertEquals("A0:B1:C2:D3:E4:F5", Power.normalize("a0-b1-c2-d3-e4-f5"))
        assertEquals("A0:B1:C2:D3:E4:F5", Power.normalize("A0B1.C2D3.E4F5"))
        assertNull(Power.normalize("A0:B1:C2"))
        assertNull(Power.normalize("00:00:00:00:00:00"))
        assertNull(Power.normalize("zz:b1:c2:d3:e4:f5"))
    }

    @Test
    fun neighborTable() {
        val out = """
            192.168.0.27 dev wlan0 lladdr 20:3d:bd:12:34:56 REACHABLE
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.0.28     0x1         0x2         58:fd:b1:aa:bb:cc     *        wlan0
            192.168.0.270 dev wlan0 lladdr 11:11:11:11:11:11 STALE
        """.trimIndent()
        assertEquals("20:3D:BD:12:34:56", Power.parseNeighbor(out, "192.168.0.27"))
        assertEquals("58:FD:B1:AA:BB:CC", Power.parseNeighbor(out, "192.168.0.28"))
        assertNull(Power.parseNeighbor("192.168.0.29 dev wlan0 FAILED", "192.168.0.29"))
    }

    @Test
    fun awakeOrAsleep() {
        assertTrue(Power.isAwake("  mWakefulness=Awake"))
        assertTrue(Power.isAwake("  mWakefulness=Dreaming"))
        assertFalse(Power.isAwake("  mWakefulness=Asleep"))
        assertFalse(Power.isAwake("  mWakefulness=Dozing"))
        assertTrue(Power.isAwake(""))
    }
}

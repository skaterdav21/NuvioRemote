package dev.nuvioremote.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputersTest {
    @Test
    fun readsTheReceiversState() {
        val s = Computers.parseState("""{"screen":"player","title":"Dune","episode":"","poster":"","playing":true,"positionMs":5,"durationMs":9}""")!!
        assertEquals("player", s.screen)
        assertEquals("Dune", s.title)
        assertTrue(s.playing)
        assertNull(Computers.parseState("not json"))
    }
}

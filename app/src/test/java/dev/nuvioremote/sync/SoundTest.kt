package dev.nuvioremote.sync

import dev.nuvioremote.party.Groups
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.Sound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundTest {
    private val rooms = listOf("living", "bed", "kitchen")

    @Test
    fun tapping() {
        assertEquals(setOf("bed"), Sound.tap("bed", null, rooms, moves = true))
        assertEquals(setOf("living"), Sound.tap("living", setOf("bed"), rooms, moves = true))
        assertNull(Sound.tap("bed", setOf("bed"), rooms, moves = true))         // again: everywhere
        assertEquals(setOf("living", "kitchen"), Sound.tap("bed", null, rooms, moves = false))
        assertNull(Sound.tap("bed", setOf("living", "kitchen"), rooms, moves = false))
    }

    @Test
    fun theNextRoom() {
        assertEquals("living", Sound.next(null, rooms, emptySet()))
        assertEquals("bed", Sound.next(setOf("living"), rooms, emptySet()))
        assertEquals("living", Sound.next(setOf("kitchen"), rooms, emptySet()))
        assertEquals("kitchen", Sound.next(setOf("living"), rooms, setOf("bed")))
        assertNull(Sound.next(null, rooms, rooms.toSet()))
    }

    @Test
    fun levels() {
        assertEquals(100, Sound.level("bed", null, emptySet(), 0))
        assertEquals(15, Sound.level("bed", setOf("living"), emptySet(), 15))
        assertEquals(100, Sound.level("bed", setOf("living"), setOf("bed"), 0))
    }

    @Test
    fun groupsAreKept() {
        val g = Groups.Group("1", "Both", listOf(Party.Member("10.0.0.2", "Living"), Party.Member("10.0.0.3", "iPad", Party.Kind.Tv, "http://10.0.0.3:7272/nuvio/0f8fad5b-d9cb-469f-a165-70867728950e/description.xml")), true)
        assertEquals(listOf(g), Groups.parse(Groups.json(listOf(g))))
        assertTrue(g.matches(setOf("10.0.0.2", "0f8fad5b-d9cb-469f-a165-70867728950e")))
        assertEquals(emptyList<Groups.Group>(), Groups.parse("nonsense"))
    }
}

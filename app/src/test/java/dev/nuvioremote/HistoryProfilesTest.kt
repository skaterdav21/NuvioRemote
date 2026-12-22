package dev.nuvioremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryProfilesTest {
    private val dave = "me@example.com#1"
    private val kid = "me@example.com#2"
    private fun e(id: String, at: Long, owner: String = "") =
        History.Entry(Meta.Item(id, id, true), season = 1, episode = 1, at = at, owner = owner)
    private fun ids(l: List<History.Entry>) = l.map { it.item.id }

    @Test
    fun onlyTheChosenProfilesTitlesShow() {
        val phone = listOf(e("tt0000001", 50, dave), e("tt0000002", 40, kid), e("tt0000003", 30))
        val row = listOf(e("tt0000009", 45, ""))
        assertEquals(listOf("tt0000002", "tt0000009"), ids(History.merge(phone, kid, row, emptyMap())).sortedBy { it })
        assertEquals(listOf("tt0000001", "tt0000009"), ids(History.merge(phone, dave, row, emptyMap())))
        // Right after switching, before the new profile's row is in: nothing of the old one's.
        assertTrue(History.merge(listOf(e("tt0000001", 50, dave)), kid, emptyList(), emptyMap()).isEmpty())
    }

    @Test
    fun signedOutShowsOnlyWhatWasSentSignedOut() {
        val phone = listOf(e("tt0000001", 50, dave), e("tt0000003", 30))
        assertEquals(listOf("tt0000003"), ids(History.merge(phone, "", emptyList(), emptyMap())))
    }

    @Test
    fun sameTitleInTwoProfilesKeepsBoth() {
        val list = History.put(listOf(e("tt0000001", 10, dave), e("tt0000001", 20, kid)), e("tt0000001", 30, kid))
        assertEquals(listOf(kid to 30L, dave to 10L), list.map { it.owner to it.at })
    }

    @Test
    fun theAccountsNewerProgressWins() {
        val phone = listOf(e("tt0000001", 1_000, dave))
        val row = listOf(e("tt0000001", 5_000))
        assertEquals(5_000L, History.merge(phone, dave, row, mapOf("tt0000001" to 5_000L)).single().at)
    }

    @Test
    fun fullProfileDoesNotPushOutAnother() {
        var list = listOf(e("tt0000001", 1, dave))
        for (i in 0 until 40) list = History.put(list, e("tt1%06d".format(i), 10L + i, kid))
        assertEquals(1, list.count { it.owner == dave })
        assertEquals(20, list.count { it.owner == kid })
    }
}

package dev.nuvioremote.party

import dev.nuvioremote.FakeWatchTogether
import dev.nuvioremote.Meta
import dev.nuvioremote.addons.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class NuvioRoomTest {
    private val fake = FakeWatchTogether()
    private val server = object : NuvioRoom.Server {
        override suspend fun rpc(name: String, params: JSONObject): Any? = withContext(Dispatchers.IO) {
            val c = URL("${fake.url}/rest/v1/rpc/$name").openConnection() as HttpURLConnection
            c.doOutput = true
            c.outputStream.use { it.write(params.toString().toByteArray()) }
            JSONObject(c.inputStream.readBytes().decodeToString())
        }
        override suspend fun token() = "token"
        override val socketUrl get() = fake.url.replaceFirst("http", "ws") + "/realtime/v1/websocket?vsn=1.0.0&apikey=k"
    }
    private val source = Source("Torrentio", "4K", "HDR", "https://cdn.example/e2.mkv", headers = mapOf("User-Agent" to "x"), filename = "e2.mkv", sizeBytes = 9_000_000_000L)
    private val episode = Party.Media(Meta.Item("tt11691774", "Only Murders in the Building", true), season = 6, episode = 5, source = source)

    private fun box(tv: FakeWatchTogether.Tv, front: Boolean = true) = object : NuvioRoom.Box {
        override suspend fun invite(link: String) { assertTrue(link, Regex("nuvio://party/[A-Z2-9]{6}").matches(link)); tv.invite(link.substringAfterLast('/')) }
        override suspend fun ok() = tv.ok()
        override suspend fun nuvioInFront() = front
    }

    private fun house(m: Party.Media = episode, at: Long = 754_000) = NuvioRoom.House(server, NuvioRoom.media(m), NuvioRoom.stream(m), at) { println(it) }

    @After fun tidy() { fake.close() }

    @Test
    fun aBoxOpensTheVerySourceHeldAtTheSpot(): Unit = runBlocking {
        val tv = fake.Tv("shield")
        val h = house()
        h.bring(box(tv))
        assertEquals("player", tv.where)
        assertEquals("https://cdn.example/e2.mkv", tv.stream!!.getString("url"))
        assertEquals("x", tv.stream!!.getJSONObject("headers").getString("User-Agent"))
        assertEquals(754_000L, tv.spot!!.getLong("position_ms"))
        assertTrue(tv.spot!!.getBoolean("paused"))
        assertEquals("series|tt11691774|6|5", tv.spot!!.getString("media_key"))
        assertEquals("no OK once it plays", 0, tv.strayOk)
        assertFalse(fake.rooms[0].ended)
        h.close()
        assertTrue(fake.rooms[0].ended)
        assertEquals(emptyList<String>(), fake.problems)
    }

    @Test
    fun threeBoxesTakeTwoRooms(): Unit = runBlocking {
        val tvs = listOf("shield", "onn", "chromecast").map { fake.Tv(it) }
        val h = house()
        tvs.map { async(Dispatchers.IO) { h.bring(box(it)) } }.awaitAll()
        for (tv in tvs) { assertEquals(tv.name, "player", tv.where); assertEquals(tv.name, 0, tv.strayOk) }
        assertEquals(2, fake.rooms.size)
        h.close()
        assertTrue(fake.rooms.all { it.ended })
    }

    @Test
    fun aMovie(): Unit = runBlocking {
        val tv = fake.Tv("shield")
        val h = house(Party.Media(Meta.Item("tt0111161", "Film", false), source = source), 0)
        h.bring(box(tv))
        assertEquals("movie|tt0111161||", tv.stream!!.getString("media_key"))
        h.close()
    }

    private suspend fun why(tv: FakeWatchTogether.Tv, front: Boolean = true): NuvioRoom.Failed {
        val h = house()
        try { h.bring(box(tv, front)) } catch (e: NuvioRoom.Failed) { return e } finally { h.close() }
        throw AssertionError("came in")
    }

    @Test
    fun saysWhenItDoesntWork(): Unit = runBlocking {
        assertFalse(why(fake.Tv("signed out").apply { fault = "signedOut" }).joined)
        why(fake.Tv("bad source").apply { fault = "badSource" }).let { assertTrue(it.joined); assertTrue(it.message!!, "couldn't play" in it.message!!) }
        // Something else on screen: nothing is pressed there.
        val busy = fake.Tv("busy")
        assertFalse(why(busy, front = false).joined)
        assertEquals("join", busy.where)
        fake.refuse = "rate_limited"
        why(fake.Tv("late")).let { assertFalse(it.joined); assertTrue(it.message!!, "rate limited" in it.message!!) }
    }
}

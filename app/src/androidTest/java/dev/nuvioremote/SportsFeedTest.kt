package dev.nuvioremote

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nuvioremote.watch.Sports
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real scoreboards, asked the way the app asks: every league answers for today. */
@RunWith(AndroidJUnit4::class)
class SportsFeedTest {
    @Test
    fun everyLeagueAnswers() = runBlocking {
        val got = Sports.load(Sports.LEAGUES, Sports.day(System.currentTimeMillis()))
        for (l in got) println("sports ${l.league.short}: ${l.games.size} games${if (l.stale) " (shared copy)" else ""} ${l.problem ?: ""}")
        android.util.Log.i("SportsFeedTest", got.joinToString { "${it.league.short}=${it.games.size}${if (it.stale) "s" else ""}${it.problem ?: ""}" })
        assertTrue(got.mapNotNull { it.problem }.joinToString(), got.none { it.problem != null })
    }
}

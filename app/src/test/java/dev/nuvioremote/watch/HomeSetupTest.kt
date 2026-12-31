package dev.nuvioremote.watch

import dev.nuvioremote.watch.HomeSetup.StockState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSetupTest {
    private val homes = """
        3 activities found:
          Activity #0:
            priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true
            ActivityInfo:
              name=com.google.android.apps.tv.launcherx.home.HomeActivity
              packageName=com.google.android.apps.tv.launcherx
              enabled=true exported=true directBootAware=false
          Activity #1:
            ActivityInfo:
              name=com.nuvio.tv.MainActivity
              packageName=com.nuvio.tv.notflixlauncher
          Activity #2:
            ActivityInfo:
              name=com.android.tv.settings.FallbackHome
              packageName=com.android.tv.settings
    """.trimIndent()

    @Test
    fun launchersSkipFallbackHome() {
        val l = HomeSetup.parseHomes(homes)
        assertEquals(listOf(HomeSetup.GOOGLE_TV, HomeSetup.NOTFLIX), l.map { it.pkg })
        assertEquals("com.nuvio.tv.notflixlauncher/com.nuvio.tv.MainActivity", l[1].component)
        assertEquals("Notflix Launcher", l[1].label)
    }

    @Test
    fun briefFormAndShortActivity() {
        val l = HomeSetup.parseHomes("priority=0 preferredOrder=0\n  com.spocky.projengmenu/.ui.home.MainActivity\n")
        assertEquals("com.spocky.projengmenu/com.spocky.projengmenu.ui.home.MainActivity", l.single().component)
        assertEquals("Projectivy Launcher", l.single().label)
    }

    @Test
    fun statusWithStockRemovedAndNotflixHome() {
        val out = """
            @@homes
            ${homes.lines().drop(1).filter { "launcherx" !in it }.joinToString("\n")}
            @@role
            com.nuvio.tv.notflixlauncher
            @@resolve
            packageName=com.nuvio.tv.notflixlauncher
            @@all
            package:com.google.android.apps.tv.launcherx
            package:com.nuvio.tv.notflixlauncher
            package:com.google.android.play.games
            package:com.google.android.tvrecommendations
            @@on
            package:com.nuvio.tv.notflixlauncher
            package:com.google.android.tvrecommendations
            @@off
            package:com.google.android.play.games
            @@anim
            0.5
            @@doze
            system-excidle,com.android.shell,2000
            user,com.nuvio.tv.notflixlauncher,10123
            @@end
        """.trimIndent()
        val s = HomeSetup.parseStatus(out)
        assertEquals(HomeSetup.NOTFLIX, s.home)
        assertEquals(StockState.REMOVED, s.stock[HomeSetup.GOOGLE_TV])
        assertEquals(StockState.ABSENT, s.stock[HomeSetup.ANDROID_TV])
        assertTrue(s.onlyOwn)
        assertEquals(HomeSetup.NOTFLIX, s.own)
        val both = s.copy(home = null, enabled = setOf(HomeSetup.PRIME, HomeSetup.NOTFLIX))
        assertEquals("Prime first when neither is Home", HomeSetup.PRIME, both.own)
        assertEquals("the one that is Home stays the one", HomeSetup.NOTFLIX, both.copy(home = HomeSetup.NOTFLIX).own)
        assertEquals(HomeSetup.Anim.FAST, HomeSetup.anim(s.animScale))
        assertTrue(HomeSetup.NOTFLIX in s.keptRunning)
        assertTrue("com.google.android.play.games" in s.installed && "com.google.android.play.games" !in s.enabled)
    }

    @Test
    fun stockStates() {
        val none = emptyList<HomeSetup.Launcher>()
        assertEquals(StockState.ON, HomeSetup.stockState("a.b", setOf("a.b"), setOf("a.b"), emptySet(), none))
        assertEquals(StockState.OFF, HomeSetup.stockState("a.b", setOf("a.b"), emptySet(), setOf("a.b"), none))
        assertEquals(StockState.REMOVED, HomeSetup.stockState("a.b", setOf("a.b"), emptySet(), emptySet(), none))
        assertEquals(StockState.ABSENT, HomeSetup.stockState("a.b", emptySet(), emptySet(), emptySet(), none))
    }

    @Test
    fun roleAndResolve() {
        assertEquals("com.x.home", HomeSetup.roleHolder("com.x.home\n"))
        assertNull(HomeSetup.roleHolder(""))
        assertNull(HomeSetup.roleHolder("Error: unknown role"))
        assertNull(HomeSetup.resolvedPackage("packageName=android\n"))
        assertTrue(HomeSetup.verifies("com.nuvio.tv.notflixlauncher\n@@resolve\npackageName=com.nuvio.tv.notflixlauncher", HomeSetup.NOTFLIX))
        assertTrue(HomeSetup.verifies("\n@@resolve\npackageName=com.nuvio.tv.notflixlauncher", HomeSetup.NOTFLIX))
        assertFalse(HomeSetup.verifies("com.google.android.apps.tv.launcherx\n@@resolve\npackageName=com.google.android.apps.tv.launcherx", HomeSetup.NOTFLIX))
    }

    @Test
    fun takeoverOrderForGoogleTv() {
        val n = HomeSetup.Launcher(HomeSetup.NOTFLIX, "com.nuvio.tv.MainActivity")
        val steps = HomeSetup.takeoverSteps(n, listOf(HomeSetup.GOOGLE_TV), remove = true)
        val listed = steps.indexOfFirst { it.command == HomeSetup.canBeHome }
        val remove = steps.indexOfFirst { it.removesStock }
        val verify = steps.indexOfFirst { it.command == HomeSetup.VERIFY_HOME }
        // Listed as a Home app before the stock launcher goes; Home checked after it's gone.
        assertTrue(listed in 0 until remove && remove < verify)
        assertTrue(steps[listed].critical && steps[remove].critical && steps[verify].critical)
        assertEquals(HomeSetup.NOTFLIX, steps[verify].expect)
        assertTrue("pm uninstall -k --user 0 ${HomeSetup.GOOGLE_TV}" in steps[remove].command)
        // Asking first never stops the run: Google TV refuses it while its launcher is on.
        assertFalse(steps.first().critical)
        // Nothing stock left: no removal step, still checked.
        val none = HomeSetup.takeoverSteps(n, emptyList(), remove = true)
        assertTrue(none.none { it.removesStock } && none.any { it.command == HomeSetup.VERIFY_HOME })
    }

    @Test
    fun listsHomeFromBriefQuery() {
        val out = "priority=0 preferredOrder=0\n  com.google.android.apps.tv.launcherx/.home.HomeActivity\npriority=0\n  com.nuvio.tv.notflixlauncher/com.nuvio.tv.MainActivity\n"
        assertTrue(HomeSetup.listsHome(out, HomeSetup.NOTFLIX))
        assertFalse(HomeSetup.listsHome("priority=0\n  com.google.android.apps.tv.launcherx/.home.HomeActivity", HomeSetup.NOTFLIX))
    }

    @Test
    fun restoreNeverTouchesOtherApps() {
        assertTrue(HomeSetup.STOCK.all { it in HomeSetup.restoreStock })
        assertFalse("uninstall" in HomeSetup.restoreStock)
    }

    @Test
    fun extrasNeverIncludeCastingOrStore() {
        val pkgs = HomeSetup.EXTRAS.map { it.pkg }
        for (keep in listOf("com.google.android.apps.mediashell", "com.android.vending", "com.google.android.gms", "com.google.android.katniss", "com.google.android.tv.remote.service")) {
            assertFalse(keep in pkgs)
        }
    }

    @Test
    fun failures() {
        assertTrue(HomeSetup.failed("Error: Failed to set the home activity"))
        assertTrue(HomeSetup.failed("Failure [DELETE_FAILED_INTERNAL_ERROR]"))
        assertFalse(HomeSetup.failed("Success: Default home activity set to: ComponentInfo{x/y}"))
        assertFalse(HomeSetup.failed("Package com.x new state: disabled-user"))
        assertFalse(HomeSetup.failed(""))
    }
}

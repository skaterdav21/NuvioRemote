package dev.nuvioremote

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real app, used the way TalkBack would: finding its way between sections, and back out again. */
@RunWith(AndroidJUnit4::class)
class GettingAroundTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private val ui = inst.uiAutomation

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()

    @Before
    fun setUp() {
        ui.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        prefs("remote").putString("host", "10.0.2.99").putString("tvName", "Living room").putBoolean("followActive", false).putBoolean("askedNotify", true).commit()
        prefs("updater").putLong("checkedAt", System.currentTimeMillis()).commit()
        open(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
        until("home") { find("Search movies & shows") != null && find("More") != null }
    }

    @After
    fun tidy() { prefs("remote").clear().commit() }

    private fun open(i: Intent) = context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    private fun all(n: AccessibilityNodeInfo? = ui.rootInActiveWindow): Sequence<AccessibilityNodeInfo> = sequence {
        if (n == null) return@sequence
        yield(n)
        for (i in 0 until n.childCount) yieldAll(all(n.getChild(i)))
    }
    private fun find(text: String) = all().firstOrNull { it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text) }
    private fun until(what: String, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < end) { if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(250) }
        throw AssertionError("$what; on screen: " + all().mapNotNull { it.text ?: it.contentDescription }.take(60).joinToString(" | "))
    }
    private fun tap(text: String) = until("tap $text") {
        var n = find(text)
        while (n != null && !n.isClickable) n = n.parent
        n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }
    private fun back() { Thread.sleep(600); ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }

    @Test
    fun moreHasTheRestAndBackGoesUpOneStepAtATime() {
        tap("More")
        until("more") { find("Apps on the TV") != null && find("Living room") != null }
        tap("Home screen & speed")
        until("inside") { find("Apps on the TV") == null && find("Back") != null }
        back()
        until("more again") { find("Apps on the TV") != null }
        back()
        until("home again") { find("Search movies & shows") != null }
    }

    @Test
    fun theRemoteIsOneTapAwayEverywhereAndItsKeysCanBePressed() {
        for (section in listOf("Sports", "YouTube", "Live TV", "Home")) {
            tap(section)
            Thread.sleep(800)
            tap("Remote")
            until("the remote over $section") { find("Up") != null && find("Voice") != null }
            for (key in listOf("Up", "Down", "Left", "Right", "Play or pause", "Volume up")) assertTrue("$key can be pressed", find(key)!!.let { k -> generateSequence(k) { it.parent }.any { it.isClickable } })
            back()
            until("closed") { find("Up") == null }
        }
    }

    @Test
    fun backLeavesASearchBeforeItLeavesTheApp() {
        until("typed") {
            all().firstOrNull { it.isEditable }?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "matrix") }) == true
        }
        until("searching") { find("Movies") != null || all().any { it.text?.startsWith("Movies") == true } }
        back()
        until("the search is gone, the app isn't") { find("Search movies & shows") != null }
    }

    @Test
    fun aSharedTitleOpensInFrontOfTheSectionYouAreIn() {
        tap("Live TV")
        until("live") { find("Search movies & shows") == null || find("LIVE TV") != null }
        context.startActivity(
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://www.imdb.com/title/tt0903747/")
                .putExtra(Intent.EXTRA_SUBJECT, "Breaking Bad (TV Series 2008–2013) - IMDb").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        until("its page, not Live TV") { find("Cast to…") != null && find("LIVE TV") == null }
    }

    /** A tap on the remote's notification opens the full remote, over any section, and it stays closed once closed. */
    @Test
    fun tappingTheNotificationOpensTheFullRemote() {
        RemoteService.show(context, "Bad Day", "", "Living room", null, force = true)
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        fun shown() = nm.activeNotifications.firstOrNull { it.id == 7 }?.notification
        until("the notification") { shown() != null }
        tap("Live TV")
        Thread.sleep(800)
        shown()!!.contentIntent.send()
        until("the full remote") { find("Up") != null && find("Voice") != null }
        back()
        until("closed") { find("Up") == null }
        inst.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first { it is MainActivity }.recreate()
        }
        Thread.sleep(3_000)
        until("the app again") { find("More") != null }
        assertTrue("still closed", find("Up") == null)
    }

    /** The same with the app not running: straight to the remote. */
    @Test
    fun theNotificationOpensTheRemoteFromAColdStart() {
        open(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_REMOTE, true))
        until("the full remote") { find("Up") != null && find("Voice") != null }
    }
}

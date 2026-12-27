package dev.nuvioremote

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The remote's notification picked as "always open" is one Android (16 and newer) keeps open. */
@RunWith(AndroidJUnit4::class)
class OpenNotificationTest {
    @Test
    fun staysOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        context.getSharedPreferences("remote", Context.MODE_PRIVATE).edit().putBoolean(RemoteService.PREF_OPEN, true).putString("host", "127.0.0.9").commit()
        context.startActivity(android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        // Android lets an app start this only while it's on screen: wait for that, however slow the phone.
        val inst = InstrumentationRegistry.getInstrumentation()
        val end = android.os.SystemClock.elapsedRealtime() + 90_000
        var there = false
        while (!there && android.os.SystemClock.elapsedRealtime() < end) {
            Thread.sleep(500)
            inst.runOnMainSync {
                there = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { a -> a is MainActivity && a.hasWindowFocus() }
            }
        }
        assertTrue("the app is on screen", there)
        Thread.sleep(2_000)
        RemoteService.show(context, "Only Murders in the Building", "S6 E5 · Forced Perspective", "Living room SHIELD", null, force = true)
        val nm = context.getSystemService(NotificationManager::class.java)
        var n: Notification? = null
        repeat(40) { if (n == null) { Thread.sleep(250); n = nm.activeNotifications.firstOrNull { it.id == 7 }?.notification } }
        val it = n!!
        assertTrue("can stay open", it.hasPromotableCharacteristics())
        assertTrue("does: flags ${it.flags}", it.flags and Notification.FLAG_PROMOTED_ONGOING != 0)
        assertNull(it.bigContentView)
        assertEquals(listOf("Rewind", "Play", "Fast forward").size, it.actions.size)
        Thread.sleep(20_000)        // for the picture of the open shade
    }
}

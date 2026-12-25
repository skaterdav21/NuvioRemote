package dev.nuvioremote

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
        Thread.sleep(4_000)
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

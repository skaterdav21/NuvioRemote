package dev.nuvioremote

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.nuvioremote.party.Power
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Sleep timer: puts your TV box to sleep after a while (falling asleep to a show), even with the app closed. One
 * timer at a time; setting another replaces it.
 */
object SleepTimer {
    private const val PREFS = "sleep"

    /** When the TV goes to sleep (System.currentTimeMillis), or null when no timer is set. */
    fun endsAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("at", 0L).takeIf { it > System.currentTimeMillis() }

    fun set(context: Context, host: String, minutes: Int) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("at", at).putString("host", host).apply()
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + minutes * 60_000L, intent(context),
        )
    }

    fun cancel(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        context.getSystemService(AlarmManager::class.java).cancel(intent(context))
    }

    private fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 77, Intent(context, SleepReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

class SleepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val p = context.getSharedPreferences("sleep", Context.MODE_PRIVATE)
        val host = p.getString("host", null) ?: return
        p.edit().clear().apply()
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Power.init(context)
                // Pause first, so Nuvio saves where it was; then sleep.
                TvKeys.press(context, host, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
                kotlinx.coroutines.delay(2_000)
                Power.sleepBox(host)
            } finally {
                done.finish()
            }
        }
    }
}

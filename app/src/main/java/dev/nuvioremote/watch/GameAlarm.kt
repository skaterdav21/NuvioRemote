package dev.nuvioremote.watch

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.nuvioremote.MainActivity
import dev.nuvioremote.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

/**
 * Tells you a quarter of an hour before a game: ones you asked for, and every game of the teams you follow. One alarm
 * at a time, for the next thing to do: a reminder, or (twice a day) looking up your teams' coming games.
 */
class GameAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Receivers get about half a minute.
                withTimeoutOrNull(25_000) { run(context.applicationContext, look = true) } ?: run(context.applicationContext, look = false)
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val BEFORE_MS = 15 * 60_000L
        private const val LOOK_EVERY_MS = 12 * 3_600_000L
        private const val CHANNEL = "games"
        private val one = Mutex()

        /** What to tell now, and when to wake next. */
        internal data class Plan(val tell: List<Reminder>, val nextAt: Long?)

        internal fun plan(list: List<Reminder>, told: Set<String>, now: Long, lookAt: Long?): Plan {
            val open = list.filter { it.game !in told && "off:" + it.game !in told }
            val tell = open.filter { now >= it.startMs - BEFORE_MS - 60_000L && now < it.startMs + 30 * 60_000L }
            val next = open.filter { it !in tell && it.startMs - BEFORE_MS > now }.minOfOrNull { it.startMs - BEFORE_MS }
            return Plan(tell, listOfNotNull(next, lookAt).minOrNull())
        }

        suspend fun run(context: Context, look: Boolean) = one.withLock {
            val my = MySports(context)
            val prefs = context.getSharedPreferences("sports", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val follows = my.remindTeams && my.teams.isNotEmpty()
            var looked = prefs.getLong("lookedAt", 0L)
            var coming = MySports.decodeReminders(prefs.getString("coming", null))
            if (follows && look && now - looked > LOOK_EVERY_MS - 60_000L) {
                coming(my.teams, my.leagues, now)?.let { found ->
                    coming = found
                    looked = now
                    prefs.edit().putString("coming", MySports.encodeReminders(found)).putLong("lookedAt", now).apply()
                }
            }
            val p = plan((my.reminders + if (follows) coming else emptyList()).distinctBy { it.game }, my.told, now, if (follows) maxOf(looked + LOOK_EVERY_MS, now + 30 * 60_000L) else null)
            for (r in p.tell) tell(context, r, now)
            if (p.tell.isNotEmpty()) my.told += p.tell.map { it.game }
            my.reminders = my.reminders.filter { it.startMs > now - 3 * 3_600_000L }
            val alarms = context.getSystemService(AlarmManager::class.java)
            val intent = PendingIntent.getBroadcast(context, 78, Intent(context, GameAlarm::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (p.nextAt == null) alarms.cancel(intent) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.nextAt, intent)
        }

        /** The followed teams changed: look their games up now. */
        fun changed(context: Context) {
            context.getSharedPreferences("sports", Context.MODE_PRIVATE).edit().putLong("lookedAt", 0L).apply()
            refresh(context)
        }

        fun refresh(context: Context) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch { runCatching { run(app, look = true) } }
        }

        /** [teams]' games today and the two days after, in their own league and the other ones they play in that you follow; null when nothing answered. */
        internal suspend fun coming(teams: List<Team>, followed: List<String>, now: Long): List<Reminder>? {
            val families = teams.map { Sports.family(it.league) }.toSet()
            val leagues = (teams.map { it.league } + followed.filter { Sports.family(it) in families }).distinct().mapNotNull { Sports.league(it) }
            val got = (0..2).flatMap { Sports.load(leagues, Sports.day(now + it * 24 * 3_600_000L)) }
            if (got.all { it.problem != null }) return null
            return got.flatMap { it.games }.filter { it.state == Sports.State.PRE && it.startMs > now && MySports.isMine(it, teams) }
                .distinctBy { it.id }.map { reminder(it) }
        }

        fun reminder(g: Sports.Game) = Reminder(g.id, name(g), g.startMs, g.league.id)
        fun name(g: Sports.Game) = if (g.away != null && g.home != null) "${g.away.name} at ${g.home.name}" else g.title

        private fun tell(context: Context, r: Reminder, now: Long) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Games", NotificationManager.IMPORTANCE_HIGH).apply { description = "Before a game you follow starts" })
            val open = PendingIntent.getActivity(
                context, r.game.hashCode(),
                Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SECTION, "sports").putExtra(MainActivity.EXTRA_GAME, r.game)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.startMs))
            val league = Sports.league(r.league)?.name.orEmpty()
            runCatching {
                nm.notify(
                    r.game.hashCode(),
                    NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_remote)
                        .setContentTitle(r.title).setContentText((if (r.startMs > now) "Starts at $at" else "Started at $at") + " · $league. Tap to pick a channel.")
                        .setContentIntent(open).setAutoCancel(true).setWhen(r.startMs).setTimeoutAfter(4 * 3_600_000L).build(),
                )
            }
        }
    }
}

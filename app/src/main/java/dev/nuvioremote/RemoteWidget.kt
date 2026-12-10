package dev.nuvioremote

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.widget.RemoteViews

/**
 * The remote as a widget, for the home screen and (on Android versions and phones that allow it) the lock screen:
 * what's on and where, play/pause, back 10 s and ahead, back and home, the arrows with OK, and volume. Buttons go
 * through the remote's service, so in a party they move every TV. The TV button opens the quick panel.
 */
class RemoteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Look.init(context)
        val p = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
        val tv = context.getSharedPreferences("remote", Context.MODE_PRIVATE).let {
            it.getString("smartTv.name", null) ?: it.getString("tvName", "").orEmpty().ifEmpty { it.getString("host", "").orEmpty() }
        }
        val views = views(context, p.getString("title", null) ?: "Nuvio Remote", p.getString("line", null) ?: tv.ifEmpty { "Tap the TV button to pick one" }, p.getBoolean("playing", false), null)
        manager.updateAppWidget(ids, views)
    }

    companion object {
        /** The theme colour changed: redraw every widget in it. */
        fun restyle(context: Context) {
            val p = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
            show(context, p.getString("title", null) ?: "Nuvio Remote", p.getString("line", null) ?: "", p.getBoolean("playing", false), null)
        }

        /** What's on changed: every widget shows it (called by the remote's service). */
        fun show(context: Context, title: String, line: String, playing: Boolean, art: Bitmap?) {
            context.getSharedPreferences("widget", Context.MODE_PRIVATE).edit()
                .putString("title", title).putString("line", line).putBoolean("playing", playing).apply()
            val manager = AppWidgetManager.getInstance(context)
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(context, RemoteWidget::class.java)) }.getOrNull() ?: return
            if (ids.isEmpty()) return
            runCatching { manager.updateAppWidget(ids, views(context, title, line, playing, art)) }
        }

        /** [ids]' round backgrounds in the theme colour (Glow keeps its blue-violet-rose). */
        fun RemoteViews.accent(vararg ids: Int) {
            val bg = if (!Look.notflix) R.drawable.n_play_bg else when (Look.accent) {
                Accent.RED -> R.drawable.n_play_bg_red
                Accent.BLUE -> R.drawable.n_play_bg_blue
                Accent.GREEN -> R.drawable.n_play_bg_green
                Accent.PURPLE -> R.drawable.n_play_bg_purple
                Accent.ORANGE -> R.drawable.n_play_bg_orange
                Accent.PINK -> R.drawable.n_play_bg_pink
            }
            for (id in ids) setInt(id, "setBackgroundResource", bg)
        }

        private fun views(context: Context, title: String, line: String, playing: Boolean, art: Bitmap?): RemoteViews =
            RemoteViews(context.packageName, R.layout.widget_remote).apply {
                setTextViewText(R.id.title, title)
                setTextViewText(R.id.subtitle, line)
                setImageViewResource(R.id.play, if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play)
                accent(R.id.play, R.id.ok)
                if (art != null) {
                    setImageViewBitmap(R.id.art, art)
                    setViewVisibility(R.id.art, View.VISIBLE)
                } else setViewVisibility(R.id.art, View.GONE)
                fun service(id: Int, request: Int, intent: Intent) = setOnClickPendingIntent(
                    id, PendingIntent.getForegroundService(context, 300 + request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
                listOf(
                    R.id.back to TvKeys.BACK, R.id.home to TvKeys.HOME, R.id.play to TvKeys.PLAY_PAUSE,
                    R.id.up to TvKeys.UP, R.id.down to TvKeys.DOWN, R.id.left to TvKeys.LEFT, R.id.right to TvKeys.RIGHT,
                    R.id.ok to TvKeys.OK, R.id.vol_up to TvKeys.VOLUME_UP, R.id.vol_down to TvKeys.VOLUME_DOWN, R.id.mute to TvKeys.MUTE,
                ).forEach { (id, code) -> service(id, code, RemoteService.keyIntent(context, code)) }
                service(R.id.rewind, 1, RemoteService.skipIntent(context, ahead = false))
                service(R.id.forward, 2, RemoteService.skipIntent(context, ahead = true))
                val quick = PendingIntent.getActivity(
                    context, 299, Intent(context, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                setOnClickPendingIntent(R.id.open, quick)
                setOnClickPendingIntent(R.id.head, quick)
            }
    }
}

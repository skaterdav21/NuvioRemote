package dev.nuvioremote

import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** A Quick Settings tile that plays or pauses your TV (every TV in a party) without opening anything. */
class PlayTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val w = getSharedPreferences("widget", Context.MODE_PRIVATE)
        val r = getSharedPreferences("remote", Context.MODE_PRIVATE)
        val playing = w.getBoolean("playing", false)
        tile.label = if (playing) "Pause TV" else "Play TV"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = w.getString("title", null)?.takeIf { it != "Nuvio Remote" }
                ?: r.getString("tvName", "").orEmpty().ifEmpty { "Your TV" }
        }
        tile.icon = Icon.createWithResource(this, if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play)
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        runCatching { startForegroundService(RemoteService.keyIntent(this, TvKeys.PLAY_PAUSE)) }
        qsTile?.let { t ->
            val nowPlaying = t.state != Tile.STATE_ACTIVE
            t.state = if (nowPlaying) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            t.label = if (nowPlaying) "Pause TV" else "Play TV"
            t.icon = Icon.createWithResource(this, if (nowPlaying) R.drawable.ic_n_pause else R.drawable.ic_n_play)
            t.updateTile()
        }
    }
}

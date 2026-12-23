package dev.nuvioremote

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.nuvioremote.party.Party
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** A Quick Settings tile that moves the party's sound to the next room, and shows where it is. */
class SoundTile : TileService() {
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        Party.init(this)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s -> s.launch { Party.view.collectLatest(::show) } }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    private fun show(v: Party.View) {
        val tile = qsTile ?: return
        val on = v.active && v.tvs.size > 1
        tile.label = if (on) v.soundIn ?: "Every room" else "Party sound"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (on) "Tap: next room" else "No party on"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_n_vol_up)
        tile.state = when { !on -> Tile.STATE_UNAVAILABLE; v.soundIn != null -> Tile.STATE_ACTIVE; else -> Tile.STATE_INACTIVE }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        Party.nextSound()
    }
}

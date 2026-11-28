package dev.nuvioremote

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.nuvioremote.party.Party
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * The Quick Settings tile: shows your TV (or what's playing on it) and opens the quick panel: controls, the next
 * episode, and switching, adding or dropping TVs. Lit while something plays in a party or cast.
 */
class QuickTile : TileService() {
    private var scope: CoroutineScope? = null
    private var watch: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        Party.init(this)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        watch = scope?.launch { Party.view.collectLatest { update(it) } }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    private fun update(v: Party.View) {
        val tile = qsTile ?: return
        val prefs = getSharedPreferences("remote", Context.MODE_PRIVATE)
        val yourTv = prefs.getString("smartTv.name", null)
            ?: prefs.getString("tvName", "").orEmpty().ifEmpty { prefs.getString("host", "").orEmpty() }
        tile.label = v.media?.item?.name?.takeIf { v.active } ?: "Nuvio Remote"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !v.active -> yourTv.ifEmpty { "Pick a TV" }
                v.castingTo != null -> v.castingTo
                else -> "Party · ${v.tvs.size} TVs"
            }
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_remote)
        tile.state = if (v.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

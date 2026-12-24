package dev.nuvioremote.screen

import android.app.ActivityManager
import android.content.Context
import dev.nuvioremote.party.Party
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * The phone that runs the party as one of its screens. It's the same party screen a spare tablet uses, reached at this
 * phone's own address and opened by the party itself, so it takes its nudges, pauses and jumps like any other.
 */
object HereScreen {
    const val HOST = "127.0.0.1"
    val Party.Member.isHere: Boolean get() = host == HOST

    /** Where the open screen listens, and whether it's in sight (full screen or in its small window). */
    @Volatile internal var port: Int? = null
    @Volatile internal var inSight = false

    /** This device's lasting id as a party screen. */
    fun id(context: Context): String = context.getSharedPreferences("screen", Context.MODE_PRIVATE).let { p ->
        synchronized(this) { p.getString("id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("id", it).commit() } }
    }

    fun member(context: Context) = Party.Member(HOST, "This phone", Party.Kind.Tv, location(context))

    private fun location(context: Context) = "http://$HOST:${port ?: ScreenServer.PORT}/nuvio/${id(context)}/description.xml"

    /** Opens the screen when it isn't, and gives its address. Android only lets an app that's in use open one. */
    suspend fun open(context: Context): String {
        if (port == null || !inSight) {
            val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
            if (me.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) error("Open it here to join in again")
            withContext(Dispatchers.Main) { PartyScreenActivity.openHere(context) }
            withTimeoutOrNull(10_000) { while (port == null || !inSight) delay(100) } ?: error("The picture didn't open on this phone")
        }
        return location(context)
    }
}

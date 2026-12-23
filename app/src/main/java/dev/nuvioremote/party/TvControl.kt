package dev.nuvioremote.party

import dev.nuvioremote.sync.Reading

/**
 * One TV in a party, however the phone reaches it: an Android TV box over ADB ([PartyLink], with Just Player or
 * Nuvio) or a TV's own player over DLNA ([DlnaLink], LG and other smart TVs). [pkg] names the player on a box and is
 * ignored by a TV's own player.
 */
interface TvControl {
    val host: String
    /** Can seek (and read the spot) exactly; without it a party only plays and pauses this TV. */
    val precise: Boolean
    /** Why it isn't [precise], for the TV's status line. */
    val helperNote: String?

    suspend fun connect()
    suspend fun read(pkg: String): Reading?
    suspend fun play(pkg: String): Boolean
    suspend fun pause(pkg: String): Boolean
    /** Ends the video and closes its player. */
    suspend fun stop(pkg: String): Boolean
    suspend fun seek(pkg: String, positionMs: Long): Boolean
    /** False when the player can't change speed (the party then fixes drift with a short pause or a jump). */
    suspend fun speed(pkg: String, rate: Float): Boolean
    /** Its sound: 100 as it was, 0 silent, between: turned down to that much. False when it can't. */
    suspend fun level(percent: Int): Boolean
    /** One step louder or quieter. */
    suspend fun volume(up: Boolean): Boolean
    fun close()
}

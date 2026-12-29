package dev.standin

import android.app.Activity
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * A pretend player on a TV box: "video" is a clock behind a real media session. What Nuvio would do with an invitation
 * and with OK is decided by the check, which it tells over HTTP; a link handed over directly (Just Player) just plays.
 */
class StandIn : Activity() {
    private var session: MediaSession? = null
    private var base = 0L
    private var at = 0L
    private var playing = false
    private var rate = 1f

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(TextView(this).apply { text = packageName; textSize = 30f; isFocusable = true })
        take(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }

    private fun take(i: Intent) {
        val d = i.dataString ?: return
        if (d.startsWith("nuvio://party/")) ask("/tv/invite?code=" + d.substringAfterLast('/'))
        else if (d.startsWith("nuvio://nutube/video/")) d.substringAfterLast('/').let { open("Video $it", 0L, 600_000L, true, art = "https://i.ytimg.com/vi/$it/hqdefault.jpg") }
        else if (d.startsWith("nuvio://nutube/")) open(d, 0L, 600_000L, true, art = "https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg")
        else if (d.startsWith("http")) open(i.getStringExtra("title").orEmpty(), i.getIntExtra("position", 0).toLong(), 3_600_000L, true)
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER) { ask("/tv/ok"); return true }
        return super.onKeyDown(code, e)
    }

    /** The check's word: nothing, or a video to open. */
    private fun ask(path: String) = thread {
        val answer = runCatching {
            (URL("http://127.0.0.1:8791$path").openConnection() as HttpURLConnection).run { try { inputStream.readBytes().decodeToString() } finally { disconnect() } }
        }.getOrDefault("{}")
        val o = JSONObject(answer)
        if (o.has("title")) runOnUiThread { open(o.getString("title"), o.getLong("position"), o.optLong("length", 3_600_000L), o.getBoolean("playing"), o.optString("line")) }
    }

    private fun position() = base + if (playing) ((SystemClock.elapsedRealtime() - at) * rate).toLong() else 0L

    private fun open(title: String, position: Long, length: Long, play: Boolean, line: String = "", art: String? = null) {
        session?.release()
        base = position; at = SystemClock.elapsedRealtime(); playing = play; rate = 1f
        session = MediaSession(this, "standin").apply {
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, line).putString(MediaMetadata.METADATA_KEY_ART_URI, art).putLong(MediaMetadata.METADATA_KEY_DURATION, length).build())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { settle(true) }
                override fun onPause() { settle(false) }
                override fun onSeekTo(pos: Long) { base = pos; at = SystemClock.elapsedRealtime(); tell() }
                override fun onSetPlaybackSpeed(speed: Float) { base = position(); at = SystemClock.elapsedRealtime(); rate = speed; tell() }
            })
            isActive = true
        }
        tell()
    }

    private fun settle(play: Boolean) { base = position(); at = SystemClock.elapsedRealtime(); playing = play; tell() }

    private fun tell() {
        session?.setPlaybackState(PlaybackState.Builder()
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, base, if (playing) rate else 0f, at)
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SET_PLAYBACK_SPEED).build())
    }

    override fun onDestroy() { session?.release(); super.onDestroy() }
}

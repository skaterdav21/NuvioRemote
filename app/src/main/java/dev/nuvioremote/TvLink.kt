package dev.nuvioremote

import android.content.Context
import dadb.AdbKeyPair
import dadb.Dadb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import dev.nuvioremote.sync.Wire
import java.io.File

/**
 * Opens a title in Nuvio on the TV over Wi-Fi, through the TV's own ADB (port 5555), as `adb shell am start` would
 * from a computer. Nuvio has no link for a title: it reads these extras (the ones it writes to its own "Continue
 * Watching" row), and with launchMode=stream (and a name) it goes straight to the stream picker.
 *
 * The phone has its own ADB key, made once: the first time, the TV asks "Allow USB debugging?" for it.
 */
object TvLink {
    /** Nuvio's GitHub build. The Play Store one is com.nuvio.app: see [Wire.nuvioPackages]. */
    const val NUVIO = "com.nuvio.tv"
    /** Nuvio's main screen: the same class in every build. */
    private const val MAIN = "com.nuvio.tv.MainActivity"
    internal const val PORT = 5555

    internal fun keyPair(context: Context): AdbKeyPair {
        val private = File(context.filesDir, "adbkey")
        val public = File(context.filesDir, "adbkey.pub")
        if (!private.exists() || !public.exists()) AdbKeyPair.generate(private, public)
        return AdbKeyPair.read(private, public)
    }

    /** The shell command for the Nuvio installed as [pkg], with every value quoted for the TV's shell. */
    fun command(t: Title, pkg: String = NUVIO): String = buildString {
        append("am start -n $pkg/$MAIN -f 0x14000000")
        append(" --es contentId ").append(q(t.imdbId))
        append(" --es contentType ").append(if (t.series) "series" else "movie")
        append(" --es videoId ").append(q(t.videoId))
        append(" --es launchMode stream")
        append(" --es name ").append(q(t.name))
        if (t.series) append(" --ei season ${t.season} --ei episode ${t.episode}")
    }

    /** Opens Search in the Nuvio installed as [pkg] with [words] searched (Notflix Launcher runs it at once). */
    /** Opens a nuvio:// (or stremio://) link in [pkg]: a title's page, a watch party code, Live TV, an addon. */
    fun linkCommand(pkg: String, uri: String): String =
        "am start -a android.intent.action.VIEW -d ${q(uri)} -f 0x14000000 $pkg"

    fun searchCommand(pkg: String, words: String): String =
        "am start -n $pkg/$MAIN -f 0x14000000 -a android.intent.action.SEARCH --es query ${q(words)}"

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Off the main thread. Returns the TV's answer; throws when the TV can't be reached or refuses. Gives up after
     * [TIMEOUT_MS] (long enough to accept "Allow USB debugging?" on the TV the first time), closing the connection so
     * a stuck socket doesn't linger.
     */
    suspend fun open(context: Context, host: String, t: Title): String {
        var tv: Dadb? = null
        val work = CoroutineScope(Dispatchers.IO).async {
            Dadb.create(host.trim(), PORT, keyPair(context)).use { d ->
                tv = d
                // Whichever Nuvio it has (GitHub or Play Store build), in any profile.
                val nuvio = Wire.nuvioIn(Wire.parsePackages(d.shell("pm list packages nuvio").output))
                    ?: error("Nuvio isn't installed on that TV.")
                val r = d.shell(command(t, nuvio))
                val out = r.allOutput.trim()
                if (r.exitCode != 0 || out.contains("Error")) error(out.ifEmpty { "The TV said no (exit ${r.exitCode})." })
                out
            }
        }
        return try {
            withTimeout(TIMEOUT_MS) { work.await() }
        } catch (e: TimeoutCancellationException) {
            runCatching { tv?.close() }
            work.cancel()
            throw IllegalStateException("The TV didn't answer. Is it on, with USB debugging allowed for this phone?")
        }
    }

    const val TIMEOUT_MS = 40_000L
}

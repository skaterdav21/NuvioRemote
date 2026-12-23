package dev.nuvioremote.agent

import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.SystemClock
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.URLEncoder

/**
 * The watch party's helper ON the TV. The phone pushes its own APK to the TV and starts this class there over ADB, as
 * the shell user (the same way scrcpy runs its server):
 *
 *     CLASSPATH=/data/local/tmp/nuvio-remote-….apk app_process /system/bin dev.nuvioremote.agent.TvAgent
 *
 * It talks to the player's media session directly, so the phone can read the exact position and seek to a
 * millisecond or nudge the speed (1.05×, 0.95×) to line two TVs up without a visible jump. Key presses can't seek to a
 * position, and `dumpsys` is slow and coarse. The shell user may list media sessions on Android 10 and later
 * (STATUS_BAR_SERVICE on 10 and 11, MEDIA_CONTENT_CONTROL from 12); on older TVs the first command fails and the phone
 * falls back to key presses.
 *
 * A line protocol on stdin/stdout. The phone sends `<id> <command> [package] [value]`, one per line; the reply is
 * `<id> <answer>`. It starts by printing `ready <sdk> ok` (or `ready <sdk> err <why>`), and quits at the end of stdin
 * (the phone hung up) or on `quit`.
 *
 *     state <pkg>      st <pkg> <state> <positionMs> <speed> <durationMs> <title> <subtitle> <art link>   (or: none)
 *                      (the last three URL-encoded, "-" when there's none)
 *     play <pkg>       ok
 *     pause <pkg>      ok
 *     seek <pkg> <ms>  ok
 *     speed <pkg> <x>  ok (or: unsupported, before Android 10)
 *     list             list <pkg>,<pkg>,…
 *     mute <1|0>       ok, or "unsure" when the TV or receiver does the volume (then it was passed on over HDMI-CEC)
 *     ping             pong <elapsedRealtime>
 *     app <pkg>        app <b|i|-> <system 0|1> <label> <version> <png, base64 or ->   (the app manager: its name, and
 *                      its TV banner, else its icon, drawn here from its APK)
 *
 * `<pkg>` is `*` for whichever session is playing. The position in `st` is where the player is at the moment of the
 * answer (the session's last position, moved on by the time since it was set), so the phone only needs the round trip.
 *
 * The media session interfaces are hidden and changed over the years (all called by reflection, by name):
 *  - ISessionManager.getSessions: a list of binders up to Android 9, of MediaSession.Token from 10.
 *  - ISessionController.play/pause/seekTo: no caller up to 8.1; (package, callback) on 9 and 10; (package) from 11.
 *    setPlaybackSpeed from 10.
 * So arguments are filled by type: a String is the calling package, a callback is null, numbers are the values given.
 */
object TvAgent {
    private const val CALLER = "com.android.shell"

    @JvmStatic
    fun main(args: Array<String>) {
        val out = System.out
        val status = try {
            sessions()
            "ok"
        } catch (t: Throwable) {
            "err " + describe(t)
        }
        out.println("ready ${Build.VERSION.SDK_INT} $status")
        out.flush()
        val input = System.`in`.bufferedReader()
        while (true) {
            val line = try {
                input.readLine()
            } catch (_: Throwable) {
                null
            } ?: break
            val words = line.trim().split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            if (words[0] == "quit") break
            val reply = try {
                handle(words.drop(1))
            } catch (t: Throwable) {
                "err " + describe(t)
            }
            out.println("${words[0]} $reply")
            out.flush()
        }
        System.exit(0)
    }

    private fun handle(w: List<String>): String {
        when (w.getOrNull(0)) {
            "ping" -> return "pong ${SystemClock.elapsedRealtime()}"
            "list" -> return "list " + sessions().joinToString(",") { packageOf(it) }
            "mute" -> return mute(w[1] == "1")
            "app" -> return app(w.getOrNull(1) ?: return "err no package")
            null -> return "err empty"
        }
        val c = find(w.getOrNull(1) ?: "*") ?: return "none"
        return when (w[0]) {
            "state" -> state(c)
            "play" -> {
                call(c, "play")
                "ok"
            }
            "pause" -> {
                call(c, "pause")
                "ok"
            }
            "seek" -> {
                call(c, "seekTo", w[2].toLong().coerceAtLeast(0L))
                "ok"
            }
            "speed" -> if (method(c, "setPlaybackSpeed") == null) "unsupported" else {
                call(c, "setPlaybackSpeed", w[2].toFloat())
                "ok"
            }
            else -> "err unknown command"
        }
    }

    private fun state(c: Any): String {
        val s = call(c, "getPlaybackState") as PlaybackState?
        val m = try {
            call(c, "getMetadata") as MediaMetadata?
        } catch (_: Throwable) {
            null
        }
        val now = SystemClock.elapsedRealtime()
        val st = s?.state ?: PlaybackState.STATE_NONE
        val speed = s?.playbackSpeed ?: 0f
        var position = s?.position ?: -1L
        if (s != null && st == PlaybackState.STATE_PLAYING && position >= 0L && s.lastPositionUpdateTime > 0L) {
            val rate = if (speed > 0f) speed else 1f
            position += ((now - s.lastPositionUpdateTime) * rate).toLong()
        }
        val duration = m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        // What it plays, in more words: Nuvio puts "S1:E2 – Episode" (or the year) here, and its poster's link.
        val subtitle = m?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val art = m?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
            ?: ""
        return "st ${packageOf(c)} $st $position $speed $duration ${word(title)} ${word(subtitle)} ${word(art)}"
    }

    /** One word of the answer: URL-encoded, "-" for nothing. */
    private fun word(s: String): String = if (s.isEmpty()) "-" else URLEncoder.encode(s, "UTF-8")

    /** The session of [pkg] that's playing, or else the one updated last. `*`: whichever is playing. */
    private fun find(pkg: String): Any? {
        val all = sessions()
        val mine = if (pkg == "*") all else all.filter { packageOf(it) == pkg }
        return mine.maxByOrNull(::rank)
    }

    private fun rank(c: Any): Long {
        val s = try {
            call(c, "getPlaybackState") as PlaybackState?
        } catch (_: Throwable) {
            null
        } ?: return 0L
        val live = s.state == PlaybackState.STATE_PLAYING || s.state == PlaybackState.STATE_BUFFERING
        return (if (live) 1L shl 60 else 0L) + s.lastPositionUpdateTime.coerceAtLeast(0L)
    }

    // MARK: Sound

    private const val MUSIC = 3
    private const val ADJUST_MUTE = -100
    private const val ADJUST_UNMUTE = 100

    /** Silences the TV's media sound, or brings it back: a state, not a toggle, so asking twice does no harm. */
    private fun mute(on: Boolean): String {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "audio") as IBinder?
            ?: return "err no audio service"
        val audio = Class.forName("android.media.IAudioService\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val isMute = audio.javaClass.methods.firstOrNull { it.name == "isStreamMute" && it.parameterTypes.size == 1 }
        fun muted() = isMute?.invoke(audio, MUSIC) as? Boolean
        if (muted() == on) return "ok"
        val m = audio.javaClass.methods.filter { it.name == "adjustStreamVolume" }.minByOrNull { it.parameterTypes.size } ?: return "unsupported"
        var n = 0
        val numbers = listOf(MUSIC, if (on) ADJUST_MUTE else ADJUST_UNMUTE, 0)
        val args = m.parameterTypes.map<Class<*>, Any?> { t ->
            when (t) {
                Int::class.javaPrimitiveType -> numbers.getOrElse(n++) { 0 }
                String::class.java -> CALLER
                else -> null
            }
        }.toTypedArray()
        try {
            m.invoke(audio, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
        return if (muted() == on) "ok" else "unsure"
    }

    // MARK: Apps

    private val packages: Any by lazy {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "package") as IBinder? ?: error("no package service")
        Class.forName("android.content.pm.IPackageManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: error("no package manager")
    }

    private fun app(pkg: String): String {
        val m = packages.javaClass.methods.first { it.name == "getPackageInfo" && it.parameterTypes.size == 3 }
        val args = m.parameterTypes.mapIndexed { i, t ->
            when {
                i == 0 -> pkg
                t == Long::class.javaPrimitiveType -> 0L
                else -> 0
            }
        }.toTypedArray()
        val info = try {
            m.invoke(packages, *args) as android.content.pm.PackageInfo?
        } catch (e: InvocationTargetException) {
            throw e.targetException
        } ?: return "none"
        val ai = info.applicationInfo ?: return "none"
        val system = if (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) 1 else 0
        val res = try {
            val am = android.content.res.AssetManager::class.java.getDeclaredConstructor().newInstance()
            android.content.res.AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(am, ai.sourceDir)
            val dm = android.util.DisplayMetrics().apply { setToDefaults(); densityDpi = 320; density = 2f; scaledDensity = 2f }
            android.content.res.Resources(am, dm, android.content.res.Configuration().apply { setToDefaults() })
        } catch (_: Throwable) {
            null
        }
        val label = ai.nonLocalizedLabel?.toString()
            ?: res?.let { r -> if (ai.labelRes != 0) runCatching { r.getText(ai.labelRes).toString() }.getOrNull() else null }
            ?: pkg
        var kind = "-"
        var png = "-"
        if (res != null) {
            val banner = if (ai.banner != 0) ai.banner else 0
            val id = if (banner != 0) banner else ai.icon
            val d = if (id != 0) runCatching { res.getDrawableForDensity(id, 320, null) }.getOrNull() else null
            if (d != null) {
                kind = if (banner != 0) "b" else "i"
                val (w, h) = if (banner != 0) 240 to 135 else 128 to 128
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                d.setBounds(0, 0, w, h)
                d.draw(canvas)
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                png = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            }
        }
        return "app $kind $system ${word(label)} ${word(info.versionName.orEmpty())} $png"
    }

    // MARK: Sessions

    private val manager: Any by lazy {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "media_session") as IBinder? ?: error("no media_session service")
        Class.forName("android.media.session.ISessionManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: error("no session manager")
    }

    private val getSessions: Method by lazy {
        manager.javaClass.methods.first { it.name == "getSessions" && it.parameterTypes.size == 2 }
    }

    private val asController: Method by lazy {
        Class.forName("android.media.session.ISessionController\$Stub").getMethod("asInterface", IBinder::class.java)
    }

    /** The user whose sessions we may list: all of them (-1), else the current one (-2), else the owner (0). */
    private var user: Int? = null

    private fun sessions(): List<Any> {
        var failure: Throwable? = null
        for (u in user?.let { listOf(it) } ?: listOf(-1, -2, 0)) {
            try {
                val result = getSessions.invoke(manager, null, u)
                user = u
                return items(result).mapNotNull(::controller)
            } catch (e: InvocationTargetException) {
                failure = e.targetException
            }
        }
        throw failure ?: IllegalStateException("can't list media sessions")
    }

    /** A List, or a ParceledListSlice. */
    private fun items(result: Any?): List<Any?> = when (result) {
        null -> emptyList()
        is List<*> -> result
        else -> (result.javaClass.getMethod("getList").invoke(result) as? List<*>).orEmpty()
    }

    /** An ISessionController from what getSessions gave: a binder (≤ 9) or a MediaSession.Token (10+). */
    private fun controller(o: Any?): Any? {
        if (o == null) return null
        if (o is IInterface) return o
        if (o is IBinder) return asController.invoke(null, o)
        val inner = try {
            o.javaClass.getDeclaredMethod("getBinder").also { it.isAccessible = true }.invoke(o)
        } catch (_: Throwable) {
            try {
                o.javaClass.getDeclaredField("mBinder").also { it.isAccessible = true }.get(o)
            } catch (_: Throwable) {
                null
            }
        }
        return when (inner) {
            is IInterface -> inner
            is IBinder -> asController.invoke(null, inner)
            else -> null
        }
    }

    private fun packageOf(c: Any): String = (call(c, "getPackageName") as? String).orEmpty()

    // MARK: Calls

    private fun method(c: Any, name: String): Method? =
        c.javaClass.methods.filter { it.name == name }.maxByOrNull { it.parameterTypes.size }

    /** Calls [name] whatever its signature on this Android version: see the class comment. */
    private fun call(c: Any, name: String, vararg values: Number): Any? {
        val m = method(c, name) ?: throw NoSuchMethodException(name)
        var next = 0
        val args = m.parameterTypes.map<Class<*>, Any?> { type ->
            when (type) {
                String::class.java -> CALLER
                Long::class.javaPrimitiveType -> values[next++].toLong()
                Float::class.javaPrimitiveType -> values[next++].toFloat()
                Int::class.javaPrimitiveType -> values[next++].toInt()
                Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }.toTypedArray()
        return try {
            m.invoke(c, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    private fun describe(t: Throwable): String =
        "${t.javaClass.simpleName}: ${t.message.orEmpty()}".replace('\n', ' ').take(300)
}

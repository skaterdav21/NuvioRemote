package dev.nuvioremote.account

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Your Nuvio account, the one Nuvio on the TV is signed in to: the same server and public client key the Nuvio apps
 * use (a Supabase backend at api.nuvio.tv).
 *
 * Signing in keeps only the session (access and refresh tokens), never the password. The access token lasts about an
 * hour; it's renewed with the refresh token before it runs out, and the new refresh token (they rotate) is saved
 * straight away, so the app stays signed in across restarts, updates and days off. Only a refresh the server rejects
 * (signed out elsewhere, password changed) signs the app out.
 */
class NuvioAccount private constructor(context: Context) {
    data class Session(
        val email: String,
        val userId: String,
        val accessToken: String,
        val refreshToken: String,
        val expiresAt: Long,        // epoch ms
    )

    data class Profile(
        val index: Int, val name: String, val color: String?, val avatarUrl: String?, val pin: Boolean,
        /** It uses the first profile's addons instead of its own. */
        val sharesAddons: Boolean = false,
    )

    /** One addon of a profile, as the account keeps it. */
    data class AddonRow(val url: String, val name: String?, val enabled: Boolean, val order: Int)

    /** One row of Nuvio's watch progress (what its Continue Watching row is built from). */
    data class Progress(
        val key: String,
        val contentId: String,
        val contentType: String,
        val videoId: String,
        val season: Int?,
        val episode: Int?,
        val positionMs: Long,
        val durationMs: Long,
        val lastWatched: Long,
    )

    /** The server said this session is over: sign in again. */
    class SignedOut(message: String) : IOException(message)

    private val prefs = context.applicationContext.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val lock = Mutex()

    var session: Session? = load()
        private set

    // MARK: Sign in and out

    suspend fun signIn(email: String, password: String): Session {
        val body = JSONObject().put("email", email.trim()).put("password", password)
        val r = call("$AUTH/token?grant_type=password", body, token = null)
        return lock.withLock { save(sessionFrom(r, fallbackEmail = email.trim())) }
    }

    fun signOut() {
        val s = session
        session = null
        prefs.edit().clear().apply()
        // Best effort: end the session on the server too (not waited for, and fine if offline).
        if (s != null) Thread {
            runCatching { post("$AUTH/logout", JSONObject(), s.accessToken) }
        }.start()
    }

    /** A valid access token, refreshed first when it's about to run out. */
    private suspend fun token(forceRefresh: Boolean = false): String = lock.withLock {
        val s = session ?: throw SignedOut("Not signed in.")
        if (!forceRefresh && s.expiresAt - System.currentTimeMillis() > 90_000) return@withLock s.accessToken
        // Never cut off halfway: the old refresh token is spent as soon as the server answers with the new one.
        withContext(NonCancellable) { renew(s) }
    }

    private suspend fun renew(s: Session): String {
        val r = try {
            call("$AUTH/token?grant_type=refresh_token", JSONObject().put("refresh_token", s.refreshToken), token = null)
        } catch (e: HttpError) {
            // 400/401 from the auth server: the refresh token is dead (revoked, reused, or the account changed).
            if (e.code in 400..401) {
                session = null
                prefs.edit().remove(K_REFRESH).remove(K_ACCESS).apply()
                throw SignedOut("Your Nuvio sign-in ran out. Sign in again.")
            }
            throw e
        }
        return save(sessionFrom(r, fallbackEmail = s.email)).accessToken
    }

    // MARK: Data

    suspend fun profiles(): List<Profile> {
        val a = rpc("sync_pull_profiles", JSONObject()) as? JSONArray ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Profile(
                index = o.optInt("profile_index", 1),
                name = o.optString("name").ifBlank { "Profile ${o.optInt("profile_index", 1)}" },
                color = o.text("avatar_color_hex"),
                avatarUrl = o.text("avatar_url")?.takeIf { it.startsWith("http") },
                pin = o.optBoolean("pin_enabled"),
                sharesAddons = o.optInt("profile_index", 1) != 1 && o.optBoolean("uses_primary_addons"),
            )
        }.sortedBy { it.index }
    }

    suspend fun progress(profileIndex: Int, limit: Int = 300): List<Progress> {
        val params = JSONObject().put("p_profile_id", profileIndex).put("p_limit", limit)
        val a = rpc("sync_pull_watch_progress", params) as? JSONArray ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val contentId = o.optString("content_id").trim().ifBlank { return@mapNotNull null }
            Progress(
                key = o.optString("progress_key"),
                contentId = contentId,
                contentType = o.optString("content_type"),
                videoId = o.optString("video_id"),
                season = o.optIntOrNull("season"),
                episode = o.optIntOrNull("episode"),
                positionMs = o.optLong("position"),
                durationMs = o.optLong("duration"),
                lastWatched = o.optLong("last_watched"),
            )
        }
    }

    /** Saves where playback is, as Nuvio does from its own player: it's what Continue Watching is built from. */
    suspend fun saveProgress(profileIndex: Int, entries: List<Progress>) {
        rpc("sync_push_watch_progress", progressParams(profileIndex, entries, clientId))
    }

    /** Marks finished movies and episodes (each with its title) as watched. */
    suspend fun saveWatched(profileIndex: Int, items: List<Pair<Progress, String>>) {
        rpc("sync_push_watched_items", watchedParams(profileIndex, items, clientId))
    }

    /** A profile's own addons, in order. Asks who owns the account first, as Nuvio does: a linked device isn't the owner. */
    suspend fun addons(profileIndex: Int): List<AddonRow> {
        val owner = (rpc("get_sync_owner", JSONObject()) as? String)?.trim('"', ' ')?.takeIf { it.isNotEmpty() }
            ?: throw IOException("The Nuvio server didn't say whose addons to read.")
        val id = java.net.URLEncoder.encode(owner, "UTF-8")
        val url = "$REST/addons?select=url,name,enabled,sort_order&user_id=eq.$id&profile_id=eq.$profileIndex&order=sort_order.asc"
        val a = try {
            read(url, token())
        } catch (e: HttpError) {
            if (e.code != 401) throw e
            read(url, token(forceRefresh = true))
        } as? JSONArray ?: throw IOException("The Nuvio server sent an unexpected answer.")
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            AddonRow(o.getString("url"), o.text("name"), o.optBoolean("enabled", true), o.optInt("sort_order", i))
        }.sortedBy { it.order }
    }

    /**
     * Adds, takes out or changes a profile's addons with [edit] (null: nothing to do). The server only takes the whole
     * list, so nothing is saved when the list couldn't be read or came back empty, and it's read again afterwards: if
     * any other addon went missing, the list from before is put back.
     */
    suspend fun editAddons(profileIndex: Int, edit: (List<AddonRow>) -> List<AddonRow>?) {
        val before = addons(profileIndex)
        if (before.isEmpty()) throw IOException("This profile has no addons saved in your Nuvio account. Open Nuvio on the TV with it once, then try again.")
        val wanted = edit(before) ?: return
        // Closing the sheet halfway doesn't skip the check.
        withContext(NonCancellable) {
            rpc("sync_push_addons", addonParams(profileIndex, wanted, clientId))
            val after = addons(profileIndex)
            if (after.map { it.url } != wanted.map { it.url }) {
                rpc("sync_push_addons", addonParams(profileIndex, before, clientId))
                throw IOException("Nuvio didn't keep the addon list as it was sent, so the old one was put back.")
            }
        }
    }

    /** Names this phone as the one that saved it, so every Nuvio on the TVs takes it as news. */
    private val clientId: String by lazy {
        val own = context.applicationContext.getSharedPreferences("sync_client", Context.MODE_PRIVATE)
        own.getString("id", null) ?: ("nuvio-remote-" + java.util.UUID.randomUUID().toString().replace("-", ""))
            .also { own.edit().putString("id", it).apply() }
    }

    /** Nuvio Launcher's saved setup and its number, which a save has to name (the service refuses one based on an old copy). */
    class LauncherSetup(val revision: Int, val data: JSONObject)

    /** This phone, as the launcher's sync service tells devices apart. */
    private val setupDevice: String by lazy {
        val own = context.applicationContext.getSharedPreferences("sync_client", Context.MODE_PRIVATE)
        own.getString("setup_device", null) ?: java.util.UUID.randomUUID().toString().also { own.edit().putString("setup_device", it).apply() }
    }

    /** One call to the launcher's sync service with the Nuvio sign-in, renewed once if it had run out. */
    private suspend fun setupCall(server: String, method: String, body: String? = null): Pair<Int, String> {
        suspend fun once(token: String): Pair<Int, String> = withContext(Dispatchers.IO) {
            val c = URL("$server/v1/setup").openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 10_000
                c.readTimeout = 30_000
                c.setRequestProperty("Accept", "application/json")
                c.setRequestProperty("apikey", ANON_KEY)
                c.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    val bytes = body.toByteArray()
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setFixedLengthStreamingMode(bytes.size)
                    c.outputStream.use { it.write(bytes) }
                }
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                code to (stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                c.disconnect()
            }
        }
        val first = once(token())
        return if (first.first == 401) once(token(forceRefresh = true)) else first
    }

    private fun setupProblem(code: Int): IOException =
        if (code == 401) SignedOut("Sign in to Nuvio again.") else HttpError(code, "Nuvio Launcher's sync answered $code.")

    private suspend fun setupFrom(server: String): LauncherSetup? {
        val (code, text) = setupCall(server, "GET")
        return when (code) {
            200 -> JSONObject(text).let { o -> o.optJSONObject("data")?.let { LauncherSetup(o.optInt("revision"), it) } }
            404 -> null
            else -> throw setupProblem(code)
        }
    }

    /**
     * The setup Nuvio Launcher 1.2.5 and newer saves for this account with its Setup Sync: playlists, logins, favorites
     * and settings. It's kept by the launcher's own small service, which checks the Nuvio sign-in. Null when nothing is
     * saved for the account (Setup Sync off on the TV).
     */
    suspend fun launcherSetup(): LauncherSetup? = setupFrom(launcherSync)

    /** The same setup for Live TV, from the service launchers before 1.2.5 used when the new one has nothing. */
    suspend fun liveTvSetup(): JSONObject? {
        val problem = try {
            launcherSetup()?.let { return it.data }
            null
        } catch (e: IOException) { e }
        val old = try { setupFrom(launcherSyncBefore) } catch (e: IOException) { throw problem ?: e }
        if (old == null && problem != null) throw problem
        return old?.data
    }

    /**
     * Changes the saved setup with [edit], which gives how many settings it changed. A TV saving at the same moment
     * wins the race, not the setting: its copy is read again and the same edit made to that. How many were saved.
     */
    suspend fun editLauncherSetup(edit: (JSONObject) -> Int): Int {
        repeat(4) {
            val setup = launcherSetup() ?: throw IOException("Nothing is saved for this account any more.")
            val changed = edit(setup.data)
            if (changed == 0) return 0
            val body = JSONObject().put("baseRevision", setup.revision).put("device", "Nuvio Remote (${android.os.Build.MODEL})")
                .put("deviceId", setupDevice).put("data", setup.data)
            when (val code = setupCall(launcherSync, "PUT", body.toString()).first) {
                200 -> return changed
                409 -> kotlinx.coroutines.delay(400)
                413 -> throw IOException("The saved setup is too big for the launcher's sync service.")
                429 -> throw IOException("The launcher's sync service has had enough saves for now. Try again later.")
                else -> throw setupProblem(code)
            }
        }
        throw IOException("A TV keeps saving at the same time. Try again in a minute.")
    }

    /** What a [dev.nuvioremote.party.NuvioRoom] needs: Watch Together's functions and its live channel. */
    val watchTogether = object : dev.nuvioremote.party.NuvioRoom.Server {
        override suspend fun rpc(name: String, params: JSONObject) = this@NuvioAccount.rpc(name, params)
        override suspend fun token() = this@NuvioAccount.token()
        override val socketUrl get() = server.replaceFirst("http", "ws") + "/realtime/v1/websocket?nuvio_realtime=1&vsn=1.0.0&apikey=" + ANON_KEY
    }

    /** A database function, as the signed-in user. An expired token is refreshed and the call tried once more. */
    private suspend fun rpc(name: String, params: JSONObject): Any? {
        val url = "$REST/rpc/$name"
        return try {
            call(url, params, token())
        } catch (e: HttpError) {
            if (e.code != 401) throw e
            call(url, params, token(forceRefresh = true))
        }
    }

    // MARK: Storage

    private fun load(): Session? {
        val refresh = prefs.getString(K_REFRESH, null)?.takeIf { it.isNotBlank() } ?: return null
        return Session(
            email = prefs.getString(K_EMAIL, "").orEmpty(),
            userId = prefs.getString(K_USER, "").orEmpty(),
            accessToken = prefs.getString(K_ACCESS, "").orEmpty(),
            refreshToken = refresh,
            expiresAt = prefs.getLong(K_EXPIRES, 0L),
        )
    }

    /** Saved with commit(), not apply(): a rotated refresh token lost to a crash would sign the app out. */
    private fun save(s: Session): Session {
        prefs.edit()
            .putString(K_EMAIL, s.email).putString(K_USER, s.userId)
            .putString(K_ACCESS, s.accessToken).putString(K_REFRESH, s.refreshToken)
            .putLong(K_EXPIRES, s.expiresAt)
            .commit()
        session = s
        return s
    }

    private fun sessionFrom(r: Any?, fallbackEmail: String): Session {
        val o = r as? JSONObject ?: throw IOException("The Nuvio server sent an unexpected answer.")
        val access = o.optString("access_token").ifBlank { throw IOException("The Nuvio server sent no session.") }
        val refresh = o.optString("refresh_token").ifBlank { throw IOException("The Nuvio server sent no session.") }
        val expiresAt = o.optLong("expires_at", 0L).takeIf { it > 0 }?.times(1000)
            ?: (System.currentTimeMillis() + o.optLong("expires_in", 3600L) * 1000)
        val user = o.optJSONObject("user")
        return Session(
            email = user?.text("email") ?: fallbackEmail,
            userId = user?.text("id").orEmpty(),
            accessToken = access,
            refreshToken = refresh,
            expiresAt = expiresAt,
        )
    }

    // MARK: HTTP

    class HttpError(val code: Int, message: String) : IOException(message)

    private suspend fun call(url: String, body: JSONObject, token: String?): Any? = withContext(Dispatchers.IO) {
        val (code, text) = post(url, body, token)
        if (code !in 200..299) throw HttpError(code, errorText(code, text))
        parse(text)
    }

    private suspend fun read(url: String, token: String): Any? = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("apikey", ANON_KEY)
            c.setRequestProperty("Authorization", "Bearer $token")
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw HttpError(code, errorText(code, text))
            parse(text)
        } finally {
            c.disconnect()
        }
    }

    private fun post(url: String, body: JSONObject, token: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("apikey", ANON_KEY)
            c.setRequestProperty("Authorization", "Bearer " + (token ?: ANON_KEY))
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            return code to (stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            c.disconnect()
        }
    }

    private fun parse(text: String): Any? {
        val t = text.trim()
        return when {
            t.isEmpty() || t == "null" -> null
            t.startsWith("[") -> JSONArray(t)
            t.startsWith("{") -> JSONObject(t)
            else -> t
        }
    }

    /** Supabase errors come as error_description (auth), msg, or message (database). */
    private fun errorText(code: Int, text: String): String {
        val o = runCatching { JSONObject(text) }.getOrNull()
        val raw = o?.let { it.text("error_description") ?: it.text("msg") ?: it.text("message") ?: it.text("error") }
        return when {
            raw != null && raw.contains("Invalid login credentials", ignoreCase = true) -> "Wrong email or password."
            raw != null && raw.contains("Email not confirmed", ignoreCase = true) -> "Confirm your email first (check your inbox)."
            code == 429 -> "Too many tries. Wait a minute and try again."
            raw != null -> raw
            else -> "The Nuvio server answered $code."
        }
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun JSONObject.optIntOrNull(key: String): Int? = if (isNull(key) || !has(key)) null else optInt(key)

    companion object {
        @android.annotation.SuppressLint("StaticFieldLeak")       // only keeps preferences
        @Volatile private var instance: NuvioAccount? = null

        /**
         * One for the whole app: refresh tokens rotate, so two that each kept a session would sign each other out.
         */
        fun get(context: Context): NuvioAccount =
            instance ?: synchronized(this) { instance ?: NuvioAccount(context).also { instance = it } }

        fun progressParams(profileIndex: Int, entries: List<Progress>, clientId: String): JSONObject = JSONObject()
            .put("p_entries", JSONArray(entries.map { e ->
                JSONObject()
                    .put("content_id", e.contentId).put("content_type", e.contentType).put("video_id", e.videoId)
                    .apply { e.season?.let { put("season", it) }; e.episode?.let { put("episode", it) } }
                    .put("position", e.positionMs).put("duration", e.durationMs)
                    .put("last_watched", e.lastWatched).put("progress_key", e.key)
            }))
            .put("p_profile_id", profileIndex)
            .put("p_origin_client_id", clientId)

        fun addonParams(profileIndex: Int, rows: List<AddonRow>, clientId: String): JSONObject = JSONObject()
            .put("p_addons", JSONArray(rows.mapIndexed { i, r ->
                JSONObject().put("url", r.url).put("sort_order", i).put("enabled", r.enabled).apply { r.name?.let { put("name", it) } }
            }))
            .put("p_profile_id", profileIndex)
            .put("p_origin_client_id", clientId)

        fun watchedParams(profileIndex: Int, items: List<Pair<Progress, String>>, clientId: String): JSONObject = JSONObject()
            .put("p_items", JSONArray(items.map { (e, title) ->
                JSONObject()
                    .put("content_id", e.contentId).put("content_type", e.contentType).put("title", title)
                    .put("season", e.season ?: JSONObject.NULL).put("episode", e.episode ?: JSONObject.NULL)
                    .put("watched_at", e.lastWatched)
            }))
            .put("p_profile_id", profileIndex)
            .put("p_origin_client_id", clientId)

        /** Nuvio's server; the on-device test puts its own here. */
        @Volatile var server = "https://api.nuvio.tv"
        private val AUTH get() = "$server/auth/v1"
        private val REST get() = "$server/rest/v1"
        /** Nuvio Launcher's Setup Sync service: since 1.2.5, and the one before (tests put their own here). */
        @Volatile var launcherSync = "https://livetv-cloud.nuvioplusiptv.workers.dev"
        @Volatile var launcherSyncBefore = "https://nuvioone-sync.nuviotv-sync.workers.dev"

        /** Nuvio's public client key (the "anon" key every Nuvio app ships; it only identifies the app). */
        private const val ANON_KEY =
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJyb2xlIjoiYW5vbiIsImlzcyI6InN1cGFiYXNlIiwi" +
                "aWF0IjoxNzgxNTIxMzQ2LCJleHAiOjE5MzkyMDEzNDZ9.tmQaj682pwzehpqlgCDMnySOqiUvpgRbrE43T4VJpDI"

        private const val K_EMAIL = "email"
        private const val K_USER = "userId"
        private const val K_ACCESS = "access"
        private const val K_REFRESH = "refresh"
        private const val K_EXPIRES = "expiresAt"
    }
}

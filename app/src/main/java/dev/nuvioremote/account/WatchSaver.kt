package dev.nuvioremote.account

import android.content.Context
import dev.nuvioremote.party.Party
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Saves what a party or cast plays to your Nuvio account, so Nuvio's Continue Watching moves on with it. The TVs play
 * it in a player Nuvio knows nothing about, so the phone tells the account, exactly as Nuvio does after its own player.
 *
 * What couldn't be sent (no internet, the app was closed) is kept on the phone and goes with the next one.
 */
object WatchSaver {
    /** One spot to save. [email] and [profile]: whose Continue Watching it belongs to. */
    data class Entry(
        val email: String,
        val profile: Int,
        val contentId: String,
        val title: String,
        val series: Boolean,
        val season: Int,
        val episode: Int,
        val positionMs: Long,
        val durationMs: Long,
        val at: Long,
    ) {
        val finished: Boolean get() = durationMs > 0 && positionMs >= durationMs * ContinueRow.DONE_AT
        val slot: String get() = "$email#$profile#${progress.key}"
        val progress: NuvioAccount.Progress
            get() = NuvioAccount.Progress(
                key = if (series) "${contentId}_s${season}e$episode" else contentId,
                contentId = contentId,
                contentType = if (series) "series" else "movie",
                videoId = if (series) "$contentId:$season:$episode" else contentId,
                season = season.takeIf { series },
                episode = episode.takeIf { series },
                positionMs = positionMs,
                durationMs = durationMs,
                lastWatched = at,
            )
    }

    private const val KEY = "pending"
    private const val KEEP_MS = 14 * 24 * 60 * 60_000L
    /** Waiting this long, something newer may have been saved on a TV meanwhile: that one stays. */
    private const val STALE_MS = 2 * 60_000L
    private val RETRIES = listOf(20_000L, 60_000L, 5 * 60_000L, 15 * 60_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sending = Mutex()
    private var job: Job? = null

    private val _saved = MutableStateFlow(0)
    /** Goes up when a stop or a finished episode reached the account: time to show the row anew. */
    val saved: StateFlow<Int> = _saved

    /** [owner] as in [dev.nuvioremote.AccountSync.owner]: "email#profile". Null when there's nobody to save it for. */
    fun owner(owner: String): Pair<String, Int>? {
        val profile = owner.substringAfterLast('#', "").toIntOrNull() ?: return null
        return owner.substringBeforeLast('#').takeIf { it.isNotBlank() }?.let { it to profile }
    }

    /** Titles Nuvio knows (not YouTube or live TV). */
    fun saves(contentId: String): Boolean = IMDB.matches(contentId)
    private val IMDB = Regex("^tt\\d{5,10}$")

    @Synchronized
    fun save(context: Context, e: Entry, show: Boolean) {
        val app = context.applicationContext
        keep(app, put(load(app), e))
        if (show) showNext = true
        if (job == null) job = scope.launch {
            for (x in news) {
                // A try that fails is made again after a while, or right away with the next spot to save.
                for (wait in RETRIES) {
                    if (flush(app)) break
                    withTimeoutOrNull(wait) { news.receive() }
                }
            }
        }
        news.trySend(Unit)
    }

    private val news = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var showNext = false

    /** Sends what's waiting. True when nothing is left to try again. */
    suspend fun flush(context: Context): Boolean = sending.withLock {
        val app = context.applicationContext
        val account = NuvioAccount.get(app)
        val email = account.session?.email?.trim()?.lowercase() ?: return@withLock true
        val mine = load(app).filter { it.email == email }
        var ok = true
        for ((profile, waiting) in mine.groupBy { it.profile }) {
            try {
                val now = System.currentTimeMillis()
                val entries = if (waiting.none { now - it.at > STALE_MS }) waiting else {
                    val there = account.progress(profile).associate { it.key to it.lastWatched }
                    val (old, new) = waiting.partition { (there[it.progress.key] ?: 0L) > it.at }
                    drop(app, old)
                    new
                }
                if (entries.isEmpty()) continue
                try {
                    send(app, account, profile, entries)
                } catch (e: NuvioAccount.HttpError) {
                    if (entries.size == 1 || e.code !in 400..499) throw e
                    // One of them isn't accepted: it mustn't hold up the rest.
                    for (one in entries) runCatching { send(app, account, profile, listOf(one)) }
                        .onFailure { if (it is CancellationException) throw it; ok = false }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ok = false
                Party.log(null, "couldn't save to Nuvio's Continue Watching (kept for later): ${e.message}")
            }
        }
        if (ok && mine.isNotEmpty() && showNext) {
            showNext = false
            _saved.value++
        }
        ok
    }

    private suspend fun send(app: Context, account: NuvioAccount, profile: Int, entries: List<Entry>) {
        account.saveProgress(profile, entries.map { it.progress })
        val done = entries.filter { it.finished }
        if (done.isNotEmpty()) account.saveWatched(profile, done.map { it.progress to it.title })
        drop(app, entries)
        for (e in entries) Party.log(
            null,
            "saved to Nuvio: ${e.title}" + (if (e.series) " S${e.season}E${e.episode}" else "") +
                if (e.finished) ", watched" else " at ${e.positionMs / 1000} s",
        )
    }

    // MARK: Waiting on the phone

    /** The newest spot for each episode is all that counts. */
    fun put(list: List<Entry>, e: Entry): List<Entry> =
        (list.filter { it.slot != e.slot && e.at - it.at < KEEP_MS } + e).takeLast(200)

    @Synchronized
    private fun drop(app: Context, sent: List<Entry>) {
        if (sent.isNotEmpty()) keep(app, load(app) - sent.toSet())       // one saved anew meanwhile stays
    }

    private fun prefs(app: Context) = app.getSharedPreferences("watch_saver", Context.MODE_PRIVATE)
    private fun keep(app: Context, list: List<Entry>) = prefs(app).edit().putString(KEY, encode(list)).apply()
    private fun load(app: Context): List<Entry> = decode(prefs(app).getString(KEY, "[]"))

    fun encode(list: List<Entry>): String = JSONArray(list.map { e ->
        JSONObject().put("email", e.email).put("profile", e.profile).put("id", e.contentId).put("title", e.title)
            .put("series", e.series).put("season", e.season).put("episode", e.episode)
            .put("position", e.positionMs).put("duration", e.durationMs).put("at", e.at)
    }).toString()

    fun decode(text: String?): List<Entry> = runCatching {
        val a = JSONArray(text ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Entry(
                o.getString("email"), o.getInt("profile"), o.getString("id"), o.optString("title"), o.getBoolean("series"),
                o.optInt("season"), o.optInt("episode"), o.getLong("position"), o.getLong("duration"), o.getLong("at"),
            )
        }
    }.getOrDefault(emptyList())
}

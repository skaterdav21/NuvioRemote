package dev.nuvioremote

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.nuvioremote.account.ContinueRow
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.account.WatchSaver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Nuvio account side of the app: signed in or not, which profile, and that profile's Continue Watching, the same
 * row Nuvio shows on the TV. The last row pulled is kept on the phone, so it's there at once on launch (and offline),
 * then refreshed: on launch, whenever the app comes back to the front, and after sending something to the TV.
 */
class AccountSync(private val context: Context, private val scope: CoroutineScope) {
    private val account = NuvioAccount.get(context)

    /** Nuvio Launcher's synced Live TV setup (see [NuvioAccount.liveTvSetup]). */
    suspend fun liveTvSetup() = account.liveTvSetup()
    suspend fun launcherSetup() = account.launcherSetup()
    suspend fun editLauncherSetup(edit: (JSONObject) -> Int) = account.editLauncherSetup(edit)
    private val prefs = context.getSharedPreferences("account_row", Context.MODE_PRIVATE)

    var email by mutableStateOf(account.session?.email)
        private set
    val signedIn: Boolean get() = email != null

    var profiles by mutableStateOf(loadProfiles())
        private set
    var profileIndex by mutableStateOf(prefs.getInt(K_PROFILE, 1))
        private set
    val profileName: String? get() = profiles.firstOrNull { it.index == profileIndex }?.name

    /** Whose Continue watching this is: the account and its profile, or "" when signed out. */
    val owner: String get() = email?.let { "${it.trim().lowercase()}#$profileIndex" }.orEmpty()

    /** The account's Continue Watching, newest first (cached until the next pull). */
    var row by mutableStateOf(if (account.session != null) History.decode(prefs.getString(K_ROW, "[]")) else emptyList())
        private set
    /** Every title the account has any progress for, with when it was last watched: tells a stale phone entry apart. */
    private var seen: Map<String, Long> = loadSeen()

    var syncing by mutableStateOf(false)
        private set
    var lastSynced by mutableStateOf(prefs.getLong(K_SYNCED, 0L))
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var job: Job? = null

    suspend fun signIn(email: String, password: String) {
        val s = account.signIn(email, password)
        this.email = s.email
        error = null
        val list = runCatching { account.profiles() }.getOrDefault(emptyList())
        profiles = list
        saveProfiles(list)
        // Nuvio's first profile unless the account doesn't have one by that number.
        val pick = list.firstOrNull { it.index == profileIndex } ?: list.firstOrNull()
        profileIndex = pick?.index ?: 1
        prefs.edit().putInt(K_PROFILE, profileIndex).apply()
        refresh(force = true)
    }

    /** The profiles as they are now (renamed, added, sharing addons or not). */
    suspend fun reloadProfiles() {
        account.profiles().takeIf { it.isNotEmpty() }?.let { profiles = it; saveProfiles(it) }
    }
    suspend fun addons(profile: Int) = account.addons(profile)
    suspend fun editAddons(profile: Int, edit: (List<NuvioAccount.AddonRow>) -> List<NuvioAccount.AddonRow>?) = account.editAddons(profile, edit)

    fun signOut() {
        job?.cancel()
        job = null
        syncing = false
        account.signOut()
        email = null
        profiles = emptyList()
        row = emptyList()
        seen = emptyMap()
        error = null
        lastSynced = 0
        prefs.edit().clear().apply()
    }

    fun selectProfile(index: Int) {
        if (index == profileIndex) return
        profileIndex = index
        row = emptyList()
        seen = emptyMap()
        prefs.edit().putInt(K_PROFILE, index).remove(K_ROW).remove(K_SEEN).apply()
        refresh(force = true)
    }

    /** Hides a card until that title is watched again (Nuvio on the TV keeps its progress). */
    fun hide(id: String) {
        val e = row.firstOrNull { it.item.id == id } ?: return
        val hidden = loadHidden().apply { put(id, e.at) }
        prefs.edit().putString(hiddenKey, hidden.toString()).apply()
        row = row.filter { it.item.id != id }
        prefs.edit().putString(K_ROW, History.encode(row)).apply()
    }

    /** What Continue Watching shows: this profile's row, plus what was just sent from this phone in it. */
    fun merge(local: List<History.Entry>): List<History.Entry> = History.merge(local, owner, row, seen)

    /** Pulls the row again (at most every 20 s unless [force]). Errors show in the account sheet, the cached row stays. */
    fun refresh(force: Boolean = false) {
        if (account.session == null) {
            // It ran out while a party was being saved: say so here.
            if (email != null) { signOut(); error = "Your Nuvio sign-in ran out. Sign in again." }
            return
        }
        if (!force && (job?.isActive == true || System.currentTimeMillis() - lastSynced < 20_000)) return
        job?.cancel()
        job = scope.launch {
            syncing = true
            try {
                if (profiles.isEmpty()) runCatching { account.profiles() }.getOrNull()?.let { profiles = it; saveProfiles(it) }
                WatchSaver.flush(context)       // what a party played and couldn't be saved yet: part of the row too
                val records = account.progress(profileIndex)
                seen = records.groupBy { it.contentId }.mapValues { (_, r) -> r.maxOf { it.lastWatched } }
                val hidden = loadHidden()
                val picks = ContinueRow.picks(records).filter { p -> p.lastWatched > hidden.optLong(p.contentId, Long.MIN_VALUE) }
                row = resolve(picks)
                lastSynced = System.currentTimeMillis()
                error = null
                prefs.edit()
                    .putString(K_ROW, History.encode(row))
                    .putString(K_SEEN, JSONObject(seen.mapValues { it.value }).toString())
                    .putLong(K_SYNCED, lastSynced)
                    .apply()
            } catch (e: NuvioAccount.SignedOut) {
                signOut()
                error = e.message
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't refresh Continue watching: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                // Cancelled for a newer pull (another profile): that one is still going.
                if (job == null || job === coroutineContext[Job]) syncing = false
            }
        }
    }

    /** Titles, art and episode names from Cinemeta (as the rest of the app), 4 at a time; cached art when offline. */
    private suspend fun resolve(picks: List<ContinueRow.Pick>): List<History.Entry> = coroutineScope {
        val cached = row.associateBy { it.item.id }
        val gate = Semaphore(4)
        picks.map { p ->
            async {
                gate.withPermit {
                    val page = Meta.details(p.contentId, p.series)
                    val item = page?.item ?: cached[p.contentId]?.item ?: return@withPermit null
                    val ep = page?.episodes?.firstOrNull { it.season == p.season && it.episode == p.episode }
                    if (p.finished) {
                        // Up next: the episode after the finished one, once it's out.
                        val next = page?.after(p.season, p.episode)?.takeIf { it.aired } ?: return@withPermit null
                        History.Entry(
                            item = item, season = p.season, episode = p.episode, episodeName = ep?.name,
                            nextSeason = next.season, nextEpisode = next.episode, nextName = next.name,
                            at = p.lastWatched, fromAccount = true,
                        )
                    } else {
                        History.Entry(
                            item = item,
                            season = if (p.series) p.season else 0,
                            episode = if (p.series) p.episode else 0,
                            episodeName = ep?.name ?: cached[p.contentId]?.episodeName,
                            at = p.lastWatched, positionMs = p.positionMs, durationMs = p.durationMs, fromAccount = true,
                        )
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    /** Each profile hides its own cards (the plain key is from before that: every profile starts from it). */
    private val hiddenKey: String get() = "$K_HIDDEN#$profileIndex"
    private fun loadHidden(): JSONObject =
        runCatching { JSONObject(prefs.getString(hiddenKey, null) ?: prefs.getString(K_HIDDEN, "{}")!!) }.getOrDefault(JSONObject())

    private fun loadSeen(): Map<String, Long> = runCatching {
        val o = JSONObject(prefs.getString(K_SEEN, "{}")!!)
        o.keys().asSequence().associateWith { o.optLong(it) }
    }.getOrDefault(emptyMap())

    private fun saveProfiles(list: List<NuvioAccount.Profile>) {
        val a = JSONArray(list.map { JSONObject().put("index", it.index).put("name", it.name).put("color", it.color).put("pin", it.pin).put("shares", it.sharesAddons) })
        prefs.edit().putString(K_PROFILES, a.toString()).apply()
    }

    private fun loadProfiles(): List<NuvioAccount.Profile> = runCatching {
        val a = JSONArray(prefs.getString(K_PROFILES, "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            NuvioAccount.Profile(o.optInt("index", 1), o.optString("name"), o.optString("color").takeIf { it.startsWith("#") }, null, o.optBoolean("pin"), o.optBoolean("shares"))
        }
    }.getOrDefault(emptyList())

    private companion object {
        const val K_PROFILE = "profile"
        const val K_PROFILES = "profiles"
        const val K_ROW = "row"
        const val K_SEEN = "seen"
        const val K_HIDDEN = "hidden"
        const val K_SYNCED = "synced"
    }
}

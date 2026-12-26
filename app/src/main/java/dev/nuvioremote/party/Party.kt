package dev.nuvioremote.party

import android.content.Context
import android.os.SystemClock
import dev.nuvioremote.History
import dev.nuvioremote.Meta
import dev.nuvioremote.RemoteService
import dev.nuvioremote.Title
import dev.nuvioremote.TvFinder
import dev.nuvioremote.TvLink
import dev.nuvioremote.account.WatchSaver
import dev.nuvioremote.screen.HereScreen
import dev.nuvioremote.screen.HereScreen.isHere
import dev.nuvioremote.account.WatchTracker
import dev.nuvioremote.addons.Source
import dev.nuvioremote.speaker.FilmSound
import dev.nuvioremote.speaker.SpeakerFinder
import dev.nuvioremote.speaker.SpeakerLink
import dev.nuvioremote.sync.Clock
import dev.nuvioremote.sync.EpisodeEnd
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import dev.nuvioremote.sync.SeekSent
import dev.nuvioremote.sync.Step
import dev.nuvioremote.sync.Sync
import dev.nuvioremote.sync.Track
import dev.nuvioremote.sync.Video
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The watch party: the same video on two (or more) TVs at the same moment, so you can walk from one room to the next
 * and pick up at the same spot.
 *
 * A source picked on the phone (a link from one of your addons) opens in Nuvio on the TV boxes, handed over through
 * its own Watch Together ([NuvioRoom]), with Just Player or VLC as the backup, and in the other screens' own players; or Nuvio opens its own source list on every TV and you pick the same one on
 * each. Each TV is held as soon as it plays. Once all are in, they're put at the same spot and started together. From
 * then on, every second, each TV is compared with the party's clock and nudged, seeked or held back ([Sync]); pause,
 * play or a jump on any TV's own remote takes the others along.
 *
 * It runs on its own thread, kept alive by the remote's foreground service, so it carries on with the phone in your
 * pocket.
 */
object Party {
    /**
     * A TV in the party. [kind] Box: an Android TV box reached over ADB (Just Player or Nuvio on it). [kind] Tv: a
     * smart TV's own player reached over DLNA (LG and others), at its description [location]. [kind] Speaker: a Google
     * speaker or speaker group, which plays the sound for the screens; [host] is its lasting id.
     */
    data class Member(val host: String, val name: String, val kind: Kind = Kind.Box, val location: String? = null) {
        /** An iPad or tablet with Nuvio Remote: its lasting id, whatever its address is today. */
        val screenId: String? get() = Dlna.ownId(location)
        val isSpeaker: Boolean get() = kind == Kind.Speaker
    }

    enum class Kind { Box, Tv, Speaker }

    enum class NextMode { Off, Ask, Auto }

    /** What the party plays: a title, and the source picked on the phone (null: picked in Nuvio on each TV). */
    data class Media(
        val item: Meta.Item,
        val season: Int = 0,
        val episode: Int = 0,
        val episodeName: String? = null,
        val source: Source? = null,
        /** Backup sources, most like [source] first: the party moves on to the next if no TV can open this one. */
        val alternates: List<Source> = emptyList(),
        /** Where to start (resuming from Continue watching); 0 from the beginning. */
        val startMs: Long = 0L,
        /** A TV already playing it in Nuvio: it isn't started over, and the others join it where it is. */
        val adopt: String? = null,
        /** The Nuvio profile it was started in: the next episodes go in that one's Continue watching. */
        val owner: String = "",
    ) {
        val inNuvio: Boolean get() = source == null
        val subtitle: String
            get() = if (item.series) "S$season E$episode" + (episodeName?.let { " · $it" } ?: "")
            else listOfNotNull("Movie", item.year).joinToString(" · ")
    }

    enum class Phase { Off, Starting, Playing }

    enum class Tone { Good, Busy, Wait, Bad }

    data class TvView(
        val host: String,
        val name: String,
        val status: String,
        val detail: String?,
        val tone: Tone,
        val driftMs: Long?,
        val player: String,
        val key: String = host,
        /** The sound is on here ([soundOk] false: this screen can't be silenced from the phone). */
        val sound: Boolean = true,
        val soundOk: Boolean = true,
        val speaker: Boolean = false,
    )

    data class View(
        /** The room (or rooms) with sound; null when it's everywhere. */
        val soundIn: String? = null,
        /** The screens it's on now. */
        val playingOn: List<Member> = emptyList(),
        /** The TVs picked for the party. */
        val members: List<Member> = emptyList(),
        /** Party mode: Play buttons start the party on [members] instead of playing on the one TV. */
        val armed: Boolean = false,
        val phase: Phase = Phase.Off,
        val media: Media? = null,
        val paused: Boolean = true,
        /** Where the party is, at [at] (SystemClock.elapsedRealtime): see [positionAt]. */
        val positionMs: Long = 0L,
        val at: Long = 0L,
        val durationMs: Long = 0L,
        val tvs: List<TvView> = emptyList(),
        /** Some TVs are ready and others aren't: they could start without them. */
        val canStartNow: Boolean = false,
        val message: String? = null,
        /** Pause every TV while one is loading (buffering), and go on together. */
        val waitForLoading: Boolean = true,
        /** What happens when an episode ends on every TV: nothing, offer the next one, or play it. */
        val nextMode: NextMode = NextMode.Ask,
        /** Casting to one TV: when an episode ends, the next plays by itself. */
        val binge: Boolean = true,
        /** "Next: S1 E5 in 8 s", while the next episode is counting down or being found. */
        val upNext: String? = null,
        /** The next episode, offered (Ask) or queued: "S1 E5 · Name". Play it with [playNextNow]. */
        val nextOffer: String? = null,
        /** Queued by hand: the next episode plays when this one ends, whatever [nextMode] says. */
        val nextQueued: Boolean = false,
        /** Casting to one TV (not a party): its name. */
        val castingTo: String? = null,
        /** It began as a cast to one TV (others may have been added since): binge mode goes for it. */
        val fromCast: Boolean = false,
        /** That TV itself, to go on casting there. */
        val castTarget: Member? = null,
    ) {
        val active: Boolean get() = phase != Phase.Off
        /** A series played from a source picked on the phone: next-episode handling applies. */
        val canQueueNext: Boolean get() = media?.let { it.item.series && !it.inNuvio } == true
        val on: Boolean get() = armed && members.size >= 2

        /** Where the party is at [now], moving on between updates while it plays. */
        fun positionAt(now: Long): Long {
            val p = if (paused || phase != Phase.Playing) positionMs else positionMs + (now - at).coerceAtLeast(0L)
            return if (durationMs > 0L) p.coerceAtMost(durationMs) else p
        }
        val inSync: Int get() = tvs.count { it.tone == Tone.Good }
        /** "2 TVs in sync", "Starting…", "1 of 2 in sync". */
        val summary: String
            get() = when (phase) {
                Phase.Off -> if (on) "${members.size} TVs ready for a party" else "Watch party"
                Phase.Starting -> castingTo?.let { "Starting on $it…" } ?: "Starting on ${tvs.size} TVs…"
                Phase.Playing -> castingTo?.let { "Casting to $it" }
                    ?: if (inSync == tvs.size) "${tvs.size} TVs in sync" else "$inSync of ${tvs.size} in sync"
            }
    }

    /** After a box's Nuvio didn't come in: this long straight to a link player. */
    private const val NUVIO_AGAIN_MS = 15 * 60_000L
    private const val START_LATENCY_MS = 150L
    private const val IN_SYNC_MS = 150L
    private const val MAX_HOLD_MS = 120_000L
    private const val IDLE_END_MS = 30 * 60_000L
    private const val LOST_END_MS = 5 * 60_000L
    private const val URL_START_TIMEOUT_MS = 120_000L
    /** [Run.pkg] of a TV's own player (DLNA has no packages). */
    private const val TV_PLAYER = "tv-player"
    private const val LOADING_WAIT_MS = 3_500L
    /** An iPad that hasn't answered for this long isn't waited for. */
    private const val SCREEN_GONE_MS = 15_000L
    /** Speakers that take longer than this after the screens are ready come in when they play. */
    private const val SPEAKER_WAIT_MS = 12_000L
    /** Binge or "Play the next": the next episode is looked up this long before the end, so it starts right away. */
    private const val LOOK_AHEAD_MS = 120_000L
    private const val UP_NEXT_SECONDS = 10

    private val engine = Executors.newSingleThreadExecutor { Thread(it, "watch-party").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + engine)

    private val _view = MutableStateFlow(View())
    val view: StateFlow<View> = _view

    private lateinit var app: Context
    private var members = emptyList<Member>()
    /** Casting: the one TV it plays on, instead of the party's [members]. */
    private var castTo: Member? = null
    /** Screens added to a cast while it played: with it until it ends, next episodes included. */
    private var guests = emptyList<Member>()
    private var armed = false
    private var phase = Phase.Off
    private var media: Media? = null
    /** How far [media] was watched, for Nuvio's Continue Watching; null when Nuvio itself plays it, or can't know it. */
    private var watch: WatchTracker? = null
    private var clock: Clock? = null
    private val links = LinkedHashMap<String, TvControl>()
    private val runs = LinkedHashMap<String, Run>()
    private var job: Job? = null
    private var startNow = false
    private var pendingSeek = 0L
    private var seekJob: Job? = null
    private var message: String? = null
    private var messageAt = 0L
    private var lastActive = 0L
    private var waitForLoading = true
    private var nextMode = NextMode.Ask
    private var binge = true
    /** The rooms with sound (by key), null for all: stays through the episodes of a party. */
    private var soundOn: Set<String>? = null
    private var soundSet = false
    /** Screens turned down by the party, to bring back when it ends. */
    private val quieted = mutableSetOf<String>()
    /** Speakers the sound went to when they came in: only the first time, then it's where you put it. */
    private val soundGiven = mutableSetOf<String>()
    /** Smart TVs that do the sound for a box ([SoundPrefs.via]). */
    private val soundLinks = HashMap<String, DlnaLink>()
    private var nextQueued = false
    /** This ending was dealt with (played on, offered, cancelled, nothing left): once is enough. */
    private var endHandled = false
    private var lookAhead: Job? = null
    /** The next episode, ready to go (looked up when queued, offered or counted down). */
    private var nextReady: Media? = null
    private var nextOffer: String? = null
    private var upNext: String? = null
    private var upNextJob: Job? = null
    /** A TV that was loading made the party wait: who, to say when it goes on. */
    private var waitingFor: String? = null

    /** One TV during a party. */
    private class Run(val member: Member) {
        val host: String get() = member.host
        /** What it plays when that isn't the party's own (added with its own source to something on in Nuvio). */
        var own: Media? = null
        /** Giving the link another way after it failed: one try at a time. */
        var retrying = false
        /** The level last asked for, and whether it took. */
        var level: Int? = null
        var soundOk = true
        /** iPads, tablets and PCs give exact times and take small speed changes: held closer than a TV can be. */
        val track = Track().apply { exact = member.screenId != null || member.isSpeaker; lips = member.isSpeaker }
        /** How far off the party's clock it was the last few looks, for speakers that follow this screen. */
        val drifts = ArrayDeque<Long>()
        /** The player's package; `*` (whichever plays) in Nuvio until it plays, as Nuvio may use an external player. */
        var pkg = "*"
        var player = ""
        /** Nuvio itself plays the source picked on the phone here ([NuvioRoom]). */
        var viaNuvio = false
        /** Was already playing it when the party started: kept playing, the others join it. */
        var adopted = false
        var launchedAt = 0L
        var ready = false
        var error: String? = null
        var reading: Reading? = null
        var unreachableSince = 0L
        var frontChecked = 0L
        /** A TV player playing the source through the phone's relay. */
        var relayed = false
        /** Plain http was tried for this TV (if the TV couldn't play it, the retry goes through the phone). */
        var triedPlain = false
        /** The source wouldn't open on this TV (a player error, or the player closed or dropped it). */
        var sourceFailed = false
        /** Since when it's been loading (buffering) mid-party, 0 when it isn't. */
        var loadingSince = 0L
        /** Its last reading while playing or paused: was it at the end when it stopped? */
        var lastPlaying: Reading? = null
        var other = false
        /** An iPad that was closed or left: the others go on, and it's put at the party's spot when it's back. */
        var away = false
        /** Paused by us for a moment so the others catch up; cancelled by any command of the party's. */
        var holdJob: Job? = null
        var status = "Connecting…"
        var detail: String? = null
        var tone = Tone.Busy
    }

    // MARK: Setup

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        DlnaFinder.init(app)
        Power.init(app)
        Groups.init(app)
        SoundPrefs.init(app)
        SpeakerFinder.init(app)
        val prefs = app.getSharedPreferences("party", Context.MODE_PRIVATE)
        members = runCatching {
            val a = JSONArray(prefs.getString("members", "[]"))
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let {
                    Member(
                        it.optString("host"), it.optString("name"),
                        when (it.optString("kind")) { "tv" -> Kind.Tv; "speaker" -> Kind.Speaker; else -> Kind.Box },
                        it.optString("location").takeIf { l -> l.startsWith("http") },
                    )
                }?.takeIf { it.host.isNotBlank() }
            }
        }.getOrDefault(emptyList())
        armed = prefs.getBoolean("armed", false) && members.size >= 2
        waitForLoading = prefs.getBoolean("waitForLoading", true)
        nextMode = prefs.getString("nextMode", null)?.let { runCatching { NextMode.valueOf(it) }.getOrNull() }
            ?: NextMode.Ask
        binge = prefs.getBoolean("binge", true)
        Groups.default?.let { members = it.members }
        publish()
    }

    fun setWaitForLoading(on: Boolean) {
        scope.launch {
            waitForLoading = on
            app.getSharedPreferences("party", Context.MODE_PRIVATE).edit().putBoolean("waitForLoading", on).apply()
            publish()
        }
    }

    /** Binge mode for casting: on, the next episode plays by itself; off, it's offered. */
    fun setBinge(on: Boolean) {
        scope.launch {
            binge = on
            app.getSharedPreferences("party", Context.MODE_PRIVATE).edit().putBoolean("binge", on).apply()
            if (castTo != null && !nextQueued) {
                if (on && nextOffer != null && upNextJob == null) {
                    // The episode had ended and the next was only offered: go on with it.
                    nextOffer = null
                    endHandled = false
                } else if (!on && upNextJob != null) {
                    cancelNext()
                }
            }
            publish()
        }
    }

    /** What happens at an episode's end now: casting goes by binge mode, a party by its own setting. */
    private fun modeNow(): NextMode = when {
        castTo == null -> nextMode
        binge -> NextMode.Auto
        nextMode == NextMode.Off -> NextMode.Off
        else -> NextMode.Ask
    }

    fun setNextMode(mode: NextMode) {
        scope.launch {
            nextMode = mode
            app.getSharedPreferences("party", Context.MODE_PRIVATE).edit().putString("nextMode", mode.name).apply()
            publish()
        }
    }

    /**
     * Queue (or unqueue) the next episode: it plays right after this one ends. Looked up now, so it starts at once
     * and the phone shows which episode and source it'll be.
     */
    fun queueNext(on: Boolean) {
        scope.launch {
            nextQueued = on
            if (on) endHandled = false
            publish()
            if (!on) return@launch
            val m = media ?: return@launch
            val like = m.source ?: return@launch
            if (nextReady == null) {
                upNext = "Finding the next episode…"
                publish()
                nextReady = prepareNext(m, like)
                upNext = null
                if (nextReady == null) nextQueued = false
            }
            nextOffer = nextReady?.let(::label)
            note(nextReady?.let { "Queued: ${label(it)}" } ?: "No next episode to queue")
            publish()
        }
    }

    /** Play the offered or queued next episode now, on the same TVs. */
    fun playNextNow() {
        scope.launch {
            upNextJob?.cancel()
            upNextJob = null
            val m = media ?: return@launch
            val next = nextReady ?: m.source?.let { prepareNext(m, it) } ?: return@launch
            record(next)
            begin(next)
        }
    }

    /** The next episode's season and episode (for picking its source by hand), when there's a series on. */
    suspend fun nextEpisode(): Pair<Int, Int>? {
        val m = media ?: return null
        nextReady?.let { return it.season to it.episode }
        val ep = Meta.details(m.item.id, true)?.after(m.season, m.episode)?.takeIf { it.aired } ?: return null
        return ep.season to ep.episode
    }

    /** Stop the countdown to the next episode, or drop the offer or queue (the TVs stay where they are). */
    fun cancelUpNext() {
        scope.launch {
            cancelNext()
            publish()
        }
    }

    private fun cancelNext() {
        upNextJob?.cancel()
        upNextJob = null
        if (upNext != null) note("Next episode cancelled")
        upNext = null
        nextOffer = null
        nextQueued = false
    }

    /** The next episode, in Continue watching of the profile this was started in. */
    private fun record(m: Media) {
        runCatching {
            History(app).add(
                History.Entry(item = m.item, season = m.season, episode = m.episode, episodeName = m.episodeName, owner = m.owner),
            )
        }
    }

    /** To a spot, on every TV, at once (the time lines in the app, the notification's progress bar). */
    fun seekTo(positionMs: Long) {
        scope.launch {
            if (clock == null) return@launch
            seekJob?.cancel()
            pendingSeek = 0L
            moveAll(positionMs)
        }
    }

    // MARK: Saved groups

    /** The screens of [g]: for the next party, or right now when one is on (added and taken out as needed). */
    fun useGroup(g: Groups.Group) {
        scope.launch {
            if (phase == Phase.Off || media == null) {
                setMembersNow(g.members)
                armed = g.members.size >= 2
                save()
                publish()
                return@launch
            }
            val keys = g.members.map { it.key }.toSet()
            val here = runs.values.filter { it.error == null }.map { it.member.key }.toSet()
            for (m in g.members) if (m.key !in here) addTv(m)
            val leaving = runs.values.filter { it.member.key !in keys }.map { it.host }
            scope.launch { for (h in leaving) removeTv(h, stop = true) }
            if (castTo == null) setMembersNow(g.members)
        }
    }

    // MARK: Sound

    /** A tap on a room's sound, by [SoundPrefs.tapMoves]: moves it there, or switches that room. */
    fun tapSound(key: String) = scope.launch { setSound(Sound.tap(key, soundOn, rooms(), SoundPrefs.tapMoves)) }
    fun soundOnly(key: String) = scope.launch { setSound(setOf(key)) }
    fun soundEverywhere() = scope.launch { setSound(null) }
    /** On to the next room: the notification's button, the tile. */
    fun nextSound() = scope.launch { Sound.next(soundOn, rooms(), SoundPrefs.skipped)?.let { setSound(setOf(it)) } }
    fun soundChanged() { if (::app.isInitialized) scope.launch { for (r in joined()) applySound(r) } }

    /** The timing of a speaker was changed by hand: it's put there now. */
    fun lateChanged(key: String) = scope.launch {
        for (r in joined()) if (r.member.key == key) {
            r.track.tighten = true
            r.track.fixes = 0
            r.track.nextFix = 0L
        }
    }

    /** Speakers just came in: the sound goes there, and the screens they play for go quiet. */
    private fun giveSound(r: Run) {
        if (r.member.isSpeaker && soundGiven.add(r.host)) {
            val speakers = (joined() + r).filter { it.member.isSpeaker }.map { it.member.key }.toSet()
            setSound(speakers)
        }
        applySound(r)
    }

    /** The room with the sound left, or its speaker stopped: nobody sits in silence for it. */
    private fun soundBack() {
        val on = soundOn ?: return
        if (runs.values.none { it.error == null && it.member.key in on }) setSound(null)
    }

    /** The phone's volume keys: the rooms where the sound is. */
    fun volume(up: Boolean) = scope.launch {
        for (r in joined()) if (levelOf(r) == 100) soundLink(r)?.let { l -> launch { l.volume(up) } }
    }

    private fun rooms() = runs.values.filter { it.error == null }.map { it.member.key }

    private fun setSound(on: Set<String>?) {
        soundOn = on
        soundSet = true
        for (r in joined()) applySound(r)
        note(if (on == null) "Sound everywhere" else "Sound in " + roomNames(on).ifEmpty { "no room" })
        publish()
    }

    private fun roomNames(on: Set<String>) =
        runs.values.filter { it.member.key in on }.joinToString(", ") { it.member.name.ifBlank { it.host } }

    private fun levelOf(r: Run) = Sound.level(r.member.key, soundOn, SoundPrefs.always, SoundPrefs.others)

    private fun soundLink(r: Run): TvControl? {
        val tv = SoundPrefs.via[r.member.key] ?: return links[r.host]
        return soundLinks.getOrPut(tv.host) { DlnaLink(tv.host, tv.location) }
    }

    /** Sets a screen's sound to what it should be. Full sound is only sent to one the party had turned down. */
    private fun applySound(r: Run) {
        val want = levelOf(r)
        if (r.level == want || (want == 100 && r.host !in quieted && r.level == null)) return
        val link = soundLink(r) ?: return
        r.level = want
        if (want < 100) quieted += r.host
        scope.launch {
            val ok = link.level(want)
            if (r.level != want) return@launch        // changed again meanwhile
            r.soundOk = ok
            if (want == 100 && ok) quieted -= r.host
            log(r.host, "sound to $want%: ${if (ok) "done" else "not possible"}")
            if (!ok) note("${r.member.name.ifBlank { r.host }} can't be silenced from here: see the sound settings")
            publish()
        }
    }

    // MARK: Switching TVs

    /**
     * Adds a TV to what's playing: it opens the same thing (at the party's spot, for a link) and joins the others
     * once it plays. Kept in the party's TVs for next time too; added to a cast, it's along until that ends.
     *
     * [source]: for a screen that can't open Nuvio itself (a smart TV, an iPad, a tablet, a PC), joining something
     * the others play in Nuvio. One that failed can be added again.
     */
    fun addTv(member: Member, source: Source? = null) {
        scope.launch {
            val playing = media ?: return@launch
            if (phase == Phase.Off || runs[member.host]?.let { it.error == null } == true) return@launch
            val m = if (source != null) playing.copy(source = source, alternates = emptyList(), adopt = null) else playing
            if (castTo != null) {
                if (castTo?.host != member.host) guests = (guests.filter { it.host != member.host } + member)
            } else if (members.none { it.host == member.host }) setMembersNow(members + member)
            val link = linkFor(member)
            val r = Run(member)
            if (source != null) r.own = m
            runs[member.host] = r
            log(member.host, "added to what's playing")
            note("Adding ${member.name.ifBlank { member.host }}…")
            publish()
            val at = clock?.positionAt(now()) ?: 0L
            val house = houseFor(m, at, listOf(r))
            try {
                open(r, if (m.inNuvio) m else m.copy(startMs = at), house)
            } finally {
                house?.close()
            }
            // Held where the others were when it was asked: it plays, and is put where they are now.
            if (r.viaNuvio && phase == Phase.Playing && clock?.paused == false) link.play(r.pkg)
            if (link is DlnaLink || (!m.inNuvio && !r.viaNuvio)) r.launchedAt = now()
            r.error?.let { note("${member.name.ifBlank { member.host }}: $it") }
            publish()
        }
    }

    /**
     * Takes a TV out of what's playing; [pause] pauses it there. The last one out ends it. A party keeps the TV in
     * its list (untick it in the party sheet to drop it for good). [stop]: ends the video there instead of pausing.
     */
    fun removeTv(host: String, pause: Boolean = true, stop: Boolean = false) {
        scope.launch {
            if (stop && runs[host]?.member?.isSpeaker == false && screens().none { it.host != host && it.error == null }) return@launch finish("Stopped", stop = true)
            val r = runs.remove(host) ?: return@launch
            val link = links[host]
            log(host, "taken out of what's playing")
            guests = guests.filter { it.host != host }
            if (castTo?.host == host && guests.isNotEmpty()) {
                // The TV the cast began on leaves: it goes on with the ones added.
                castTo = guests.first()
                guests = guests.drop(1)
            }
            soundGiven -= host
            if (r.member.isSpeaker) {
                // It plays from this phone: nothing to pause there or leave on.
                links.remove(host)?.let { l -> launch { stopOne(host, l, r.pkg); l.close() } }
                note("${r.member.name} left: the sound is back on the screens")
                soundBack()
                publish()
                return@launch
            }
            if (host in quieted) soundLink(r)?.let { s -> quieted -= host; launch { runCatching { s.level(100) } } }
            if (stop && link != null) launch { stopOne(r.host, link, r.pkg) }
            else if (pause && link != null) launch { runCatching { link.pause(r.pkg) } }
            note("${r.member.name.ifBlank { host }} " + if (stop) "stopped" else "left")
            if (screens().none { it.error == null }) finish(null) else { soundBack(); publish() }
        }
    }

    /**
     * Casting: moves what's playing to [member], from where it is now; the TV it was on pauses. Not casting (a
     * party), the same as [addTv].
     */
    fun moveTo(member: Member) {
        scope.launch {
            val m = media ?: return@launch
            val from = castTo
            if (from == null) {
                addTv(member)
                return@launch
            }
            if (from.host == member.host) return@launch
            val at = clock?.positionAt(now()) ?: 0L
            val old = runs[from.host]
            val oldLink = links[from.host]
            log(member.host, "moving here from ${from.name.ifBlank { from.host }} at $at ms")
            castTo = member
            guests = guests.filter { it.isSpeaker }       // the picture moves; speakers go on playing its sound
            begin(m.copy(startMs = if (m.inNuvio) 0L else at))
            if (old != null && oldLink != null) launch { runCatching { oldLink.pause(old.pkg) } }
        }
    }

    private fun setMembersNow(list: List<Member>) {
        members = list.distinctBy { it.host }
        save()
    }

    private fun linkFor(mem: Member): TvControl {
        // A TV that changed between a box and a TV player since last time gets a fresh link.
        val old = links[mem.host]
        if (old != null && (old is DlnaLink) != (mem.kind == Kind.Tv)) {
            old.close()
            links.remove(mem.host)
        }
        return links.getOrPut(mem.host) { newLink(mem) }
    }

    private fun newLink(mem: Member): TvControl = when (mem.kind) {
        Kind.Tv -> DlnaLink(mem.host, mem.location)
        Kind.Box -> PartyLink(app, mem.host)
        Kind.Speaker -> SpeakerLink(app, mem.host, mem.name.ifBlank { "The speaker" })
    }

    private fun label(m: Media): String =
        "S${m.season} E${m.episode}" + (m.episodeName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")

    private fun save() {
        app.getSharedPreferences("party", Context.MODE_PRIVATE).edit()
            .putString(
                "members",
                JSONArray(
                    members.map {
                        JSONObject().put("host", it.host).put("name", it.name)
                            .put("kind", it.kind.name.lowercase(Locale.ROOT)).put("location", it.location ?: "")
                    },
                ).toString(),
            )
            .putBoolean("armed", armed)
            .apply()
    }

    /** The TVs for the party (they take effect at the next start). */
    fun setMembers(list: List<Member>) {
        scope.launch {
            members = list.distinctBy { it.host }
            if (members.size < 2) armed = false
            save()
            publish()
        }
    }

    fun setArmed(on: Boolean) {
        scope.launch {
            armed = on && members.size >= 2
            save()
            publish()
        }
    }

    /** TVs found on the Wi-Fi: a member whose address changed is followed by its name. */
    fun seen(tvs: List<TvFinder.Tv>) {
        if (!::app.isInitialized) return
        scope.launch {
            var changed = false
            members = members.map { m ->
                if (m.kind != Kind.Box) return@map m
                val now = tvs.firstOrNull { it.ready && it.name == m.name && m.name.isNotBlank() && m.name != "Android TV" }
                if (now != null && now.host != m.host && phase == Phase.Off) {
                    changed = true
                    m.copy(host = now.host)
                } else m
            }
            if (changed) {
                save()
                publish()
            }
        }
    }

    // MARK: Commands (from the app, the remote and the notification)

    /** Opens [m] on every member TV and starts the party (a new title in a running party keeps the same TVs). */
    fun start(context: Context, m: Media) {
        init(context)
        RemoteService.party(app)
        scope.launch {
            // A new title keeps the screens of what's playing, also when that's a cast others were added to.
            if (phase == Phase.Off || castTo == null || guests.isEmpty()) {
                castTo = null
                guests = emptyList()
            }
            begin(m)
        }
    }

    /**
     * Casts [m] to one TV, any the phone can reach on this Wi-Fi (a smart TV's own player or a box), with all of a
     * party's handling: the phone's relay for links the TV can't open, backups, resume, next episode, and the
     * remote's controls. The party's saved TVs stay as they are.
     */
    fun cast(context: Context, m: Media, target: Member) {
        init(context)
        RemoteService.party(app)
        scope.launch {
            castTo = target
            guests = emptyList()
            begin(m)
        }
    }

    /**
     * Plays [m] together on [tvs], picked for this once: a party with all of its handling, while the party's saved
     * TVs stay as they are. More can be added, or taken out, while it plays.
     */
    fun group(context: Context, m: Media, tvs: List<Member>) {
        val list = tvs.distinctBy { it.host }.sortedBy { it.isSpeaker }       // the picture leads
        if (list.isEmpty()) return
        init(context)
        RemoteService.party(app)
        scope.launch {
            castTo = list.first()
            guests = list.drop(1)
            begin(m)
        }
    }

    /**
     * A party from what [host] already plays in Nuvio ([item], [season] and [episode]): that TV goes on playing, and
     * the party's other TVs open it in Nuvio (pick the same source on each) and join it at its spot.
     */
    fun startFrom(context: Context, host: String, name: String, item: Meta.Item, season: Int, episode: Int, episodeName: String?) {
        init(context)
        RemoteService.party(app)
        scope.launch {
            if (members.none { it.host == host }) setMembersNow(members + Member(host, name))
            castTo = null
            guests = emptyList()
            begin(Media(item, season, episode, episodeName, source = null, adopt = host))
        }
    }

    /**
     * [host] already plays this in Nuvio: goes on untouched, and [member] joins it there, with [source] when it
     * can't open Nuvio itself. The party's saved TVs stay as they are.
     */
    fun joinFrom(
        context: Context, host: String, name: String, item: Meta.Item, season: Int, episode: Int, episodeName: String?,
        member: Member, source: Source?,
    ) {
        init(context)
        RemoteService.party(app)
        scope.launch {
            castTo = Member(host, name)
            guests = emptyList()
            begin(Media(item, season, episode, episodeName, source = null, adopt = host))
            // Once the TV that's playing is in, so there's a spot to join.
            withTimeoutOrNull(45_000L) { while (phase == Phase.Starting) delay(200) }
            if (phase == Phase.Playing) addTv(member, source)
        }
    }

    /** The same film or episode from another source, on the same screens, from the spot it's at. */
    fun changeSource(source: Source, alternates: List<Source>) {
        scope.launch {
            val m = media ?: return@launch
            // Still starting (a source that won't open): where it was to start.
            val at = clock?.positionAt(now())?.minus(2_000)?.coerceAtLeast(0L) ?: m.startMs
            log(null, "another source at $at ms: ${source.label}")
            begin(m.copy(source = source, alternates = alternates, startMs = at, adopt = null))
            note("Changing the source…")
            publish()
        }
    }

    /** This phone's picture is in sight again: back in, if it was dropped while it was away. */
    internal fun hereAgain() {
        if (!::app.isInitialized) return
        scope.launch {
            val r = runs[HereScreen.HOST] ?: return@launch
            if (phase == Phase.Playing && r.error != null) addTv(r.member)
        }
    }

    /** Go with the TVs that are ready; the others join when they play. */
    fun startNow() {
        scope.launch { startNow = true }
    }

    fun togglePause() {
        scope.launch {
            val c = clock ?: return@launch
            if (c.paused) resume() else hold()
        }
    }

    /** Back or ahead by [deltaMs] on every TV. Presses in a row add up and go as one seek. */
    fun seekBy(deltaMs: Long) {
        scope.launch {
            if (clock == null) return@launch
            pendingSeek += deltaMs
            publish()
            seekJob?.cancel()
            seekJob = scope.launch {
                delay(400)
                val d = pendingSeek
                pendingSeek = 0L
                val c = clock ?: return@launch
                moveAll(c.positionAt(now()) + d)
            }
        }
    }

    /** Moves the party's clock to [positionMs] and every TV with it (paused or playing, as it was). */
    private suspend fun moveAll(positionMs: Long) {
        val c = clock ?: return
        val now = now()
        val end = duration().takeIf { it > 0L } ?: Long.MAX_VALUE
        val to = positionMs.coerceIn(0L, end)
        clock = c.moveTo(to, now)
        note("Moved to ${Sync.time(to)}")
        publish()       // the time lines show the new spot right away
        coroutineScope {
            for (r in joined()) {
                val link = links[r.host] ?: continue
                val unNudge = prep(r, now)
                val target = if (c.paused) to else to + r.track.lead
                r.track.seekSent = SeekSent(target, now, c.paused)
                launch {
                    if (unNudge) link.speed(r.pkg, 1f)
                    link.seek(r.pkg, target)
                }
            }
        }
        publish()
    }

    /** Put every TV back at the party's spot. */
    fun resync() {
        scope.launch {
            val c = clock
            if (c == null) {
                startNow = true
                return@launch
            }
            note("Lining up…")
            lineUp(c.positionAt(now()), play = !c.paused)
        }
    }

    /** The TVs keep playing, each on its own. */
    fun end() {
        scope.launch { finish(null) }
    }

    /** Ends it and stops the video on every screen ([end] only lets go: they play on by themselves). */
    fun stopAll() {
        scope.launch { if (phase != Phase.Off) finish("Stopped", stop = true) }
    }

    /** Stops whatever [m] plays, in the party or not. */
    suspend fun stopDevice(m: Member): Boolean {
        if (view.value.tvs.any { it.host == m.host }) {
            removeTv(m.host, stop = true)
            return true
        }
        val computers = dev.nuvioremote.watch.Computers
        if (computers.isComputer(m.host)) {
            val c = computers.fromHost(m.host) ?: return false
            return runCatching { computers.command(c, "pause"); computers.command(c, "back") }.getOrDefault(false)
        }
        return withLink(m) { it.stop("*") }
    }

    /** Dims [m]'s screen or brings it back: an iPad or tablet with this app. */
    suspend fun dimDevice(m: Member, on: Boolean): Boolean = withLink(m) { (it as? DlnaLink)?.dim(on) == true }

    private suspend fun withLink(m: Member, act: suspend (TvControl) -> Boolean): Boolean {
        val link = newLink(m)
        return try {
            withTimeoutOrNull(20_000L) { link.connect(); act(link) } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(m.host, "no answer: ${e.message}")
            false
        } finally {
            link.close()
        }
    }

    private suspend fun stopOne(host: String, link: TvControl, pkg: String) {
        val ok = withTimeoutOrNull(12_000L) { runCatching { link.stop(pkg) }.getOrDefault(false) } ?: false
        log(host, if (ok) "stopped" else "didn't take the stop")
    }

    // MARK: Starting

    private suspend fun begin(m: Media) {
        finalUrls.clear()       // debrid links expire: follow the redirects again for each party
        plainUrls.clear()
        log(null, "start: ${m.item.name} ${m.subtitle}, " + (m.source?.let { "source ${it.url?.take(80)}" } ?: "in Nuvio") +
            ", TVs: " + group().joinToString { it.name.ifBlank { it.host } } + if (castTo != null) " (cast)" else "")
        job?.cancelAndJoin()
        seekJob?.cancel()
        pendingSeek = 0L
        upNextJob?.takeIf { it != kotlin.coroutines.coroutineContext[Job] }?.cancel()
        upNextJob = null
        upNext = null
        nextQueued = false
        nextReady = null
        nextOffer = null
        endHandled = false
        lookAhead?.cancel()
        lookAhead = null
        waitingFor = null
        followScreens()
        val group = group()
        val hosts = group.map { it.host }.toSet()
        for ((h, l) in links.toList()) if (h !in hosts) {
            l.close()
            links.remove(h)
        }
        for (mem in group) linkFor(mem)
        runs.clear()
        for (mem in group) runs[mem.host] = Run(mem)
        if (!soundSet) soundOn = SoundPrefs.start?.takeIf { k -> group.size > 1 && group.any { it.key == k } }?.let(::setOf)
        // One of the rooms with sound isn't in this party: nobody should sit in silence for it.
        if (soundOn?.none { k -> group.any { it.key == k } } == true) soundOn = null
        leaveWatch()
        media = m
        watch = WatchTracker().takeIf { !m.inNuvio && WatchSaver.saves(m.item.id) && WatchSaver.owner(m.owner) != null }
        clock = null
        phase = Phase.Starting
        startNow = false
        message = null
        lastActive = now()
        publish()
        job = scope.launch { go(m) }
    }

    /** iPads get new addresses from the Wi-Fi now and then: finds the picked ones again by their id. */
    private suspend fun followScreens() {
        val lost = coroutineScope {
            group().filter { it.screenId != null && !it.isHere }.map { m -> async { m.takeIf { DlnaFinder.ownAt(it.location!!) == null } } }.awaitAll()
        }.filterNotNull()
        if (lost.isEmpty()) return
        val found = DlnaFinder.ownScreens(2_500, lost.mapNotNull { it.screenId }.toSet()).associateBy { Dlna.ownId(it.location) }
        fun moved(m: Member): Member = found[m.screenId]?.takeIf { m.screenId != null }
            ?.let { m.copy(host = it.host, name = it.name, location = it.location) } ?: m
        for (m in group()) moved(m).takeIf { it != m }?.let(Groups::moved)
        castTo = castTo?.let(::moved)
        guests = guests.map(::moved)
        val now = members.map(::moved)
        if (now != members) setMembersNow(now)
    }

    /** The TVs a start plays on: the cast target, or the party's TVs. */
    private fun group(): List<Member> = castTo?.let { listOf(it) + guests } ?: members

    private suspend fun go(m: Media) = coroutineScope {
        // Nuvio takes a while to be let in and opens held at the spot; the others start as soon as they have the link.
        // So the boxes go first, and the rest wait for them.
        val house = houseFor(m, m.startMs, runs.values.toList())
        val tries = if (house == null) null else runs.values.filter { it.member.kind == Kind.Box }.associate { it.host to CompletableDeferred<Unit>() }
        try {
            val (speakers, tvs) = runs.values.partition { it.member.isSpeaker }
            for (r in speakers) launch { open(r, m) }       // the picture doesn't wait here for the sound to be decoded
            tvs.map { r -> launch { open(r, m, house, tries) } }.joinAll()
        } finally {
            house?.close()
        }
        if (screens().isEmpty()) {
            finish("Pick a screen too: speakers play the sound of one")
            return@coroutineScope
        }
        if (screens().all { it.error != null }) {
            finish("Couldn't open it on the TVs. " + screens().firstOrNull()?.error.orEmpty())
            return@coroutineScope
        }
        val since = now()
        var pictureSince = 0L
        while (true) {
            runs.values.filter { it.error == null && !it.ready }.map { r -> launch { waitFor(r) } }.joinAll()
            publish()
            val open = runs.values.filter { it.error == null }
            if (open.none { !it.member.isSpeaker }) {
                if (tryNextSource(m)) return@coroutineScope
                finish(screens().firstNotNullOfOrNull { it.error } ?: "None of the TVs started playing.")
                return@coroutineScope
            }
            // A held TV that plays on by itself (Just Player starts once the TV's display has switched to the
            // video's frame rate): hold it again.
            open.filter { it.ready && !it.adopted }.map { r ->
                launch {
                    val link = links[r.host] ?: return@launch
                    val x = link.read(r.pkg) ?: return@launch
                    if (x.play == Play.Playing && now() > r.track.graceUntil) {
                        log(r.host, "played on while held, holding again")
                        link.pause(r.pkg)
                        r.track.graceUntil = now() + Sync.GRACE_MS
                    }
                }
            }.joinAll()
            if (open.none { !it.ready }) break
            if (open.all { it.ready || it.member.isSpeaker }) {
                if (pictureSince == 0L) pictureSince = now()
                if (now() - pictureSince > SPEAKER_WAIT_MS) break
            }
            if (startNow && open.any { it.ready }) break
            if (!m.inNuvio && now() - since > URL_START_TIMEOUT_MS) {
                if (open.none { it.ready && !it.member.isSpeaker }) {
                    if (tryNextSource(m)) return@coroutineScope
                    finish("None of the TVs started playing that source.")
                    return@coroutineScope
                }
                break
            }
            delay(700)
        }
        soundBack()
        val ready = joined().filter { !it.member.isSpeaker }
        if (ready.isNotEmpty() && ready.all { it.adopted }) {
            // Started from a TV that was already playing: the party's clock is that TV, untouched; the others join it.
            val x = ready.firstNotNullOfOrNull { r -> links[r.host]?.read(r.pkg)?.takeIf { it.positionMs >= 0L } }
            clock = if (x != null) Clock(x.play != Play.Playing, x.positionMs, x.at) else Clock(false, 0L, now())
            for (r in ready) {
                r.track.graceUntil = now() + Sync.GRACE_MS
                r.track.forgetDrift()
            }
            log(null, "joining what ${ready.first().member.name.ifBlank { ready.first().host }} plays, at ${clock?.positionMs} ms")
        } else {
            // Where each held TV is: start from the furthest (one may have resumed where you left off).
            val spots = ready.map { r -> async { links[r.host]?.read(r.pkg)?.positionMs ?: -1L } }.awaitAll()
            log(null, "lining up at ${Sync.startAt(spots)} ms (spots: $spots)")
            lineUp(Sync.startAt(spots), play = true)
        }
        phase = Phase.Playing
        publish()
        keepTogether()
    }

    /**
     * No TV could open the source: start over with the next backup source (picked on the phone with it). True when
     * there was one.
     */
    private fun tryNextSource(m: Media): Boolean {
        val next = m.alternates.firstOrNull() ?: return false
        log(null, "source failed everywhere, trying the next: ${next.label} (${next.url?.take(80)})")
        val retry = m.copy(source = next, alternates = m.alternates.drop(1))
        scope.launch {
            begin(retry)
            note("That source didn't play: trying ${next.label}")
            publish()
        }
        return true
    }

    // MARK: Nuvio with a source from the phone

    /** Play picked sources in Nuvio on the TV boxes (on unless switched off). */
    var nuvioOnBoxes: Boolean
        get() = app.getSharedPreferences("party", Context.MODE_PRIVATE).getBoolean("nuvioOnBoxes", true)
        set(on) {
            app.getSharedPreferences("party", Context.MODE_PRIVATE).edit().putBoolean("nuvioOnBoxes", on).apply()
            refusedNuvio.clear()
        }

    /** Boxes whose Nuvio didn't come in, and when: Just Player right away for a while, instead of trying each time. */
    private val refusedNuvio = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Rooms for the boxes among [on] to get [m]'s source in Nuvio from [at]; null when that can't be. */
    private fun houseFor(m: Media, at: Long, on: List<Run>): NuvioRoom.House? {
        val account = dev.nuvioremote.account.NuvioAccount.get(app)
        val can = m.source?.playable == true && WatchSaver.saves(m.item.id) && nuvioOnBoxes && account.session != null &&
            on.any { it.member.kind == Kind.Box }
        if (!can) return null
        return NuvioRoom.House(account.watchTogether, NuvioRoom.media(m), NuvioRoom.stream(m), at.coerceAtLeast(0L)) { log(null, "nuvio room: $it") }
    }

    /**
     * Opens [m]'s source in Nuvio on the box and leaves it held at the spot. False when that didn't work out: then a
     * link player gets it.
     */
    private suspend fun openInNuvio(r: Run, m: Media, link: PartyLink, installed: Set<String>, house: NuvioRoom.House): Boolean {
        if (Wire.nuviosIn(installed).isEmpty()) return false
        refusedNuvio[r.host]?.let { if (now() - it < NUVIO_AGAIN_MS) return false }
        var pkg = Wire.nuviosIn(installed).first()
        val name = r.member.name.ifBlank { r.host }
        r.player = Wire.nuvioName(pkg)
        r.status = "Opening in ${r.player}…"
        publish()
        try {
            // Something on in it already: it keeps that spot, and doesn't talk through the joining.
            link.read(pkg)?.takeIf { it.session && it.play == Play.Playing }?.let { link.pause(pkg) }
            house.bring(object : NuvioRoom.Box {
                override suspend fun invite(link_: String) {
                    pkg = TvLink.start(installed, shell = { c -> link.shell(c, 20_000).also { log(r.host, it.trim()) } }) { TvLink.linkCommand(it, link_) }.first
                    r.player = Wire.nuvioName(pkg)
                }
                override suspend fun ok() { link.shell("input keyevent KEYCODE_DPAD_CENTER", 8_000) }
                override suspend fun nuvioInFront() = Wire.inFront(link.shell(Wire.FRONT_COMMAND, 8_000), pkg)
            })
            // Its player, now it shows the picture: held, and at the spot.
            val began = now()
            var x: Reading? = null
            while (now() - began < 8_000L) {
                x = link.read(pkg)?.takeIf { it.session && it.positionMs >= 0L && (it.play == Play.Paused || it.play == Play.Playing) }
                if (x != null && (x.play == Play.Paused || now() - began > 1_500L)) break
                delay(300)
            }
            val there = x ?: throw NuvioRoom.Failed("it plays in another app", joined = true)
            if (there.play == Play.Playing) link.pause(pkg)
            if (link.precise && abs(there.positionMs - m.startMs) > 1_500L) link.seek(pkg, m.startMs)
            r.pkg = pkg
            r.viaNuvio = true
            r.reading = there
            r.launchedAt = now() - 5_000L
            r.track.graceUntil = now() + Sync.GRACE_MS
            if (phase == Phase.Starting) {
                r.ready = true
                r.track.joined = true
                r.track.key = Video.of(there)
                applySound(r)
            }
            refusedNuvio.remove(r.host)
            log(r.host, "${r.player} has the source, held at ${there.positionMs} ms")
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(r.host, "not in Nuvio: ${e.message}")
            if ((e as? NuvioRoom.Failed)?.joined == false) refusedNuvio[r.host] = now()
            note("$name: ${e.message}. Trying Just Player")
            // Off the page it got stuck on, so it isn't what Back leads to later.
            runCatching { if (Wire.inFront(link.shell(Wire.FRONT_COMMAND, 8_000), pkg)) link.shell("input keyevent KEYCODE_BACK", 8_000) }
            return false
        }
    }

    /**
     * Connects, starts the helper, and opens the title (Nuvio) or the source on one TV. [tries]: the boxes that are
     * still being let into Nuvio, which every other player waits for.
     */
    private suspend fun open(r: Run, m: Media, house: NuvioRoom.House? = null, tries: Map<String, CompletableDeferred<Unit>>? = null) {
        val any = links[r.host] ?: run { tries?.get(r.host)?.complete(Unit); return }
        if (any is SpeakerLink) {
            openSpeaker(r, m, any)
            describe(r)
            publish()
            return
        }
        if (any is DlnaLink) {
            tries?.values?.forEach { it.await() }
            // TV players (LG at least) refuse https links ("716 Resource not found"). A debrid server that also
            // answers on plain http lets the TV fetch it itself (openTv tries that); otherwise through the phone.
            val src = m.source
            // An iPad's player takes https and headers itself.
            val needsPhone = r.member.screenId == null && (src?.headers?.isNotEmpty() == true || src?.url?.startsWith("https") == true)
            openTv(r, m, any, relay = needsPhone)
            describe(r)
            publish()
            return
        }
        val link = any as PartyLink
        try {
            r.status = "Connecting…"
            publish()
            link.connect()
            log(r.host, "connected")
            // Asleep? Wake it (and its TV, over HDMI-CEC). Nothing happens when it's already on.
            runCatching { link.shell("input keyevent KEYCODE_WAKEUP", 8_000) }
            r.status = "Opening…"
            publish()
            val helper = scope.async {
                try {
                    link.startHelper()
                } catch (e: Exception) {
                    false
                }
            }
            val installed = link.installed()
            val source = m.source
            if (source == null) {
                val nuvio = Wire.nuvioIn(installed) ?: error("Nuvio isn't installed on this TV.")
                r.player = "Nuvio"
                r.pkg = "*"
                // Already playing it in Nuvio (or it's the TV the party starts from)? Don't start it over: it goes on,
                // and the others join it.
                val live = link.read("*")
                val showing = live?.let { Wire.showing(it) }
                val already = live != null && showing != null && live.positionMs >= 0L &&
                    (live.play == Play.Playing || live.play == Play.Paused) &&
                    (m.adopt == r.host || showing.sameAs(m.item.id, m.item.name, m.item.series, m.season, m.episode))
                if (already && live != null) {
                    r.pkg = live.pkg
                    r.adopted = true
                    r.ready = true
                    r.track.joined = true
                    r.track.key = Video.of(live)
                    r.launchedAt = now() - 5_000L
                    startNow = true
                    log(r.host, "already playing ${showing?.name} ${showing?.season}x${showing?.episode} at ${live.positionMs} ms: joins as it is")
                } else {
                    val title = Title(m.item.id, m.item.name, m.item.series, m.season.coerceAtLeast(1), m.episode.coerceAtLeast(1))
                    TvLink.start(installed, shell = { c -> link.shell(c, 20_000).also { log(r.host, it.trim()) } }) { TvLink.command(title, it) }
                }
            } else {
                val url = source.url ?: error("That source has no link.")
                if (house != null) {
                    helper.await()      // it's held to the exact spot
                    if (openInNuvio(r, m, link, installed, house)) {
                        tries?.get(r.host)?.complete(Unit)
                        describe(r)
                        publish()
                        return
                    }
                    tries?.get(r.host)?.complete(Unit)
                    tries?.values?.forEach { it.await() }
                }
                val player = Wire.playerFor(installed, source.headers.isNotEmpty())
                    ?: error("No player for links on this TV: install Just Player from the Play Store.")
                if (source.headers.isNotEmpty() && !player.headers) {
                    log(r.host, "source wants headers ${source.headers.keys}, ${player.label} can't send them (MX Player can)")
                }
                r.player = player.label
                r.pkg = player.pkg
                link.shell("am force-stop ${player.pkg}", 10_000)
                log(r.host, "opening in ${player.label}: ${url.take(120)}")
                checkStarted(link.shell(Wire.urlCommand(player, url, playerTitle(m), source.headers, m.startMs), 20_000).also { log(r.host, "am: " + it.trim()) })
            }
            r.launchedAt = now()
            val precise = helper.await()
            log(r.host, if (precise) "sync helper running" else "no sync helper: " + link.helperNote.orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            r.error = e.message ?: "Can't reach the TV."
            log(r.host, "failed: ${r.error} (${e.javaClass.simpleName}: ${e.cause?.message.orEmpty()})")
        } finally {
            tries?.get(r.host)?.complete(Unit)
        }
        describe(r)
        publish()
    }

    /** Speakers: this phone reads the same source, decodes its sound and hands them that. */
    private suspend fun openSpeaker(r: Run, m: Media, link: SpeakerLink) {
        try {
            val source = m.source ?: error("Add the speakers again, to pick a source for their sound")
            val given = source.url ?: error("That source has no link.")
            if (m.item.id.startsWith("live:")) error(FilmSound.LIVE)
            r.player = "Speakers"
            r.pkg = SpeakerLink.PLAYER
            r.status = "Getting the sound ready…"
            publish()
            link.open(finalUrl(given, source.headers), source.headers, playerTitle(m), m.startMs)
            r.launchedAt = now()
            log(r.host, "speakers have the sound, from ${m.startMs} ms")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            speakerOut(r, e.message ?: "couldn't reach it")
        }
    }

    /** The speakers are out: said there, their player closed, and the screens get their sound back. */
    private fun speakerOut(r: Run, why: String) {
        r.error = why.replaceFirstChar { it.uppercase() }
        log(r.host, "speakers out: $why")
        soundGiven -= r.host
        links.remove(r.host)?.close()
        note("${r.member.name}: $why")
        soundBack()
    }

    /**
     * A smart TV's own player (DLNA): the phone hands it the source. [relay]: through the phone's relay, for a
     * source the TV can't open by itself (tried after the direct link fails, or first when it needs headers).
     */
    private suspend fun openTv(r: Run, m: Media, link: DlnaLink, relay: Boolean) {
        try {
            val source = m.source ?: error("Add it with \"Add a device\" in the party sheet, to pick a source for it")
            val given = source.url ?: error("That source has no link.")
            // Addon links (Torrentio, AIOStreams) redirect to the debrid server; TV players often won't follow a
            // redirect ("716 Resource not found"). Follow it once on the phone and hand the TVs where it lands.
            val direct = finalUrl(given, source.headers)
            r.status = "Connecting…"
            publish()
            val own = r.member.screenId != null
            if (r.member.isHere) {
                link.moved(HereScreen.open(app))
            } else if (own) {
                DlnaFinder.ownAt(r.member.location!!) ?: error("Open Nuvio Remote's watch party screen on it")
            } else if (DlnaFinder.renderers.none { it.host == r.host } && DlnaFinder.search().none { it.host == r.host }) {
                // Off or asleep: Wake-on-LAN, then wait for its player to answer.
                if (Power.wakeTv(r.host)) {
                    r.status = "Turning the TV on…"
                    publish()
                    if (!Power.waitForTv(r.host, 40_000)) error("The TV didn't turn on (is \"Turn on via Wi-Fi\" on?)")
                } else {
                    error("The TV is off and its network address isn't known yet: turn it on once with the remote")
                }
            }
            link.connect()
            r.player = if (own) "Nuvio Remote" else "${link.name}'s player"
            r.pkg = TV_PLAYER
            val mime = Dlna.mime(source.filename ?: direct)
            val plain = if (relay && !own && !r.triedPlain && source.headers.isEmpty() && direct.startsWith("https://")) plainHttp(direct) else null
            if (plain != null) r.triedPlain = true
            val url = when {
                plain != null -> plain          // the TV fetches it itself: the phone stays out of the stream
                relay -> TestVideoServer.get(app).relayFor(r.host, direct, source.headers, source.filename ?: direct, mime)
                else -> direct
            }
            r.relayed = relay && plain == null
            r.status = "Opening…"
            publish()
            log(r.host, "TV player ${link.name}: ${if (relay) "through the phone" else "direct"}, $mime: ${url.take(120)}")
            link.open(url, playerTitle(m), mime, m.startMs, if (relay) emptyMap() else source.headers)
            r.launchedAt = now()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!relay && m.source?.url != null && e.message?.contains("SetAVTransportURI") == true) {
                // The TV turned the link down outright (some won't take https): try it through the phone.
                log(r.host, "TV refused the link (${e.message}), trying through the phone")
                openTv(r, m, link, relay = true)
                return
            }
            r.error = e.message ?: "Can't reach the TV."
            log(r.host, "failed: ${r.error}")
        }
    }

    private val finalUrls = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val finalLock = kotlinx.coroutines.sync.Mutex()

    /** Where [url] ends up after redirects (asked once per party, shared by all TVs); [url] itself if that fails. */
    private suspend fun finalUrl(url: String, headers: Map<String, String>): String = finalLock.withLock {
        finalUrls[url]?.let { return@withLock it }
        val landed = withContext(Dispatchers.IO) {
            runCatching {
                var current = url
                var hops = 0
                while (hops < 8) {
                    val c = java.net.URL(current).openConnection() as java.net.HttpURLConnection
                    try {
                        c.instanceFollowRedirects = false       // across http/https too, one hop at a time
                        c.connectTimeout = 10_000
                        c.readTimeout = 45_000                  // a debrid service can take a while to make the link
                        c.setRequestProperty("Range", "bytes=0-0")
                        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) NuvioRemote")
                        for ((k, v) in headers) c.setRequestProperty(k, v)
                        val code = c.responseCode
                        val next = c.getHeaderField("Location")
                        if (code in 300..399 && next != null) {
                            current = java.net.URL(java.net.URL(current), next).toString()
                            hops++
                        } else {
                            if (code >= 400) log(null, "the source answered $code")
                            break
                        }
                    } finally {
                        c.disconnect()
                    }
                }
                current
            }.getOrElse { e ->
                log(null, "couldn't follow the source's redirects: ${e.message}")
                url
            }
        }
        if (landed != url) log(null, "source lands on ${landed.take(120)}")
        finalUrls[url] = landed
        landed
    }

    private val plainUrls = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * The http:// form of an https link, when the server serves the file there too (without sending it back to
     * https): a TV player can then fetch it directly. Null when it doesn't. Asked once per party.
     */
    private suspend fun plainHttp(url: String): String? = finalLock.withLock {
        plainUrls[url]?.let { return@withLock it.ifEmpty { null } }
        val http = "http://" + url.removePrefix("https://")
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL(http).openConnection() as java.net.HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 5_000
                    c.readTimeout = 15_000
                    c.setRequestProperty("Range", "bytes=0-0")
                    val code = c.responseCode
                    code == 200 || code == 206
                } finally {
                    c.disconnect()
                }
            }.getOrDefault(false)
        }
        log(null, if (ok) "the source also answers on plain http: TVs fetch it themselves" else "no plain http for this source: TVs go through the phone")
        plainUrls[url] = if (ok) http else ""
        if (ok) http else null
    }

    private fun checkStarted(out: String) {
        val bad = out.lines().firstOrNull { it.contains("Error") || it.contains("Exception") }
        if (bad != null) error(bad.substringAfter("Error:").trim().ifEmpty { bad.trim() }.take(160))
    }

    private fun playerTitle(m: Media): String =
        if (m.item.series) "${m.item.name} · S${m.season} E${m.episode}" else m.item.name

    /** Starting: is it playing yet? Then hold it there for the others. */
    private suspend fun waitFor(r: Run) {
        val link = links[r.host] ?: return
        if (r.launchedAt == 0L) return          // added while starting: still being opened
        val x = link.read(r.pkg)
        val before = r.reading
        if (x?.play != before?.play || x?.pkg != before?.pkg) {
            log(
                r.host,
                "player: " + (x?.let { "${it.pkg} ${it.play} at ${it.positionMs} ms" }
                    ?: ("no answer from the TV" + ((link as? DlnaLink)?.lastError?.let { " ($it)" } ?: ""))),
            )
        }
        r.reading = x
        if (x == null) {
            if (r.unreachableSince == 0L) r.unreachableSince = now()
        } else {
            r.unreachableSince = 0L
            val since = now() - r.launchedAt
            val url = media?.inNuvio == false
            val tvFailed = link is DlnaLink && url && (
                x.play == Play.Error || ((x.play == Play.Stopped || x.play == Play.None) && since > 12_000L)
                )
            if ((link as? DlnaLink)?.away == true && r.member.screenId != null && since > 2_000L) {
                r.error = "Closed on that device"     // don't keep the others waiting to start
                log(r.host, "closed while starting")
            } else if (tvFailed && !r.relayed && media != null) {
                // The TV's player couldn't open the link itself: give it the source through the phone.
                log(r.host, "TV player ${x.play} with the direct link, trying through the phone")
                r.frontChecked = now()
                openTv(r, r.own ?: media!!, link as DlnaLink, relay = true)
                describe(r)
                return
            } else if (tvFailed) {
                r.error = "${r.player} couldn't play this source"
                r.sourceFailed = true
                log(r.host, "TV player ${x.play} through the phone too: ${(link as DlnaLink).lastError.orEmpty()}")
            } else if (url && x.play == Play.Error) {
                r.error = "${r.player} couldn't play this source"
                r.sourceFailed = true
                log(r.host, "player error")
            } else if (url && link is PartyLink && !x.session && since > 10_000L && now() - r.frontChecked > 5_000L) {
                // No media session 10 s in. Just Player drops its session when a link fails to open (and stays on
                // screen); other players close. Either way the source didn't open, unless the player is still starting.
                r.frontChecked = now()
                val front = runCatching {
                    link.shell(Wire.FRONT_COMMAND, 8_000)
                }.getOrDefault("").trim()
                log(r.host, "no player session; in front: ${front.ifEmpty { "?" }}")
                if (front.isNotEmpty()) {
                    r.error = if (front.contains(r.pkg)) "${r.player} couldn't open this source"
                    else "${r.player} closed without playing this source"
                    r.sourceFailed = true
                }
            }
            if (r.error == null && x.play == Play.Playing && since > 1_500L) {
                r.pkg = x.pkg
                link.pause(r.pkg)
                r.ready = true
                r.track.joined = true
                r.track.key = Video.of(x)
                r.track.graceUntil = now() + Sync.GRACE_MS
                giveSound(r)
                log(r.host, "ready at ${x.positionMs} ms, holding")
            }
        }
        describe(r)
    }

    /** Holds every TV in the party, puts them all at [target], and (with [play]) starts them together. */
    private suspend fun lineUp(target: Long, play: Boolean) = coroutineScope {
        val all = joined()
        val now = now()
        all.map { r ->
            val link = links[r.host]
            val unNudge = prep(r, now, extra = 2_000L)
            r.track.seekSent = null
            launch {
                if (link == null) return@launch
                if (unNudge) link.speed(r.pkg, 1f)
                link.pause(r.pkg)
                if (link.precise) link.seek(r.pkg, target)
            }
        }.joinAll()
        clock = Clock(true, target, now())
        publish()
        if (!play) return@coroutineScope
        delay(1_500)        // a seek in a stream takes a moment to land
        val start = now()
        all.map { r -> launch { links[r.host]?.play(r.pkg) } }.joinAll()
        clock = Clock(false, target, start + START_LATENCY_MS)
        for (r in all) {
            r.track.graceUntil = now() + Sync.GRACE_MS
            r.track.forgetDrift()
        }
        publish()
    }

    // MARK: Keeping together

    private suspend fun keepTogether() = coroutineScope {
        while (isActive) {
            val live = runs.values.filter { it.error == null }
            val readings = live.map { r -> async { r to links[r.host]?.read(r.pkg) } }.awaitAll()
            val now = now()
            var moved = false
            for ((r, x) in readings) {
                if (moved) {
                    // The clock just changed (someone used a TV's remote): the rest are looked at next time.
                    r.reading = x
                    describe(r)
                    continue
                }
                moved = look(r, x, now)
            }
            if (!moved) nextVideo(readings)
            if (!moved) endOfEpisode(readings)
            watched(readings, now)
            findAhead()
            if (phase == Phase.Off) return@coroutineScope
            autoEnd(now, readings)
            if (phase == Phase.Off) return@coroutineScope
            publish()
            delay(if (clock?.paused == true) 1_500L else 1_000L)
        }
    }

    /** One TV, one look. True when what it did moved the party's clock. */
    private fun CoroutineScope.look(r: Run, x: Reading?, now: Long): Boolean {
        val link = links[r.host] ?: return false
        val t = r.track
        r.reading = x
        if (x == null) {
            if (r.unreachableSince == 0L) r.unreachableSince = now
            t.forgetDrift()
            if (r.member.isSpeaker && r.launchedAt > 0L && now - r.unreachableSince > SCREEN_GONE_MS) speakerOut(r, "lost touch with it")
            if (r.member.screenId != null && t.joined && now - r.unreachableSince > SCREEN_GONE_MS) leftBehind(r)
            describe(r)
            return false
        }
        r.unreachableSince = 0L
        if ((link as? DlnaLink)?.takeSoundAsked() == true) setSound(setOf(r.member.key))
        if ((link as? SpeakerLink)?.gone == true && r.launchedAt > 0L) {
            speakerOut(r, "stopped there")
            describe(r)
            return false
        }
        val c = clockFor(r) ?: return false
        if ((link as? DlnaLink)?.away == true) {
            if (t.joined) leftBehind(r)
            describe(r)
            return false
        }
        if (x.play == Play.Buffering && t.joined && !r.other) {
            if (r.loadingSince == 0L) r.loadingSince = now
            if (waitForLoadingTv(r, x, c, now)) return true
        } else {
            r.loadingSince = 0L
        }
        if ((x.play == Play.Playing || x.play == Play.Paused) && x.positionMs >= 0L && t.joined && !r.other) {
            r.lastPlaying = EpisodeEnd.keep(r.lastPlaying, x)
        }
        if (r.member.isSpeaker && t.joined && (x.play == Play.Stopped || x.play == Play.Error) && now > t.graceUntil) {
            // Told to stop, or it gave up; at the end of the film it just runs out.
            val length = duration()
            if (length <= 0L || c.positionAt(now) < length - 2 * Sync.END_MS) speakerOut(r, if (x.play == Play.Error) "couldn't go on playing the sound" else "stopped there")
            describe(r)
            return false
        }
        if ((x.play != Play.Playing && x.play != Play.Paused) || x.positionMs < 0L) {
            if (x.play != Play.Buffering) t.forgetDrift() else t.lastDrift = null
            if (!t.joined) lateTrouble(r, link, x, now)
            describe(r)
            return false
        }
        if (x.play == Play.Playing) lastActive = now
        if (!t.joined) {
            // A late one (its source picked after the others started, or a slow player): straight to the party's spot.
            // Only once it plays: in Nuvio, until then, a paused session may be anyone's.
            if (x.play != Play.Playing || r.launchedAt == 0L || now - r.launchedAt < 1_500L) {
                describe(r)
                return false
            }
            t.joined = true
            r.ready = true
            r.away = false
            r.pkg = x.pkg
            t.key = Video.of(x)
            r.level = null           // a screen that comes back has its own sound again
            giveSound(r)
            join(r, link, c, now)
            describe(r)
            return false
        }
        val key = t.key
        if (key != null && !key.matches(x)) {
            r.other = true
            t.forgetDrift()
            describe(r)
            return false
        }
        r.other = false
        t.key = key?.update(x) ?: Video.of(x)
        if (r.member.isSpeaker) t.forgetDrift()       // nobody jumps on a speaker: off is off, and it's put back
        else follow(r, c, x, now)
        val step = Sync.decide(c, x, t, now, link.precise)
        if (step !is Step.Suspect) t.jumpSeen = null
        Sync.learn(c, x, t, now)
        val moved = act(r, link, step, x, now)
        describe(r)
        return moved
    }

    /**
     * A screen added while the others play, whose player didn't take the link: once more through the phone, then
     * it's out, saying so (adding it again tries afresh). The others never notice.
     */
    private fun CoroutineScope.lateTrouble(r: Run, link: TvControl, x: Reading, now: Long) {
        val m = (r.own ?: media)?.takeIf { it.source != null } ?: return
        if (r.away || r.retrying || r.launchedAt == 0L) return
        val since = now - r.launchedAt
        val failed = when {
            x.play == Play.Error -> since > 1_000L
            link is DlnaLink -> (x.play == Play.Stopped || x.play == Play.None) && since > 12_000L
            else -> !x.session && since > 25_000L
        }
        if (!failed) return
        if (link is DlnaLink && !r.relayed) {
            log(r.host, "late: ${x.play} with the direct link, trying through the phone")
            r.retrying = true
            launch {
                val at = clock?.positionAt(now()) ?: 0L
                openTv(r, m.copy(startMs = at), link, relay = true)
                r.retrying = false
            }
            return
        }
        if (r.member.isSpeaker) return speakerOut(r, "couldn't play the sound of this source")
        r.error = "${r.player.ifEmpty { "Its player" }} couldn't play this source"
        log(r.host, "late: gave up (${x.play})")
        note("${r.member.name.ifBlank { r.host }} couldn't play this source")
    }

    /**
     * An iPad was closed, went to sleep or left the party. Unlike a TV paused by its remote, that says nothing about
     * the others: they play on (and the next episode doesn't wait for it). Playing again, it joins like a late one.
     */
    private fun leftBehind(r: Run) {
        log(r.host, "away: the others go on")
        r.holdJob?.cancel()
        r.holdJob = null
        r.away = true
        r.other = false
        r.loadingSince = 0L
        r.lastPlaying = null
        r.track.joined = false
        r.track.nudge = null
        r.track.seekSent = null
        r.track.key = null
        r.track.forgetDrift()
        if (waitingFor == r.host) {
            waitingFor = null
            scope.launch { if (clock?.paused == true) resume() }
        }
    }

    /**
     * A TV has been loading for a while mid-party (a slow link, a weak box): pause the others at its spot, so nobody
     * misses anything. When it plays again, that counts as a "play" on its remote, and everyone goes on together.
     */
    private fun CoroutineScope.waitForLoadingTv(r: Run, x: Reading, c: Clock, now: Long): Boolean {
        val t = r.track
        if (!waitForLoading || r.member.isSpeaker || c.paused || phase != Phase.Playing) return false
        if (now - r.loadingSince < LOADING_WAIT_MS || now < t.graceUntil || now < t.holdUntil || t.seekSent != null) return false
        val at = if (x.positionMs >= 0L) minOf(x.positionMs, c.positionAt(now)) else c.positionAt(now)
        clock = Clock(true, at, now)
        waitingFor = r.host
        val name = r.member.name.ifBlank { r.host }
        log(r.host, "loading for ${now - r.loadingSince} ms, the others wait at $at ms")
        note("Waiting for $name to load…")
        for (o in joined()) {
            o.track.forgetDrift()
            if (o === r) continue
            val link = links[o.host] ?: continue
            val unNudge = prep(o, now, extra = 500L)
            launch {
                if (unNudge) link.speed(o.pkg, 1f)
                link.pause(o.pkg)
                if (link.precise) link.seek(o.pkg, at)
            }
        }
        return true
    }

    private fun CoroutineScope.join(r: Run, link: TvControl, c: Clock, now: Long) {
        val t = r.track
        val target = c.positionAt(now) + if (c.paused) 0L else t.lead
        t.graceUntil = now + Sync.GRACE_MS + 1_000L
        t.forgetDrift()
        if (link.precise) t.seekSent = SeekSent(target, now, c.paused)
        launch {
            if (c.paused) link.pause(r.pkg)
            if (link.precise) link.seek(r.pkg, target)
        }
    }

    private fun CoroutineScope.act(r: Run, link: TvControl, step: Step, x: Reading, now: Long): Boolean {
        val t = r.track
        when (step) {
            Step.Wait -> {}
            is Step.Suspect -> t.jumpSeen = step.drift
            is Step.Seek -> {
                if (t.lips) Sync.fixed(t, now)
                t.seekSent = SeekSent(step.toMs, now, clock?.paused == true)
                t.graceUntil = now + Sync.GRACE_MS
                t.forgetDrift()
                val unNudge = t.nudge != null
                t.nudge = null
                launch {
                    if (unNudge) link.speed(r.pkg, 1f)
                    link.seek(r.pkg, step.toMs)
                }
            }
            is Step.Speed -> {
                t.nudge = if (step.rate == 1f) null else step.rate
                t.nudgeAt = now
                launch {
                    if (!link.speed(r.pkg, step.rate) && step.rate != 1f) {
                        t.speedOk = false
                        t.nudge = null
                    }
                }
            }
            is Step.Hold -> {
                if (t.lips) Sync.fixed(t, now)
                val ms = step.ms.coerceAtMost(MAX_HOLD_MS)
                t.holdUntil = now + ms + Sync.GRACE_MS
                t.forgetDrift()
                r.holdJob?.cancel()
                r.holdJob = launch {
                    link.pause(r.pkg)
                    delay(ms)
                    link.play(r.pkg)
                    r.holdJob = null
                }
            }
            is Step.Viewer -> {
                viewer(r, step, x, now)
                return true
            }
        }
        return false
    }

    /** Someone paused, played or jumped on [from]'s own remote: everyone follows. */
    private fun CoroutineScope.viewer(from: Run, step: Step.Viewer, x: Reading, now: Long) {
        val c = clock ?: return
        val next = when (step.action) {
            Step.Action.Paused -> Clock(true, step.positionMs, now)
            Step.Action.Resumed -> Clock(false, step.positionMs, x.at)
            Step.Action.Jumped -> if (c.paused) Clock(true, step.positionMs, now) else Clock(false, step.positionMs, x.at)
        }
        clock = next
        if (step.action != Step.Action.Paused) waitingFor = null
        val name = from.member.name
        log(from.host, "viewer ${step.action} at ${step.positionMs} ms")
        note(
            when (step.action) {
                Step.Action.Paused -> "Paused on $name"
                Step.Action.Resumed -> if (waitingFor == from.host) "$name caught up: playing" else "Playing, from $name"
                Step.Action.Jumped -> "Moved to ${Sync.time(step.positionMs)} on $name"
            },
        )
        for (r in joined()) {
            r.track.forgetDrift()
            if (r === from) {
                r.track.graceUntil = now
                continue
            }
            val link = links[r.host] ?: continue
            val unNudge = prep(r, now, extra = 1_000L)
            val there = r.reading?.positionMs
            launch {
                if (unNudge) link.speed(r.pkg, 1f)
                when (step.action) {
                    Step.Action.Paused -> link.pause(r.pkg)     // the paused frames are lined up after
                    Step.Action.Resumed -> {
                        if (link.precise && (there == null || abs(there - next.positionMs) > 400L)) {
                            link.seek(r.pkg, next.positionAt(now()) + r.track.lead)
                        }
                        link.play(r.pkg)
                    }
                    Step.Action.Jumped -> if (link.precise) {
                        link.seek(r.pkg, if (next.paused) next.positionMs else next.positionAt(now()) + r.track.lead)
                    }
                }
            }
        }
    }

    /**
     * Every TV went on to another video (Nuvio played the next episode): line them up there, from the earliest. Only
     * once all of them play it: one still at the end of the last video (or loading the next) is waited for.
     */
    private suspend fun nextVideo(all: List<Pair<Run, Reading?>>) {
        val readings = all.filter { (r, _) -> !r.member.isSpeaker }
        val joined = readings.filter { (r, _) -> r.track.joined }
        if (joined.isEmpty()) return
        val m = media
        if (m?.source != null && joined.any { (r, _) -> r.viaNuvio }) {
            // Nuvio went on by itself while it had the phone's source: with other screens in, the ending is dealt with
            // for all of them ([endOfEpisode]). With only Nuvio, it leads from here, and keeps the spot itself.
            if (joined.any { (r, x) -> !r.viaNuvio || !r.other || x == null }) return
            val on = joined.first().second!!
            val show = Wire.showing(on) ?: return
            if (!m.item.series || !show.sameAs(m.item.id, m.item.name, true, show.season, show.episode) || (show.season == m.season && show.episode == m.episode)) return
            leaveWatch()
            media = m.copy(season = show.season, episode = show.episode, episodeName = show.episodeName, source = null, alternates = emptyList(), startMs = 0L)
            log(null, "Nuvio went on to S${show.season}E${show.episode}")
        }
        val moved = joined.mapNotNull { (r, x) ->
            if (x != null && r.other && x.positionMs >= 0L && (x.play == Play.Playing || x.play == Play.Paused)) r to x else null
        }
        if (moved.size != joined.size) return
        for ((r, x) in moved) {
            r.track.key = Video.of(x)
            r.other = false
        }
        note("Next video: lining up")
        lineUp(moved.minOf { it.second.positionMs }, play = true)
    }

    /**
     * A series played from a link: when every TV's player has stopped at the end (Just Player closes itself there),
     * count down and start the next episode on all of them, with the source most like this one.
     */
    private fun endOfEpisode(readings: List<Pair<Run, Reading?>>) {
        val m = media ?: return
        val source = m.source ?: return
        if (!m.item.series || upNextJob != null || nextOffer != null && !nextQueued || phase != Phase.Playing) return
        val mode = modeNow()
        if (mode == NextMode.Off && !nextQueued) return
        val joined = readings.filter { (r, _) -> r.track.joined && !r.member.isSpeaker }
        if (joined.isEmpty()) return
        val now = now()
        // Only Nuvio, and it went on by itself: [nextVideo] follows it.
        if (joined.all { (r, _) -> r.viaNuvio && r.other }) return
        val ended = joined.all { (r, x) ->
            EpisodeEnd.ended(r.lastPlaying, x, if (r.loadingSince > 0L) now - r.loadingSince else 0L) ||
                (r.viaNuvio && r.other && EpisodeEnd.nearlyOver(r.lastPlaying))
        }
        if (!ended) {
            // Playing again (someone went back): its next ending counts anew.
            if (joined.any { (_, x) -> x?.play == Play.Playing && !x.nearEnd }) endHandled = false
            return
        }
        if (endHandled) return
        endHandled = true
        log(null, "episode ended on every TV")
        // Nuvio may be on its own next episode already: it waits with the rest.
        for ((r, x) in joined) if (r.viaNuvio && r.other && x?.play == Play.Playing) links[r.host]?.let { l -> scope.launch { l.pause(r.pkg) } }
        upNextJob = scope.launch {
            when {
                nextQueued -> playNext(m, source, countdown = 3)
                mode == NextMode.Auto -> playNext(m, source, countdown = UP_NEXT_SECONDS)
                else -> offerNext(m, source)
            }
        }
    }

    /**
     * Saves how far it is to the Nuvio account. Only from what a TV really shows (not the party's clock, which would
     * run on past TVs that were stopped), taking the one closest to the party's spot.
     */
    private fun watched(readings: List<Pair<Run, Reading?>>, now: Long) {
        val w = watch ?: return
        val c = clock ?: return
        val joined = readings.filter { (r, _) -> r.track.joined && !r.member.isSpeaker }
        if (joined.isEmpty()) return
        // The last look of each TV that is from now: one that fell back to 0:00 after the end isn't taken over there.
        val spot = joined.mapNotNull { (r, x) -> r.lastPlaying?.takeIf { x != null && it.at == x.at && !r.other } }
            .minByOrNull { abs(it.positionMs - c.positionAt(it.at)) }
        val due = if (spot != null) w.look(spot.positionMs, maxOf(spot.durationMs, duration()), spot.play == Play.Playing, now)
        else joined.all { (r, x) -> EpisodeEnd.ended(r.lastPlaying, x, if (r.loadingSince > 0L) now - r.loadingSince else 0L) } && w.ended()
        if (due) saveWatch(w, show = w.finished || c.paused)
    }

    /** Before something else starts, or the party ends: the last spot. */
    private fun leaveWatch() {
        watch?.takeIf { it.leaving() }?.let { saveWatch(it, show = true) }
        watch = null
    }

    private fun saveWatch(w: WatchTracker, show: Boolean) {
        val m = media ?: return
        val (email, profile) = WatchSaver.owner(m.owner) ?: return
        w.saved(now())
        WatchSaver.save(
            app,
            WatchSaver.Entry(email, profile, m.item.id, m.item.name, m.item.series, m.season, m.episode, w.positionMs, w.durationMs, System.currentTimeMillis()),
            show,
        )
    }

    /** Near the end, when the next episode will play by itself: finds it and its source now, so nothing waits then. */
    private fun findAhead() {
        val m = media ?: return
        val source = m.source ?: return
        val c = clock ?: return
        if (lookAhead != null || nextReady != null || upNextJob != null || !m.item.series || modeNow() != NextMode.Auto) return
        val length = duration()
        if (length <= 0L || c.positionAt(now()) < length - LOOK_AHEAD_MS) return
        lookAhead = scope.launch {
            try {
                val next = prepareNext(m, source, quiet = true)
                if (media === m && nextReady == null) nextReady = next
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(null, "looking ahead failed: ${e.message}")       // asked again at the end
            }
        }
    }

    /** The next episode with the source most like this one's; null (and a note) when there's none. */
    private suspend fun prepareNext(m: Media, like: Source, quiet: Boolean = false): Media? {
        val details = Meta.details(m.item.id, true)
        val ep = details?.after(m.season, m.episode)?.takeIf { it.aired }
        if (ep == null) {
            if (!quiet) note(if (details == null) "Couldn't look up the next episode" else "That was the last episode out")
            return null
        }
        val videoId = Title(m.item.id, m.item.name, true, ep.season, ep.episode).videoId
        val addons = dev.nuvioremote.addons.AddonStore(app).load().filter { it.serves("series", videoId) }
        val sources = dev.nuvioremote.addons.AddonClient.streams(addons, "series", videoId).flatMap { it.sources }
        val ranked = dev.nuvioremote.addons.SourceMatch.rank(like, sources)
        val pick = ranked.firstOrNull()
        if (pick == null) {
            if (!quiet) note("No source found for S${ep.season} E${ep.episode}: pick one")
            return null
        }
        log(null, "next episode S${ep.season}E${ep.episode} with ${pick.label} · ${pick.addon}")
        return Media(
            item = m.item, season = ep.season, episode = ep.episode, episodeName = ep.name.ifBlank { null },
            source = pick, alternates = ranked.drop(1).take(3), owner = m.owner,
        )
    }

    /** Ask: offer the next episode (looked up now, so Play starts it at once) and wait for the phone. */
    private suspend fun offerNext(m: Media, like: Source) {
        try {
            upNext = "Finding the next episode…"
            publish()
            val next = nextReady ?: prepareNext(m, like)
            upNext = null
            nextReady = next
            nextOffer = next?.let(::label)
            publish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            upNext = null
            publish()
        } finally {
            if (upNextJob == kotlin.coroutines.coroutineContext[Job]) upNextJob = null
        }
    }

    /** Auto or queued: count down [countdown] seconds, then the next episode on every TV. */
    private suspend fun playNext(m: Media, like: Source, countdown: Int) {
        try {
            val next = nextReady ?: run {
                upNext = "Finding the next episode…"
                publish()
                lookAhead?.join()
                nextReady ?: prepareNext(m, like)
            }
            if (next == null) {
                upNext = null
                publish()
                return
            }
            nextReady = next
            nextOffer = label(next)
            for (sec in countdown downTo 1) {
                upNext = "Next: ${label(next)} in $sec s"
                publish()
                delay(1_000)
            }
            upNext = null
            record(next)
            begin(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(null, "next episode failed: ${e.message}")
            note("Couldn't start the next episode")
            upNext = null
            publish()
        } finally {
            if (upNextJob == kotlin.coroutines.coroutineContext[Job]) upNextJob = null
        }
    }

    private fun autoEnd(now: Long, readings: List<Pair<Run, Reading?>>) {
        val lost = readings.any { (r, _) -> !r.member.isSpeaker } && readings.filter { (r, _) -> !r.member.isSpeaker }.all { (r, x) -> x == null && r.unreachableSince > 0L && now - r.unreachableSince > LOST_END_MS }
        when {
            lost -> finish("Lost touch with the TVs: the party ended.")
            now - lastActive > IDLE_END_MS -> finish("Nothing played for 30 minutes: the party ended.")
        }
    }

    // MARK: Phone commands

    private suspend fun hold() = coroutineScope {
        val now = now()
        clock = clock?.pause(now) ?: return@coroutineScope
        for (r in joined()) {
            val link = links[r.host] ?: continue
            val unNudge = prep(r, now)
            launch {
                if (unNudge) link.speed(r.pkg, 1f)
                link.pause(r.pkg)
            }
        }
        publish()
    }

    private suspend fun resume() = coroutineScope {
        val c = clock ?: return@coroutineScope
        val now = now()
        for (r in joined()) {
            val link = links[r.host] ?: continue
            prep(r, now)
            val there = r.reading?.positionMs
            launch {
                if (link.precise && there != null && abs(there - c.positionMs) > 400L) link.seek(r.pkg, c.positionMs)
                link.play(r.pkg)
            }
        }
        clock = Clock(false, c.positionMs, now + START_LATENCY_MS)
        lastActive = now
        publish()
    }

    /** Before a command of ours: give it time to land. True when the TV was nudged (set it back to normal speed). */
    private fun prep(r: Run, now: Long, extra: Long = 0L): Boolean {
        r.holdJob?.cancel()
        r.holdJob = null
        val t = r.track
        t.holdUntil = 0L
        t.fixes = 0
        t.nextFix = 0L
        t.graceUntil = now + Sync.GRACE_MS + extra
        t.forgetDrift()
        val nudged = t.nudge != null
        t.nudge = null
        return nudged
    }

    // MARK: State

    private fun joined(): List<Run> = runs.values.filter { it.error == null && it.track.joined }

    private fun screens(): List<Run> = runs.values.filter { !it.member.isSpeaker }

    /**
     * Where [r] should be. For a screen, the party's clock. For a speaker, that and how far the first screen is off it
     * just now (up to a quarter second, too little to correct a TV for): it's the picture the sound has to match.
     */
    private fun clockFor(r: Run): Clock? {
        val c = clock ?: return null
        if (!r.member.isSpeaker || c.paused) return c
        val picture = screens().firstOrNull { it.error == null && it.track.joined && !it.other } ?: return c
        val off = picture.drifts.sorted().let { if (it.size < 3) 0L else it[it.size / 2] }
        return c.copy(positionMs = c.positionMs + off)
    }

    /** Remembers how far off the clock a screen is, while it plays undisturbed. */
    private fun follow(r: Run, c: Clock, x: Reading, now: Long) {
        val d = x.positionMs - c.positionAt(x.at)
        if (c.paused || x.play != Play.Playing || now < r.track.graceUntil || abs(d) > Sync.SEEK_OVER_MS) return r.drifts.clear()
        r.drifts.addLast(d)
        if (r.drifts.size > 5) r.drifts.removeFirst()
    }

    private fun duration(): Long = screens().mapNotNull { it.reading?.durationMs?.takeIf { d -> d > 0L } }.maxOrNull() ?: 0L

    private fun drift(r: Run): Long? {
        val x = r.reading ?: return null
        val c = clockFor(r) ?: return null
        if (x.positionMs < 0L || !r.track.joined || r.other) return null
        return x.positionMs - c.positionAt(x.at)
    }

    private fun describe(r: Run) {
        val now = now()
        val t = r.track
        val x = r.reading
        val link = links[r.host]
        fun set(status: String, tone: Tone, detail: String? = null) {
            r.status = status
            r.tone = tone
            r.detail = detail
        }
        when {
            r.error != null -> set(r.error.orEmpty(), Tone.Bad)
            r.away -> set("Away, the others play on", Tone.Wait, if (r.member.isHere) "Tap to come back in" else "Open Nuvio Remote on it to catch up")
            (link as? PartyLink)?.connecting == true -> set("Waiting for the TV", Tone.Busy, "First time? Accept “Allow USB debugging?” on it")
            r.unreachableSince > 0L -> set(if (r.member.isSpeaker) "No answer from the speakers" else "Can't reach the TV", if (r.member.isSpeaker) Tone.Busy else Tone.Bad)
            r.member.isSpeaker && !t.joined -> set("Getting the sound ready…", Tone.Busy)
            !t.joined -> when {
                r.launchedAt == 0L -> if (r.player.isNotEmpty()) set("Opening in ${r.player}…", Tone.Busy) else set("Opening…", Tone.Busy)
                media?.inNuvio == true -> set("Pick a source on this TV", Tone.Wait, "The same one on every TV")
                x?.play == Play.Buffering -> set("Loading…", Tone.Busy)
                else -> set("Opening in ${r.player}…", Tone.Busy)
            }
            phase == Phase.Starting -> set("Ready", Tone.Good, "Waiting for the others")
            r.other -> set("Playing something else", Tone.Wait)
            x == null || x.positionMs < 0L -> set("Not playing", Tone.Wait)
            x.play == Play.Buffering -> set(if (waitingFor == r.host) "Loading, the others wait" else "Buffering…", Tone.Busy)
            x.play != Play.Playing && x.play != Play.Paused -> set("Not playing", Tone.Wait)
            now < t.holdUntil -> set("Waiting for the others", Tone.Busy)
            now < t.graceUntil && t.seekSent != null -> set("Catching up", Tone.Busy)
            else -> {
                val d = drift(r) ?: 0L
                when {
                    x.play == Play.Paused -> set("Paused", Tone.Good, if (abs(d) > Sync.PAUSED_TOLERANCE_MS) gap(d) else null)
                    abs(d) <= IN_SYNC_MS -> set("In sync", Tone.Good)
                    t.nudge != null -> set("Lining up", Tone.Busy, gap(d))
                    else -> set(gap(d), Tone.Wait)
                }
            }
        }
        if (r.detail == null && link != null && !link.precise) r.detail = link.helperNote
    }

    private fun gap(d: Long) =
        String.format(Locale.ROOT, "%.1f s %s", abs(d) / 1000.0, if (d > 0L) "ahead" else "behind")

    private fun note(text: String) {
        message = text
        messageAt = now()
    }

    private fun finish(reason: String?, stop: Boolean = false) {
        log(null, "end" + (reason?.let { ": $it" } ?: ""))
        val running = job
        job = null
        seekJob?.cancel()
        upNextJob?.cancel()
        upNextJob = null
        lookAhead?.cancel()
        lookAhead = null
        endHandled = false
        upNext = null
        waitingFor = null
        nextQueued = false
        nextReady = null
        nextOffer = null
        pendingSeek = 0L
        val old = links.toMap()
        links.clear()
        val nudged = runs.values.filter { it.track.nudge != null }.map { it.host to it.pkg }
        // A TV held back for the others would stay paused: it plays on.
        // Speakers play from this phone: they always stop.
        val stopping = runs.values.filter { stop || it.member.isSpeaker }.map { it.host to it.pkg }
        val held = runs.values.filter { !stop && !it.member.isSpeaker && it.holdJob?.isActive == true }.map { it.host to it.pkg }
        val hushed = runs.values.filter { it.host in quieted }.mapNotNull { r ->
            (SoundPrefs.via[r.member.key]?.let { soundLinks[it.host] } ?: old[r.host])
        }
        quieted.clear()
        soundGiven.clear()
        soundLinks.clear()
        soundOn = null
        soundSet = false
        if (castTo == null) Groups.default?.let { setMembersNow(it.members) }
        runs.values.forEach { it.holdJob?.cancel() }
        runs.clear()
        leaveWatch()
        clock = null
        media = null
        phase = Phase.Off
        message = reason
        messageAt = now()
        publish()
        scope.launch {
            coroutineScope { for ((h, pkg) in stopping) old[h]?.let { l -> launch { stopOne(h, l, pkg) } } }
            // Back to normal speed where we were nudging, then hang up.
            for ((h, pkg) in nudged) withTimeoutOrNull(3_000L) { old[h]?.speed(pkg, 1f) }
            coroutineScope { for (l in hushed) launch { withTimeoutOrNull(6_000L) { l.level(100) } } }
            for ((h, pkg) in held) withTimeoutOrNull(3_000L) { old[h]?.play(pkg) }
            old.values.forEach { it.close() }
        }
        running?.cancel()
    }

    private fun publish() {
        val c = clock
        val now = now()
        _view.value = View(
            members = members,
            playingOn = runs.values.filter { it.error == null }.map { it.member },
            armed = armed,
            phase = phase,
            media = media,
            paused = c?.paused ?: true,
            positionMs = ((c?.positionAt(now) ?: 0L) + pendingSeek).coerceAtLeast(0L),
            at = now,
            durationMs = duration(),
            tvs = runs.values.map { TvView(it.host, it.member.name.ifBlank { it.host }, it.status, it.detail, it.tone, drift(it), it.player, it.member.key, levelOf(it) == 100, it.soundOk, it.member.isSpeaker) },
            soundIn = soundOn?.takeIf { phase != Phase.Off }?.let { roomNames(it).ifEmpty { "No room" } },
            canStartNow = phase == Phase.Starting && runs.values.any { it.ready } && runs.values.any { it.error == null && !it.ready },
            message = message?.takeIf { now - messageAt < 8_000L },
            waitForLoading = waitForLoading,
            nextMode = nextMode,
            binge = binge,
            nextOffer = nextOffer,
            nextQueued = nextQueued,
            upNext = upNext,
            fromCast = castTo != null && phase != Phase.Off,
            castingTo = castTo?.takeIf { phase != Phase.Off && guests.all { g -> g.isSpeaker } }?.let { it.name.ifBlank { it.host } },
            castTarget = castTo?.takeIf { phase != Phase.Off && guests.all { g -> g.isSpeaker } },
        )
    }

    private fun now() = SystemClock.elapsedRealtime()

    // MARK: Log

    private val logLines = ArrayDeque<String>()
    private val stamp = java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    /** What the party did, one line per step, for "Copy party log" (the last 500 lines). */
    fun log(host: String?, text: String) {
        val who = host?.let { h -> group().firstOrNull { it.host == h }?.name?.ifBlank { null } ?: h }
        val rest = (who?.let { " [$it]" } ?: "") + " " + text.replace('\n', ' ').take(400)
        synchronized(logLines) {
            val line = stamp.format(java.util.Date()) + rest
            if (logLines.size >= 500) logLines.removeFirst()
            logLines.addLast(line)
        }
    }

    fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }
}

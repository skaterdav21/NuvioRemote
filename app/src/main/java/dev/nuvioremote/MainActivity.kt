package dev.nuvioremote

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.nuvioremote.addons.Addon
import dev.nuvioremote.addons.AddonStore
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The open app's dimmer, for its setting in the remote. */
internal var openDim by mutableStateOf<AutoDim?>(null)

class MainActivity : ComponentActivity() {
    /** The last IMDb page shared to us, read by the screen (null = nothing new). */
    private var shared by mutableStateOf<Title.Shared?>(null)
    /** Opened from the remote notification: show the remote. */
    private var openRemote by mutableStateOf(false)
    /** Counts each time the app comes back to the front, to refresh Continue watching. */
    private var resumes by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumes++
    }

    // What the TVs already play: looked at while the app is on screen.
    override fun onStart() {
        super.onStart()
        dev.nuvioremote.party.Watching.start(this)
        dim.start()
    }

    /** "Keep the remote open": off unless asked for. */
    private val dim by lazy { AutoDim(this, "remoteDim", 0) }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = dim.touched(ev) || super.dispatchTouchEvent(ev)

    override fun onStop() {
        dim.stop()
        dev.nuvioremote.party.Watching.stop()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.init(this)
        // Only when it's asked for: not again when the screen turns, or when the app comes back from recents.
        val fresh = savedInstanceState == null && (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        openRemote = fresh && intent?.getBooleanExtra(EXTRA_REMOTE, false) == true
        intent?.getStringExtra(EXTRA_GAME)?.let { pendingGame = it }
        intent?.getStringExtra(EXTRA_SECTION)?.let { if (it == "remote") openRemote = true else pendingSection = it }
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        shared = sharedTitle(intent)
        sharedTube(intent)
        if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN && dev.nuvioremote.screen.PartyScreenActivity.opensHere(this)) {
            dev.nuvioremote.screen.PartyScreenActivity.open(this)
        }
        openDim = dim
        setContent {
            AppTheme {
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    RemoteApp(shared, onSharedUsed = { shared = null }, openRemote, onRemoteOpened = { openRemote = false }, resumes)
                }
                DimCover(dim)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedTitle(intent)?.let { shared = it }
        sharedTube(intent)
        if (intent.getBooleanExtra(EXTRA_REMOTE, false)) openRemote = true
        intent.getStringExtra(EXTRA_GAME)?.let { pendingGame = it }
        intent.getStringExtra(EXTRA_SECTION)?.let { if (it == "remote") openRemote = true else pendingSection = it }
    }

    /** While the remote is open, the phone's volume buttons turn the TV's volume (like a real remote). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        val keys = remoteKeys
        if (keys != null && (code == android.view.KeyEvent.KEYCODE_VOLUME_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && keys(code)) return true
            if (event.action == android.view.KeyEvent.ACTION_UP) return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_REMOTE = "remote"
        /** App shortcuts: "live", "tube" or "apps" opens that section. */
        const val EXTRA_SECTION = "section"
        var pendingSection by mutableStateOf<String?>(null)
        /** With "sports": the game to open there (from its reminder). */
        const val EXTRA_GAME = "game"
        var pendingGame by mutableStateOf<String?>(null)
        /** Set while the remote is open: sends a key to the TV, true when taken. */
        @Volatile var remoteKeys: ((Int) -> Boolean)? = null
        /** Set by the quick panel's Move: play the last thing on the (new) TV when the app comes up. */
        @Volatile var playLastOnOpen = false
        /** A shared YouTube link, for the YouTube screen. */
        var pendingTube by mutableStateOf<String?>(null)
    }

    /** A YouTube link shared to the app opens it in YouTube, ready to play on a TV. */
    private fun sharedTube(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        dev.nuvioremote.watch.Tube.idIn(text)?.let { pendingTube = "https://youtu.be/$it" }
    }

    /** Chrome shares the page's URL as the text and its title as the subject; the IMDb app, both in the text. */
    private fun sharedTitle(intent: Intent?): Title.Shared? =
        if (intent?.action == Intent.ACTION_SEND) {
            Title.fromShared(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT))
        } else null
}

/**
 * The app's state outside the screens: the TV (found on the Wi-Fi or typed), what's been played, and the one send in
 * flight. Plays wait for a TV: with none picked, the TV sheet opens and the play goes as soon as one is.
 *
 * With party mode on, a play picks a source for the watch party instead ([partyPick]), on all the party's TVs.
 */
class Remote(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE)
    private val history = History(context)
    private val addonStore = AddonStore(context)

    init {
        Party.init(context)
        // A cast that went on to the next episode by itself put it in Continue watching: show that.
        scope.launch {
            Party.view.map { it.media }.distinctUntilChanged().collect { if (it != null) local = history.load() }
        }
        // A party or cast saved a finished episode, or where it stopped: Continue watching shows it.
        scope.launch {
            dev.nuvioremote.account.WatchSaver.saved.drop(1).collect { account.refresh(force = true) }
        }
    }

    var host by mutableStateOf(prefs.getString("host", "").orEmpty())
    var tvName by mutableStateOf(prefs.getString("tvName", "").orEmpty())   // follow the TV by name if its address changes
    var tvs by mutableStateOf(emptyList<TvFinder.Tv>())
    var lookingForTvs by mutableStateOf(true)
    var tvSheet by mutableStateOf(false)
    /** Switch the remote by itself to the box that's playing. */
    var followActive by mutableStateOf(prefs.getBoolean("followActive", true))
        private set
    fun setFollow(on: Boolean) {
        followActive = on
        prefs.edit().putBoolean("followActive", on).apply()
    }
    /** What this phone sent to the TV; with a Nuvio account, merged into the account's row ([recents]). */
    private var local by mutableStateOf(history.load())
    /** The Nuvio account: sign-in, profile, and its Continue Watching. */
    val account = AccountSync(context, scope)
    /** Continue watching: the account's row (when signed in) plus anything just sent from here. */
    val recents: List<History.Entry> get() = account.merge(local)
    var accountSheet by mutableStateOf(false)
    var send by mutableStateOf<Send?>(null)
    var remoteSheet by mutableStateOf(false)
    var notifyOn by mutableStateOf(prefs.getBoolean(RemoteService.PREF_NOTIFY, true))
    var volumeMode by mutableStateOf(RemoteService.volumeMode(prefs))
    var notifyOpen by mutableStateOf(RemoteService.alwaysOpen(prefs))
    var idleMinutes by mutableStateOf(prefs.getInt(RemoteService.PREF_IDLE_MIN, 30))
    private var pending: (() -> Unit)? = null

    // The watch party's sheets, and the addons its sources come from.
    var partySheet by mutableStateOf(false)
    var partyPick by mutableStateOf<PartyPick?>(null)
    /** Choosing a TV to cast this title to (then its source, in the sources sheet). */
    var castFor by mutableStateOf<PartyPick?>(null)
    var addonsSheet by mutableStateOf(false)
    var remoteSettings by mutableStateOf(false)
    /** The section over Home: "live", "sports", "tube", "more", or one of More's own ("apps", "home", "settings", "cloud", "watching"). */
    var watch by mutableStateOf<String?>(null)
    var tubeQuery by mutableStateOf("")
    var addons by mutableStateOf(addonStore.load())

    /**
     * A smart TV picked as "your TV" (its own player, over DLNA: LG and others). Play then casts to it (source
     * first); a box picked instead clears it.
     */
    var smartTv by mutableStateOf(
        prefs.getString("smartTv.host", null)?.let { h ->
            Party.Member(h, prefs.getString("smartTv.name", "").orEmpty(), Party.Kind.Tv,
                prefs.getString("smartTv.location", "")?.takeIf { it.startsWith("http") })
        },
    )
        private set
    val tvLabel: String get() = smartTv?.let { it.name.ifBlank { it.host } } ?: tvName.ifEmpty { host.trim().ifEmpty { "your TV" } }
    val tvReady: Boolean
        get() = smartTv?.let { t -> dev.nuvioremote.party.DlnaFinder.renderers.any { it.host == t.host } }
            ?: (host.isNotBlank() && tvs.any { it.ready && it.host == host.trim() })
    /** Play buttons play on this phone rather than your TV. */
    var here by mutableStateOf(prefs.getBoolean("playHere", false))
        private set
    fun playHere(on: Boolean) {
        here = on
        prefs.edit().putBoolean("playHere", on).apply()
    }
    /** Something is picked to play on: a box or a smart TV. */
    val hasTv: Boolean get() = smartTv != null || host.isNotBlank()

    /** "Your TV" as saved (the quick panel changes it outside the app). */
    fun reloadTv() {
        val h = prefs.getString("host", "").orEmpty()
        val n = prefs.getString("tvName", "").orEmpty()
        if (h != host) host = h
        if (n != tvName) tvName = n
        val sh = prefs.getString("smartTv.host", null)
        if (sh?.let { s -> smartTv?.host == s } != true) {
            smartTv = sh?.let {
                Party.Member(it, prefs.getString("smartTv.name", "").orEmpty(), Party.Kind.Tv,
                    prefs.getString("smartTv.location", "")?.takeIf { l -> l.startsWith("http") })
            }
        }
    }

    /** Plays the last thing watched (Continue watching's first) on your TV: Nuvio picks up where it was. */
    fun playLast() {
        val e = recents.firstOrNull() ?: return
        if (e.item.series) play(e.item, e.season.coerceAtLeast(1), e.episode.coerceAtLeast(1)) else play(e.item)
    }

    fun pickSmart(tv: Party.Member) {
        playHere(false)
        smartTv = tv
        prefs.edit().putString("smartTv.host", tv.host).putString("smartTv.name", tv.name)
            .putString("smartTv.location", tv.location ?: "").apply()
        pending?.let {
            pending = null
            tvSheet = false
            it()
        }
    }

    /** What the Wi-Fi announcement (mDNS) found, and the saved TV when it answers directly (announcements get lost). */
    private var announced = emptyList<TvFinder.Tv>()
    /** Boxes that answered a direct knock on their ADB port: the saved one and every box seen before. */
    private var answered: List<TvFinder.Tv> = emptyList()

    val finder = TvFinder(context) { found ->
        announced = found
        updateTvs()
    }

    private fun updateTvs() {
        // Many boxes (the onn among them) don't announce ADB on the Wi-Fi: the knocked ones count as found too.
        val knocked = answered.filter { a -> announced.none { it.host == a.host && it.ready } }
        val found = announced.filter { t -> knocked.none { it.host == t.host } } + knocked
        tvs = found.sortedBy { !it.ready }
        Party.seen(tvs)
        TvControls.remember(context, tvs.filter { it.ready }.map { it.host to it.name })
        val same = tvs.firstOrNull { it.ready && it.name == tvName && tvName.isNotBlank() }
        when {
            same != null -> host = same.host
            host.isBlank() -> tvs.singleOrNull { it.ready }?.let { pick(it.host, it.name, openPending = false) }
        }
    }

    /** Looks again: a fresh mDNS search, plus a direct knock on the saved TV's ADB port. Runs on each return to the app. */
    fun searchTvs() {
        finder.start()
        lookingForTvs = true
        val saved = host.trim()
        scope.launch {
            // The saved TV (when it's a box) and every box seen before, all at once: the remote must still see the
            // onn and the Shield while "your TV" is the MacBook, a smart TV, or a box that doesn't announce itself.
            val candidates = buildList {
                if (saved.isNotEmpty() && !dev.nuvioremote.watch.Computers.isComputer(saved)) add(saved to tvName.ifBlank { "Android TV" })
                addAll(TvControls.known(context))
            }.distinctBy { it.first }
            if (candidates.isEmpty()) return@launch
            answered = candidates.map { (h, n) -> async { if (TvFinder.answers(h)) TvFinder.Tv(h, n.ifBlank { h }, ready = true) else null } }
                .awaitAll().filterNotNull()
            updateTvs()
        }
        scope.launch {
            delay(8_000)
            lookingForTvs = false
        }
    }

    /** The Rescan button is working. */
    var rescanning by mutableStateOf(false)
        private set

    /**
     * Rescan (the button beside your TV): finds the boxes and computers on the Wi-Fi again, checks what each plays,
     * and connects the remote to the right one: the one playing (Nuvio and its forks first), else your TV if it's
     * still there, else the first one found.
     */
    fun rescan() {
        if (rescanning) return
        rescanning = true
        searchTvs()
        scope.launch {
            try {
                val pcs = async { runCatching { dev.nuvioremote.watch.Computers.search(context, full = true) } }
                delay(4_500)    // the Wi-Fi search and the knocks on known boxes
                pcs.await()
                runCatching { dev.nuvioremote.watch.Computers.poll() }
                delay(300)      // Home hands the boxes found to Watching
                dev.nuvioremote.party.Watching.lookNow()
                val active = dev.nuvioremote.party.Watching.active.value.filter { it.playing }
                val box = active.firstOrNull { dev.nuvioremote.sync.Wire.isNuvio(it.pkg) } ?: active.firstOrNull()
                val pc = dev.nuvioremote.watch.Computers.states.entries.firstOrNull { it.value.screen == "player" && it.value.playing }
                val h = host.trim()
                val stillHere = when {
                    smartTv != null -> true
                    h.isBlank() -> false
                    dev.nuvioremote.watch.Computers.isComputer(h) ->
                        dev.nuvioremote.watch.Computers.found.any { dev.nuvioremote.watch.Computers.hostOf(it) == h }
                    else -> tvs.any { it.ready && it.host == h }
                }
                val target: Pair<String, String>? = when {
                    box != null -> box.host to box.name
                    pc != null -> pc.key to (dev.nuvioremote.watch.Computers.fromHost(pc.key)?.name ?: "Computer")
                    stillHere -> null
                    else -> tvs.firstOrNull { it.ready }?.let { it.host to it.name }
                        ?: dev.nuvioremote.watch.Computers.found.firstOrNull()?.let { dev.nuvioremote.watch.Computers.hostOf(it) to it.name }
                }
                val playing = box != null || pc != null
                val msg = when {
                    target != null && (target.first != h || smartTv != null) -> {
                        pick(target.first, target.second, openPending = false)
                        if (playing) "Connected to ${target.second} (playing)" else "Connected to ${target.second}"
                    }
                    target != null || stillHere -> "Connected to $tvLabel" + if (playing) " (playing)" else ""
                    else -> "No TVs found on this Wi-Fi"
                }
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                showNotification()
            } finally {
                rescanning = false
            }
        }
    }

    /** When a TV was last picked by hand (elapsedRealtime): following the playing TV waits a while after it. */
    var pickedByHandAt = 0L

    fun pick(host: String, name: String, openPending: Boolean = true) {
        if (openPending) pickedByHandAt = android.os.SystemClock.elapsedRealtime()
        if (openPending && smartTv != null) {
            // A box picked by hand: it's "your TV" again.
            smartTv = null
            prefs.edit().remove("smartTv.host").remove("smartTv.name").remove("smartTv.location").apply()
        }
        this.host = host
        tvName = name
        prefs.edit().putString("host", host.trim()).putString("tvName", name).apply()
        showNotification()
        if (openPending && host.isNotBlank()) {
            pending?.let {
                pending = null
                tvSheet = false
                it()
            }
        }
    }

    fun entry(id: String): History.Entry? = recents.firstOrNull { it.item.id == id }

    /** A remote button. With no TV picked, the TV sheet instead. In a party, play/pause and seeking go to every TV. */
    fun press(code: Int) {
        if (Party.view.value.active) when (code) {
            TvKeys.PLAY_PAUSE -> return Party.togglePause()
            TvKeys.FAST_FORWARD -> return Party.seekBy(RemoteService.SEEK_STEP_MS)
            TvKeys.REWIND -> return Party.seekBy(-RemoteService.SEEK_STEP_MS)
            // The volume of the room with the sound: a smart TV or speakers have no volume key to press.
            TvKeys.VOLUME_UP, TvKeys.VOLUME_DOWN -> if (smartTv != null || Party.view.value.soundIn != null) {
                Party.volume(code == TvKeys.VOLUME_UP)
                return
            }
        }
        if (host.isBlank() || smartTv != null) {
            // A smart TV has no remote buttons; its play/pause/skip work while casting (above).
            if (smartTv == null) tvSheet = true
            return
        }
        TvKeys.press(context, host, code)
    }

    /** Searches [words] in Nuvio on the TV. With no TV picked, the TV sheet instead. */
    /**
     * Continue on another TV: pauses what [from] plays, then the same title and episode on [to]. A box opens it in
     * Nuvio (which resumes from your account's spot, saved when it paused); a smart TV casts it from the same spot
     * once a source is picked. [to] becomes your TV.
     */
    fun moveWatch(from: dev.nuvioremote.party.Watching.OnTv, to: Party.Member) {
        val item = from.item ?: return
        val sh = from.showing
        val at = (from.positionAt(android.os.SystemClock.elapsedRealtime()) - 3_000).coerceAtLeast(0)
        TvKeys.press(context, from.host, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        handoff(item, if (sh.series) sh.season.coerceAtLeast(1) else 1, if (sh.series) sh.episode.coerceAtLeast(1) else 1, at, to)
    }

    /** Continue the YouTube video [from] plays on another screen; a box becomes your TV. */
    fun moveTube(from: dev.nuvioremote.party.Watching.OnTv, to: Party.Member) {
        val id = from.tube ?: return
        val at = from.positionAt(android.os.SystemClock.elapsedRealtime())
        val video = dev.nuvioremote.watch.Tube.Video(id, "https://www.youtube.com/watch?v=$id", from.showing.name, "", "https://i.ytimg.com/vi/$id/hqdefault.jpg", 0, false, -1, null)
        scope.launch {
            val done = runCatching { dev.nuvioremote.watch.Beam.move(context, video, from.host, to, at) }.getOrElse { "Couldn't move it: ${it.message}" }
            if (to.kind == Party.Kind.Box && to.host != dev.nuvioremote.screen.HereScreen.HOST) pick(to.host, to.name, openPending = false)
            android.widget.Toast.makeText(context, done, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Continue what a computer plays (Nuvio Desktop) on another TV, from the same spot. */
    fun moveFromComputer(pc: dev.nuvioremote.watch.Computers.Computer, st: dev.nuvioremote.watch.Computers.State, to: Party.Member) {
        if (st.metaId.isBlank()) {
            android.widget.Toast.makeText(context, "Update Nuvio Desktop on ${pc.name} (desktop-latest) to move what it plays.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        scope.launch {
            // The spot right now (the card's may be seconds old), then pause it there.
            val now = runCatching { dev.nuvioremote.watch.Computers.state(pc) }.getOrNull()?.takeIf { it.metaId == st.metaId } ?: st
            runCatching { dev.nuvioremote.watch.Computers.command(pc, "pause") }
            val at = (now.positionMs - 2_000).coerceAtLeast(0)
            val item = Meta.Item(now.metaId, now.title, now.series)
            handoff(item, if (now.series) now.season.coerceAtLeast(1) else 1, if (now.series) now.episodeNumber.coerceAtLeast(1) else 1, at, to)
        }
    }

    /**
     * Carries on [item] at [atMs] on [to], which becomes your TV: a box opens it in Nuvio and is then put on the exact
     * spot through its media session; a computer opens its page (Nuvio Desktop resumes from the account); a smart TV
     * casts it from that spot once a source is picked.
     */
    private fun handoff(item: Meta.Item, season: Int, episode: Int, atMs: Long, to: Party.Member) {
        if (to.kind == Party.Kind.Tv) {
            partyPick = PartyPick(item, season, episode, null, castTo = to, startMs = atMs)
            return
        }
        playHere(false)
        if (smartTv != null) {
            smartTv = null
            prefs.edit().remove("smartTv.host").remove("smartTv.name").remove("smartTv.location").apply()
        }
        pick(to.host, to.name, openPending = false)
        if (dev.nuvioremote.watch.Computers.isComputer(to.host)) {
            scope.launch { delay(1_500); play(item, season, episode) }
            return
        }
        scope.launch {
            delay(2_500)    // Nuvio saves the spot to the account as it pauses
            play(item, season, episode)
            // Then the exact spot: wait for Nuvio's player on the box, and seek it if it started elsewhere.
            val link = dev.nuvioremote.party.PartyLink(context, to.host)
            try {
                link.startHelper()
                val started = android.os.SystemClock.elapsedRealtime()
                while (android.os.SystemClock.elapsedRealtime() - started < 150_000) {
                    delay(2_000)
                    val r = runCatching { link.read("*") }.getOrNull() ?: continue
                    if (!dev.nuvioremote.sync.Wire.isNuvio(r.pkg) || r.play != dev.nuvioremote.sync.Play.Playing) continue
                    val target = atMs + 1_500
                    if (kotlin.math.abs(r.positionMs - target) > 8_000) link.seek(r.pkg, target)
                    android.widget.Toast.makeText(context, "Picked up at ${dev.nuvioremote.sync.Sync.time(target)} on ${to.name}", android.widget.Toast.LENGTH_SHORT).show()
                    break
                }
            } finally {
                link.close()
            }
        }
    }

    /** Opens [item]'s page in Nuvio on your TV (nuvio://meta). */
    fun showOnTv(item: Meta.Item) {
        val type = if (item.series) "series" else "movie"
        openOnTv("nuvio://meta?type=$type&id=${android.net.Uri.encode(item.id)}", "Opening ${item.name} on ${tvLabel}…")
    }

    /** A nuvio:// link on your TV, with a short note how it went. */
    fun openOnTv(uri: String, doing: String) {
        if (host.isBlank()) { tvSheet = true; return }
        android.widget.Toast.makeText(context, doing, android.widget.Toast.LENGTH_SHORT).show()
        TvKeys.openLink(context, host, uri) { why ->
            if (why != null) android.widget.Toast.makeText(context, why, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun searchOnTv(words: String) {
        if (host.isBlank() || smartTv != null) {
            if (smartTv == null) tvSheet = true
            return
        }
        TvKeys.search(context, host, words)
    }

    fun changeNotify(on: Boolean) {
        notifyOn = on
        prefs.edit().putBoolean(RemoteService.PREF_NOTIFY, on).apply()
        if (on) showNotification() else RemoteService.stop(context)
    }

    fun changeVolumeMode(mode: String) {
        volumeMode = mode
        prefs.edit().putString(RemoteService.PREF_VOLUME_MODE, mode).apply()
        if (notifyOn && host.isNotBlank()) RemoteService.settingsChanged(context)
    }

    fun changeNotifyOpen(open: Boolean) {
        notifyOpen = open
        prefs.edit().putBoolean(RemoteService.PREF_OPEN, open).apply()
        if (notifyOn && hasTv) RemoteService.settingsChanged(context)
    }

    fun changeIdle(minutes: Int) {
        idleMinutes = minutes
        prefs.edit().putInt(RemoteService.PREF_IDLE_MIN, minutes).apply()
    }

    /** The remote notification, for the last thing sent (when it's on and there's a TV). */
    fun showNotification(justSent: Boolean = false, force: Boolean = false) {
        if (!notifyOn || !hasTv) return
        val e = recents.firstOrNull()
        val subtitle = when {
            e == null -> "Remote for $tvLabel"
            e.item.series -> "S${e.season} E${e.episode}" + (e.episodeName?.let { " · $it" } ?: "")
            else -> listOfNotNull("Movie", e.item.year).joinToString(" · ")
        }
        RemoteService.show(context, e?.item?.name ?: "Nuvio Remote", subtitle, tvLabel, e?.item?.background ?: e?.item?.poster, justSent, force)
    }

    fun forget(id: String) {
        local = history.remove(id, account.owner)
        account.hide(id)
    }

    fun addAddon(addon: Addon) {
        addons = addonStore.add(addon)
    }

    fun removeAddon(manifestUrl: String) {
        addons = addonStore.remove(manifestUrl)
    }

    /**
     * Starts the watch party on the party's TVs with [pick] and [source] (null: picked in Nuvio on each TV), or moves
     * a running one to it. It goes in Continue watching like a play.
     */
    /** Casts [pick] to its one TV ([PartyPick.castTo]), the way a party plays, and remembers that TV for next time. */
    fun cast(pick: PartyPick, source: Source?, alternates: List<Source> = emptyList()) {
        val target = pick.castTo ?: return
        if (target.host == dev.nuvioremote.screen.OnPhone.HOST) return startParty(pick, source, alternates)
        if (pick.joining) return join(pick, source)
        context.getSharedPreferences("cast", Context.MODE_PRIVATE).edit()
            .putString("host", target.host).putString("name", target.name)
            .putString("kind", target.kind.name).putString("location", target.location ?: "").apply()
        startParty(pick, source, alternates)
    }

    /** Adds [PartyPick.castTo] to what's playing, with a [source] of its own when the rest is in Nuvio. */
    private fun join(pick: PartyPick, source: Source?) {
        val to = pick.castTo ?: return
        partyPick = null
        partySheet = true
        val on = pick.from
        if (on == null || Party.view.value.active) Party.addTv(to, source)
        else Party.joinFrom(context, on.host, on.name, pick.item, pick.season, pick.episode, on.showing.episodeName, to, source)
    }

    /** [to] joins what a TV already plays in Nuvio ([on]); a source is picked first for a screen without Nuvio. */
    fun addTo(on: dev.nuvioremote.party.Watching.OnTv, to: Party.Member) {
        val item = on.item ?: return
        val pick = PartyPick(item, on.showing.season, on.showing.episode, null, castTo = to, joining = true, from = on)
        if (to.kind != Party.Kind.Box) partyPick = pick else join(pick, null)
    }

    /** [to] joins the party or cast that's on. */
    fun addToParty(m: Party.Media, to: Party.Member) {
        if (m.inNuvio && to.kind != Party.Kind.Box) partyPick = PartyPick(m.item, m.season, m.episode, null, castTo = to, joining = true)
        else Party.addTv(to)
    }

    /** The TV cast to last time, offered first. */
    val lastCast: Party.Member?
        get() {
            val p = context.getSharedPreferences("cast", Context.MODE_PRIVATE)
            val host = p.getString("host", null) ?: return null
            return Party.Member(
                host, p.getString("name", "").orEmpty(),
                runCatching { Party.Kind.valueOf(p.getString("kind", "Box")!!) }.getOrDefault(Party.Kind.Box),
                p.getString("location", "")?.takeIf { it.startsWith("http") },
            )
        }

    fun startParty(pick: PartyPick, source: Source?, alternates: List<Source> = emptyList()) {
        partyPick = null
        val phone = pick.castTo?.host == dev.nuvioremote.screen.OnPhone.HOST
        if (!phone) partySheet = true
        // Resuming something from Continue watching: start every TV where you stopped.
        val resume = recents.firstOrNull {
            it.item.id == pick.item.id && it.resuming && (!pick.item.series || (it.season == pick.season && it.episode == pick.episode))
        }
        val startMs = pick.startMs.takeIf { it > 0 } ?: resume?.positionMs?.minus(5_000)?.coerceAtLeast(0) ?: 0L
        val owner = account.owner       // the profile it was started in, whichever is picked by the time it plays
        scope.launch {
            val page = pick.details ?: Meta.details(pick.item.id, pick.item.series)
            val full = record(pick.item, pick.season, pick.episode, page, owner)
            val epName = page?.episodes?.firstOrNull { it.season == pick.season && it.episode == pick.episode }?.name
            val media = Party.Media(
                    item = full,
                    season = if (full.series) pick.season else 0,
                    episode = if (full.series) pick.episode else 0,
                    episodeName = epName,
                    source = source,
                    alternates = alternates,
                    startMs = if (source != null) startMs else 0L,
                    owner = owner,
                )
            val target = pick.castTo
            if (phone) dev.nuvioremote.screen.OnPhone.media(context, media)
            else if (target != null) Party.cast(context, media, target) else Party.start(context, media)
        }
    }

    /**
     * A watch party from what a TV already plays in Nuvio: that TV goes on, the party's other TVs open the same
     * episode in Nuvio and join it there. With no other TV picked for the party yet, the party sheet asks for them.
     */
    fun startFrom(on: dev.nuvioremote.party.Watching.OnTv) {
        val item = on.item ?: return
        partySheet = true
        if (Party.view.value.members.none { it.host != on.host }) return
        record(item, on.showing.season, on.showing.episode, null)
        Party.startFrom(context, on.host, on.name, item, on.showing.season, on.showing.episode, on.showing.episodeName)
    }

    /** Puts what was played first in Continue watching, with the episode after it. Returns the title with its art. */
    private fun record(item: Meta.Item, season: Int, episode: Int, page: Meta.Details?, owner: String = account.owner): Meta.Item {
        val full = page?.item?.let { p ->
            p.copy(poster = p.poster ?: item.poster, background = p.background ?: item.background)
        } ?: item
        // Signed in, "up next" comes from the account once Nuvio on the TV saves progress, not from guessing here.
        val next = if (item.series && owner.isEmpty()) page?.after(season, episode) else null
        local = history.add(
            History.Entry(
                item = full,
                season = if (item.series) season else 0,
                episode = if (item.series) episode else 0,
                episodeName = page?.episodes?.firstOrNull { it.season == season && it.episode == episode }?.name,
                nextSeason = next?.season ?: 0,
                nextEpisode = next?.episode ?: 0,
                nextName = next?.name,
                owner = owner,
            ),
        )
        return full
    }

    /** Opens [item] on the TV: a movie, or one episode. The page ([details]) is fetched when not given. */
    fun play(item: Meta.Item, season: Int = 1, episode: Int = 1, details: Meta.Details? = null) {
        if (Party.view.value.on) {
            partyPick = PartyPick(item, season, episode, details)
            return
        }
        if (here) {
            partyPick = PartyPick(item, season, episode, details, castTo = dev.nuvioremote.screen.OnPhone.member)
            return
        }
        // A smart TV is "your TV": cast to it (its source is picked first, best pick on top).
        smartTv?.let { tv ->
            partyPick = PartyPick(item, season, episode, details, castTo = tv)
            return
        }
        if (send is Send.Busy) return
        if (host.isBlank()) {
            pending = { play(item, season, episode, details) }
            tvSheet = true
            return
        }
        // A computer with Nuvio Desktop: its page there (it resumes from your account's spot).
        if (dev.nuvioremote.watch.Computers.isComputer(host)) {
            val type = if (item.series) "series" else "movie"
            openOnTv("nuvio://meta?type=$type&id=${android.net.Uri.encode(item.id)}", "Opening ${item.name} on $tvLabel…")
            return
        }
        val owner = account.owner
        val what = item.name.ifBlank { "Title" } + if (item.series) " · S$season E$episode" else ""
        val tv = tvLabel
        send = Send.Busy(what, tv)
        scope.launch {
            try {
                val page = details ?: Meta.details(item.id, item.series)
                val full = page?.item?.let { p ->
                    p.copy(poster = p.poster ?: item.poster, background = p.background ?: item.background)
                } ?: item
                val name = full.name.ifBlank { error("Couldn't find this title's name.") }
                TvLink.open(context, host, Title(item.id, name, item.series, season, episode))
                record(item, season, episode, page, owner)
                // Nuvio on the TV saves progress as it plays: pull it a little later, and again after a while.
                scope.launch { delay(90_000); account.refresh(force = true); delay(10 * 60_000); account.refresh(force = true) }
                val epName = page?.episodes?.firstOrNull { it.season == season && it.episode == episode }?.name
                showNotification(justSent = true)
                val done = Send.Done(name + if (item.series) " · S$season E$episode" + (epName?.let { " · $it" } ?: "") else "", tv)
                send = done
                delay(3_000)
                if (send == done) send = null
            } catch (e: Exception) {
                send = Send.Failed(what, plainly(e, tv)) { play(item, season, episode, details) }
            }
        }
    }
}

/** What went wrong reaching [tv], in words that say what to do. */
internal fun plainly(e: Throwable, tv: String): String {
    val m = e.message.orEmpty()
    val lost = listOf("unreachable", "failed to connect", "refused", "timed out", "timeout", "ECONN", "EHOST", "ENET", "Connection reset", "Broken pipe")
    return when {
        lost.any { m.contains(it, ignoreCase = true) } || e is java.net.ConnectException || e is java.net.SocketTimeoutException ->
            "Can't reach $tv. Is it on, and on the same Wi-Fi?"
        m.isBlank() -> "That didn't work (${e.javaClass.simpleName})."
        else -> m
    }
}

/** A title's page to show, and whether to play it as soon as it's known to be a movie (a shared link). */
private data class Page(val item: Meta.Item, val typeKnown: Boolean = true, val autoPlay: Boolean = false)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RemoteApp(shared: Title.Shared?, onSharedUsed: () -> Unit, openRemote: Boolean, onRemoteOpened: () -> Unit, resumes: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val remote = remember { Remote(context, scope) }
    LaunchedEffect(resumes) {
        remote.reloadTv()       // the quick panel may have picked another TV
        launch { Updater.check(context) }
        launch { dev.nuvioremote.watch.Computers.search(context) }
        if (MainActivity.playLastOnOpen) {
            MainActivity.playLastOnOpen = false
            remote.playLast()
        }
        remote.account.refresh()
        if (resumes > 1) remote.searchTvs()     // the first search starts below; afterwards, look again on each return
    }
    val party by Party.view.collectAsState()
    // What the TVs already play in Nuvio: your TV and the party's boxes (TVs this phone was let in on).
    val onTvs by dev.nuvioremote.party.Watching.state.collectAsState()
    LaunchedEffect(remote.host, remote.tvName, remote.smartTv, party.members, remote.tvs, remote.followActive) {
        val boxes = buildList {
            if (remote.smartTv == null && remote.host.isNotBlank()) add(remote.host.trim() to remote.tvName.ifBlank { remote.host.trim() })
            for (m in party.members) if (m.kind == Party.Kind.Box) add(m.host to m.name.ifBlank { m.host })
            // Every box on the Wi-Fi that lets this phone in: what any of them plays shows up (and can be followed).
            for (t in remote.tvs) if (t.ready) add(t.host to t.name)
        }
        dev.nuvioremote.party.Watching.setBoxes(boxes.filterNot { dev.nuvioremote.watch.Computers.isComputer(it.first) })
    }
    // The remote follows the box that's playing: the Shield playing, the onn asleep, the remote goes to the Shield.
    val active by dev.nuvioremote.party.Watching.active.collectAsState()
    // Computers' players, checked every 10 seconds while the app is open (for following and their cards).
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { dev.nuvioremote.watch.Computers.poll() }
            delay(10_000)
        }
    }
    LaunchedEffect(active, remote.followActive, dev.nuvioremote.watch.Computers.states.toMap()) {
        if (!remote.followActive || party.active) return@LaunchedEffect
        // Picked by hand a moment ago: that choice wins for 10 minutes.
        if (android.os.SystemClock.elapsedRealtime() - remote.pickedByHandAt < 10 * 60_000L) return@LaunchedEffect
        val pcs = dev.nuvioremote.watch.Computers.states.filter { it.value.screen == "player" && it.value.playing }
            .map { (h, st) -> dev.nuvioremote.party.Watching.Active(h, dev.nuvioremote.watch.Computers.fromHost(h)?.name ?: st.title, "nuvio.desktop", true) }
        val playing = active.filter { it.playing } + pcs
        if (playing.isEmpty() || playing.any { it.host == remote.host.trim() }) return@LaunchedEffect
        val best = playing.firstOrNull { dev.nuvioremote.sync.Wire.isNuvio(it.pkg) } ?: playing.first()
        remote.pick(best.host, best.name.ifBlank { best.host }, openPending = false)
        android.widget.Toast.makeText(context, "Remote on ${best.name.ifBlank { best.host }}: it's playing", android.widget.Toast.LENGTH_SHORT).show()
    }
    // Not those already in the party: it shows them.
    val playingNow = onTvs.filter { on -> !(party.active && party.tvs.any { it.host == on.host }) }
    val haptics = LocalHapticFeedback.current
    var page by remember { mutableStateOf<Page?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val homeList = rememberLazyListState()

    DisposableEffect(Unit) {
        remote.searchTvs()
        onDispose { remote.finder.stop() }
    }

    // A shared IMDb page opens its page (and plays right away when it's a movie).
    LaunchedEffect(shared) {
        if (shared != null) {
            remote.watch = null         // else it opens behind Live TV or another section
            page = Page(Meta.Item(shared.imdbId, shared.name, shared.series ?: false), typeKnown = shared.series != null, autoPlay = true)
            onSharedUsed()
        }
    }

    // Haptics on start, success and failure.
    val send = remote.send
    LaunchedEffect(send?.javaClass) {
        when (send) {
            is Send.Busy -> haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            is Send.Done -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            is Send.Failed -> haptics.performHapticFeedback(HapticFeedbackType.Reject)
            null -> {}
        }
    }
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(send) {
        seconds = 0
        if (send is Send.Busy) while (true) {
            delay(1_000)
            seconds = ((System.currentTimeMillis() - send.started) / 1000).toInt()
        }
    }

    LaunchedEffect(openRemote) {
        if (openRemote) {
            // In front of whatever was open.
            remote.tvSheet = false
            remote.accountSheet = false
            remote.partySheet = false
            remote.addonsSheet = false
            remote.partyPick = null
            remote.castFor = null
            remote.remoteSheet = true
            onRemoteOpened()
        }
    }

    // The remote notification: ask once for notifications (Android 13+), then keep it up while there's a TV.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(remote.hasTv, remote.notifyOn, resumes) {
        if (remote.notifyOn && remote.hasTv) {
            val prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE)
            if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("askedNotify", false) &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                prefs.edit().putBoolean("askedNotify", true).apply()
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            remote.showNotification()
        }
    }

    BackHandler(enabled = page != null) { page = null }
    // The bars make room for the keyboard.
    val typing = WindowInsets.isImeVisible
    val sections = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                if (targetState != null) (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith fadeOut()
                else fadeIn() togetherWith fadeOut()
            },
            label = "screen",
        ) { p ->
            if (p == null) HomeScreen(remote, party, playingNow, query, { query = it }, homeList, open = { page = Page(it) })
            else DetailsScreen(remote, party, p, back = { page = null })
        }

        UpdatePopup()

        // Live TV and YouTube, over Home, under the party bar.
        LaunchedEffect(MainActivity.pendingSection) {
            MainActivity.pendingSection?.let {
                if (it == "party") remote.partySheet = true
                else {
                    page = null
                    remote.watch = it.takeIf { s -> s in setOf("live", "tube", "apps", "cloud", "home", "sports", "settings", "more", "watching") }
                }
                MainActivity.pendingSection = null
            }
        }
        LaunchedEffect(MainActivity.pendingTube) {
            MainActivity.pendingTube?.let {
                remote.tubeQuery = it
                page = null
                remote.watch = "tube"
                MainActivity.pendingTube = null
            }
        }
        // Each keeps its place in its lists while another is open.
        AnimatedContent(
            targetState = remote.watch,
            transitionSpec = { (fadeIn(tween(200)) togetherWith fadeOut(tween(120))) using null },
            label = "section",
        ) { section ->
            val more = { remote.watch = "more" }
            val home = { remote.watch = null }
            if (section == null) Box(Modifier.fillMaxSize())
            else sections.SaveableStateProvider(section) {
                when (section) {
                    "live" -> dev.nuvioremote.watch.LiveTvScreen(remote, back = home)
                    "tube" -> dev.nuvioremote.watch.TubeScreen(remote, remote.tubeQuery, back = { remote.watch = null; remote.tubeQuery = "" })
                    "sports" -> dev.nuvioremote.watch.SportsScreen(remote, back = home)
                    "more" -> MoreScreen(remote, party, back = home)
                    "apps" -> dev.nuvioremote.watch.AppsScreen(remote, back = more)
                    "home" -> dev.nuvioremote.watch.HomeSetupScreen(remote, back = more)
                    "settings" -> dev.nuvioremote.watch.TvSettingsScreen(remote, back = more)
                    "cloud" -> dev.nuvioremote.watch.TorBoxScreen(remote, back = more)
                    "watching" -> dev.nuvioremote.watch.NowWatchingScreen(remote, back = more)
                }
            }
        }

        // What scrolls under the bars fades out, down to the edge of the screen.
        if (page == null && !typing) Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.55f to Ink.copy(alpha = 0.9f), 1f to Ink)).navigationBarsPadding().height(84.dp),
        )

        // The app's sections, as a floating bar (off on a title's page).
        AnimatedVisibility(
            visible = page == null && !typing,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
        ) {
            NavBar(remote.watch, onRemote = { remote.remoteSheet = true }) {
                // Home again while at home: up to the top, out of a search.
                if (it == null && remote.watch == null) {
                    query = ""
                    scope.launch { homeList.animateScrollToItem(0) }
                }
                remote.watch = it
            }
        }

        // While a party runs (and nothing is being sent): what's on, and how the TVs are doing.
        AnimatedVisibility(
            visible = party.active && send == null && !typing,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(16.dp)
                .padding(bottom = if (page == null) 76.dp else 0.dp),
        ) {
            PartyBar(party, onOpen = { remote.partySheet = true })
        }

        AnimatedVisibility(
            visible = send != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(16.dp)
                .padding(bottom = if (page == null) 76.dp else 0.dp),
        ) {
            // Keep the last card while it slides away.
            var last by remember { mutableStateOf(send) }
            if (send != null) last = send
            last?.let { SendCard(it, seconds, onDismiss = { remote.send = null }, onRemote = { remote.send = null; remote.remoteSheet = true }) }
        }
    }

    if (remote.remoteSheet) RemoteSheet(remote, party)
    if (remote.tvSheet) TvSheet(remote)
    if (remote.accountSheet) AccountSheet(remote.account, onDismiss = { remote.accountSheet = false })
    if (remote.partySheet) PartySheet(remote, party)
    remote.partyPick?.let { SourcesSheet(remote, it, party) }
    remote.castFor?.let { CastSheet(remote, it) }
    if (remote.addonsSheet) AddonsSheet(remote)
    if (remote.remoteSettings && !remote.remoteSheet) RemoteSettingsSheet(remote) { remote.remoteSettings = false }
}

// MARK: Home

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HomeScreen(
    remote: Remote,
    party: Party.View,
    playingNow: List<dev.nuvioremote.party.Watching.OnTv>,
    query: String,
    onQuery: (String) -> Unit,
    list: LazyListState,
    open: (Meta.Item) -> Unit,
) {
    val rows = remember { mutableStateMapOf<String, List<Meta.Item>>() }
    var rowsFailed by remember { mutableStateOf(false) }
    var reloadRows by remember { mutableIntStateOf(0) }
    LaunchedEffect(reloadRows) {
        rowsFailed = false
        Meta.homeRows.map { (title, type, cat) ->
            async { Meta.catalog(type, cat).also { if (it.isNotEmpty()) rows[title] = it } }
        }.awaitAll().let { all -> rowsFailed = all.all { it.isEmpty() } }
    }

    // Search: wait for a pause in typing, keep the last results while the next ones load.
    val focus = LocalFocusManager.current
    // Back leaves a search before it leaves the app.
    BackHandler(enabled = query.isNotEmpty() && remote.watch == null) { onQuery(""); focus.clearFocus() }
    // A list holds on to the row it was at when others come in above it. A search starts at its top (the filters), and
    // something that starts playing shows at once. Coming back from a title's page, it's where it was left.
    var searched by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) { if (query != searched) { searched = query; list.scrollToItem(0) } }
    LaunchedEffect(playingNow.map { it.host }) {
        if (list.firstVisibleItemScrollOffset == 0 && list.firstVisibleItemIndex in 1..playingNow.size + 1) list.scrollToItem(0)
    }
    var results by remember { mutableStateOf<List<Meta.Item>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableIntStateOf(0) }    // 0 all, 1 movies, 2 shows
    val typedId = Title.idIn(query)
    LaunchedEffect(query) {
        if (query.isBlank() || typedId != null) {
            results = null
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(350)
        results = Meta.search(query)
        searching = false
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (Look.notflix) buildAnnotatedString {
                    // Notflix's wordmark: Bebas Neue, the theme colour.
                    withStyle(SpanStyle(color = Look.accent.color)) { append("NUVIO") }
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(" REMOTE") }
                } else buildAnnotatedString {
                    withStyle(SpanStyle(brush = GlowBrush, fontWeight = FontWeight.Black)) { append("nuvio") }
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)) { append(" remote") }
                },
                style = if (Look.notflix) MaterialTheme.typography.headlineMedium.copy(fontFamily = Look.Bebas, letterSpacing = 1.sp)
                else MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier.weight(1f),
            )
            AccountHeaderButton(remote.account, onClick = { remote.accountSheet = true })
            Spacer(Modifier.width(8.dp))
            PartyHeaderButton(party, onClick = { remote.partySheet = true })
        }
        // The TV on its own line, so the title and buttons never get squeezed (long TV names included).
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f, fill = false)) { TvChip(remote) }
            Spacer(Modifier.width(8.dp))
            RescanButton(remote)
        }
        // Party mode or one TV: the main choice when sending something, so it's right here, not in a sheet.
        PartyModeCard(party, openSheet = { remote.partySheet = true }, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        SearchField(query, onQuery, searching, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

        LazyColumn(state = list, modifier = Modifier.fillMaxSize().imePadding()) {
            when {
                typedId != null -> item {
                    // A pasted IMDb link or id: straight to its page.
                    RowHeader("IMDb title")
                    Surface(
                        onClick = { open(Meta.Item(typedId, "", false)) },
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(AppIcons.Movie, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(14.dp))
                            Text("Open $typedId", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        }
                    }
                }

                query.isNotBlank() -> {
                    val all = results.orEmpty()
                    val shown = when (filter) {
                        1 -> all.filter { !it.series }
                        2 -> all.filter { it.series }
                        else -> all
                    }
                    item {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val labels = listOf(
                                "All" to all.size,
                                "Movies" to all.count { !it.series },
                                "Shows" to all.count { it.series },
                            )
                            items(labels.size) { i ->
                                FilterChip(
                                    selected = filter == i,
                                    onClick = { filter = i },
                                    label = { Text(if (results == null) labels[i].first else "${labels[i].first}  ${labels[i].second}") },
                                    shape = CircleShape,
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ),
                                )
                            }
                        }
                    }
                    if (results == null) {
                        item { PosterGridSkeleton() }
                    } else if (shown.isEmpty()) {
                        item {
                            Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Search, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outline)
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "Nothing found for “${query.trim()}”",
                                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        items(shown.distinctBy { it.id }.chunked(3), key = { row -> row.first().id }) { row ->
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                for (x in row) PosterCard(x, onClick = { open(x) }, modifier = Modifier.weight(1f))
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                else -> {
                    if (!remote.hasTv) item(key = "connect") { ConnectCard(remote) }
                    // What a TV is already playing in Nuvio: the remote for it, or a party from it.
                    items(playingNow, key = { "on:" + it.host }) { on ->
                        PlayingNowCard(remote, on, party, open = { on.item?.let(open) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    }
                    // The other profiles, wherever they are (when Now watching is set up).
                    item(key = "watching") { dev.nuvioremote.watch.WatchingLine(remote, Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                    // Nuvio Desktop on a Mac or PC (with the remote's receiver): its remote and Watch Together.
                    item(key = "computers") { dev.nuvioremote.watch.ComputersCard(remote, Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                    // Where you left off comes first: it's what the app is opened for most.
                    if (remote.recents.isNotEmpty()) {
                        item {
                            RowHeader("Continue watching") {
                                remote.account.profileName?.let {
                                    TextButton(onClick = { remote.accountSheet = true }, modifier = Modifier.widthIn(max = 160.dp)) { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                        item {
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(remote.recents, key = { it.item.id }) { e ->
                                    ContinueCard(
                                        e,
                                        open = { open(e.item) },
                                        play = {
                                            when {
                                                e.hasNext -> remote.play(e.item, e.nextSeason, e.nextEpisode)
                                                e.item.series -> remote.play(e.item, e.season, e.episode)
                                                else -> remote.play(e.item)
                                            }
                                        },
                                        forget = { remote.forget(e.item.id) },
                                        onCast = {
                                            val (cs, ce) = when {
                                                e.hasNext -> e.nextSeason to e.nextEpisode
                                                e.item.series -> e.season to e.episode
                                                else -> 1 to 1
                                            }
                                            remote.castFor = PartyPick(e.item, cs, ce, null)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    item {
                        val featured = remember(rows["Popular movies"], rows["Popular shows"]) {
                            val m = rows["Popular movies"].orEmpty().filter { it.background != null }.take(4)
                            val s = rows["Popular shows"].orEmpty().filter { it.background != null }.take(4)
                            m.zip(s).flatMap { (a, b) -> listOf(a, b) }
                        }
                        if (featured.isEmpty()) {
                            Skeleton(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).aspectRatio(16f / 10f), 28.dp)
                        } else {
                            HeroPager(featured, open = open, play = { remote.play(it) })
                        }
                    }
                    if (!remote.account.signedIn) {
                        item { SignInPrompt(onClick = { remote.accountSheet = true }) }
                    }
                    if (rowsFailed) {
                        item {
                            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Couldn't load the catalog. Check your internet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick = { reloadRows++ }) { Text("Retry") }
                            }
                        }
                    }
                    for ((title, _, _) in Meta.homeRows) {
                        item(key = title) {
                            RowHeader(title)
                            val row = rows[title]
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (row == null) {
                                    items(5) { Skeleton(Modifier.width(124.dp).aspectRatio(2f / 3f)) }
                                } else {
                                    items(row, key = { it.id }) { PosterCard(it, onClick = { open(it) }, modifier = Modifier.width(124.dp)) }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.navigationBarsPadding()); BottomRoom() }
        }
    }
}

/** The sections in a floating bar, and the remote beside them: one thumb away on every one. */
@Composable
private fun NavBar(current: String?, onRemote: () -> Unit, onSelect: (String?) -> Unit) {
    val tabs = listOf(
        Triple(null as String?, "Home", Icons.Rounded.Home),
        Triple("live", "Live TV", AppIcons.LiveTv),
        Triple("sports", "Sports", AppIcons.Star),
        Triple("tube", "YouTube", AppIcons.Tube),
        Triple("more", "More", AppIcons.Apps),
    )
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 10.dp).widthIn(max = 560.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
            shadowElevation = 12.dp,
            modifier = Modifier.weight(1f).border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(32.dp)),
        ) {
            Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for ((key, label, icon) in tabs) {
                    val on = current == key || (key == "more" && current in setOf("apps", "home", "settings", "cloud", "watching"))
                    val color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    Box(
                        Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(26.dp))
                            .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .selectable(selected = on, role = androidx.compose.ui.semantics.Role.Tab) { onSelect(key) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon, null, Modifier.size(22.dp), tint = color)
                            FitText(
                                label, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                                modifier = Modifier.padding(horizontal = 4.dp),
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = color,
                            )
                        }
                    }
                }
            }
        }
        Surface(onClick = onRemote, shape = CircleShape, color = Color.Transparent, shadowElevation = 12.dp, modifier = Modifier.size(60.dp)) {
            Box(Modifier.background(GlowBrush), contentAlignment = Alignment.Center) { Icon(AppIcons.Remote, "Remote", Modifier.size(28.dp), tint = Color.White) }
        }
    }
}

/** The first time: nothing plays anywhere until there's a TV. */
@Composable
private fun ConnectCard(remote: Remote) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connect your TV", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
            ConnectSteps()
            GlowButton("Find my TV", onClick = { remote.tvSheet = true }, icon = AppIcons.Tv, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
    }
}

/** The TV you're sending to: a status dot and its name. Opens the TV sheet. */
@Composable
private fun TvChip(remote: Remote) {
    val dot = when {
        remote.tvReady -> Color(0xFF4ADE80)
        remote.hasTv -> Color(0xFFFBBF24)
        else -> MaterialTheme.colorScheme.outline
    }
    Surface(
        onClick = { remote.tvSheet = true },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(start = 12.dp, end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(8.dp))
            Icon(if (remote.smartTv != null) AppIcons.Cast else AppIcons.Tv, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (!remote.hasTv) "Pick TV" else remote.tvLabel,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 260.dp),
            )
        }
    }
}

/** Rescan: finds the TVs again and connects to the one playing (spins while it works). */
@Composable
private fun RescanButton(remote: Remote) {
    val turn = rememberInfiniteTransition(label = "rescan")
    val angle by turn.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    Surface(
        onClick = { remote.rescan() },
        enabled = !remote.rescanning,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                AppIcons.Sync, "Rescan TVs",
                Modifier.size(20.dp).graphicsLayer { rotationZ = if (remote.rescanning) angle else 0f },
                tint = if (remote.rescanning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** The search pill: the accent edge lights up while it's focused, and moves while results load. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, busy: Boolean, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .glowBorder(28.dp, active = busy, idleAlpha = if (focused) 0.9f else 0f),
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            modifier = Modifier.fillMaxSize().onFocusChanged { focused = it.isFocused },
            decorationBox = { field ->
                Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text("Search movies & shows", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        field()
                    }
                    if (busy) LoadingIndicator(Modifier.size(28.dp))
                    else if (query.isNotEmpty()) {
                        Icon(
                            Icons.Rounded.Close, "Clear",
                            Modifier.clip(CircleShape).clickable { onQuery(""); focus.clearFocus() }.padding(4.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
}

/** Big backdrops of what's popular, peeking at the next one, turning on their own every few seconds. */
@Composable
private fun HeroPager(items: List<Meta.Item>, open: (Meta.Item) -> Unit, play: (Meta.Item) -> Unit) {
    val pager = rememberPagerState(pageCount = { items.size })
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress }.collect { if (it) touched = true }
    }
    LaunchedEffect(touched) {
        if (!touched) while (true) {
            delay(6_000)
            pager.animateScrollToPage((pager.currentPage + 1) % items.size)
        }
    }
    Column {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 20.dp),
            pageSpacing = 12.dp,
            modifier = Modifier.padding(top = 20.dp),
        ) { i ->
            val item = items[i]
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(Look.heroCorner))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { open(item) },
            ) {
                AsyncImage(item.background, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Black.copy(alpha = 0.15f), 1f to Color.Black.copy(alpha = 0.9f)),
                    ),
                )
                Row(Modifier.align(Alignment.BottomStart).padding(18.dp), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TitleArt(item, height = 52.dp)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxLines = 1) {
                            Pill(if (item.series) "Show" else "Movie", accent = true)
                            item.year?.let { Pill(it) }
                            item.rating?.let { Pill("★ $it") }
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    PlayDot(onClick = { if (item.series) open(item) else play(item) }, size = 52.dp)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.Center) {
            repeat(items.size) { i ->
                val on = pager.currentPage == i
                Box(
                    Modifier
                        .padding(horizontal = 3.dp)
                        .height(6.dp)
                        .width(if (on) 20.dp else 6.dp)
                        .clip(CircleShape)
                        .background(if (on) GlowBrush else SolidColor(MaterialTheme.colorScheme.outlineVariant)),
                )
            }
        }
    }
}

/** The title's logo art when Cinemeta has it, its name otherwise. */
@Composable
private fun TitleArt(item: Meta.Item, height: Dp, big: Boolean = false) {
    var logoFailed by remember(item.logo) { mutableStateOf(item.logo == null) }
    if (!logoFailed) {
        AsyncImage(
            item.logo, item.name,
            Modifier.height(height).widthIn(max = 260.dp),
            contentScale = ContentScale.Fit,
            alignment = Alignment.BottomStart,
            onError = { logoFailed = true },
        )
    } else {
        Text(
            item.name, color = Color.White, fontWeight = FontWeight.Black,
            style = if (big) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineSmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A title you've played: its backdrop, what's next, and a play button for it. Long-press to remove. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(e: History.Entry, open: () -> Unit, play: () -> Unit, forget: () -> Unit, onCast: () -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(264.dp)
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(onClick = open, onLongClick = { menu = true }),
    ) {
        AsyncImage(e.item.background ?: e.item.poster, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.92f))))
        Row(Modifier.align(Alignment.BottomStart).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        e.hasNext -> "UP NEXT · S${e.nextSeason} E${e.nextEpisode}"
                        e.resuming -> listOfNotNull(
                            if (e.item.series) "S${e.season} E${e.episode}" else null,
                            if (e.minutesLeft > 0) "${e.minutesLeft} MIN LEFT" else "RESUME",
                        ).joinToString(" · ")
                        e.item.series -> "LAST PLAYED · S${e.season} E${e.episode}"
                        else -> "WATCH AGAIN"
                    },
                    style = MaterialTheme.typography.labelSmall, color = Look.label, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    e.item.name, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val sub = if (e.hasNext) e.nextName else if (e.resuming && e.item.series) e.episodeName else null
                if (sub != null) {
                    Text(
                        sub, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            PlayDot(onClick = play)
        }
        if (e.resuming && e.fraction > 0f) {
            // How far in, like Nuvio's own cards.
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(e.fraction).height(4.dp).background(GlowBrush))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Cast to…") }, onClick = { menu = false; onCast() })
            DropdownMenuItem(text = { Text("Remove from Continue watching") }, onClick = { menu = false; forget() })
        }
    }
}

@Composable
private fun PosterGridSkeleton() {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(2) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(3) { Skeleton(Modifier.weight(1f).aspectRatio(2f / 3f)) }
            }
        }
    }
}

// MARK: Title page

private val airDate = DateTimeFormatter.ofPattern("MMM d, yyyy").withZone(ZoneId.systemDefault())

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DetailsScreen(remote: Remote, party: Party.View, page: Page, back: () -> Unit) {
    var details by remember(page) { mutableStateOf<Meta.Details?>(null) }
    var failed by remember(page) { mutableStateOf(false) }
    var attempt by remember(page) { mutableIntStateOf(0) }
    LaunchedEffect(page, attempt) {
        failed = false
        val d = Meta.details(page.item.id, if (page.typeKnown) page.item.series else null)
        details = d
        failed = d == null
        if (d != null && page.autoPlay && attempt == 0 && !d.item.series) remote.play(d.item, details = d)
    }
    val d = details
    // The page's art when it's in, what the list had until then.
    val item = d?.item?.let { it.copy(poster = it.poster ?: page.item.poster, background = it.background ?: page.item.background) } ?: page.item
    val entry = remote.entry(item.id)
    val busy = remote.send is Send.Busy

    var season by remember(page) { mutableIntStateOf(-1) }
    var manualSeason by rememberSaveable(page.item.id) { mutableIntStateOf(1) }
    var manualEpisode by rememberSaveable(page.item.id) { mutableIntStateOf(1) }
    if (d != null && season < 0 && d.seasons.isNotEmpty()) {
        season = when {
            entry?.hasNext == true -> entry.nextSeason
            entry != null && entry.season in d.seasons -> entry.season
            else -> d.first()?.season ?: d.seasons.first()
        }
    }

    val list = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item {
            Box(Modifier.fillMaxWidth().height(380.dp)) {
                if (item.background != null) {
                    AsyncImage(item.background, null, Modifier.matchParentSize().padding(bottom = 1.dp), contentScale = ContentScale.Crop)
                } else if (item.poster != null) {
                    AsyncImage(item.poster, null, Modifier.matchParentSize().blur(32.dp).alpha(0.7f), contentScale = ContentScale.Crop)
                }
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(0f to Ink.copy(alpha = 0.55f), 0.25f to Color.Transparent, 0.6f to Ink.copy(alpha = 0.45f), 0.97f to Ink, 1f to Ink),
                    ),
                )
                Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp), verticalAlignment = Alignment.Bottom) {
                    if (item.poster != null) {
                        AsyncImage(
                            item.poster, null, contentScale = ContentScale.Crop,
                            modifier = Modifier.width(96.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(16.dp)),
                        )
                        Spacer(Modifier.width(16.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (item.name.isNotBlank()) TitleArt(item, height = 64.dp, big = true)
                        else if (!failed) LoadingIndicator()
                        val facts = listOfNotNull(item.year, d?.runtime, item.rating?.let { "★ $it" })
                        if (facts.isNotEmpty()) {
                            Text(facts.joinToString("  ·  "), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium)
                        }
                        if (item.genres.isNotEmpty()) {
                            androidx.compose.foundation.layout.FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxLines = 2,
                            ) { for (g in item.genres) Pill(g) }
                        }
                    }
                }
            }
        }

        if (failed) {
            item {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Couldn't load this title.", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { attempt++ }) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Try again")
                    }
                }
            }
        }

        // The one big button: the movie, the next episode, or the first one.
        item {
            val series = d?.item?.series ?: item.series
            val firstEp = d?.first()
            val (label, go) = when {
                d == null -> "Loading…" to {}
                !series && entry?.resuming == true ->
                    "Resume" + (if (entry.minutesLeft > 0) " · ${entry.minutesLeft} min left" else "") to {
                        remote.play(item, details = d)
                    }
                !series -> "Play" to { remote.play(item, details = d) }
                entry?.hasNext == true -> "Play next · S${entry.nextSeason} E${entry.nextEpisode}" to {
                    remote.play(item, entry.nextSeason, entry.nextEpisode, d)
                }
                d.episodes.isEmpty() -> "Play S$manualSeason E$manualEpisode" to { remote.play(item, manualSeason, manualEpisode, d) }
                entry != null && entry.resuming -> "Resume · S${entry.season} E${entry.episode}" to { remote.play(item, entry.season, entry.episode, d) }
                entry != null -> "Play again · S${entry.season} E${entry.episode}" to { remote.play(item, entry.season, entry.episode, d) }
                firstEp != null -> "Play S${firstEp.season} E${firstEp.episode}" to { remote.play(item, firstEp.season, firstEp.episode, d) }
                else -> "Play" to { remote.play(item, 1, 1, d) }
            }
            // In party mode the same button picks a source for the party's TVs.
            val partyLabel = if (!party.on || d == null) label
            else "Watch party · " + label.removePrefix("Play").trim().ifBlank { "${party.members.size} screens" }
            // What the big button plays, for Cast.
            val (castSeason, castEpisode) = when {
                !series -> 1 to 1
                entry?.hasNext == true -> entry.nextSeason to entry.nextEpisode
                d != null && d.episodes.isEmpty() -> manualSeason to manualEpisode
                entry != null -> entry.season to entry.episode
                firstEp != null -> firstEp.season to firstEp.episode
                else -> 1 to 1
            }
            // Play has the whole width, for "Resume on (a long TV name) · 40 min left"; the rest go under it.
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                GlowButton(
                    partyLabel, onClick = go, enabled = d != null, busy = busy,
                    icon = if (party.on) AppIcons.Party else Icons.Rounded.PlayArrow,
                    modifier = Modifier.fillMaxWidth(),
                )
                // Where the button above, and the episodes below, play.
                if (!party.on) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((onPhone, name) in listOf(false to if (remote.hasTv) remote.tvLabel else "Your TV", true to "This phone")) {
                        androidx.compose.material3.FilterChip(
                            selected = remote.here == onPhone, onClick = { remote.playHere(onPhone) }, shape = CircleShape,
                            label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(if (onPhone) AppIcons.Phone else AppIcons.Tv, null, Modifier.size(18.dp)) },
                            modifier = if (onPhone) Modifier else Modifier.weight(1f, fill = false),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Cast: this title to any one screen on the Wi-Fi (a smart TV's own player or a box).
                Row(
                    Modifier.weight(1f).height(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .combinedClickable(
                            enabled = d != null,
                            onLongClick = {
                                // Long press: the TV cast to last time, straight to its sources.
                                val last = remote.lastCast
                                if (last != null) remote.partyPick = PartyPick(item, castSeason, castEpisode, d, castTo = last)
                                else remote.castFor = PartyPick(item, castSeason, castEpisode, d)
                            },
                        ) { remote.castFor = PartyPick(item, castSeason, castEpisode, d) }.padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Cast, "Cast to a TV", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    FitText("Cast to…", MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                // Show on TV: opens this title's page in Nuvio on your TV (to browse it there, trailers, sources).
                if (remote.smartTv == null && remote.host.isNotBlank()) {
                    Row(
                        Modifier.weight(1f).height(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable { remote.showOnTv(item) }.padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Tv, "Show its page on the TV", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        FitText("Show on TV", MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                }
                // On a computer with Nuvio Desktop: its page there.
                dev.nuvioremote.watch.Computers.found.firstOrNull()?.let { pc ->
                    val ctx = LocalContext.current
                    val sc = rememberCoroutineScope()
                    Row(
                        Modifier.weight(1f).height(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                val type = if (item.series) "series" else "movie"
                                sc.launch {
                                    val ok = runCatching { dev.nuvioremote.watch.Computers.open(pc, "nuvio://meta?type=$type&id=${android.net.Uri.encode(item.id)}") }.isSuccess
                                    android.widget.Toast.makeText(ctx, if (ok) "Opened on ${pc.name}" else "Couldn't reach ${pc.name}", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }.padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Apps, "Show its page on ${pc.name}", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        FitText("On computer", MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                }
                }
            }
        }

        if (d != null) {
            item {
                var expanded by remember { mutableStateOf(false) }
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    d.description?.let {
                        Text(
                            it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { expanded = !expanded },
                        )
                    }
                    if (d.cast.isNotEmpty()) {
                        Text(
                            "Starring " + d.cast.joinToString(", "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (d != null && d.item.series) {
            if (d.episodes.isEmpty()) {
                item {
                    RowHeader("Pick an episode")
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Stepper("Season", manualSeason, { manualSeason = it }, Modifier.weight(1f))
                        Stepper("Episode", manualEpisode, { manualEpisode = it }, Modifier.weight(1f))
                    }
                }
            } else {
                item {
                    RowHeader("Episodes")
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(d.seasons) { s ->
                            FilterChip(
                                selected = s == season,
                                onClick = { season = s },
                                label = { Text(if (s == 0) "Specials" else "Season $s") },
                                shape = CircleShape,
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                items(d.episodes.filter { it.season == season }, key = { "${it.season}:${it.episode}" }) { ep ->
                    val tag = when {
                        entry?.hasNext == true && entry.nextSeason == ep.season && entry.nextEpisode == ep.episode -> "UP NEXT"
                        entry != null && entry.season == ep.season && entry.episode == ep.episode ->
                            if (entry.resuming) "RESUME" else "LAST PLAYED"
                        else -> null
                    }
                    EpisodeRow(ep, tag, enabled = !busy, onClick = { remote.play(item, ep.season, ep.episode, d) })
                }
            }
        }
        item { Spacer(Modifier.navigationBarsPadding()); BottomRoom() }
    }
        // Back and the remote stay put while the page scrolls; once the picture is gone, its name joins them.
        val past by remember { androidx.compose.runtime.derivedStateOf { list.firstVisibleItemIndex > 0 } }
        val shade by androidx.compose.animation.core.animateFloatAsState(if (past) 1f else 0f, label = "bar")
        Row(
            Modifier.fillMaxWidth().background(Ink.copy(alpha = 0.96f * shade)).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (right in listOf(false, true)) {
                if (right) Text(
                    item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp).alpha(shade),
                )
                Surface(
                    onClick = { if (right) remote.remoteSheet = true else back() }, shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.45f), modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (right) Icon(AppIcons.Remote, "Remote", Modifier.size(20.dp), tint = Color.White)
                        else Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
                    }
                }
            }
        }
    }
}

/** An episode: its still, number and name, air date and rating, and the start of its story. Tap to play it. */
@Composable
private fun EpisodeRow(ep: Meta.Episode, tag: String?, enabled: Boolean, onClick: () -> Unit) {
    val aired = ep.aired
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled && aired, onClick = onClick)
            .alpha(if (aired) 1f else 0.5f)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .width(140.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .then(if (tag == "UP NEXT") Modifier.glowBorder(14.dp, active = false, idleAlpha = 1f) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text("E${ep.episode}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.outline)
            if (ep.thumbnail != null) AsyncImage(ep.thumbnail, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            if (aired) {
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(6.dp).size(28.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp), tint = Color.White)
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (tag != null) {
                Text(tag, style = MaterialTheme.typography.labelSmall, color = Look.label, fontWeight = FontWeight.Bold)
            }
            Text(
                "${ep.episode}. ${ep.name}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val facts = listOfNotNull(
                ep.released?.let { (if (aired) "" else "Airs ") + airDate.format(it) },
                ep.rating?.let { "★ $it" },
            )
            if (facts.isNotEmpty()) {
                Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ep.overview?.let {
                Text(
                    it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// MARK: TV sheet

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TvSheet(remote: Remote) {
    val appContext = LocalContext.current
    LaunchedEffect(Unit) {
        Party.init(appContext)
        dev.nuvioremote.party.DlnaFinder.search()
    }
    val context = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var manual by remember { mutableStateOf(remote.host.isNotBlank() && remote.tvName.isBlank()) }
    var address by remember { mutableStateOf(if (remote.tvName.isBlank()) remote.host else "") }
    /** A TV that doesn't let the phone in yet was tapped: how to change that. */
    var how by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = { remote.tvSheet = false },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Your TV", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (remote.lookingForTvs) LoadingIndicator(Modifier.size(32.dp))
                else TextButton(onClick = { remote.searchTvs() }) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Search again")
                }
            }
            if (remote.tvs.isEmpty()) {
                Text(
                    if (remote.lookingForTvs) "Looking for TVs on your Wi-Fi…" else "No TV found on this Wi-Fi. Enter its address below.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (tv in remote.tvs) {
                TvCard(
                    tv = tv,
                    selected = remote.smartTv == null && tv.ready && tv.host == remote.host.trim(),
                    onClick = {
                        if (tv.ready) {
                            manual = false
                            remote.pick(tv.host, tv.name)
                        } else how = true
                    },
                )
            }
            SmartTvList(remote)
            // Computers with Nuvio Desktop: one can be "your TV" too (the remote drives its player).
            for (pc in dev.nuvioremote.watch.Computers.found) {
                val h = dev.nuvioremote.watch.Computers.hostOf(pc)
                val mine = remote.host == h
                Surface(
                    onClick = { remote.pick(h, pc.name) },
                    shape = RoundedCornerShape(20.dp),
                    color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.Apps, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pc.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (mine) "Your TV · Nuvio on ${pc.os}" else "Nuvio on ${pc.os.ifBlank { "a computer" }}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Group(null) {
                SwitchRow("Follow the TV that's playing", "The remote switches to the box that's playing something while the others sleep", remote.followActive, { remote.setFollow(it) })
            }
            AnimatedVisibility(visible = manual || (!remote.lookingForTvs && remote.tvs.none { it.ready })) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        label = { Text("TV address") },
                        placeholder = { Text("192.168.1.7") },
                        supportingText = { Text("On the TV: Settings → Network & Internet") },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (address.isNotBlank()) remote.pick(address.trim(), "") }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { remote.pick(address.trim(), "") }, enabled = address.isNotBlank()) { Text("Use") }
                }
            }
            if (!manual && remote.tvs.any { it.ready }) {
                TextButton(onClick = { manual = true }) { Text("Enter an address instead") }
            }
            if (how || (!remote.lookingForTvs && remote.tvs.none { it.ready })) Group("Let this phone in, once per TV") { ConnectSteps() }
            else Expander("Connect another TV box", "What to turn on so it shows up here") { ConnectSteps() }
        }
    }
}


/**
 * In "Your TV": the smart TVs on this Wi-Fi with their own player (LG and others), the same ones a party sees.
 * Picking one makes Play cast to it.
 */
@Composable
private fun SmartTvList(remote: Remote) {
    val boxes = remote.tvs.map { it.host }.toSet()
    val found = dev.nuvioremote.party.DlnaFinder.renderers.filter { it.host !in boxes }
    val picked = remote.smartTv
    val rows = found.map { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) } +
        listOfNotNull(picked?.takeIf { p -> found.none { it.host == p.host } })
    if (rows.isEmpty()) {
        if (dev.nuvioremote.party.DlnaFinder.searching) {
            Text(
                "Looking for smart TVs…", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Text(
        "Smart TVs · their own player",
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    for (m in rows) {
        val on = picked?.host == m.host
        val seen = found.any { it.host == m.host }
        val r = found.firstOrNull { it.host == m.host }
        Surface(
            onClick = { remote.pickSmart(m) },
            shape = RoundedCornerShape(24.dp),
            color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Cast, null, tint = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        listOfNotNull(
                            r?.manufacturer?.takeIf { it.isNotBlank() },
                            if (seen) "plays here: pick a source, it casts" else "not seen right now",
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

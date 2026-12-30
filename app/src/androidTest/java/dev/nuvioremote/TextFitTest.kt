package dev.nuvioremote

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.addons.Addon
import dev.nuvioremote.addons.AddonStore
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.Watching
import dev.nuvioremote.sync.Showing
import dev.nuvioremote.watch.SendToSheet
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Opens every screen at several phone widths and text sizes, with long names, and measures each text as Android laid
 * it out. Fails when one is cut off, broken in the middle of a word, squeezed to nothing, or runs out of its box.
 * Texts shortened with "…" are listed too (SHORT): fine for a file name, not for a button.
 */
@RunWith(AndroidJUnit4::class)
class TextFitTest {
    private val inst: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private val out = File(context.getExternalFilesDir(null), "fit").apply { deleteRecursively(); mkdirs() }
    private val bad = linkedMapOf<String, MutableSet<String>>()
    private val short = linkedMapOf<String, MutableSet<String>>()

    private data class Phone(val label: String, val width: Int, val font: Float)
    private val phones = listOf(
        Phone("384dp-x1.0", 384, 1f), Phone("384dp-x1.3", 384, 1.3f), Phone("360dp-x1.15", 360, 1.15f),
        Phone("320dp-x1.0", 320, 1f), Phone("384dp-x1.6", 384, 1.6f), Phone("820dp-x1.0", 820, 1f),
    )

    // MARK: What the screens show

    private val show = Meta.Item("tt0903747", "The Extraordinarily Long Adventures of Somebody", true, year = "2008–2013", rating = "9.5", genres = listOf("Crime", "Drama", "Science Fiction", "Thriller"))
    private val source = Source(
        "Torrentio Real-Debrid", "Torrentio\n4k DV | HDR", "Show.Name.S01E05.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GROUP.mkv\n👤 120 💾 14.2 GB ⚙️ ThePirateBay",
        "https://example.com/a.mkv", headers = mapOf("A" to "b"), filename = "Show.Name.S01E05.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GROUP.mkv",
        sizeBytes = 15_200_000_000, quality = "2160p", tags = listOf("Dolby Vision", "HDR10+", "Atmos", "HEVC"),
    )
    private val members = listOf(
        Party.Member("192.168.100.150", "Living room SHIELD Android TV"),
        Party.Member("192.168.100.151", "[LG] webOS TV OLED65C1PUB", Party.Kind.Tv, "http://192.168.100.151:1/x.xml"),
        Party.Member("192.168.100.152", "Bedroom Chromecast with Google TV"),
    )
    private val media = Party.Media(show, 1, 5, "The One Where the Episode Title Is Long", source)
    private fun tv(m: Party.Member, status: String, detail: String?, tone: Party.Tone, sound: Boolean = true) =
        Party.TvView(m.host, m.name, status, detail, tone, 0, "Just Player", sound = sound)
    private val playing = Party.View(
        members = members, playingOn = members, armed = true, phase = Party.Phase.Playing, media = media, paused = true,
        positionMs = 3_725_000, durationMs = 7_325_000, soundIn = "Bedroom Chromecast with Google TV", binge = true,
        tvs = listOf(
            tv(members[0], "In sync", null, Party.Tone.Good), tv(members[1], "Loading, the others wait", null, Party.Tone.Busy, false),
            tv(members[2], "Waiting for the TV", "First time? Accept “Allow USB debugging?” on it", Party.Tone.Bad),
        ),
    )
    private val offering = playing.copy(nextOffer = "S1 E6 · The One After It With a Long Name", nextQueued = true, nextMode = Party.NextMode.Auto)
    private val counting = playing.copy(upNext = "Next: S1 E6 · The One After It With a Long Name in 10 s", castingTo = members[0].name, fromCast = true, castTarget = members[0], tvs = playing.tvs.take(1))
    private val starting = playing.copy(phase = Party.Phase.Starting, canStartNow = true, message = "That source didn't play: trying 1080p · Show.Name.S01E05.1080p.WEB-DL.mkv")
    private val withSpeakers = counting.copy(
        soundIn = "Living room and kitchen speakers", upNext = null,
        tvs = playing.tvs.take(1).map { it.copy(sound = false) } + Party.TvView("speaker:1", "Living room and kitchen speakers", "In sync", null, Party.Tone.Good, 0, "Speakers", speaker = true),
    )
    private val idle = Party.View(members = members, armed = true)

    private fun side(place: String, name: String, color: Int) = dev.nuvioremote.watch.Sports.Side(name, "ABC", null, "104", "21-7", false, listOf("$place $name", name), place, color)
    private val game = dev.nuvioremote.watch.Sports.Game(
        "espn:basketball/nba:1", dev.nuvioremote.watch.Sports.LEAGUES.first { it.id == "basketball/nba" }, 0, dev.nuvioremote.watch.Sports.State.LIVE, "4th - 10:42",
        side("Portland", "Trail Blazers", 0xE03A3E), side("Minnesota", "Timberwolves", 0x266092), "POR @ MIN", listOf("ESPN", "NBA League Pass", "FanDuel SN North"), null,
    )
    private val gameChannels = dev.nuvioremote.watch.SportsChannels(listOf("NBA 03: Portland Trail Blazers vs Minnesota Timberwolves @ 7:30 PM ET", "NBA: Minnesota Timberwolves", "US: ESPN FHD", "US: ESPN HD (Backup)").map {
        dev.nuvioremote.watch.LiveTv.Channel(it, "My playlist", it, "Sports", null, null, "http://x", emptyMap())
    })

    private val portland = dev.nuvioremote.watch.Team("basketball/nba", "22", "Portland Trail Blazers", null, 0xE03A3E)
    private val fixture = dev.nuvioremote.watch.Sports.Game("espn:basketball/nba:2", game.league, System.currentTimeMillis() + 86_400_000, dev.nuvioremote.watch.Sports.State.PRE, "", game.away!!.copy(id = "22"), game.home!!.copy(id = "16"), game.title, game.broadcasts, null)
    private val info = dev.nuvioremote.watch.GameInfo(
        listOf(dev.nuvioremote.watch.GameInfo.Play("Overtime", "10:42", "MIN", "Anthony Edwards makes 27-foot three point jumper (Mike Conley assists)", "104-107"), dev.nuvioremote.watch.GameInfo.Play("", "90'+4'", "MCI", "Goal! A long description of who scored and how", "")),
        listOf(dev.nuvioremote.watch.GameInfo.Stat("Fast Break Points", "14", "21"), dev.nuvioremote.watch.GameInfo.Stat("Field Goal %", "47.3", "51.2"), dev.nuvioremote.watch.GameInfo.Stat("Possession", "31:22", "28:38")),
        listOf(dev.nuvioremote.watch.GameInfo.Leader("Passing Yards", "MIN", "S. Gilgeous-Alexander", "24/35, 312 YDS, 3 TD, 1 INT")), "Target Center",
    )
    private val table = dev.nuvioremote.watch.Table("Western Conference", listOf("W", "L", "Pct", "GB", "Strk"), listOf(
        dev.nuvioremote.watch.Table.Row(1, "25", "Thunder", null, listOf("58", "11", ".841", "-", "W12")), dev.nuvioremote.watch.Table.Row(12, "22", "Trail Blazers", null, listOf("28", "41", ".406", "30.5", "L10"))))
    private val table2 = dev.nuvioremote.watch.Table("Premier League", listOf("P", "W", "D", "L", "GD", "Pts"), listOf(dev.nuvioremote.watch.Table.Row(20, "1", "Brighton & Hove Albion", null, listOf("38", "28", "10", "10", "-105", "103"))))

    private val server = FakeServer { path, _ ->
        when {
            path.contains("/stream/") -> 200 to JSONObject().put("streams", JSONArray(listOf("2160p", "1080p", "720p", "480p").map { q ->
                JSONObject().put("name", "Torrentio RD+\n$q DV | HDR10+").put("title", "Show.Name.S01E05.$q.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GROUP.mkv\n👤 120 💾 14.2 GB ⚙️ ThePirateBay")
                    .put("url", "https://example.com/$q.mkv")
                    .put("behaviorHints", JSONObject().put("filename", "Show.Name.S01E05.$q.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GROUP.mkv").put("proxyHeaders", JSONObject().put("request", JSONObject().put("Referer", "https://x"))))
            } + JSONObject().put("name", "Torrentio 1080p").put("title", "Some torrent 1080p").put("infoHash", "a".repeat(40)))).toString()
            path.endsWith("sync_pull_profiles") -> 200 to """[{"profile_index":1,"name":"Dave and the whole family"},{"profile_index":2,"name":"Kids","uses_primary_addons":true},{"profile_index":3,"name":"Guests staying over","pin_enabled":true}]"""
            path.endsWith("get_sync_owner") -> 200 to "\"u\""
            path.contains("/token") -> 200 to """{"access_token":"a","refresh_token":"r","expires_in":3600,"user":{"id":"u","email":"a.really.long.address.for.testing@example-mail.com"}}"""
            else -> 200 to "[]"
        }
    }

    // MARK: Running

    private fun shell(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()

    @Before
    fun setUp() {
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        prefs("remote").putString("host", "10.0.2.99").putString("tvName", "Living room SHIELD Android TV")
            .putBoolean("followActive", false).putBoolean("askedNotify", true).commit()
        prefs("updater").putLong("checkedAt", System.currentTimeMillis()).commit()       // no update popup over the screens
        NuvioAccount.server = server.url
        AddonStore(context).apply {
            add(Addon("${server.url}/manifest.json", "Torrentio Real-Debrid with a long name"))
            add(Addon("${server.url}/b/manifest.json", "Comet"))
        }
        val h = History(context)
        h.add(History.Entry(Meta.Item("tt0133093", "The Matrix", false, year = "1999"), positionMs = 3_000_000, durationMs = 8_160_000))
        h.add(History.Entry(show, 1, 5, "The One Where the Episode Title Is Long", 1, 6, "The One After It With a Long Name"))
        h.add(History.Entry(show.copy(id = "tt0944947"), 10, 12, "The One Where the Episode Title Is Long", positionMs = 1_000_000, durationMs = 9_000_000))
        inst.runOnMainSync { Party.init(context) }
    }

    @After
    fun tidy() {
        server.close()
        for (n in listOf("remote", "addons", "history", "account", "account_row")) prefs(n).clear().commit()
        shell("wm size reset"); shell("wm density reset"); shell("settings put system font_scale 1.0")
        NuvioAccount.server = "https://api.nuvio.tv"
    }

    @Suppress("UNCHECKED_CAST")
    private fun partyShows(v: Party.View) =
        (Party::class.java.getDeclaredField("_view").apply { isAccessible = true }.get(Party) as MutableStateFlow<Party.View>).let { it.value = v }

    private fun host(content: @Composable (Remote) -> Unit): () -> Unit = {
        TestHostActivity.content = {
            val scope = rememberCoroutineScope()
            content(remember { Remote(context, scope) })
        }
        start(Intent(context, TestHostActivity::class.java))
    }

    /** From a blank one, so nothing of the last screen is still there to be measured (or takes this one's section). */
    private fun fresh(i: Intent) {
        TestHostActivity.content = {}
        start(Intent(context, TestHostActivity::class.java))
        Thread.sleep(900)
        start(i)
    }
    private fun start(i: Intent) = context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    private fun title(id: String, name: String): () -> Unit = {
        fresh(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://www.imdb.com/title/$id/").putExtra(Intent.EXTRA_SUBJECT, name))
    }
    private val quick: () -> Unit = { start(Intent(context, QuickActivity::class.java)) }

    private fun screens(): List<Pair<String, () -> Unit>> = listOf(
        "home" to { fresh(Intent(context, MainActivity::class.java)) },
        "home-in-a-party" to { partyShows(playing); fresh(Intent(context, MainActivity::class.java)) },
        "show-page" to { partyShows(Party.View()); title("tt0903747", "Breaking Bad (TV Series 2008–2013) - IMDb")() },
        "movie-page" to title("tt0133093", "The Matrix (1999) - IMDb"),
        "show-page-in-party-mode" to { partyShows(idle); title("tt0944947", "Game of Thrones (TV Series 2011–2019) - IMDb")() },
        "home-first-time" to { partyShows(Party.View()); prefs("remote").remove("host").remove("tvName").commit(); fresh(Intent(context, MainActivity::class.java)) },
        "more" to { prefs("remote").putString("host", "10.0.2.99").putString("tvName", "Living room SHIELD Android TV").commit(); host { MoreScreen(it, Party.View()) {} }() },
        "remote-settings" to host { RemoteSettingsSheet(it) {} },
        "appearance" to host { AppearanceSheet {} },
        "party-options" to host { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(top = 40.dp).verticalScroll(rememberScrollState())) { PartyOptions(it, idle); ConnectSteps() } },
        "remote-smart-tv" to {
            prefs("remote").putString("smartTv.host", "192.168.100.151").putString("smartTv.name", "[LG] webOS TV OLED65C1PUB").commit()
            host { RemoteSheet(it, Party.View()) }()
        },
        "live" to { prefs("remote").remove("smartTv.host").remove("smartTv.name").commit(); partyShows(Party.View()); host { dev.nuvioremote.watch.LiveTvScreen(it) {} }() },
        "youtube" to host { dev.nuvioremote.watch.TubeScreen(it, "") {} },
        "apps" to host { dev.nuvioremote.watch.AppsScreen(it, {}) },
        // In the app itself, with the casting bar over the list: Install APK has to stay in reach.
        "apps-in-a-party" to { partyShows(playing); fresh(Intent(context, MainActivity::class.java)); Thread.sleep(1500); MainActivity.pendingSection = "apps" },
        "home-setup" to { partyShows(Party.View()); host { dev.nuvioremote.watch.HomeSetupScreen(it) {} }() },
        "sports" to host { dev.nuvioremote.watch.SportsScreen(it) {} },
        "sports-game" to host { dev.nuvioremote.watch.GameSheet(it, game, gameChannels) {} },
        "sports-game-tomorrow" to host { dev.nuvioremote.watch.GameSheet(it, fixture, gameChannels) {} },
        "sports-fix-channel" to host { dev.nuvioremote.watch.FixDialog(fixture, gameChannels.search("ESPN").first(), dev.nuvioremote.watch.Fixes(), {}) {} },
        "sports-game-page" to host {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(20.dp).verticalScroll(rememberScrollState())) {
                dev.nuvioremote.watch.Plays(info, game); dev.nuvioremote.watch.Stats(info, game)
                dev.nuvioremote.watch.TableView(table, setOf("22")); dev.nuvioremote.watch.TableView(table2, emptySet())
                dev.nuvioremote.watch.NextCard(portland, dev.nuvioremote.watch.NextGame.Next("x", 1_798_000_000_000, "POR @ MIN")) {}
                dev.nuvioremote.watch.GuideLine(dev.nuvioremote.watch.GuideStore.State.Waiting) {}
                dev.nuvioremote.watch.GuideLine(dev.nuvioremote.watch.GuideStore.State.Failed("the server answered 503")) {}
            }
        },
        "sports-leagues" to host { dev.nuvioremote.watch.LeagueSheet(listOf("football/nfl", "basketball/nba"), 3, {}, {}) {} },
        "sports-teams" to host { dev.nuvioremote.watch.TeamsSheet(listOf(portland), dev.nuvioremote.watch.Sports.MAIN, {}) {} },
        "phone-player" to host {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                dev.nuvioremote.screen.PhonePlayerProblem("The provider turned this channel away. It may be off the air, or your login may be in use on another screen.", other = {}, retry = {}) {}
                dev.nuvioremote.screen.PhonePlayerTop("US: ESPN FHD (Backup) with a long name", "Sports", true, source = {}) {}
            }
        },
        "sources-change" to host { ChangeSourceSheet(media, {}) { _, _ -> } },
        "sources-phone" to host { SourcesSheet(it, PartyPick(show, 1, 5, null, castTo = dev.nuvioremote.screen.OnPhone.member, manual = true), idle) },
        "tv-settings" to host { dev.nuvioremote.watch.TvSettingsScreen(it) {} },
        "tv-settings-launcher" to host {
            val rows = dev.nuvioremote.watch.LauncherSettings.read(org.json.JSONObject())
            androidx.compose.foundation.lazy.LazyColumn(androidx.compose.ui.Modifier.fillMaxSize()) {
                items(rows.size) { i -> dev.nuvioremote.watch.SettingRow(rows[i], rows[i].value, i % 3 == 0, true) {} }
            }
        },
        "tv-settings-launcher-2" to host {
            // The rows with the longest names and choices, which the list above has below the fold.
            val rows = dev.nuvioremote.watch.LauncherSettings.read(org.json.JSONObject()).sortedByDescending { it.label.length + (it.options.maxOfOrNull { o -> o.second.length } ?: 0) }
            androidx.compose.foundation.lazy.LazyColumn(androidx.compose.ui.Modifier.fillMaxSize()) {
                items(rows.size) { i -> dev.nuvioremote.watch.SettingRow(rows[i], rows[i].options.maxByOrNull { it.second.length }?.first ?: rows[i].value, true, true) {} }
            }
        },
        "torbox" to host { dev.nuvioremote.watch.TorBoxScreen(it) {} },
        "add-device" to host { SendToSheet(it, show.name, "It joins at the same spot. Nothing stops on the others.", "A note.", {}, adding = setOf("10.0.0.9")) {} },
        "party-idle" to host { PartySheet(it, idle) },
        "party-speakers" to host { PartySheet(it, withSpeakers) },
        "speakers" to host { SpeakerSheet({}, listOf(
            dev.nuvioremote.speaker.SpeakerFinder.Speaker("1", "Living room and kitchen speakers", dev.nuvioremote.speaker.SpeakerFinder.GROUP, "10.0.0.7", 32187),
            dev.nuvioremote.speaker.SpeakerFinder.Speaker("2", "Bedroom", "Google Home Mini", "10.0.0.8", 8009),
        )) {} },
        "party-playing" to host { PartySheet(it, playing) },
        "party-next-offered" to host { PartySheet(it, offering) },
        "party-casting" to host { PartySheet(it, counting) },
        "party-starting" to host { PartySheet(it, starting) },
        "sources" to host { SourcesSheet(it, PartyPick(show, 1, 5, null, manual = true), idle) },
        "sources-cast" to host { SourcesSheet(it, PartyPick(show, 1, 5, null, castTo = members[0], manual = true), idle) },
        "cast-to" to host { CastSheet(it, PartyPick(show, 1, 5, null)) },
        "send-to" to host { SendToSheet(it, show.name, "A subtitle that says what happens on the other TVs", "A note.", {}, onHere = {}, onGroup = { _, _ -> }, stepNote = "On: every screen plays the same second.") {} },
        "send-to-several" to {
            prefs("cast").putBoolean("several", true).putStringSet("group", setOf("10.0.0.1", "10.0.0.2")).commit()
            host { SendToSheet(it, show.name, "A channel", "Boxes open it in SmartTube or YouTube, smart TVs in their own YouTube app.", {}, onHere = {}, onGroup = { _, _ -> }, stepNote = "On: every screen plays the same second, up to 720p, with the party's controls. Off: each opens its own YouTube app.",
                screens = (1..9).map { n -> Party.Member("10.0.0.$n", "Living room SHIELD Android TV $n") }) {} }()
        },
        "addons" to { prefs("cast").clear().commit(); host { AddonsSheet(it) }() },
        "tv-picker" to host { TvSheet(it) },
        "remote" to host { RemoteSheet(it, Party.View()) },
        "remote-in-a-party" to host { RemoteSheet(it, playing) },
        "playing-now" to host {
            PlayingNowCard(it, Watching.OnTv("10.0.2.99", members[0].name, Showing(show.name, 1, 5, "The One Where the Episode Title Is Long"), show, false, 1_000_000, 3_000_000, 0), Party.View(), null)
        },
        "playing-now-nutube" to host {
            PlayingNowCard(it, Watching.OnTv("10.0.2.99", members[0].name, Showing("A YouTube Video With Quite a Long Name, Part 2 of 3"), null, true, 1_000_000, 3_000_000, 0, tube = "dQw4w9WgXcQ"), Party.View(), null)
        },
        "watching" to host {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(top = 40.dp).verticalScroll(rememberScrollState())) {
                dev.nuvioremote.watch.WatchingCard("Dave and the whole family", "#8E24AA", members[0].name, show.name, "S1 E5 · The One Where the Episode Title Is Long",
                    "https://images.metahub.space/background/medium/tt0903747/img", "https://images.metahub.space/poster/small/tt0903747/img", true, 7_325_000) { 3_725_000 }
                dev.nuvioremote.watch.WatchingCard("Kids", "#1E88E5", "Nuvio TV", "The Matrix", "1999",
                    "https://images.metahub.space/background/medium/tt0133093/img", "https://images.metahub.space/poster/small/tt0133093/img", false, 8_160_000) { 1_112_000 }
                val names = listOf(NuvioAccount.Profile(1, "Dave and the whole family", null, null, false), NuvioAccount.Profile(2, "Kids", null, null, false, sharesAddons = true))
                for (v in listOf("tt0903747:1:5", "tt0133093", "tmdb:1396:1:2")) dev.nuvioremote.watch.RecentRow(
                    dev.nuvioremote.watch.NowWatching.Session(1, "d", "Nuvio Launcher", if (':' in v) "series" else "movie", v, null, 1_000_000, 3_000_000, 0), names)
            }
        },
        "watching-setup" to host { dev.nuvioremote.watch.ConnectWatching {} },
        "watching-who" to host { r ->
            androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { r.account.signIn("a.really.long.address.for.testing@example-mail.com", "x") } }
            if (r.account.signedIn) dev.nuvioremote.watch.WhoSheet(r) {}
        },
        "youtube-search" to host { dev.nuvioremote.watch.TubeScreen(it, "lofi") {} },
        "signed-out" to host { AccountSheet(it.account) {} },
        "signed-in" to host { r ->
            androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { r.account.signIn("a.really.long.address.for.testing@example-mail.com", "x") } }
            AccountSheet(r.account) {}
        },
        "quick-panel-party" to { partyShows(offering); quick() },
        "quick-panel-casting" to { partyShows(counting); quick() },
        "quick-panel" to { partyShows(Party.View()); quick() },
    )

    @Test
    fun everyTextFits() {
        val seen = StringBuilder()
        for (phone in phones) {
            val px = if (phone.width > 500) 1600 to 2560 else 1080 to 2340
            shell("wm size ${px.first}x${px.second}")
            shell("wm density ${px.first * 160 / phone.width}")
            shell("settings put system font_scale ${phone.font}")
            Thread.sleep(2_500)
            for ((name, open) in screens()) {
                open()
                Thread.sleep(if (name.startsWith("sources") || name.endsWith("page") || name in setOf("home", "youtube", "sports", "sports-game", "sports-teams")) 5_000 else 2_500)
                val before = bad.values.sumOf { it.size }
                if (phone.label == "384dp-x1.0") picture("top-$name")
                val texts = look(phone, name)
                seen.append("${phone.label} $name: $texts texts\n")
                if (bad.values.sumOf { it.size } > before || phone.font == 1.3f || phone.label == "384dp-x1.0") picture("${phone.label}-$name")
                if (name.startsWith("quick")) shell("input keyevent KEYCODE_BACK")
            }
            partyShows(Party.View())
        }
        val report = buildString {
            append("${bad.size} texts that don't fit\n")
            for ((k, v) in bad) append("BAD   $k\n      ${v.joinToString()}\n")
            append("\n${short.size} shortened with …\n")
            for ((k, v) in short) append("SHORT $k\n      ${v.joinToString()}\n")
            append("\n").append(seen)
        }
        File(out, "report.txt").writeText(report)
        if (bad.isNotEmpty()) throw AssertionError(report)
    }

    /** Checks what's on screen, scrolling down through it. The number of texts looked at. */
    private fun look(phone: Phone, name: String): Int {
        val texts = HashSet<String>()
        for (page in 0 until 9) {
            var more = false
            val first = mutableSetOf<Pair<MutableMap<String, MutableSet<String>>, String>>()
            for (again in listOf(false, true)) {
                found.clear()
                inst.runOnMainSync {
                for (n in nodes()) {
                    n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get ->
                        val r = mutableListOf<TextLayoutResult>()
                        if (get(r)) r.firstOrNull()?.let { l -> texts += l.layoutInput.text.text; check(n, l) }
                    }
                }
                }
                // Something sliding in or out is over by the second look.
                if (!again) { first += found; if (found.isNotEmpty()) SystemClock.sleep(700) }
                else for ((to, what) in found.toSet()) if (first.any { it.first === to && it.second == what }) to.getOrPut(what) { linkedSetOf() } += "${phone.label}:$name"
            }
            inst.runOnMainSync {
                val scroller = nodes().filter { n ->
                    n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { it.value() < it.maxValue() - 1f } == true && n.size.height > 200
                }.maxByOrNull { it.size.height }
                if (scroller != null) more = scroller.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, scroller.size.height * 0.7f) == true
            }
            if (!more) break
            SystemClock.sleep(700)
        }
        return texts.size
    }

    private fun nodes(): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is RootForTest) roots += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        for (v in WindowInspector.getGlobalWindowViews()) walk(v)
        return roots.flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
    }

    private val found = mutableListOf<Pair<MutableMap<String, MutableSet<String>>, String>>()
    private fun check(n: SemanticsNode, l: TextLayoutResult) {
        val text = l.layoutInput.text.text
        if (text.isBlank() || n.config.getOrNull(SemanticsActions.SetText) != null) return
        fun parents(p: androidx.compose.ui.semantics.SemanticsPropertyKey<*>) = generateSequence(n.parent) { it.parent }.any { p in it.config }
        fun report(to: MutableMap<String, MutableSet<String>>, what: String) {
            found += to to "$what | ${text.replace('\n', ' ').take(70)}"
        }
        if (n.size.width < 2 || n.size.height < 2) return report(bad, "NO ROOM")
        if (l.layoutInput.overflow != TextOverflow.Ellipsis) {
            // Measured, as hasVisualOverflow also counts a fraction of a pixel.
            val wide = (0 until l.lineCount).maxOf { l.getLineRight(it) - l.getLineLeft(it) } - l.size.width
            val tall = l.getLineBottom(l.lineCount - 1) - l.size.height
            if (wide > 2f || tall > 2f || l.multiParagraph.didExceedMaxLines) report(bad, "CUT OFF")
        }
        for (i in 0 until l.lineCount) {
            if (l.isLineEllipsized(i)) report(short, "…")
            val end = l.getLineEnd(i)
            if (i < l.lineCount - 1 && end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()) {
                val word = text.substring(0, end).takeLastWhile { it.isLetterOrDigit() } + text.substring(end).takeWhile { it.isLetterOrDigit() }
                if (word.length <= 18 && ".mkv" !in text && "-$word" !in text && "$word-" !in text) report(bad, "BROKEN WORD ($word)")
            }
        }
        // Drawn outside its box or the screen, and nothing scrolls it into view.
        val at = n.positionInRoot
        val b = n.boundsInRoot
        if (b.width <= 0f || b.height <= 0f) return      // scrolled away
        if (b.width < n.size.width - 2 && !parents(SemanticsProperties.HorizontalScrollAxisRange)) report(bad, "OUT OF ITS BOX sideways (${(n.size.width - b.width).toInt()} px at ${at.x.toInt()})")
        if (b.height < n.size.height - 2 && !parents(SemanticsProperties.VerticalScrollAxisRange)) report(bad, "OUT OF ITS BOX up or down (${(n.size.height - b.height).toInt()} px)")
    }

    private fun picture(name: String) = runCatching {
        inst.uiAutomation.takeScreenshot()?.let { b ->
            val small = Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), b.width / 2, b.height / 2, true)
            File(out, "$name.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        }
    }
}

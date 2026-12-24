package dev.nuvioremote.watch

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.io.Writer
import java.util.Calendar
import java.util.TimeZone
import javax.xml.parsers.SAXParserFactory

/**
 * What your channels say they show: the sport in your playlists' own guides (XMLTV), read once every few hours and kept
 * small, so a game can be matched to what is really on a channel rather than to its name alone.
 */
class Guide(programmes: List<Entry>, private val alias: Map<String, String> = emptyMap()) {
    /** One programme. [channel]: the guide's id for the channel, in lower case. */
    class Entry(val channel: String, val startMs: Long, val endMs: Long, val title: String, val about: String) {
        val t: String by lazy(LazyThreadSafetyMode.PUBLICATION) { SportsChannels.norm(title) }
        val a: String by lazy(LazyThreadSafetyMode.PUBLICATION) { SportsChannels.norm(about) }
    }

    private val byStart = programmes.sortedBy { it.startMs }
    private val starts = LongArray(byStart.size) { byStart[it].startMs }
    private val channels = programmes.groupBy { it.channel }
    val size: Int get() = byStart.size

    /** The guide's id for a channel of yours: its tvg-id, or the id of the guide channel with its name. */
    fun idOf(c: LiveTv.Channel): String? {
        val id = c.key.split('|').getOrNull(1)?.trim()?.lowercase().orEmpty()
        return id.ifBlank { null } ?: alias[SportsChannels.norm(c.name)]
    }

    /** Everything that starts around [g]'s start. */
    fun around(g: Sports.Game): List<Entry> {
        var i = starts.binarySearch(g.startMs - EARLY_MS).let { if (it < 0) -it - 1 else it }
        while (i > 0 && starts[i - 1] >= g.startMs - EARLY_MS) i--
        val out = ArrayList<Entry>()
        while (i < starts.size && starts[i] <= g.startMs + LATE_MS) { if (byStart[i].endMs >= g.startMs + 15 * 60_000L) out += byStart[i]; i++ }
        return out
    }

    /** What [channel] has on once the game is well under way. */
    fun during(channel: String, g: Sports.Game): Entry? = channels[channel]?.firstOrNull { covers(it.startMs, it.endMs, g) }

    companion object {
        const val EARLY_MS = 100 * 60_000L
        const val LATE_MS = 60 * 60_000L
        fun covers(from: Long, to: Long, g: Sports.Game) = from <= g.startMs + 10 * 60_000L && to >= g.startMs + 30 * 60_000L

        /** How sure a programme is this game: from [SURE] it is; 0 when it isn't. */
        fun score(g: Sports.Game, e: Entry): Int {
            if (e.startMs < g.startMs - EARLY_MS || e.startMs > g.startMs + LATE_MS || e.endMs < g.startMs + 15 * 60_000L) return 0
            val t = e.t; val all = t + e.a
            if (!womens(g) && WOMEN.any { it in all } || womens(g) && MEN.any { it in all }) return 0
            val league = g.league.words.map(SportsChannels::norm)
            val inLeague = league.any { it in all }
            val away = g.away; val home = g.home
            val base = if (away != null && home != null) {
                val a = names(away); val b = names(home)
                val aT = a.any { it in t }; val bT = b.any { it in t }
                val aAll = aT || a.any { it in e.a }; val bAll = bT || b.any { it in e.a }
                val ap = place(away); val bp = place(home)
                when {
                    aT && bT -> 100
                    aT && bp != null && bp in t || bT && ap != null && ap in t -> 90
                    aAll && bAll -> 82
                    inLeague && ap != null && bp != null && ap in t && bp in t -> 82
                    (aT || bT) && inLeague && !matchup(e.title) -> 58
                    else -> 0
                }
            } else {
                val own = SportsChannels.norm(g.title).trim().split(' ').filter { it.length >= 4 && it !in NOISE && league.none { l -> " $it " in l } }
                if (inLeague && own.any { " $it " in all }) 92 else 0
            }
            if (base == 0) return 0
            val off = e.startMs - g.startMs
            return if (off < -80 * 60_000L || off > 25 * 60_000L) base - 10 else base
        }

        const val SURE = 72

        private fun names(s: Sports.Side) = s.names.map(SportsChannels::norm).filter { it.length > 4 }.distinct()
        private fun place(s: Sports.Side) = SportsChannels.norm(s.place).takeIf { it.length > 5 }
        internal fun womens(g: Sports.Game) = "women" in g.league.name.lowercase() || "wnba" in g.league.id || "nwsl" in g.league.id
        private val WOMEN = listOf(" women ", " womens ", " women s ", " ncaaw ", " wnba ")
        private val MEN = listOf(" men s ", " mens ")
        private val NOISE = setOf("grand", "prix", "fight", "night", "main", "card", "prelims", "race", "championship", "round", "open", "tour", "classic")

        private val versus = Regex("""\s(?:vs?\.?|versus|@|at)\s""", RegexOption.IGNORE_CASE)
        /** "Lakers at Suns": names a game. */
        fun matchup(title: String) = versus.containsMatchIn(title)

        private val SPORT = Regex(
            """\b(nba|wnba|nfl|nhl|mlb|mls|ncaa\w*|ufc|pfl|mma|boxing|wwe|football|f[uú]tbol|futebol|basketball|baseball|hockey|soccer|rugby|cricket|tennis|golf|pga|lpga|nascar|indycar|formula|grand prix|motogp|racing|volleyball|lacrosse|softball|afl|nrl|la ?liga|serie a|bundesliga|ligue 1|premier league|champions league|europa league|liga mx|cup|copa|playoffs?)\b""",
            RegexOption.IGNORE_CASE,
        )
        fun sporty(title: String, about: String, category: String) = "sport" in category.lowercase() || matchup(title) || SPORT.containsMatchIn(title) || matchup(about) && SPORT.containsMatchIn(about)
    }
}

/** Where a guide is. */
data class GuideSource(val url: String, val userAgent: String = "", val shiftMinutes: Int = 0)

/** Fetches and keeps the guide. */
object GuideStore {
    private const val KEEP_MS = 8 * 3_600_000L
    private const val BACK_MS = 5 * 3_600_000L
    private const val AHEAD_MS = 40 * 3_600_000L
    private const val MOST = 150_000

    sealed interface State {
        data object None : State
        data object Reading : State
        /** Read [at]; [problems]: guides that couldn't be. */
        data class Ready(val at: Long, val programmes: Int, val problems: Int) : State
        /** Not on Wi-Fi: guides are large, so it waits to be asked. */
        data object Waiting : State
        data class Failed(val why: String) : State
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state
    private val _guide = MutableStateFlow<Guide?>(null)
    val guide: StateFlow<Guide?> = _guide

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var loadedAt = 0L

    private fun file(context: Context) = File(context.filesDir, "guide.tsv")

    /** The saved guide now, and a new one when that's old. [asked]: also on mobile data, and also when it isn't old. */
    @Synchronized
    fun refresh(context: Context, lineup: LiveTv.Lineup, asked: Boolean = false) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            val f = file(app)
            val age = System.currentTimeMillis() - f.lastModified()
            if (f.exists() && age < 48 * 3_600_000L && loadedAt != f.lastModified()) {
                runCatching { f.useLines { read(it) } }.getOrNull()?.let { _guide.value = it; loadedAt = f.lastModified(); _state.value = State.Ready(loadedAt, it.size, 0) }
            }
            if (lineup.guides.isEmpty() || !asked && f.exists() && age < KEEP_MS) return@launch
            if (!asked && app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) {
                if (_guide.value == null) _state.value = State.Waiting
                return@launch
            }
            _state.value = State.Reading
            val tmp = File(app.filesDir, "guide.tmp")
            val now = System.currentTimeMillis()
            val wanted = lineup.channels.mapNotNullTo(HashSet()) { it.key.split('|').getOrNull(1)?.trim()?.lowercase()?.ifBlank { null } }
            val names = lineup.channels.filter { it.key.split('|').getOrNull(1).isNullOrBlank() }.mapTo(HashSet()) { SportsChannels.norm(it.name) }
            var kept = 0
            var why: String? = null
            var failed = 0
            tmp.bufferedWriter().use { w ->
                for (g in lineup.guides) {
                    val before = kept
                    try {
                        withTimeoutOrNull(5 * 60_000L) {
                            val me = coroutineContext
                            LiveTv.open(g.url, g.userAgent).use { input ->
                                kept += parse(input, wanted, names, now - BACK_MS, now + AHEAD_MS, g.shiftMinutes, MOST - kept, w) { me.isActive }
                            }
                        } ?: run { if (kept == before) error("took too long") }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        why = e.message ?: e.javaClass.simpleName
                    }
                }
            }
            if (kept == 0) {
                tmp.delete()
                _state.value = if (_guide.value != null) State.Ready(loadedAt, _guide.value!!.size, failed) else State.Failed(why ?: "no sport in it for your channels")
                return@launch
            }
            tmp.renameTo(f)
            val g = f.useLines { read(it) }
            _guide.value = g
            loadedAt = f.lastModified()
            _state.value = State.Ready(loadedAt, g.size, failed)
        }
    }

    /** Reads what [parse] wrote. */
    internal fun read(lines: Sequence<String>): Guide {
        val list = ArrayList<Guide.Entry>()
        val alias = HashMap<String, String>()
        for (l in lines) {
            val p = l.split('\t')
            if (p[0] == "#" && p.size == 3) alias[p[1]] = p[2]
            else if (p.size == 5) list += Guide.Entry(p[0].intern(), p[1].toLongOrNull() ?: continue, p[2].toLongOrNull() ?: continue, p[3], p[4])
        }
        return Guide(list, alias)
    }

    private class Enough : SAXException("enough")

    /**
     * Goes through a guide of any size without holding it: keeps the sport on channels in [wanted] (or with a name in
     * [names]) between [from] and [to]. A guide that breaks off halfway gives what came before.
     */
    internal fun parse(
        input: InputStream, wanted: Set<String>, names: Set<String>, from: Long, to: Long, shiftMinutes: Int, most: Int, out: Writer, going: () -> Boolean = { true },
    ): Int {
        var kept = 0
        val alias = HashMap<String, String>()
        val aliased = HashSet<String>()
        val shift = shiftMinutes * 60_000L
        val handler = object : DefaultHandler() {
            private var channel: String? = null
            private var start = 0L
            private var stop = 0L
            private var inChannel: String? = null
            private var reading = false
            private var title = ""
            private var sub = ""
            private var desc = ""
            private var category = ""
            private val text = StringBuilder()
            private var seen = 0

            override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))

            override fun startElement(uri: String?, local: String?, q: String?, a: Attributes) {
                val n = q?.ifEmpty { null } ?: local.orEmpty()
                text.setLength(0)
                when (n) {
                    "channel" -> inChannel = a.getValue("id")?.trim()?.lowercase()
                    "programme" -> {
                        if (++seen % 2_000 == 0 && !going()) throw Enough()
                        channel = null
                        reading = false
                        val id = a.getValue("channel")?.trim()?.lowercase() ?: return
                        if (id !in wanted && id !in aliased) return
                        start = time(a.getValue("start")) + shift
                        stop = a.getValue("stop")?.let { time(it) + shift } ?: (start + 2 * 3_600_000L)
                        if (start <= shift || stop <= from || start >= to) return
                        channel = id
                        title = ""; sub = ""; desc = ""; category = ""
                    }
                    "title", "sub-title", "desc", "category" -> reading = channel != null
                    "display-name" -> reading = inChannel != null
                }
            }

            override fun characters(ch: CharArray, s: Int, n: Int) { if (reading && text.length < 600) text.append(ch, s, n) }

            override fun endElement(uri: String?, local: String?, q: String?) {
                when (q?.ifEmpty { null } ?: local.orEmpty()) {
                    "display-name" -> inChannel?.let { id -> SportsChannels.norm(text.toString()).let { if (it in names && it !in alias) { alias[it] = id; aliased += id; out.write("#\t$it\t$id\n") } } }
                    "channel" -> inChannel = null
                    "title" -> if (channel != null && title.isEmpty()) title = clean(text, 160)
                    "sub-title" -> if (channel != null && sub.isEmpty()) sub = clean(text, 160)
                    "desc" -> if (channel != null && desc.isEmpty()) desc = clean(text, 200)
                    "category" -> if (channel != null) category += " $text"
                    "programme" -> {
                        val c = channel
                        channel = null
                        val about = "$sub $desc".trim()
                        if (c != null && title.isNotEmpty() && Guide.sporty(title, about, category)) {
                            // "NBA Basketball" with the teams under it: the sub-title is part of the name.
                            val name = if (Guide.matchup(sub) && !Guide.matchup(title)) "$title: $sub" else title
                            out.write("$c\t$start\t$stop\t$name\t$about\n")
                            if (++kept >= most) throw Enough()
                        }
                    }
                }
                reading = false
                text.setLength(0)
            }
        }
        try {
            SAXParserFactory.newInstance().newSAXParser().parse(input, handler)
        } catch (e: Enough) {
            // all that's wanted
        } catch (e: SAXException) {
            if (kept == 0) throw e
        }
        return kept
    }

    private fun clean(s: CharSequence, most: Int) = s.toString().replace(Regex("\\s+"), " ").trim().take(most)

    /** "20261223193000 -0800"; without an offset it's UTC. 0 when it can't be read. */
    internal fun time(s: String?): Long {
        val t = s?.trim() ?: return 0L
        if (t.length < 12 || (0 until 12).any { !t[it].isDigit() }) return 0L
        fun n(a: Int, b: Int) = t.substring(a, b).toInt()
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.clear()
        c.set(n(0, 4), n(4, 6) - 1, n(6, 8), n(8, 10), n(10, 12), if (t.length >= 14 && t[12].isDigit() && t[13].isDigit()) n(12, 14) else 0)
        val z = Regex("""([+-])(\d{2}):?(\d{2})""").find(t, 12) ?: return c.timeInMillis
        val off = (z.groupValues[2].toInt() * 60 + z.groupValues[3].toInt()) * 60_000L
        return c.timeInMillis - if (z.groupValues[1] == "-") -off else off
    }

    /**
     * Asks the provider what the channels in [matches] have on at [g]'s time, for those the guide said nothing about.
     * By channel key: how sure it is this game, or -1 when it's another programme.
     */
    suspend fun ask(g: Sports.Game, matches: List<SportsChannels.Match>): Map<String, Pair<Int, String>> = coroutineScope {
        val slots = Semaphore(4)
        matches.filter { !it.sure && it.channel.epg != null }.take(12).map { m ->
            async { slots.withPermit { m.channel.key to withContext(Dispatchers.IO) { LiveTv.programmes(m.channel) } } }
        }.awaitAll().mapNotNull { (key, list) ->
            val entries = list.map { Guide.Entry("", it.startMs, it.endMs, it.title, it.about) }
            val best = entries.maxByOrNull { Guide.score(g, it) }
            val score = best?.let { Guide.score(g, it) } ?: 0
            if (score >= Guide.SURE) return@mapNotNull key to (score to best!!.title)
            val on = entries.firstOrNull { Guide.covers(it.startMs, it.endMs, g) } ?: return@mapNotNull null
            if (Guide.matchup(on.title) && Guide.sporty(on.title, on.about, "")) key to (-1 to on.title) else null
        }.toMap()
    }
}

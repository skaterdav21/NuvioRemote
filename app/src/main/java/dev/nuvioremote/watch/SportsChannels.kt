package dev.nuvioremote.watch

import java.text.Normalizer
import java.util.Locale

/**
 * Which of your channels show a game. Like Nuvio Launcher's hub: a channel named after the game ("NBA 03: Lakers vs
 * Suns") comes first, then the team's own channel, then the networks the schedule names (ESPN, ABC, Sky Sports…).
 * Built once per channel list; looking a game up is quick even with tens of thousands of channels.
 */
class SportsChannels(channels: List<LiveTv.Channel>) {
    /** [sure]: the guide says it's this game (or you picked it), not only the channel's name. */
    data class Match(val channel: LiveTv.Channel, val score: Int, val why: String, val sure: Boolean = false)

    private class Entry(val channel: LiveTv.Channel, val name: String, val group: String, val country: String?, val quality: Int)

    private val entries = channels.filterNot { banner(it.name) }.map { c ->
        Entry(c, norm(c.name), norm(c.group), country(c.name) ?: country(c.group), quality(c.name))
    }
    /** Every word in a channel's name -> the channels with it. */
    private val byWord: Map<String, IntArray>

    init {
        val m = HashMap<String, ArrayList<Int>>()
        entries.forEachIndexed { i, e -> for (w in e.name.trim().split(' ').toSet()) if (w.isNotEmpty()) m.getOrPut(w) { ArrayList(4) }.add(i) }
        byWord = m.mapValues { it.value.toIntArray() }
    }

    val size: Int get() = entries.size

    private val byKey: Map<String, Int> by lazy { HashMap<String, Int>(entries.size * 2).also { m -> entries.forEachIndexed { i, e -> m.putIfAbsent(e.channel.key, i) } } }
    /** The guide's id for a channel -> the channels with it (its HD, 4K and backup versions). */
    private var guideIds: Pair<Guide, Map<String, IntArray>>? = null

    private fun ids(guide: Guide): Map<String, IntArray> {
        guideIds?.let { if (it.first === guide) return it.second }
        val m = HashMap<String, ArrayList<Int>>()
        entries.forEachIndexed { i, e -> guide.idOf(e.channel)?.let { m.getOrPut(it) { ArrayList(2) }.add(i) } }
        return m.mapValues { it.value.toIntArray() }.also { guideIds = guide to it }
    }

    fun channel(key: String): LiveTv.Channel? = byKey[key]?.let { entries[it].channel }

    /**
     * [g]'s channels, best first: the one you picked, those whose programme is this game, then the ones named after it,
     * its teams or its networks. One whose programme is another game is left out.
     */
    fun find(g: Sports.Game, most: Int = 40, fixes: Fixes = Fixes(), guide: Guide? = null): List<Match> {
        if (g.state == Sports.State.FINAL || g.state == Sports.State.OFF) return emptyList()
        val found = HashMap<Int, Match>()
        fun add(i: Int, score: Int, why: String) {
            val old = found[i]
            if (old == null || score > old.score) found[i] = Match(entries[i].channel, score, why)
        }
        val league = g.league.words.map(::norm)
        val womens = "women" in g.league.name.lowercase(Locale.ROOT) || "wnba" in g.league.id || "nwsl" in g.league.id
        fun wrongKind(e: Entry) = !womens && WOMEN.any { it in e.name || it in e.group }

        val away = g.away; val home = g.home
        if (away != null && home != null) {
            val a = away.names.map(::norm).filter { it.length > 4 }.distinct(); val b = home.names.map(::norm).filter { it.length > 4 }.distinct()
            val ap = norm(away.place).takeIf { it.length > 5 }; val bp = norm(home.place).takeIf { it.length > 5 }
            for (i in having(a + b + listOfNotNull(ap, bp))) {
                val e = entries[i]
                if (wrongKind(e)) continue
                val aT = a.any { it in e.name }; val bT = b.any { it in e.name }
                val aP = aT || (ap != null && ap in e.name); val bP = bT || (bp != null && bp in e.name)
                val inLeague = league.any { it in e.name || it in e.group }
                when {
                    aP && bP && (aT || bT || inLeague) -> add(i, 100, "Named after this game")
                    // One team and its league, and not another game of that team.
                    (aT || bT) && inLeague && VERSUS.none { it in e.name } -> add(i, 80, "The ${if (aT) away.name else home.name} channel")
                }
            }
        } else {
            val title = norm(g.title).trim().split(' ').filter { it.length >= 4 && it !in EVENT_NOISE && league.none { l -> " $it " in l } }
            for (i in having(league)) {
                val e = entries[i]
                if (league.none { it in e.name }) continue
                if (title.any { " $it " in e.name }) add(i, 100, "Named after this event") else add(i, 60, "${g.league.name} channel")
            }
        }
        for (network in g.broadcasts) {
            val key = norm(network.replace("+", " plus "))
            if (NOT_CHANNELS.any { it in key }) continue
            val (names, not) = NETWORKS[key.trim()] ?: (listOf(key.trim().removeSuffix(" tv")) to emptyList())
            for (n in names.map(::norm).filter { it.length > 3 }) for (i in having(listOf(n))) {
                val e = entries[i]
                if (n !in e.name) continue
                val rest = e.name.replaceFirst(n, " ")
                if (not.any { " $it " in rest }) continue
                add(i, if (e.country == null || e.country == "US") 60 else 40, "On $network")
            }
        }
        if (guide != null) {
            val mine = ids(guide)
            for (p in guide.around(g)) {
                val on = mine[p.channel] ?: continue
                val s = Guide.score(g, p)
                if (s == 0) continue
                for (i in on) {
                    if (s >= Guide.SURE) { if (found[i]?.let { it.sure && it.score >= 100 + s } != true) found[i] = Match(entries[i].channel, 100 + s, p.title, sure = true) }
                    else add(i, s + 10, p.title)
                }
            }
            // Found by its name, but the guide has another game on it.
            for (i in found.keys.toList()) {
                val m = found.getValue(i)
                if (m.sure || m.score >= 100) continue
                val on = guide.idOf(m.channel)?.let { guide.during(it, g) } ?: continue
                if (Guide.matchup(on.title) && Guide.score(g, on) == 0) found.remove(i)
            }
        }
        for (key in fixes.hidden(g)) byKey[key]?.let { found.remove(it) }
        for ((key, why) in fixes.picked(g)) byKey[key]?.let { i -> found[i] = Match(entries[i].channel, 300, why, sure = true) }
        return found.entries.sortedWith(
            compareByDescending<Map.Entry<Int, Match>> { it.value.score }
                .thenByDescending { entries[it.key].quality }
                // "ESPN" before "ESPN Backup 3".
                .thenBy { entries[it.key].name.length },
        ).take(most).map { it.value }
    }

    /** [matches] with what the provider said is on ([GuideStore.ask]). */
    fun checked(matches: List<Match>, answers: Map<String, Pair<Int, String>>): List<Match> = matches.mapNotNull { m ->
        val (score, title) = answers[m.channel.key] ?: return@mapNotNull m
        if (score < 0) null else m.copy(score = 100 + score, why = title, sure = true)
    }.sortedByDescending { it.score }

    /** The channels with the first word of any of [names]. */
    private fun having(names: List<String>): Set<Int> {
        val out = HashSet<Int>()
        for (n in names) byWord[n.trim().substringBefore(' ')]?.let { for (i in it) out += i }
        return out
    }

    /** By name, for picking one yourself. */
    fun search(q: String, most: Int = 30): List<LiveTv.Channel> {
        val words = norm(q).trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return entries.asSequence().filter { e -> words.all { " $it" in e.name } }.take(most).map { it.channel }.toList()
    }

    companion object {
        private val marks = Regex("\\p{Mn}+")
        private val other = Regex("[^a-z0-9]+")

        /** Lower case, no accents, single spaces, and one at each end: so " espn " finds the word, not part of another. */
        fun norm(s: String): String =
            " " + Normalizer.normalize(s, Normalizer.Form.NFKD).replace(marks, "").lowercase(Locale.ROOT).replace(other, " ").trim() + " "

        private val prefix = Regex("""^\W*([A-Z]{2,3})\s*[:|\-\])]""")
        private val NOT_COUNTRIES = setOf("NBA", "NFL", "NHL", "MLB", "MLS", "UFC", "HD", "SD", "FHD", "UHD", "VIP", "PPV", "TV", "EPL", "WWE", "ABC", "NBC", "CBS", "FOX", "TNT", "TBS")
        fun country(s: String): String? = prefix.find(s)?.groupValues?.get(1)?.takeIf { it !in NOT_COUNTRIES }?.let { if (it == "USA") "US" else it }

        fun quality(s: String): Int {
            val n = norm(s)
            return when {
                listOf(" 4k ", " uhd ", " 2160p ").any { it in n } -> 4
                listOf(" fhd ", " 1080p ", " 1080 ").any { it in n } -> 3
                listOf(" hd ", " 720p ", " hevc ").any { it in n } -> 2
                listOf(" sd ", " 480p ").any { it in n } -> 0
                else -> 1
            }
        }

        /** "##### USA SPORTS #####": a heading in the list, not a channel. */
        private val run = Regex("""([#=*~_▬━─•■◆★|\-])\1{2,}""")
        fun banner(s: String) = run.containsMatchIn(s)

        private val WOMEN = listOf(" women ", " womens ", " women s ", " ncaaw ", " wnba ", " wbb ")
        private val VERSUS = listOf(" vs ", " v ", " at ", " versus ")
        private val EVENT_NOISE = setOf("grand", "prix", "fight", "night", "main", "card", "prelims", "race", "championship", "round")
        /** Said to carry it, but streamed in their own app: never a channel of yours. */
        private val NOT_CHANNELS = listOf(" league pass ", " espn plus ", " mlb tv ", " center ice ", " sunday ticket ", " peacock ", " prime video ", " paramount plus ", " apple tv ", " netflix ", " espn unlmtd ", " espn unlimited ")

        /** Whether a network of the schedule's is one a playlist can have. */
        fun hasChannel(network: String) = norm(network.replace("+", " plus ")).let { key -> NOT_CHANNELS.none { it in key } }

        private val local = listOf("news", "business", "deportes", "sports", "movies", "family", "kids")
        /** A network as the schedule writes it -> how channels name it, and words that make it another channel. */
        private val NETWORKS: Map<String, Pair<List<String>, List<String>>> = buildMap {
            fun net(vararg keys: String, names: List<String>, not: List<String> = emptyList()) { for (k in keys) put(k, names to not) }
            net("fox", names = listOf("fox"), not = local + listOf("soccer", "weather", "life", "nation", "fs1", "fs2", "crime", "comedy", "classics", "action", "cricket", "footy", "league"))
            net("cbs", names = listOf("cbs"), not = local + listOf("golazo", "reality", "drama", "action", "network"))
            net("nbc", "nbc peacock", names = listOf("nbc"), not = local + listOf("universo", "golf"))
            net("abc", names = listOf("abc"), not = local + listOf("me", "australia"))
            net("espn", names = listOf("espn"), not = listOf("2", "3", "4", "5", "u", "news", "deportes", "classic", "plus", "brasil", "brazil", "extra", "ppv", "event", "caribbean"))
            net("espn2", "espn 2", names = listOf("espn2", "espn 2"), not = listOf("brasil", "brazil"))
            net("espnu", names = listOf("espnu", "espn u"))
            net("espnews", names = listOf("espnews", "espn news"))
            net("fs1", names = listOf("fs1", "fox sports 1"))
            net("fs2", names = listOf("fs2", "fox sports 2"))
            net("nfl net", "nfl network", "nfln", names = listOf("nfl network", "nfl net"))
            net("nba tv", names = listOf("nba tv", "nbatv"))
            net("nhl net", "nhl network", names = listOf("nhl network", "nhl net"))
            net("mlb net", "mlb network", names = listOf("mlb network", "mlb net"))
            net("tnt", names = listOf("tnt"), not = listOf("sports", "drama", "series", "film", "comedy", "novelas"))
            net("trutv", names = listOf("trutv", "tru tv"))
            net("usa net", "usa network", names = listOf("usa network", "usa net"))
            net("cbssn", "cbs sports network", names = listOf("cbs sports network", "cbssn", "cbs sports net"))
            net("btn", "big ten network", names = listOf("big ten network", "btn", "big ten"))
            net("secn", "sec network", names = listOf("sec network", "secn"))
            net("accn", "acc network", names = listOf("acc network", "accn"))
            net("bein sports", names = listOf("bein sports", "bein"))
            net("yes", names = listOf("yes network", "yes hd"))
            net("dazn yes", names = listOf("yes network"))
            net("msg", names = listOf("msg"))
            net("mnmt", names = listOf("monumental sports", "monumental", "mnmt", "nbc sports washington"))
            net("nesn", names = listOf("nesn"))
            net("chsn", names = listOf("chsn", "chicago sports network"))
            net("sn", "sportsnet", names = listOf("sportsnet"))
            net("sn la", "spectrum sn", "spectrum sportsnet", names = listOf("spectrum sportsnet", "spectrum sports net"))
        }
    }
}

package dev.nuvioremote.party

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** What stays the same about a screen when the Wi-Fi gives it another address. */
val Party.Member.key: String get() = screenId ?: host

/** Saved sets of screens for a watch party ("Everywhere", "Living + bedroom"), one of them the default. */
object Groups {
    data class Group(val id: String, val name: String, val members: List<Party.Member>, val default: Boolean = false) {
        fun matches(keys: Set<String>) = keys.isNotEmpty() && members.map { it.key }.toSet() == keys
    }

    var all by mutableStateOf<List<Group>>(emptyList())
        private set
    val default: Group? get() = all.firstOrNull { it.default }
    private lateinit var app: Context

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        all = parse(prefs().getString("groups", null))
    }

    private fun prefs() = app.getSharedPreferences("party", Context.MODE_PRIVATE)

    fun save(name: String, members: List<Party.Member>, id: String = UUID.randomUUID().toString()) {
        val old = all.firstOrNull { it.id == id }
        val g = Group(id, name.trim().ifEmpty { suggest(members) }, members.distinctBy { it.key }, old?.default ?: false)
        store(if (old != null) all.map { if (it.id == id) g else it } else all + g)
    }

    /** One default at most; the same one again takes it off. */
    fun makeDefault(id: String) = store(all.map { it.copy(default = it.id == id && !it.default) })
    fun delete(id: String) = store(all.filter { it.id != id })

    /** "Living room + Bedroom", "Living room + 3". */
    fun suggest(members: List<Party.Member>): String {
        val names = members.map { it.name.ifBlank { it.host } }
        return if (names.size <= 2) names.joinToString(" + ") else "${names.first()} + ${names.size - 1}"
    }

    /** A screen seen at a new address: saved groups follow. */
    fun moved(m: Party.Member) {
        if (all.any { g -> g.members.any { it.key == m.key && it != m } })
            store(all.map { g -> g.copy(members = g.members.map { if (it.key == m.key) m else it }) })
    }

    private fun store(list: List<Group>) {
        all = list
        prefs().edit().putString("groups", json(list)).apply()
    }

    fun json(list: List<Group>): String = JSONArray(
        list.map { g ->
            JSONObject().put("id", g.id).put("name", g.name).put("default", g.default).put(
                "members",
                JSONArray(g.members.map { JSONObject().put("host", it.host).put("name", it.name).put("kind", it.kind.name).put("location", it.location ?: "") }),
            )
        },
    ).toString()

    fun parse(text: String?): List<Group> = runCatching {
        val a = JSONArray(text ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map { g ->
            val m = g.getJSONArray("members")
            Group(
                g.getString("id"), g.getString("name"),
                (0 until m.length()).map { m.getJSONObject(it) }.map {
                    Party.Member(it.getString("host"), it.optString("name"), Party.Kind.valueOf(it.getString("kind")), it.optString("location").takeIf { l -> l.startsWith("http") })
                },
                g.optBoolean("default"),
            )
        }
    }.getOrDefault(emptyList())
}

/** Where a party's sound is, and how it moves: kept between parties. Screens by their [key]. */
object SoundPrefs {
    /** The other rooms: 0 silent, or turned down to this percentage (boxes can only be silent). */
    var others by mutableStateOf(0)
        private set
    /** Tapping a room: the sound goes there alone, or that room is switched on or off by itself. */
    var tapMoves by mutableStateOf(true)
        private set
    /** Never silenced, wherever the sound is. */
    var always by mutableStateOf<Set<String>>(emptySet())
        private set
    /** Passed over by "next room". */
    var skipped by mutableStateOf<Set<String>>(emptySet())
        private set
    /** A party starts with sound only here; null: everywhere. */
    var start by mutableStateOf<String?>(null)
        private set
    /** A box whose TV does the sound: box key to that smart TV. */
    var via by mutableStateOf<Map<String, Party.Member>>(emptyMap())
        private set
    /** Speakers whose sound is heard later than they say, in ms (by [key]): set by ear, once per speaker or group. */
    var late by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private lateinit var app: Context

    private fun prefs() = app.getSharedPreferences("sound", Context.MODE_PRIVATE)

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val p = prefs()
        others = p.getInt("others", 0)
        tapMoves = p.getBoolean("tapMoves", true)
        always = p.getStringSet("always", emptySet()).orEmpty().toSet()
        skipped = p.getStringSet("skipped", emptySet()).orEmpty().toSet()
        start = p.getString("start", null)
        late = runCatching { JSONObject(p.getString("late", "{}")!!).let { j -> j.keys().asSequence().associateWith { j.getInt(it) } } }.getOrDefault(emptyMap())
        via = Groups.parse(p.getString("via", null)).associate { it.id to it.members.first() }
    }

    fun others(level: Int) { others = level; prefs().edit().putInt("others", level).apply(); Party.soundChanged() }
    fun tapMoves(on: Boolean) { tapMoves = on; prefs().edit().putBoolean("tapMoves", on).apply() }
    fun always(key: String, on: Boolean) {
        always = if (on) always + key else always - key
        prefs().edit().putStringSet("always", always).apply()
        Party.soundChanged()
    }
    fun skip(key: String, on: Boolean) {
        skipped = if (on) skipped + key else skipped - key
        prefs().edit().putStringSet("skipped", skipped).apply()
    }
    fun late(key: String, ms: Int) {
        late = late + (key to ms.coerceIn(-1_500, 1_500))
        prefs().edit().putString("late", JSONObject(late).toString()).apply()
        Party.lateChanged(key)
    }
    fun start(key: String?) { start = key; prefs().edit().putString("start", key).apply() }
    fun via(key: String, tv: Party.Member?) {
        via = if (tv != null) via + (key to tv) else via - key
        prefs().edit().putString("via", Groups.json(via.map { (k, m) -> Groups.Group(k, "", listOf(m)) })).apply()
        Party.soundChanged()
    }
}

/** The rules of moving sound around, apart from the screens themselves. [on]: the rooms with sound, null for all. */
object Sound {
    fun level(key: String, on: Set<String>?, always: Set<String>, others: Int): Int =
        if (on == null || key in on || key in always) 100 else others

    /** A tap on [key]: there alone (again: everywhere), or that one on or off ([moves] false). */
    fun tap(key: String, on: Set<String>?, rooms: List<String>, moves: Boolean): Set<String>? {
        if (moves) return if (on == setOf(key)) null else setOf(key)
        val now = on ?: rooms.toSet()
        val next = if (key in now) now - key else now + key
        return if (next.containsAll(rooms)) null else next
    }

    /** The next room round; from "everywhere", the first. Null when there's nowhere to go. */
    fun next(on: Set<String>?, rooms: List<String>, skipped: Set<String>): String? {
        val round = rooms.filter { it !in skipped }
        if (round.isEmpty()) return null
        val at = if (on == null) -1 else round.indexOfFirst { it in on }
        return round[(at + 1) % round.size]
    }
}

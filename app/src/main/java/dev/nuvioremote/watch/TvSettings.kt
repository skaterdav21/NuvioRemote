package dev.nuvioremote.watch

import org.json.JSONObject
import java.util.Base64

/**
 * Nuvio Prime's and Notflix Launcher's settings, read and written from the phone through its shell-only settings provider
 * (PhoneSettingsProvider in both). The TV decides which settings are shown (plain choices only, never
 * logins, keys or addresses) and checks every write again. No Android dependencies (tested in TvSettingsTest).
 */
object TvSettings {
    /** Packages with the phone settings hook. */
    val SUPPORTED = listOf("com.nuvio.tv.prime", "com.nuvio.tv.prime.test", "com.nuvio.tv.notflixlauncher", "com.nuvio.tv.notflixlauncher.test")

    /** Other Nuvio apps: their settings live inside the app where nothing outside can reach them. */
    val CLOSED = mapOf(
        "com.nuvio.tv" to "Nuvio", "com.notflix.tv" to "Notflix (DaoeZ)",
    )

    fun uri(pkg: String) = "content://$pkg.phonesettings"
    fun exportCommand(pkg: String) = "content call --uri ${uri(pkg)} --method export"
    fun applyCommand(pkg: String, patch: Map<String, Any>): String {
        val json = JSONObject().apply { patch.forEach { (k, v) -> put(k, v) } }.toString()
        val b64 = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        return "content call --uri ${uri(pkg)} --method apply --arg '$b64'"
    }

    /** Restart so every screen reads the new values (it's Home, so Home brings it straight back). */
    fun restartCommand(pkg: String) = "a=\$(settings get secure enabled_accessibility_services); am force-stop $pkg; sleep 1; " +
        // Force-stopping an app switches its accessibility service off (the launcher's Home button and button mapper).
        "case \"\$a\" in *$pkg/*) settings put secure enabled_accessibility_services \"\$a\"; settings put secure accessibility_enabled 1;; esac; " +
        "input keyevent KEYCODE_HOME; monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; true"

    enum class Type { BOOL, NUMBER, TEXT, CHOICE }

    data class Setting(val key: String, val group: String, val label: String, val type: Type, val value: Any, val options: List<Pair<Any, String>> = emptyList())

    /** Why an export failed, in words, or null when [out] is a good reply. */
    fun problem(out: String): String? = when {
        Regex("""b64=""").containsMatchIn(out) -> null
        out.contains("Could not find provider", true) || out.contains("Unknown authority", true) || out.contains("unknown provider", true) ->
            "This box's launcher is older than the phone settings feature. Update it, then try again."
        out.contains("SecurityException") -> "The TV refused: ${out.lineSequence().firstOrNull { "Exception" in it }?.trim()}"
        else -> out.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(200) ?: "No answer from the TV."
    }

    /** `Result: Bundle[{b64=…}]` to the settings, grouped and named. */
    fun parse(out: String): List<Setting> {
        val b64 = Regex("""b64=([A-Za-z0-9+/=]+)""").find(out)?.groupValues?.get(1) ?: return emptyList()
        val json = JSONObject(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
        return json.keys().asSequence().mapNotNull { k ->
            val e = json.optJSONObject(k) ?: return@mapNotNull null
            val type = when (e.optString("t")) { "b" -> Type.BOOL; "i", "l" -> Type.NUMBER; "str" -> Type.TEXT; else -> return@mapNotNull null }
            val v = e.opt("v") ?: return@mapNotNull null
            val (group, label) = name(k)
            Setting(k, group, label, type, v)
        }.sortedWith(compareBy({ groupOrder(it.group) }, { it.group }, { it.label })).toList()
    }

    private fun groupOrder(g: String) = when {
        g.startsWith("Prime") || g.startsWith("Notflix") || g.startsWith("Home") -> 0
        g.startsWith("Player") || g.startsWith("Playback") -> 1
        g.startsWith("Live TV") -> 2
        g.startsWith("Sports") -> 3
        else -> 4
    }

    /** A setting's group and label from its Setup Sync key. */
    fun name(key: String): Pair<String, String> {
        val profile = Regex("""_p(\d+)$""").find(key)?.groupValues?.get(1)?.toInt()
        val base = key.replace(Regex("""_p\d+$"""), "")
        val suffix = if (profile != null && profile > 1) " (Profile $profile)" else ""
        val launcher = "tv_setting_v1_launcher/"
        val store = "tv_setting_v1_datastore_"
        return when {
            base.startsWith(launcher) -> {
                val rest = base.removePrefix(launcher)
                val file = rest.substringBefore('/')
                val fileProfile = Regex("""_p(\d+)$""").find(file)?.groupValues?.get(1)
                val group = words(file.replace(Regex("""_p\d+$"""), "").removePrefix("launcher_")).let { g ->
                    when (g) { "Home sports" -> "Sports"; else -> g }
                } + (fileProfile?.let { " (Profile $it)" } ?: suffix)
                group to words(rest.substringAfter('/'))
            }
            base.startsWith(store) -> {
                val rest = base.removePrefix(store)
                val owner = rest.substringBefore('_')
                val feature = rest.substringAfter('_').substringBefore('.')
                val p = owner.removePrefix("p").toIntOrNull()?.takeIf { owner.startsWith("p") && it > 1 }
                (words(feature) + (p?.let { " (Profile $it)" } ?: "")) to words(rest.substringAfter('.'))
            }
            base.startsWith("tv_setting_v1_live_") -> "Live TV$suffix" to words(base.removePrefix("tv_setting_v1_live_"))
            base.startsWith("tv_setting_v1_") -> {
                val rest = base.removePrefix("tv_setting_v1_")
                words(rest.substringBefore('_')) + suffix to words(rest.substringAfter('_'))
            }
            else -> "Live TV$suffix" to words(base)
        }
    }

    private val upper = setOf("tv", "ui", "hdr", "epg", "vod", "ai", "4k", "hud", "dv", "id", "p2p", "http2", "ott")
    private val small = setOf("a", "an", "and", "as", "at", "by", "for", "in", "of", "on", "or", "the", "to", "with")

    /** "hover_trailers_enabled" → "Hover Trailers Enabled" (Title Case, like Notflix's own settings). */
    fun words(s: String): String = s.split('_', '.', '-', '/', ' ').filter { it.isNotBlank() }.mapIndexed { i, w ->
        val l = w.lowercase()
        when {
            l in upper -> l.uppercase()
            i > 0 && l in small -> l
            else -> l.replaceFirstChar { it.uppercase() }
        }
    }.joinToString(" ")
}

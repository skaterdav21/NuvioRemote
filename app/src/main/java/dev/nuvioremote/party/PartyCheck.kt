package dev.nuvioremote.party

import android.content.Context
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * "Check the TVs": walks one TV through everything a party needs, with a short test video instead of a real source,
 * and says which step fails. Connect, the sync helper, a link player, the player opening and playing a link, and the
 * player taking pause, seek and speed from the phone. Every step also goes to the party log.
 */
object PartyCheck {
    enum class Result { Ok, Warn, Fail, Running }

    data class Line(val result: Result, val text: String)


    suspend fun run(context: Context, member: Party.Member, update: (List<Line>) -> Unit) {
        val lines = mutableListOf<Line>()
        fun say(result: Result, text: String) {
            if (lines.lastOrNull()?.result == Result.Running) lines.removeAt(lines.lastIndex)
            lines += Line(result, text)
            update(lines.toList())
            if (result != Result.Running) Party.log(member.host, "check: $result $text")
        }

        val link = PartyLink(context, member.host)
        var pkg: String? = null
        try {
            say(Result.Running, "Connecting…")
            try {
                link.connect()
            } catch (e: Exception) {
                say(Result.Fail, "Can't connect: ${e.message}. Is the TV on, with USB/network debugging on?")
                return
            }
            say(Result.Ok, "Connected")

            say(Result.Running, "Starting the sync helper…")
            val precise = runCatching { link.startHelper() }.getOrDefault(false)
            if (precise) say(Result.Ok, "Sync helper running: exact sync")
            else say(Result.Warn, "No sync helper (${link.helperNote ?: "unknown"}): only play and pause")

            val installed = link.installed()
            val player = Wire.playerFor(installed, needsHeaders = false)
            if (player == null) {
                say(Result.Fail, "No link player: install Just Player from the Play Store on this TV")
                return
            }
            pkg = player.pkg
            say(Result.Ok, "Player: ${player.label}")

            say(Result.Running, "Opening a test video in ${player.label}…")
            // Served from this phone: the check tests the TV and its player, not somebody's website.
            val testUrl = try {
                TestVideoServer.get(context).urlFor(member.host)
            } catch (e: Exception) {
                say(Result.Fail, "Couldn't share the test video from this phone: ${e.message}")
                return
            }
            Party.log(member.host, "check video: $testUrl")
            link.shell("am force-stop ${player.pkg}", 10_000)
            val out = link.shell(Wire.urlCommand(player, testUrl, "Nuvio Remote test"), 20_000).trim()
            Party.log(member.host, "check am: $out")
            val bad = out.lines().firstOrNull { it.contains("Error") || it.contains("Exception") }
            if (bad != null) {
                say(Result.Fail, "The TV wouldn't open ${player.label}: ${bad.trim().take(160)}")
                return
            }

            // Up to 30 s to play.
            var r: Reading? = null
            val seen = linkedSetOf<String>()
            for (i in 0 until 30) {
                delay(1_000)
                r = link.read(player.pkg)
                r?.let { seen += if (it.session) it.play.name else "no session" }
                if (r?.play == Play.Playing && r.positionMs >= 0L) break
                if (r?.play == Play.Error) break
            }
            when {
                r == null -> {
                    say(Result.Fail, "The TV stopped answering while ${player.label} opened")
                    return
                }
                r.play == Play.Error -> {
                    say(Result.Fail, "${player.label} reported an error playing the test video from this phone")
                    return
                }
                r.play != Play.Playing -> {
                    val front = runCatching {
                        link.shell(Wire.FRONT_COMMAND, 8_000)
                    }.getOrDefault("").trim()
                    Party.log(member.host, "check front: $front")
                    say(
                        Result.Fail,
                        when {
                            front.contains(player.pkg) && !r.session ->
                                "${player.label} is open but dropped the test video (it couldn't load it from this phone: " +
                                    "same Wi-Fi? a VPN or ad blocker on the phone?)"
                            front.contains(player.pkg) ->
                                "${player.label} is open but not playing after 30 s (seen: ${seen.joinToString()})"
                            front.isEmpty() -> "${player.label} didn't play in 30 s (seen: ${seen.joinToString().ifEmpty { "nothing" }})"
                            else -> "${player.label} closed (in front now: ${front.take(80)})"
                        },
                    )
                    return
                }
            }
            say(Result.Ok, "${player.label} plays a link, the phone sees it at ${r.positionMs / 1000} s")

            // Pause, seek and speed, as the party sends them.
            link.pause(player.pkg)
            delay(1_200)
            val paused = link.read(player.pkg)
            if (paused?.play == Play.Paused) say(Result.Ok, "Pause works") else say(Result.Fail, "Pause didn't take (it's ${paused?.play})")

            if (precise) {
                link.seek(player.pkg, 60_000)
                delay(2_000)
                val sought = link.read(player.pkg)
                if (sought != null && abs(sought.positionMs - 60_000) < 3_000) say(Result.Ok, "Seek works")
                else say(Result.Warn, "Seek didn't land (at ${sought?.positionMs?.div(1000)} s, wanted 60 s): bigger gaps are fixed by pausing")

                link.play(player.pkg)
                delay(1_500)
                link.speed(player.pkg, 1.05f)
                delay(1_500)
                val fast = link.read(player.pkg)
                link.speed(player.pkg, 1f)
                if (fast != null && abs(fast.speed - 1.05f) < 0.01f) say(Result.Ok, "Speed nudging works: smooth corrections")
                else say(Result.Warn, "Speed nudging not taken (speed ${fast?.speed}): small gaps are fixed by short pauses")
            } else {
                link.play(player.pkg)
            }
            say(Result.Ok, "Ready for a party")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say(Result.Fail, "Stopped: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            // Close the test video even if the sheet was closed mid-check.
            withContext(NonCancellable) { pkg?.let { p -> runCatching { link.shell("am force-stop $p", 8_000) } } }
            link.close()
        }
    }
}

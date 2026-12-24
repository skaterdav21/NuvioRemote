package dev.nuvioremote

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.party.Party
import dev.nuvioremote.watch.SendToSheet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Playing on several screens in a house full of them, with real touches: the list scrolls and the button is in reach. */
@RunWith(AndroidJUnit4::class)
class SendToSeveralTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private val tvs = (1..14).map { Party.Member("10.0.0.$it", "Screen number $it") }
    @Volatile private var sent: List<Party.Member>? = null

    private fun shell(cmd: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }
    private val prefs get() = context.getSharedPreferences("cast", Context.MODE_PRIVATE)

    @Before
    fun phone() {
        shell("wm size 1080x2340"); shell("wm density 450")
        prefs.edit().clear().putBoolean("several", true).commit()
        Thread.sleep(2_000)
    }

    @After
    fun tidy() {
        shell("wm size reset"); shell("wm density reset")
        prefs.edit().clear().commit()
    }

    private fun <T> main(f: () -> T): T { var r: Result<T>? = null; inst.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }

    /** The middle of what shows [text] on screen, or null when it isn't in sight. */
    private fun spot(text: String): Pair<Int, Int>? = main {
        val found = ArrayList<SemanticsNode>()
        fun walk(v: View) {
            if (v is RootForTest) found += v.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).filter { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        for (v in WindowInspector.getGlobalWindowViews()) walk(v)
        found.firstOrNull { it.boundsInRoot.height > it.size.height * 0.9f }?.let { n -> n.positionOnScreen.let { (it.x + n.size.width / 2).toInt() to (it.y + n.size.height / 2).toInt() } }
    }

    private fun tap(text: String) {
        for (i in 0 until 40) {
            spot(text)?.let { (x, y) -> assertTrue("$text at $y", y in 1..2339); shell("input tap $x $y"); Thread.sleep(700); return }
            Thread.sleep(250)
        }
        throw AssertionError("$text isn't in sight")
    }

    @Test
    fun theListScrollsAndTheButtonStarts() {
        TestHostActivity.content = {
            val scope = rememberCoroutineScope()
            val remote = remember { Remote(context, scope) }
            SendToSheet(remote, "A video", "A channel", "A note.", {}, onHere = {}, onGroup = { l, _ -> sent = l }, stepNote = "On: every screen plays the same second.", screens = tvs) {}
        }
        context.startActivity(Intent(context, TestHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(3_000)
        tap("Screen number 1")
        tap("Play on Screen number 1".let { t -> if (spot(t) != null) "Screen number 2" else throw AssertionError("no button for one") })
        // A finger up the list, until the last one is there.
        for (i in 0 until 12) { if (spot("Screen number 14") != null) break; shell("input swipe 540 1500 540 900 300"); Thread.sleep(700) }
        tap("Screen number 14")
        tap("Play on 3 screens")
        assertEquals(listOf("10.0.0.1", "10.0.0.2", "10.0.0.14"), sent?.map { it.host })
    }
}

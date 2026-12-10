package dev.nuvioremote

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.controls.Control
import android.service.controls.ControlsProviderService
import android.service.controls.DeviceTypes
import android.service.controls.actions.BooleanAction
import android.service.controls.actions.ControlAction
import android.service.controls.templates.ControlButton
import android.service.controls.templates.StatelessTemplate
import android.service.controls.templates.ToggleTemplate
import androidx.annotation.RequiresApi
import dev.nuvioremote.party.Power
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.Flow
import java.util.function.Consumer

/**
 * Your TV boxes in Android's device controls (Samsung's "Device control" button in the quick panel): per box, power
 * (on wakes it, off pauses and puts it to sleep) and play/pause. Long-press opens the quick panel.
 */
@RequiresApi(Build.VERSION_CODES.R)
class TvControls : ControlsProviderService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun boxes(): List<Pair<String, String>> = known(this)

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this, 40, Intent(this, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun controls(stateful: Boolean): List<Control> = boxes().flatMap { (host, name) ->
        val label = name.ifBlank { host }
        if (!stateful) {
            listOf(
                Control.StatelessBuilder("power:$host", open()).setTitle(label).setSubtitle("Power").setDeviceType(DeviceTypes.TYPE_TV).build(),
                Control.StatelessBuilder("play:$host", open()).setTitle(label).setSubtitle("Play / pause").setDeviceType(DeviceTypes.TYPE_TV).build(),
            )
        } else {
            val on = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("on.$host", true)
            listOf(
                Control.StatefulBuilder("power:$host", open()).setTitle(label).setSubtitle("Power").setDeviceType(DeviceTypes.TYPE_TV)
                    .setStatus(Control.STATUS_OK).setStatusText(if (on) "On" else "Off")
                    .setControlTemplate(ToggleTemplate("power", ControlButton(on, if (on) "On" else "Off"))).build(),
                Control.StatefulBuilder("play:$host", open()).setTitle(label).setSubtitle("Play / pause").setDeviceType(DeviceTypes.TYPE_TV)
                    .setStatus(Control.STATUS_OK).setControlTemplate(StatelessTemplate("play")).build(),
            )
        }
    }

    override fun createPublisherForAllAvailable(): Flow.Publisher<Control> = publisher { controls(stateful = false) }

    override fun createPublisherFor(controlIds: MutableList<String>): Flow.Publisher<Control> =
        publisher { controls(stateful = true).filter { it.controlId in controlIds } }

    override fun performControlAction(controlId: String, action: ControlAction, consumer: Consumer<Int>) {
        consumer.accept(ControlAction.RESPONSE_OK)
        val host = controlId.substringAfter(':')
        when {
            controlId.startsWith("power:") -> {
                val on = (action as? BooleanAction)?.newState ?: true
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("on.$host", on).apply()
                scope.launch {
                    Power.init(this@TvControls)
                    if (on) Power.wakeBox(host)
                    else {
                        TvKeys.press(this@TvControls, host, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
                        kotlinx.coroutines.delay(1_500)
                        Power.sleepBox(host)
                    }
                }
            }
            controlId.startsWith("play:") -> TvKeys.press(this, host, TvKeys.PLAY_PAUSE)
        }
    }

    /** A publisher that sends [make]'s controls once, then completes (the system asks again when it needs). */
    private fun publisher(make: () -> List<Control>) = Flow.Publisher<Control> { sub ->
        var done = false
        sub.onSubscribe(object : Flow.Subscription {
            override fun request(n: Long) {
                if (done) return
                done = true
                runCatching { make() }.getOrDefault(emptyList()).forEach(sub::onNext)
                sub.onComplete()
            }

            override fun cancel() {
                done = true
            }
        })
    }

    companion object {
        private const val PREFS = "controls"

        /** The boxes that let this phone in, kept for the controls (which run without the app open). */
        fun remember(context: Context, boxes: List<Pair<String, String>>) {
            if (boxes.isEmpty()) return
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val old = known(context).toMap()
            val all = old + boxes.toMap()
            p.edit().putStringSet("boxes", all.map { (h, n) -> "$h|$n" }.toSet()).apply()
        }

        fun known(context: Context): List<Pair<String, String>> =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("boxes", emptySet()).orEmpty()
                .map { it.substringBefore('|') to it.substringAfter('|', "") }.sortedBy { it.second.lowercase() }
    }
}

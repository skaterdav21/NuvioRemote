package dev.nuvioremote

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nuvioremote.sync.Sync
import kotlinx.coroutines.delay

/**
 * Where the video is, as a line to drag: while dragging, it shows the time you'd land on and how far that is; letting
 * go (or tapping a spot) skips there with [onSeek]. Before the length is known there's nothing to drag: just the time.
 */
@Composable
fun ScrubBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    note: String? = null,
) {
    val haptics = LocalHapticFeedback.current
    var drag by remember { mutableStateOf<Float?>(null) }
    val known = durationMs > 0L
    val target = drag?.let { Sync.atFraction(it, durationMs) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (known) {
            Slider(
                value = drag ?: Sync.fractionOf(positionMs, durationMs),
                onValueChange = { v ->
                    if (drag == null) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                    drag = v
                },
                onValueChangeFinished = {
                    drag?.let {
                        onSeek(Sync.atFraction(it, durationMs))
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                    drag = null
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Sync.time(target ?: positionMs),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (target != null) FontWeight.Bold else FontWeight.Medium,
                color = if (target != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            when {
                target != null -> Text(
                    "Skip to ${Sync.time(target)} · ${Sync.jump(target - positionMs)}",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                )
                note != null -> Text(note, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                !known -> Text("Length not known yet", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))
            if (known) {
                Text(Sync.time(durationMs), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The clock (SystemClock.elapsedRealtime), ticking while [running], so a time line moves between updates. */
@Composable
fun rememberNow(running: Boolean): Long {
    val now by produceState(SystemClock.elapsedRealtime(), running) {
        value = SystemClock.elapsedRealtime()
        while (running) {
            delay(250)
            value = SystemClock.elapsedRealtime()
        }
    }
    return now
}

package dev.nuvioremote

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Notflix Launcher's theme colours, the same six, so the phone matches the TV. */
enum class Accent(val label: String, val argb: Long) {
    RED("Red", 0xFFE50914),
    BLUE("Blue", 0xFF2D7FF9),
    GREEN("Green", 0xFF1DB954),
    PURPLE("Purple", 0xFF8B5CF6),
    ORANGE("Orange", 0xFFF5761A),
    PINK("Pink", 0xFFE5197F);

    val color: Color get() = Color(argb)
}

/** Notflix: the launcher's near-black, its accent and type. Glow: the remote's original blue-violet-rose. */
enum class Style(val label: String) { NOTFLIX("Notflix"), GLOW("Glow") }

/**
 * The app's look, as Compose state (a change re-themes everything at once): Notflix Launcher's style by default,
 * in its red, with its other theme colours to pick.
 */
object Look {
    private const val PREFS = "look"
    var style by mutableStateOf(Style.NOTFLIX)
        private set
    var accent by mutableStateOf(Accent.RED)
        private set

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        style = Style.entries.firstOrNull { it.name == p.getString("style", null) } ?: Style.NOTFLIX
        accent = Accent.entries.firstOrNull { it.name == p.getString("accent", null) } ?: Accent.RED
    }

    fun set(context: Context, style: Style = this.style, accent: Accent = this.accent) {
        this.style = style
        this.accent = accent
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("style", style.name).putString("accent", accent.name).apply()
        // The widget and notification draw their own colours: tell them.
        RemoteWidget.restyle(context)
    }

    val notflix: Boolean get() = style == Style.NOTFLIX

    /** Poster and hero corners: Netflix-tight in Notflix, soft in Glow. */
    val posterCorner get() = if (notflix) 6.dp else 18.dp
    val heroCorner get() = if (notflix) 10.dp else 24.dp

    /** Section headers: Bebas Neue, wide-spaced and larger in Notflix. */
    val headerStyle: androidx.compose.ui.text.TextStyle
        @Composable get() = if (notflix) MaterialTheme.typography.titleLarge.copy(
            fontFamily = Bebas, fontSize = 26.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Normal,
        ) else MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)

    /** The main colour: the accent in Notflix, violet in Glow. */
    val primary: Color get() = if (notflix) accent.color else Color(0xFF9B6BFF)
    val primaryArgb: Int get() = primary.toArgb()

    // Notflix Launcher's surfaces: neutral for red, a faint tint of the accent otherwise.
    private fun tint(base: Color) = if (accent == Accent.RED) base else lerp(base, accent.color, 0.08f)
    val background: Color get() = if (notflix) tint(Color(0xFF0B0B0D)) else Color(0xFF09090F)
    val surface: Color get() = tint(Color(0xFF18181D))
    val surfaceVariant: Color get() = tint(Color(0xFF24242D))

    /** The moving accent: a loop of the accent's shades (Notflix) or blue, violet, rose (Glow). */
    val glowColors: List<Color>
        get() = if (notflix) {
            val a = accent.color
            listOf(a, lerp(a, Color.Black, 0.14f), lerp(a, Color.White, 0.14f), a)
        } else listOf(Color(0xFF5B8CFF), Color(0xFF9B6BFF), Color(0xFFFF6FAE), Color(0xFF5B8CFF))

    /** Small accent-coloured words ("UP NEXT") on dark cards and pictures: light enough to read. */
    val label: Color get() = lerp(primary, Color.White, 0.4f)

    val brush: Brush get() = Brush.linearGradient(glowColors.take(3))

    /** Notflix's body face (Inter), at each weight the app uses. */
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    val Inter = FontFamily(
        listOf(400, 500, 600, 700, 800, 900).map { w ->
            Font(R.font.inter_variable, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
        },
    )

    /** Notflix's display face (Bebas Neue): the wordmark and big titles. */
    val Bebas = FontFamily(Font(R.font.bebas_neue))
}

/** Style and theme colour, as in Notflix Launcher's Appearance settings. */
@Composable
fun LookPicker(context: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Appearance", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in Style.entries) {
                val on = Look.style == s
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { Look.set(context, style = s) }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        s.label, style = MaterialTheme.typography.titleSmall,
                        color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (Look.notflix) {
            Text("Theme color", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (a in Accent.entries) {
                    val on = Look.accent == a
                    Box(
                        Modifier.size(42.dp).clip(CircleShape).background(a.color)
                            .border(if (on) 3.dp else 0.dp, if (on) Color.White else Color.Transparent, CircleShape)
                            .clickable { Look.set(context, accent = a) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) Icon(Icons.Rounded.Check, a.label, Modifier.size(20.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}

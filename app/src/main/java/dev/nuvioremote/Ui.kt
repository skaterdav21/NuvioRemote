package dev.nuvioremote

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

// MARK: Theme

/** The accent's shades (see [Look]), repeated so a moving gradient loops seamlessly. */
val GlowColors: List<Color> get() = Look.glowColors
val GlowBrush: Brush get() = Look.brush
val Ink: Color get() = Look.background

/** Always dark, like a cinema: posters and backdrops look their best on near-black. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    if (Look.notflix) return NotflixTheme(content)
    val colors = darkColorScheme(
        primary = Color(0xFFB9A2FF),
        onPrimary = Color(0xFF1C0F3D),
        primaryContainer = Color(0xFF35266A),
        onPrimaryContainer = Color(0xFFEADDFF),
        secondary = Color(0xFF9CC1FF),
        secondaryContainer = Color(0xFF35266A),       // what's picked, as primaryContainer: chips look the same everywhere
        onSecondaryContainer = Color(0xFFEADDFF),
        tertiary = Color(0xFFFF9CC6),
        background = Ink,
        onBackground = Color(0xFFECEAF4),
        surface = Ink,
        onSurface = Color(0xFFECEAF4),
        onSurfaceVariant = Color(0xFFA9A6BA),
        surfaceContainerLowest = Color(0xFF050509),
        surfaceContainerLow = Color(0xFF101018),
        surfaceContainer = Color(0xFF15151F),
        surfaceContainerHigh = Color(0xFF1C1C28),
        surfaceContainerHighest = Color(0xFF252534),
        outline = Color(0xFF4A4860),
        outlineVariant = Color(0xFF2D2C3D),
        error = Color(0xFFFF8A8A),
        errorContainer = Color(0xFF4A1C24),
        onErrorContainer = Color(0xFFFFDADA),
    )
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
}

/**
 * Notflix Launcher's look: near-black (#0B0B0D), its cards (#18181D), off-white text, the chosen theme colour, and
 * Inter throughout with Bebas Neue for display text.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NotflixTheme(content: @Composable () -> Unit) {
    val a = Look.accent.color
    val bg = Look.background
    val surface = Look.surface
    val variant = Look.surfaceVariant
    val text = Color(0xFFF4F4F5)
    val colors = darkColorScheme(
        primary = androidx.compose.ui.graphics.lerp(a, Color.White, 0.12f),
        onPrimary = Color.White,
        primaryContainer = androidx.compose.ui.graphics.lerp(surface, a, 0.42f),
        onPrimaryContainer = Color.White,
        secondary = Color(0xFFC4C4CC),
        onSecondary = Color(0xFF0B0B0D),
        secondaryContainer = androidx.compose.ui.graphics.lerp(surface, a, 0.42f),      // what's picked, as primaryContainer
        onSecondaryContainer = Color.White,
        tertiary = androidx.compose.ui.graphics.lerp(a, Color.White, 0.35f),
        background = bg,
        onBackground = text,
        surface = bg,
        onSurface = text,
        surfaceVariant = variant,
        onSurfaceVariant = Color(0xFFC4C4CC),
        surfaceContainerLowest = androidx.compose.ui.graphics.lerp(bg, Color.Black, 0.4f),
        surfaceContainerLow = androidx.compose.ui.graphics.lerp(bg, surface, 0.45f),
        surfaceContainer = surface,
        surfaceContainerHigh = androidx.compose.ui.graphics.lerp(surface, variant, 0.5f),
        surfaceContainerHighest = variant,
        inverseSurface = text,
        inverseOnSurface = bg,
        outline = Color(0xFF5A5A66),
        outlineVariant = Color(0xFF2E2E36),
        error = Color(0xFFFF6B6B),
        errorContainer = Color(0xFF4A1418),
        onErrorContainer = Color(0xFFFFDADA),
    )
    val base = androidx.compose.material3.Typography()
    val inter = Look.Inter
    fun androidx.compose.ui.text.TextStyle.i() = copy(fontFamily = inter)
    val type = androidx.compose.material3.Typography(
        displayLarge = base.displayLarge.copy(fontFamily = Look.Bebas),
        displayMedium = base.displayMedium.copy(fontFamily = Look.Bebas),
        displaySmall = base.displaySmall.copy(fontFamily = Look.Bebas),
        headlineLarge = base.headlineLarge.i(), headlineMedium = base.headlineMedium.i(), headlineSmall = base.headlineSmall.i(),
        titleLarge = base.titleLarge.i(), titleMedium = base.titleMedium.i(), titleSmall = base.titleSmall.i(),
        bodyLarge = base.bodyLarge.i(), bodyMedium = base.bodyMedium.i(), bodySmall = base.bodySmall.i(),
        labelLarge = base.labelLarge.i(), labelMedium = base.labelMedium.i(), labelSmall = base.labelSmall.i(),
    )
    MaterialExpressiveTheme(colorScheme = colors, typography = type, motionScheme = MotionScheme.expressive(), content = content)
}

// MARK: Glow

/**
 * A color-shifting gradient edge around a rounded shape. Calm while idle; brighter, thicker and faster while
 * [active]. The animation is read in the draw phase only.
 */
@Composable
fun Modifier.glowBorder(radius: Dp, active: Boolean, idleAlpha: Float = 0.55f): Modifier {
    val transition = rememberInfiniteTransition(label = "glow")
    val shift = transition.animateFloat(
        0f, 1f, infiniteRepeatable(tween(if (active) 1600 else 7000, easing = LinearEasing)), label = "glowShift",
    )
    val width by animateDpAsState(if (active) 2.5.dp else 1.2.dp, label = "glowWidth")
    val alpha by animateFloatAsState(if (active) 1f else idleAlpha, label = "glowAlpha")
    return drawWithContent {
        drawContent()
        val w = width.toPx()
        val travel = size.width + size.height
        val off = shift.value * travel
        drawRoundRect(
            brush = Brush.linearGradient(GlowColors, Offset(off, 0f), Offset(off + travel / 2f, size.height), TileMode.Mirror),
            topLeft = Offset(w / 2, w / 2),
            size = Size(size.width - w, size.height - w),
            cornerRadius = CornerRadius(radius.toPx() - w / 2),
            style = Stroke(w),
            alpha = alpha,
        )
    }
}

/** The moving accent gradient as a fill (buttons): slow at rest, quick while [busy]. */
@Composable
fun Modifier.glowFill(busy: Boolean): Modifier {
    val transition = rememberInfiniteTransition(label = "fill")
    val shift = transition.animateFloat(
        0f, 2f, infiniteRepeatable(tween(if (busy) 2800 else 12000, easing = LinearEasing)), label = "fillShift",
    )
    return drawWithContent {
        val travel = size.width * 1.5f
        val off = shift.value * travel
        drawRect(Brush.linearGradient(GlowColors, Offset(off, 0f), Offset(off + travel, size.height), TileMode.Mirror))
        drawContent()
    }
}

/** The big action: a pill filled with the moving gradient. Shows a loading shape while [busy]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GlowButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    icon: ImageVector = Icons.Rounded.PlayArrow,
) {
    Box(
        modifier
            .heightIn(min = 60.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .glowFill(busy)
            .clickable(enabled = enabled && !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) LoadingIndicator(Modifier.size(28.dp), color = Color.White)
            else Icon(icon, null, Modifier.size(28.dp), tint = Color.White)
            Spacer(Modifier.width(10.dp))
            Text(
                label, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A label for a small fixed space (tabs, remote keys): one line, its letters made smaller when it wouldn't fit. */
@Composable
fun FitText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    color: Color = androidx.compose.material3.LocalContentColor.current,
) {
    androidx.compose.foundation.text.BasicText(
        text, modifier,
        style = style.merge(color = color, fontWeight = fontWeight, textAlign = TextAlign.Center),
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
            minFontSize = 7.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp,
        ),
    )
}

/** A small round gradient play button (on cards). */
@Composable
fun PlayDot(onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    Box(
        modifier.size(size).clip(CircleShape).background(GlowBrush).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.PlayArrow, "Play on TV", Modifier.size(size * 0.6f), tint = Color.White)
    }
}

// MARK: Posters

/** A poster, its name and year. Before the art loads (or without art), the name sits on a dark tile. */
@Composable
fun PosterCard(item: Meta.Item, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(Look.posterCorner)).clickable(onClick = onClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(Look.posterCorner))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                item.name, Modifier.padding(6.dp), textAlign = TextAlign.Center,
                // The tile doesn't grow with the phone's text size, so neither does this.
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.toSp() }, letterSpacing = 0.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
            if (item.poster != null) {
                AsyncImage(item.poster, item.name, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
            item.rating?.let {
                Surface(
                    shape = CircleShape, color = Color.Black.copy(alpha = 0.6f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                ) {
                    Text(
                        "★ $it", Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall, color = Color.White,
                    )
                }
            }
        }
        Text(
            item.name, Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        FitText(
            listOfNotNull(if (item.series) "Show" else "Movie", item.year).joinToString(" · "),
            MaterialTheme.typography.labelMedium, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A gently pulsing placeholder while a row loads. */
@Composable
fun Skeleton(modifier: Modifier, radius: Dp = 18.dp) {
    val t = rememberInfiniteTransition(label = "skeleton")
    val a by t.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
    Box(modifier.clip(RoundedCornerShape(radius)).alpha(a).background(MaterialTheme.colorScheme.surfaceContainerHighest))
}

@Composable
fun RowHeader(text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Look.headerStyle, modifier = Modifier.weight(1f))
        action()
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, accent: Boolean = false) {
    Surface(
        shape = CircleShape,
        color = if (accent) MaterialTheme.colorScheme.primaryContainer else Color.White.copy(alpha = 0.1f),
        modifier = modifier,
    ) {
        Text(
            text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
            color = if (accent) MaterialTheme.colorScheme.onPrimaryContainer else Color.White.copy(alpha = 0.9f),
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
    }
}

// MARK: TV

/** A TV: its name and address; the selected one gets the expressive cookie badge and the primary container. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TvCard(tv: TvFinder.Tv, selected: Boolean, onClick: () -> Unit) {
    val container by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "tv",
    )
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(if (selected) MaterialShapes.Cookie9Sided.toShape() else MaterialShapes.Circle.toShape())
                    .background(if (selected) GlowBrush else Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.surfaceContainerHighest))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.Tv, null, Modifier.size(26.dp),
                    tint = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(tv.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (selected) "Your TV" else if (tv.ready) "Ready" else "Needs USB debugging: tap for how",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) Icon(Icons.Rounded.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Season or episode: − number +. For a series Cinemeta has no episode list for. */
@Composable
fun Stepper(label: String, value: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { if (value > 1) onChange(value - 1) }, enabled = value > 1) {
                    Text("−", style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    "$value", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                    maxLines = 1, softWrap = false,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                FilledTonalIconButton(onClick = { onChange(value + 1) }) {
                    Text("+", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

// MARK: Sending

/** What the last "play" is doing: shown in the floating card at the bottom. */
sealed interface Send {
    val what: String
    data class Busy(override val what: String, val tv: String, val started: Long = System.currentTimeMillis()) : Send
    data class Done(override val what: String, val tv: String) : Send
    data class Failed(override val what: String, val message: String, val retry: () -> Unit) : Send
}

/** The floating status card: connecting (with seconds), playing, or what went wrong with Retry. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SendCard(send: Send, seconds: Int, onDismiss: () -> Unit, onRemote: () -> Unit, modifier: Modifier = Modifier) {
    val failed = send is Send.Failed
    Surface(
        shape = RoundedCornerShape(32.dp),
        color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        shadowElevation = 12.dp,
        modifier = modifier.fillMaxWidth().glowBorder(32.dp, active = send is Send.Busy, idleAlpha = if (failed) 0f else 0.7f),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            when (send) {
                is Send.Busy -> LoadingIndicator(Modifier.size(40.dp))
                is Send.Done -> Box(Modifier.size(40.dp).clip(CircleShape).background(GlowBrush), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Check, null, tint = Color.White)
                }
                is Send.Failed -> Icon(Icons.Rounded.Warning, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when (send) {
                        is Send.Busy -> "Sending to ${send.tv} · ${seconds}s"
                        is Send.Done -> "Playing on ${send.tv}"
                        is Send.Failed -> send.message
                    },
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 8, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (send is Send.Busy && seconds >= 5) "First time? Accept “Allow USB debugging?” on the TV." else send.what,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (send is Send.Failed) TextButton(onClick = send.retry) { Text("Retry", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer) }
            if (send is Send.Done) TextButton(onClick = onRemote) { Text("Remote", fontWeight = FontWeight.Bold) }
            if (send !is Send.Busy) IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Dismiss") }
        }
    }
}

/** A thin spacer used at list ends so the floating card never covers the last row. */
@Composable
fun BottomRoom() = Spacer(Modifier.height(140.dp))

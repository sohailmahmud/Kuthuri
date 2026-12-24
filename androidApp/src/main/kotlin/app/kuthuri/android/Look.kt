package app.kuthuri.android

import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// The same look as the iOS app has in Look.swift, drawn with Compose.

val Brand = Color(0xFF1B6B5D)
val Door = Color(0xFF1F4B45)
val Deep = Color(0xFF143832)
val Cream = Color(0xFFF3E3B8)
val Orange = Color(0xFFC45A0B)
val Yellow = Color(0xFFFFCC00)
val Blue = Color(0xFF3767D6)
val Plum = Color(0xFF8A3A6B)
val Gray = Color(0xFF6C6C74)

/** `background` is behind groups, `surface` is a group, `surfaceContainerHigh` a quiet button or field in one. */
private val light = lightColorScheme(
    primary = Brand, onPrimary = Color.White, primaryContainer = Color(0xFFD3E4E0), onPrimaryContainer = Brand,
    background = Color(0xFFF2F2F7), onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black, onSurfaceVariant = Color(0xFF66666C),
    surfaceContainer = Color.White, surfaceContainerLow = Color.White, surfaceContainerHigh = Color(0xFFE6E6EB),
    outline = Color(0xFFB9B9BF), outlineVariant = Color(0xFFDFDFE2), error = Color(0xFFC9261A), onError = Color.White,
)

private val dark = darkColorScheme(
    primary = Color(0xFF62CDB6), onPrimary = Color(0xFF04211C), primaryContainer = Color(0xFF1D3B35), onPrimaryContainer = Color(0xFF62CDB6),
    background = Color.Black, onBackground = Color.White,
    surface = Color(0xFF1C1C1E), onSurface = Color.White, onSurfaceVariant = Color(0xFFA0A0A8),
    surfaceContainer = Color(0xFF1C1C1E), surfaceContainerLow = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF3A3A3E),
    outline = Color(0xFF5A5A60), outlineVariant = Color(0xFF3A3A3D), error = Color(0xFFFF6A5E), onError = Color.Black,
)

private val type = Typography().run {
    fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)
    copy(
        headlineLarge = style(34, 41, FontWeight.Bold), headlineMedium = style(28, 34, FontWeight.Bold), headlineSmall = style(20, 25, FontWeight.Bold),
        titleLarge = style(20, 25, FontWeight.SemiBold), titleMedium = style(17, 22, FontWeight.SemiBold), titleSmall = style(15, 20, FontWeight.SemiBold),
        bodyLarge = style(17, 23), bodyMedium = style(15, 20), bodySmall = style(13, 18),
        labelLarge = style(17, 22), labelMedium = style(12, 15, FontWeight.Medium), labelSmall = style(11, 13, FontWeight.SemiBold),
    )
}

val isDark @Composable get() = MaterialTheme.colorScheme.onSurface == Color.White

@Composable
fun KuthuriTheme(isDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(if (isDark) dark else light, typography = type) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
}

/** In the dark, what lies on top is lighter. */
@Composable
fun RaisedTheme(content: @Composable () -> Unit) {
    val now = MaterialTheme.colorScheme
    val raised = if (!isDark) now else {
        now.copy(background = now.surface, surface = Color(0xFF2C2C2E), surfaceContainer = Color(0xFF2C2C2E), surfaceContainerHigh = Color(0xFF48484C), outlineVariant = Color(0xFF46464A))
    }
    MaterialTheme(raised, content = content)
}

/** For screens that are dark whatever the theme is, so that the clock stays readable. */
@Composable
fun LightClock() {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, view)
        val before = bars.isAppearanceLightStatusBars to bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = before.first
            bars.isAppearanceLightNavigationBars = before.second
        }
    }
}

@Composable
fun Symbol(@DrawableRes icon: Int, modifier: Modifier = Modifier, label: String? = null, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), label, modifier.size(24.dp), tint)

enum class ButtonKind { MAIN, QUIET, ON_DOOR }

/** The one action that matters most on a screen, or one less important beside it. */
@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.MAIN, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (back, front) = when (kind) {
        ButtonKind.MAIN -> colors.primary to colors.onPrimary
        ButtonKind.QUIET -> Color.Transparent to colors.primary
        ButtonKind.ON_DOOR -> Cream to Deep
    }
    Box(
        modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = 50.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(back)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        Alignment.Center,
    ) {
        Text(text, color = front, textAlign = TextAlign.Center, fontWeight = if (kind == ButtonKind.QUIET) FontWeight.Medium else FontWeight.SemiBold)
    }
}

/** Text that does something. */
@Composable
fun Link(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick).defaultMinSize(minHeight = 44.dp).padding(horizontal = 8.dp),
    Alignment.Center,
) { Text(text, color = color, modifier = Modifier.alpha(if (enabled) 1f else 0.4f)) }

@Composable
fun Note(text: String, modifier: Modifier = Modifier, isProblem: Boolean = false, maxLines: Int = Int.MAX_VALUE) = Text(
    text, modifier, if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
)

/** A large heading above a group, with a button beside it. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) = Row(
    modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 26.dp, bottom = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
    action()
}

private val groupShape = RoundedCornerShape(26.dp)

/** Lines on a rounded card, with hairlines between them. */
@Composable
fun Group(
    modifier: Modifier = Modifier,
    title: String? = null,
    note: String? = null,
    /** Where hairlines begin: below the text, not below its symbol. */
    inset: Int = 16,
    content: @Composable () -> Unit,
) = Column(modifier.fillMaxWidth()) {
    if (title != null) {
        Text(
            title, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
            MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall,
        )
    }
    val hairline = MaterialTheme.colorScheme.outlineVariant
    val edges = remember { mutableListOf<Int>() }
    Layout(
        content,
        Modifier.fillMaxWidth().clip(groupShape).background(MaterialTheme.colorScheme.surface).drawWithContent {
            drawContent()
            edges.forEach { hairlineAt(it.toFloat(), inset.dp.toPx(), hairline) }
        },
    ) { lines, constraints ->
        val placed = lines.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }.filter { it.height > 0 }
        layout(constraints.maxWidth, placed.sumOf { it.height }) {
            edges.clear()
            var y = 0
            for (line in placed) {
                if (y > 0) edges += y
                line.placeRelative(0, y)
                y += line.height
            }
        }
    }
    if (note != null) Footnote(note)
}

@Composable
fun Footnote(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
)

private fun DrawScope.hairlineAt(y: Float, inset: Float, color: Color) {
    val (from, to) = if (layoutDirection == LayoutDirection.Ltr) inset to size.width - 16.dp.toPx() else 16.dp.toPx() to size.width - inset
    drawLine(color, Offset(from, y), Offset(to, y), 1f)
}

/** The same card for lines that are loaded as they come into sight. */
@Composable
fun Modifier.partOfGroup(index: Int, count: Int, inset: Int = 72): Modifier {
    val hairline = MaterialTheme.colorScheme.outlineVariant
    val top = if (index == 0) 26.dp else 0.dp
    val bottom = if (index == count - 1) 26.dp else 0.dp
    return clip(RoundedCornerShape(top, top, bottom, bottom)).background(MaterialTheme.colorScheme.surface).drawWithContent {
        drawContent()
        if (index > 0) hairlineAt(0f, inset.dp.toPx(), hairline)
    }
}

/** One line of a group. */
@Composable
fun Line(
    title: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    /** A white symbol on a square of this color, as in settings. Otherwise the symbol has the app's color. */
    square: Color? = null,
    note: String? = null,
    isProblem: Boolean = false,
    value: String? = null,
    opens: Boolean = false,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) = Row(
    modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(enabled, role = Role.Button, onClick = onClick))
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 9.dp).alpha(if (enabled) 1f else 0.4f),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    if (icon != null) {
        Box(Modifier.size(30.dp).then(if (square == null) Modifier else Modifier.clip(RoundedCornerShape(8.dp)).background(square)), Alignment.Center) {
            Symbol(icon, if (square == null) Modifier else Modifier.padding(3.dp), tint = if (square == null) MaterialTheme.colorScheme.primary else Color.White)
        }
    }
    Column(Modifier.weight(1f)) {
        Text(title, color = color)
        if (note != null) Note(note, isProblem = isProblem)
    }
    // Long values wrap beside their names, and never push them out.
    if (value != null) Text(value, Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    trailing()
    if (opens) Chevron()
}

@Composable
fun Chevron() = Symbol(R.drawable.i_chev, Modifier.padding(4.dp), tint = MaterialTheme.colorScheme.outline)

/** A line that does something here, rather than opening something. */
@Composable
fun ActionLine(title: String, @DrawableRes icon: Int? = null, isDangerous: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    Line(title, icon = icon, color = if (isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, enabled = enabled, onClick = onClick)

@Composable
fun Toggle(label: String, isOn: Boolean, @DrawableRes icon: Int? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Line(
    label, Modifier.toggleable(isOn, enabled = enabled, role = Role.Switch, onValueChange = onChange), icon,
) {
    val position by animateFloatAsState(if (isOn) 1f else 0f)
    val track = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Canvas(Modifier.size(62.dp, 28.dp)) {
        drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
        val knob = Size(37.dp.toPx(), 24.dp.toPx())
        val gap = 2.dp.toPx()
        val travel = size.width - knob.width - 2 * gap
        val at = if (layoutDirection == LayoutDirection.Ltr) position else 1 - position
        drawRoundRect(Color.White, Offset(gap + travel * at, gap), knob, CornerRadius(knob.height / 2))
    }
}

/** Marks the chosen one of several. */
@Composable
fun Choice(label: String, isChosen: Boolean, onChoose: () -> Unit) =
    Line(label, Modifier.semantics { selected = isChosen }, onClick = onChoose) {
        if (isChosen) Symbol(R.drawable.i_check, tint = MaterialTheme.colorScheme.primary)
    }

@Composable
fun Chip(label: String, isOn: Boolean = false, @DrawableRes icon: Int? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val front = if (isOn) colors.onPrimary else colors.onSurface
    Row(
        Modifier.clip(CircleShape).background(if (isOn) colors.primary else colors.surface).semantics { selected = isOn }
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 14.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Symbol(icon, Modifier.padding(3.dp), tint = if (isOn) front else colors.primary)
        Text(label, color = front, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

@Composable
fun Bar(done: Float, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.fillMaxWidth().padding(top = 6.dp).height(5.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(done.coerceIn(0f, 1f), 0f..1f) }) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(colors.surfaceContainerHigh, cornerRadius = round)
        val width = size.width * done.coerceIn(0f, 1f)
        drawRoundRect(colors.primary, Offset(if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width, 0f), Size(width, size.height), round)
    }
}

/** Whether something is selected, while selecting. */
@Composable
fun Mark(isSelected: Boolean, modifier: Modifier = Modifier, onPicture: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val edge = if (onPicture) Color.White else colors.outline
    Box(
        modifier.size(26.dp).clip(CircleShape).background(if (isSelected) colors.primary else if (onPicture) Color.Black.copy(alpha = 0.2f) else Color.Transparent)
            .border(2.dp, if (isSelected && !onPicture) colors.primary else edge, CircleShape),
        Alignment.Center,
    ) { if (isSelected) Symbol(R.drawable.i_check, Modifier.padding(4.dp), tint = colors.onPrimary) }
}

/** A doorway with rounded top: the app's mark, drawn large. */
private fun arch(left: Float, top: Float, width: Float, height: Float) = Path().apply {
    val round = CornerRadius(width / 2)
    addRoundRect(RoundRect(Rect(left, top, left + width, top + height), topLeft = round, topRight = round))
}

/** Behind the welcome screen and the locked vault. */
@Composable
fun Doorway(wall: Color, frame: Color, inside: Color) = Canvas(Modifier.fillMaxSize()) {
    drawRect(wall)
    val width = minOf(size.width * 0.72f, 340.dp.toPx())
    val top = size.height * 0.2f
    drawPath(arch((size.width - width) / 2, top, width, size.height * 0.72f), frame)
    val inner = width * 0.72f
    drawPath(arch((size.width - inner) / 2, top + width * 0.14f, inner, size.height * 0.72f - width * 0.14f), inside)
}

/** Shown where there is nothing yet, with what to do about it. */
@Composable
fun EmptyPage(title: String, text: String, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) {
    val color = MaterialTheme.colorScheme.primary
    // Scrolls, because large text may need more than the screen.
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(84.dp, 98.dp)) {
            drawPath(arch(0f, 0f, size.width, size.height), color.copy(alpha = 0.18f))
            drawPath(arch(18.dp.toPx(), 34.dp.toPx(), 48.dp.toPx(), 64.dp.toPx()), color)
        }
        Spacer(Modifier.height(4.dp))
        Text(title, Modifier.semantics { heading() }, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineMedium)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        actions()
    }
}

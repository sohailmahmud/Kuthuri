package app.kuthuri.android

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** What floats over the content: a bar's buttons, or the tabs. */
@Composable
fun Modifier.floating(shape: Shape = CircleShape, color: Color = MaterialTheme.colorScheme.surface): Modifier {
    val edge = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.05f)
    return shadow(7.dp, shape, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f)).background(color, shape)
        .border(0.7.dp, edge, shape).clip(shape)
}

/** Buttons that belong together. */
@Composable
fun Pill(modifier: Modifier = Modifier, isMain: Boolean = false, content: @Composable RowScope.() -> Unit) = Row(
    modifier.floating(color = if (isMain) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface).heightIn(min = 44.dp).padding(horizontal = 2.dp),
    verticalAlignment = Alignment.CenterVertically, content = content,
)

@Composable
fun PillButton(@DrawableRes icon: Int, label: Int, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) = Box(
    Modifier.size(44.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else 0.35f), Alignment.Center,
) { Symbol(icon, label = stringResource(label), tint = tint) }

@Composable
fun PillText(label: String, enabled: Boolean = true, color: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) = Box(
    Modifier.clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 14.dp).alpha(if (enabled) 1f else 0.35f),
    Alignment.Center,
) { Text(label, color = color, fontWeight = FontWeight.Medium, maxLines = 1) }

/** An entry of a menu. */
data class Entry(val label: Int, @DrawableRes val icon: Int? = null, val isDangerous: Boolean = false, val enabled: Boolean = true, val action: () -> Unit)

/** [groups] are kept apart by lines. Choosing an entry closes the menu. */
@Composable
fun Menu(isOpen: Boolean, onClose: () -> Unit, vararg groups: List<Entry>) = RaisedTheme {
    DropdownMenu(isOpen, onClose, Modifier.widthIn(min = 220.dp), shape = RoundedCornerShape(24.dp), containerColor = MaterialTheme.colorScheme.surface) {
        groups.filter { it.isNotEmpty() }.forEachIndexed { index, entries ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            for (entry in entries) {
                val color = if (entry.isDangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    { Text(stringResource(entry.label), color = color) },
                    {
                        onClose()
                        entry.action()
                    },
                    leadingIcon = entry.icon?.let { { Symbol(it, tint = color) } }, enabled = entry.enabled,
                )
            }
        }
    }
}

/** A button in a bar that opens a menu. */
@Composable
fun PillMenu(@DrawableRes icon: Int = R.drawable.i_more, label: Int = R.string.more, vararg groups: List<Entry>) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        PillButton(icon, label) { isOpen = true }
        Menu(isOpen, { isOpen = false }, *groups)
    }
}

/** Room that the tabs take at the bottom. */
val LocalBottomRoom = compositionLocalOf { 0.dp }

/** Set inside a sheet, where a page's first button closes it all and the bar can be dragged. */
private class SheetHandle(val drag: Modifier, val close: () -> Unit)

private val LocalSheet = compositionLocalOf<SheetHandle?> { null }

/** The bar's buttons float over [content], which gets the room to leave around itself. */
@Composable
fun Screen(
    title: String,
    /** False while a large title in the content is in sight. */
    showsTitle: Boolean = true,
    leading: @Composable RowScope.() -> Unit = {},
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    val sheet = LocalSheet.current
    val top = if (sheet == null) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 4.dp else 20.dp
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalBottomRoom.current + 24.dp
    content(PaddingValues(start = 16.dp, top = top + 58.dp, end = 16.dp, bottom = bottom))
    val color = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().height(top + 56.dp).background(Brush.verticalGradient(0.55f to color, 1f to color.copy(alpha = 0f))))
    Row(
        Modifier.fillMaxWidth().then(sheet?.drag ?: Modifier).padding(top = top, start = 16.dp, end = 16.dp, bottom = 8.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        leading()
        Text(
            if (showsTitle) title else "", Modifier.weight(1f).then(if (showsTitle) Modifier.semantics { heading() } else Modifier),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

/** A page for text, forms and settings, with a way back. */
@Composable
fun Page(
    title: String,
    /** Null for the first page of a sheet. */
    onBack: (() -> Unit)?,
    trailing: @Composable RowScope.() -> Unit = {},
    gap: Dp = 24.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheet = LocalSheet.current
    if (onBack != null) BackHandler(onBack = onBack)
    Screen(title, leading = {
        Pill { if (onBack != null) PillButton(R.drawable.i_back, R.string.back, onClick = onBack) else PillButton(R.drawable.i_x, R.string.close) { sheet?.close() } }
    }, trailing = trailing) { room ->
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(room), Arrangement.spacedBy(gap), Alignment.CenterHorizontally,
        ) { Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(gap), content = content) }
    }
}

/** Slides over the screen from below, and is dragged down to close it. What it opens stays inside it. */
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    // How far below its place it is, as a part of its height.
    val shift = remember { Animatable(1f) }
    var height by remember { mutableIntStateOf(1) }
    val close: () -> Unit = {
        scope.launch {
            shift.animateTo(1f, tween(220))
            onClose()
        }
    }
    LaunchedEffect(Unit) { shift.animateTo(0f, tween(300)) }
    BackHandler(onBack = close)
    val drag = Modifier.draggable(
        rememberDraggableState { scope.launch { shift.snapTo((shift.value + it / height).coerceAtLeast(0f)) } }, Orientation.Vertical,
        onDragStopped = { speed -> if (shift.value > 0.25f || speed > 1_800f) close() else scope.launch { shift.animateTo(0f) } },
    )
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = 1f - shift.value.coerceIn(0f, 1f) }.background(Color.Black.copy(alpha = 0.32f))
            .pointerInput(Unit) { detectTapGestures { close() } },
    )
    Box(Modifier.fillMaxSize().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp), Alignment.BottomCenter) {
        RaisedTheme {
            Box(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight().onSizeChanged { height = it.height.coerceAtLeast(1) }
                    .graphicsLayer { translationY = shift.value * size.height }.clip(RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp))
                    .background(MaterialTheme.colorScheme.background)
                    // Taps beside the buttons must not reach what is behind.
                    .pointerInput(Unit) { detectTapGestures {} },
            ) {
                CompositionLocalProvider(LocalSheet provides SheetHandle(drag, close), LocalBottomRoom provides 0.dp, content = content)
                Box(Modifier.align(Alignment.TopCenter).padding(top = 7.dp).size(36.dp, 5.dp).background(MaterialTheme.colorScheme.outline, CircleShape))
            }
        }
    }
}

/** Closes the sheet that this is in. */
@Composable
fun rememberSheetClose(): () -> Unit = LocalSheet.current?.close ?: {}

/** Text entry inside a group. Its label shows while it is empty, and is always read out. */
@Composable
fun Modifier.field(label: String) = fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 14.dp).semantics { contentDescription = label }

@Composable
fun FieldBox(label: String, isEmpty: Boolean, content: @Composable () -> Unit) = Box(contentAlignment = Alignment.CenterStart) {
    if (isEmpty) Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
    content()
}

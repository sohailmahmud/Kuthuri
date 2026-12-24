package app.kuthuri.android

import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.Selection
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Photos and videos of the place in sight, full screen, one after the other. */
@Composable
fun PhotoViewer(first: FileEntry, viewModel: ExplorerViewModel, onClose: () -> Unit) {
    val listing by viewModel.listing.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val files = remember(listing) {
        listing?.files.orEmpty().filter { FileCategory.of(it.version.mimeType).let { kind -> kind == FileCategory.IMAGE || kind == FileCategory.VIDEO } }
    }
    val scope = rememberCoroutineScope()
    var isBare by remember { mutableStateOf(false) }
    val pager = rememberPagerState(files.indexOfFirst { it.id == first.id }.coerceAtLeast(0)) { files.size }
    BackHandler(onBack = onClose)
    DisposableEffect(viewModel) { onDispose { viewModel.stopLooking() } }
    val file = files.getOrNull(pager.currentPage)
    // The last one went to the trash, or elsewhere.
    LaunchedEffect(file == null) { if (file == null) onClose() }
    LaunchedEffect(pager.currentPage) { if (pager.currentPage >= files.size - 5) viewModel.showMore() }
    val isCovered = state.detailsOf != null || viewModel.navigator.moving != null
    if (isBare) LightClock()
    Box(
        Modifier.fillMaxSize().background(if (isBare) Color.Black else MaterialTheme.colorScheme.surface)
            // Taps beside the buttons must not reach what is behind.
            .pointerInput(Unit) { detectTapGestures {} }.then(if (isCovered) Modifier.clearAndSetSemantics {} else Modifier),
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize(), pageSpacing = 20.dp, key = { files.getOrNull(it)?.id?.value ?: it }) { index ->
            files.getOrNull(index)?.let { Picture(it, index == pager.settledPage, viewModel) { isBare = !isBare } }
        }
        if (file == null || isBare) return@Box
        Row(Modifier.fillMaxWidth().systemBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Pill { PillButton(R.drawable.i_back, R.string.back, onClick = onClose) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatTime(file.version.shownAt), style = MaterialTheme.typography.titleSmall)
            }
            Pill { PillButton(R.drawable.i_info, R.string.details) { viewModel.showDetails(file.id) } }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
        ) {
            if (files.size > 1) Strip(files, pager.currentPage, viewModel) { scope.launch { pager.scrollToPage(it) } }
            Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween) {
                val only = setOf(file.id)
                Pill { PillButton(R.drawable.i_share, R.string.share, file.isAvailable) { viewModel.share(only) } }
                Pill {
                    PillButton(
                        if (file.isFavorite) R.drawable.i_star_filled else R.drawable.i_star, if (file.isFavorite) R.string.unfavorite else R.string.favorite,
                        tint = if (file.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    ) { viewModel.setFavorite(only, !file.isFavorite) }
                    PillButton(R.drawable.i_folder, R.string.move) { viewModel.navigator.moving = Moving(Selection(only), isCopy = false) }
                }
                Pill { PillButton(R.drawable.i_trash, R.string.move_to_trash) { viewModel.trash(Selection(only)) } }
            }
        }
    }
}

/** For jumping further than swiping would. Screen readers use the pages instead. */
@Composable
private fun Strip(files: List<FileEntry>, current: Int, viewModel: ExplorerViewModel, onChoose: (Int) -> Unit) {
    val scroll = rememberLazyListState((current - 4).coerceAtLeast(0))
    LaunchedEffect(current) { scroll.animateScrollToItem((current - 4).coerceAtLeast(0)) }
    LazyRow(Modifier.height(48.dp).clearAndSetSemantics {}, scroll, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(files, { _, it -> it.id.value }) { index, file ->
            Box(
                Modifier.padding(horizontal = if (index == current) 5.dp else 0.dp).width(if (index == current) 44.dp else 30.dp).height(46.dp)
                    .clip(RoundedCornerShape(5.dp)).clickable { onChoose(index) },
            ) { Preview(file.version, viewModel) }
        }
    }
}

@Composable
private fun Picture(file: FileEntry, isInSight: Boolean, viewModel: ExplorerViewModel, onTap: () -> Unit) {
    val isVideo = FileCategory.of(file.version.mimeType) == FileCategory.VIDEO
    val small = rememberPreview(file.version, viewModel)
    var large by remember { mutableStateOf<ImageBitmap?>(null) }
    var video by remember { mutableStateOf<File?>(null) }
    var isWanted by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    LaunchedEffect(isInSight, isWanted) {
        if (!isInSight) {
            // Large pictures of all the pages passed would not fit in memory.
            large = null
            video = null
            isWanted = false
            return@LaunchedEffect
        }
        if (!file.isAvailable || isVideo && !isWanted || large != null) return@LaunchedEffect
        // Not for those that only pass by.
        if (!isVideo) delay(300.milliseconds)
        isLoading = true
        try {
            val original = viewModel.original(file.version)?.toFile() ?: return@LaunchedEffect
            if (isVideo) video = original else large = withContext(Dispatchers.IO) { decodeImage(VIEW_SIZE) { original.inputStream() } }?.asImageBitmap()
        } finally {
            isLoading = false
        }
    }
    Box(Modifier.fillMaxSize().semantics { contentDescription = file.name }, Alignment.Center) {
        val playing = video
        val image = large ?: small
        when {
            playing != null -> Player(playing)
            image != null -> Zoomable(image, onTap)
            else -> Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onTap() } }, Alignment.Center) {
                Symbol(FileCategory.of(file.version.mimeType).icon, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (isLoading) {
            CircularProgressIndicator(Modifier.floating().padding(10.dp).size(24.dp), strokeWidth = 3.dp)
        } else if (isVideo && playing == null && file.isAvailable) {
            Box(Modifier.size(72.dp).floating(CircleShape).clickable { isWanted = true }, Alignment.Center) { Symbol(R.drawable.i_play, Modifier.size(32.dp), stringResource(R.string.play)) }
        }
    }
}

private const val VIEW_SIZE = 2_048

@Composable
private fun Player(file: File) = AndroidView(
    { context ->
        VideoView(context).apply {
            setMediaController(MediaController(context).also { it.setAnchorView(this) })
            setVideoPath(file.path)
            start()
        }
    },
    onRelease = { it.stopPlayback() },
)

/** Pinch or tap twice to look closer. */
@Composable
private fun Zoomable(image: ImageBitmap, onTap: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun limited(offset: Offset): Offset {
        val x = size.width * (scale - 1) / 2
        val y = size.height * (scale - 1) / 2
        return Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y))
    }
    Image(
        image, contentDescription = null, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { at ->
                        val wasLarge = scale > 1f
                        scale = if (wasLarge) 1f else 2.5f
                        shift = if (wasLarge) Offset.Zero else limited((Offset(size.width / 2f, size.height / 2f) - at) * (scale - 1))
                    },
                    onTap = { onTap() },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        // One finger on a picture that is not enlarged turns the page.
                        if (scale > 1f || event.changes.count { it.pressed } > 1) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                            shift = limited(shift + event.calculatePan())
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = shift.x
                translationY = shift.y
            },
    )
}

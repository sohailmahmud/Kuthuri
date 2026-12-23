package app.kuthuri.android

import android.graphics.BitmapFactory
import android.text.format.Formatter
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileVersion
import app.kuthuri.shared.ExplorerState
import app.kuthuri.shared.LibraryTab
import app.kuthuri.shared.Listing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun FileList(state: ExplorerState, listing: Listing?, viewModel: ExplorerViewModel) {
    if (listing == null) return
    if (listing.files.isEmpty() && listing.folders.isEmpty()) {
        EmptyMessage(
            when {
                state.isFiltered -> R.string.no_results
                state.tab == LibraryTab.FAVORITES -> R.string.empty_favorites
                state.tab == LibraryTab.TRASH -> R.string.empty_trash
                state.tab == LibraryTab.PHOTOS -> R.string.empty_photos
                else -> R.string.empty
            },
        )
        return
    }
    if (state.tab == LibraryTab.PHOTOS) return PhotoTimeline(state, listing.files, viewModel)
    val selecting = state.selection.size > 0
    // While items are being carried, taps only navigate, so that folders stay reachable.
    val canSelect = state.carried == null
    // Each place keeps its own scroll position, starting from the top.
    key(state.tab, state.folderId, state.isFiltered) {
        val scroll = rememberLazyGridState()
        LoadMoreNearEnd(scroll, viewModel)
        LazyVerticalGrid(
            columns = if (state.grid) GridCells.Adaptive(112.dp) else GridCells.Fixed(1),
            state = scroll,
            // Room to scroll the last item clear of the button.
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 88.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(listing.folders, key = { it.id.value }) { folder ->
                val toggle = { if (canSelect) viewModel.toggle(folder.id) }
                Item(
                    state.grid, folder.name, null, folder.id in state.selection.folders,
                    // A trashed folder has to be restored before it can be opened.
                    onClick = { if (selecting || state.tab == LibraryTab.TRASH) toggle() else viewModel.open(folder.id) },
                    onLongClick = toggle,
                ) { PlaceholderIcon(R.drawable.ic_folder) }
            }
            items(listing.files, key = { it.id.value }) { file ->
                val toggle = { if (canSelect) viewModel.toggle(file.id) }
                Item(
                    state.grid, file.name, file, file.id in state.selection.files,
                    onClick = { if (selecting || state.tab == LibraryTab.TRASH) toggle() else viewModel.showDetails(file.id) },
                    onLongClick = toggle,
                ) { Preview(file.version, viewModel) }
            }
        }
    }
}

@Composable
fun LoadMoreNearEnd(scroll: LazyGridState, viewModel: ExplorerViewModel) = LaunchedEffect(scroll, viewModel) {
    snapshotFlow {
        val last = scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        scroll.layoutInfo.totalItemsCount to (last + 50 >= scroll.layoutInfo.totalItemsCount)
    }.collect { (_, nearEnd) -> if (nearEnd) viewModel.showMore() }
}

@Composable
fun EmptyMessage(text: Int) {
    Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
        Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Item(
    grid: Boolean,
    name: String,
    file: FileEntry?,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    picture: @Composable () -> Unit,
) {
    val background = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val modifier = Modifier
        .clip(RoundedCornerShape(12.dp))
        .combinedClickable(onLongClick = onLongClick, onClick = onClick)
        .semantics { selected = isSelected }
    val star: (@Composable () -> Unit)? = if (file?.isFavorite == true) {
        { Icon(painterResource(R.drawable.ic_star), stringResource(R.string.favorite), Modifier.size(18.dp)) }
    } else {
        null
    }
    if (grid) {
        Column(modifier.background(background).padding(6.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))) {
                picture()
                if (star != null) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { star() }
            }
            Text(
                name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodySmall,
                color = if (file != null && (!file.isAvailable || file.hasConflict)) MaterialTheme.colorScheme.error else Color.Unspecified,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    } else {
        ListItem(
            modifier = modifier,
            leadingContent = { Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))) { picture() } },
            supportingContent = file?.let {
                {
                    if (it.hasConflict) {
                        Text(stringResource(R.string.choose_version), color = MaterialTheme.colorScheme.error)
                    } else if (it.isAvailable) {
                        Text(formatSize(it.version.sizeBytes))
                    } else {
                        Text(stringResource(R.string.unavailable), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            trailingContent = star,
            colors = ListItemDefaults.colors(containerColor = background),
        ) {
            Text(name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
    }
}

@Composable
fun PlaceholderIcon(@DrawableRes icon: Int) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Decoded previews, about 400 KB each. */
private val decoded = LruCache<String, ImageBitmap>(100)

@Composable
fun Preview(version: FileVersion, viewModel: ExplorerViewModel, scale: ContentScale = ContentScale.Crop) {
    val category = FileCategory.of(version.mimeType)
    val key = version.hash.hex
    val image by produceState(decoded[key], key) {
        if (value != null || (category != FileCategory.IMAGE && category != FileCategory.VIDEO)) return@produceState
        val path = viewModel.preview(version) ?: return@produceState
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path.toString())?.asImageBitmap() }
            ?.also { decoded.put(key, it) }
    }
    val current = image
    if (current == null) {
        PlaceholderIcon(if (category == FileCategory.VIDEO) R.drawable.ic_play else R.drawable.ic_file)
    } else {
        Box(contentAlignment = Alignment.Center) {
            Image(current, contentDescription = null, Modifier.fillMaxSize(), contentScale = scale)
            if (category == FileCategory.VIDEO) {
                Icon(painterResource(R.drawable.ic_play), contentDescription = null, tint = Color.White)
            }
        }
    }
}

@Composable
fun formatSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

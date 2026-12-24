package app.kuthuri.android

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileEntry
import app.kuthuri.shared.BackupActivity
import app.kuthuri.shared.ExplorerState
import app.kuthuri.shared.Listing
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.toJavaInstant
import org.koin.compose.viewmodel.koinViewModel

/** Newest first, as [files] already are. */
fun groupByMonth(files: List<FileEntry>, zone: ZoneId = ZoneId.systemDefault()): Map<YearMonth, List<FileEntry>> =
    files.groupBy { YearMonth.from(it.version.shownAt.toJavaInstant().atZone(zone)) }

/** Photos and videos of all folders, by month. */
@Composable
fun PhotosPage(state: ExplorerState, listing: Listing?, viewModel: ExplorerViewModel) {
    val nav = viewModel.navigator
    val files = listing?.files.orEmpty()
    val months = remember(files) { groupByMonth(files) }
    // The month at the end of what is loaded may go on, so selecting it could silently leave some out.
    val unfinished = months.keys.lastOrNull().takeIf { files.size >= state.limit }
    val format = remember { DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()) }
    val touch = Touch(viewModel, state)
    val scroll = rememberLazyGridState()
    LoadMoreNearEnd(scroll, viewModel)
    Screen(
        if (nav.isSelecting) stringResource(R.string.selected_count, state.selection.size) else stringResource(R.string.photos),
        nav.isSelecting || scroll.hasLeftTop(),
        { if (nav.isSelecting) SelectionLeading(listing, state, viewModel) },
        {
            if (nav.isSelecting) return@Screen SelectionTrailing(nav)
            Pill {
                if (files.isNotEmpty()) PillText(stringResource(R.string.select)) { nav.isSelecting = true }
                AccountButtons(viewModel)
            }
        },
    ) { room ->
        if (listing != null && files.isEmpty()) return@Screen Empty(viewModel, Modifier.padding(room))
        LazyVerticalGrid(
            GridCells.Adaptive(90.dp), Modifier.fillMaxSize(), scroll, PaddingValues(top = room.calculateTopPadding(), bottom = room.calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            whole("title") { Box(Modifier.padding(horizontal = 16.dp)) { LargeTitle(stringResource(R.string.photos)) } }
            if (!nav.isSelecting) whole("backup") { BackupProgress { nav.sheet = SheetKind.ACTIVITY } }
            for ((month, photos) in months) {
                whole(month.toString()) {
                    Heading(format.format(month), Modifier.padding(horizontal = 12.dp)) {
                        if (nav.isSelecting && month != unfinished) {
                            val ids = photos.map { it.id }.toSet()
                            val all = state.selection.files.containsAll(ids)
                            Link(stringResource(if (all) R.string.deselect else R.string.select)) { viewModel.select(ids, !all) }
                        }
                    }
                }
                items(photos, key = { it.id.value }) { photo -> Photo(photo, touch, viewModel) }
            }
        }
    }
}

@Composable
private fun Photo(photo: FileEntry, touch: Touch, viewModel: ExplorerViewModel) {
    val isSelected = photo.id in touch.state.selection.files
    Touchable(isSelected, { touch.tap(photo) }, { touch.menu(photo) }, Modifier.fillMaxWidth().aspectRatio(1f).semantics { contentDescription = photo.name }) {
        Box(Modifier.fillMaxSize().alpha(if (isSelected) 0.7f else 1f)) { Preview(photo.version, viewModel) }
        val length = photo.version.media?.duration
        if (touch.isSelecting) {
            Mark(isSelected, Modifier.align(Alignment.BottomEnd).padding(6.dp), onPicture = true)
        } else if (length != null) {
            Text(
                DateUtils.formatElapsedTime(length.inWholeSeconds), Modifier.align(Alignment.BottomEnd).padding(5.dp), Color.White,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, shadow = Shadow(blurRadius = 6f)),
            )
        }
    }
}

/** Only while there is something to follow. */
@Composable
private fun BackupProgress(backups: BackupViewModel = koinViewModel(), onOpen: () -> Unit) {
    val profiles by backups.profiles.collectAsStateWithLifecycle()
    val running = profiles.orEmpty().find { it.activity == BackupActivity.RUNNING } ?: return
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onOpen).padding(14.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Symbol(R.drawable.i_cloud, tint = MaterialTheme.colorScheme.primary)
        Column {
            Text(running.inWords(), style = MaterialTheme.typography.bodyMedium)
            running.progress?.let { Bar(it) }
        }
    }
}

@Composable
private fun Empty(viewModel: ExplorerViewModel, modifier: Modifier) {
    val pick = rememberFilePicker(viewModel)
    EmptyPage(stringResource(R.string.empty_photos), stringResource(R.string.empty_photos_text), modifier) {
        BigButton(stringResource(R.string.set_up_backup), Modifier.padding(top = 12.dp)) { viewModel.navigator.sheet = SheetKind.BACKUP }
        BigButton(stringResource(R.string.add_pictures), kind = ButtonKind.QUIET) { pick(MEDIA) }
    }
}

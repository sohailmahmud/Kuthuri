package app.kuthuri.android

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.kuthuri.domain.FileEntry
import app.kuthuri.shared.ExplorerState
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.toJavaInstant

/** Newest first, as [files] already are. */
fun groupByMonth(files: List<FileEntry>, zone: ZoneId = ZoneId.systemDefault()): Map<YearMonth, List<FileEntry>> =
    files.groupBy { YearMonth.from(it.version.shownAt.toJavaInstant().atZone(zone)) }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoTimeline(state: ExplorerState, files: List<FileEntry>, viewModel: ExplorerViewModel) {
    val months = remember(files) { groupByMonth(files) }
    // The month at the end of what is loaded may go on, so selecting it could silently leave some out.
    val unfinished = months.keys.lastOrNull().takeIf { files.size >= state.limit }
    val selecting = state.selection.size > 0
    val format = remember { DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()) }
    key(state.category, state.search.isNullOrBlank()) {
        val scroll = rememberLazyGridState()
        LoadMoreNearEnd(scroll, viewModel)
        LazyVerticalGrid(
            GridCells.Adaptive(96.dp), Modifier.fillMaxSize(), scroll, PaddingValues(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for ((month, photos) in months) {
                item(month.toString(), { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text(
                            format.format(month), Modifier.padding(vertical = 14.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (month != unfinished) {
                            val ids = photos.map { it.id }.toSet()
                            val all = state.selection.files.containsAll(ids)
                            TextButton({ viewModel.select(ids, !all) }) {
                                Text(stringResource(if (all) R.string.deselect else R.string.select))
                            }
                        }
                    }
                }
                items(photos, key = { it.id.value }) { photo ->
                    val isSelected = photo.id in state.selection.files
                    val frame = if (isSelected) {
                        Modifier.background(MaterialTheme.colorScheme.secondaryContainer).padding(8.dp)
                            .border(2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        Modifier
                    }
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1f).combinedClickable(
                            onLongClick = { viewModel.toggle(photo.id) },
                            onClick = { if (selecting) viewModel.toggle(photo.id) else viewModel.showDetails(photo.id) },
                        ).semantics {
                            contentDescription = photo.name
                            selected = isSelected
                        }.then(frame),
                    ) { Preview(photo.version, viewModel) }
                }
            }
        }
    }
}

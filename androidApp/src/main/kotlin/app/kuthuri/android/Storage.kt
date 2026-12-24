package app.kuthuri.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.StorageStatistics
import app.kuthuri.domain.TransferDay
import app.kuthuri.domain.Usage
import app.kuthuri.shared.StatisticsModel
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun StoragePage(onBack: () -> Unit, onCheck: () -> Unit, viewModel: StatisticsModel = koinViewModel()) = Page(stringResource(R.string.storage), onBack) {
    val view by viewModel.view.collectAsStateWithLifecycle()
    val (storage, local, backups) = view ?: return@Page
    Meter(storage)
    Group(title = stringResource(R.string.remote_size), note = stringResource(R.string.remote_size_explanation)) {
        Amount(stringResource(R.string.estimate), storage.remote)
        Amount(stringResource(R.string.saved_by_sharing), storage.duplicates)
        ActionLine(stringResource(R.string.check_storage), onClick = onCheck)
    }
    Group(title = stringResource(R.string.local_size), note = stringResource(R.string.local_size_explanation)) {
        Amount(stringResource(R.string.previews), local.previews)
        Amount(stringResource(R.string.downloaded), local.downloads)
        Amount(stringResource(R.string.waiting_to_send), local.waiting)
    }
    val now = Clock.System.now()
    Transfers(R.string.last_30_days, storage.days.filter { it.day > now - 30.days })
    Transfers(R.string.last_year, storage.days.filter { it.day > now - 365.days }, stringResource(R.string.transfer_history_explanation))
    if (backups.isNotEmpty()) {
        Group(title = stringResource(R.string.backup)) {
            for (backup in backups) {
                val run = backup.lastRun
                Line(
                    backup.profile.name,
                    note = listOfNotNull(
                        pluralStringResource(R.plurals.backed_up, backup.stored, backup.stored),
                        run?.let { stringResource(R.string.backup_last, relative(it.finishedAt ?: it.startedAt)) },
                    ).joinToString("\n"),
                )
            }
        }
    }
}

/** How much there is of what, as one bar and in words. */
@Composable
private fun Meter(storage: StorageStatistics) = Group(note = stringResource(R.string.library_size_explanation)) {
    val colors = MaterialTheme.colorScheme
    val parts = CATEGORIES.zip(listOf(Brand, Orange, Blue, Color(0xFF2A9D9A), Gray)).mapNotNull { (category, color) ->
        storage.byCategory[category.first]?.let { Triple(category.second, it, color) }
    } + listOf(
        Triple(R.string.vault, storage.vault, Plum), Triple(R.string.trash, storage.trash, colors.error),
        Triple(R.string.earlier_versions, storage.oldVersions, colors.outline),
    )
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(formatSize(storage.remote.bytes), style = MaterialTheme.typography.headlineMedium)
        Note(stringResource(R.string.remote_estimate))
        val sum = parts.sumOf { it.second.bytes }
        Row(
            Modifier.padding(top = 12.dp).fillMaxWidth().height(26.dp).clip(RoundedCornerShape(9.dp)).background(colors.surfaceContainerHigh),
            Arrangement.spacedBy(2.dp),
        ) {
            // Small parts stay visible.
            for ((_, usage, color) in parts) if (usage.bytes > 0) Box(Modifier.weight((usage.bytes.toFloat() / sum).coerceAtLeast(0.01f)).fillMaxHeight().background(color))
            if (sum == 0L) Spacer(Modifier.weight(1f))
        }
    }
    for ((label, usage, color) in parts) {
        if (usage.count == 0) continue
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(color, CircleShape))
            Text(stringResource(label), Modifier.weight(1f))
            Text(inWords(usage), color = colors.onSurfaceVariant, textAlign = TextAlign.End)
        }
    }
}

private fun Collection<Usage>.sum() = Usage(sumOf { it.count }, sumOf { it.bytes })

@Composable
private fun inWords(usage: Usage) = pluralStringResource(R.plurals.files_and_size, usage.count, usage.count, formatSize(usage.bytes))

@Composable
private fun Transfers(title: Int, days: List<TransferDay>, note: String? = null) = Group(title = stringResource(title), note = note) {
    Amount(stringResource(R.string.uploaded), days.map { it.uploaded }.sum())
    Amount(stringResource(R.string.downloaded), days.map { it.downloaded }.sum())
}

@Composable
private fun Amount(label: String, usage: Usage) = Line(label, value = inWords(usage))

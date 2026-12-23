package app.kuthuri.shared

import app.kuthuri.domain.TransferJob
import app.kuthuri.transfers.StorageStatus

/** The part of a problem report that is the same everywhere. It names no files, folders or accounts. */
fun describeWork(status: StorageStatus, jobs: List<TransferJob>): String = buildString {
    // Class names are shortened in a release.
    val storage = when (status) {
        StorageStatus.SignedOut -> "signed out"
        StorageStatus.Connecting -> "connecting"
        StorageStatus.BuildingIndex -> "building index"
        is StorageStatus.Ready -> "ready"
        is StorageStatus.Failed -> "failed"
    }
    appendLine("Storage: $storage")
    jobs.groupingBy { "${it.direction} ${it.state}".lowercase() }.eachCount().entries.sortedBy { it.key }
        .forEach { (kind, count) -> appendLine("Transfers, $kind: $count") }
}

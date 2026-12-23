package app.kuthuri.domain

import kotlin.time.Instant

data class Usage(val count: Int = 0, val bytes: Long = 0)

data class TransferDay(val day: Instant, val uploaded: Usage, val downloaded: Usage)

data class StorageStatistics(
    /** Newest versions of the files in the library. */
    val byCategory: Map<FileCategory, Usage>,
    val vault: Usage,
    val trash: Usage,
    /** Versions that newer ones have replaced. */
    val oldVersions: Usage,
    /** Content known to be in the remote store. An estimate: it leaves out the provider's own overhead. */
    val remote: Usage,
    /** What did not have to be stored because the same content already was. */
    val duplicates: Usage,
    /** Newest first. Only this device's transfers. */
    val days: List<TransferDay>,
)

interface StatisticsStore {
    suspend fun load(accountId: AccountId): StorageStatistics
}

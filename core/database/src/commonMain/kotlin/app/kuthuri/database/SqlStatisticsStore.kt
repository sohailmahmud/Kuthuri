package app.kuthuri.database

import app.kuthuri.domain.AccountId
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.StatisticsStore
import app.kuthuri.domain.StorageStatistics
import app.kuthuri.domain.TransferDay
import app.kuthuri.domain.Usage
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class SqlStatisticsStore(db: KuthuriDatabase, private val dispatcher: CoroutineDispatcher) : StatisticsStore {
    private val statistics = db.statisticsQueries

    override suspend fun load(accountId: AccountId): StorageStatistics = withContext(dispatcher) {
        val account = accountId.value
        val files = statistics.countByCategory(account).executeAsList()
        fun usage(amount: Long, bytes: Long?) = Usage(amount.toInt(), bytes ?: 0)
        fun List<CountByCategory>.total() = usage(sumOf { it.amount }, sumOf { it.bytes })
        val (sealed, open) = files.partition { it.category == SEALED }
        StorageStatistics(
            byCategory = open.filter { !it.in_trash }.associate { FileCategory.valueOf(it.category) to usage(it.amount, it.bytes) },
            vault = sealed.total(),
            trash = open.filter { it.in_trash }.total(),
            oldVersions = statistics.countOldVersions(account).executeAsOne().let { usage(it.amount, it.bytes) },
            remote = statistics.countRemote(account).executeAsOne().let { usage(it.amount, it.bytes) },
            duplicates = statistics.countDuplicates(account).executeAsOne().let { usage(it.amount, it.bytes) },
            days = statistics.selectDays(account).executeAsList().map {
                TransferDay(
                    Instant.fromEpochMilliseconds(0) + it.day.days,
                    usage(it.uploads, it.upload_bytes), usage(it.downloads, it.download_bytes),
                )
            },
        )
    }
}

package app.kuthuri.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.VaultRecord
import app.kuthuri.domain.VaultStore
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SqlVaultStore(
    private val db: KuthuriDatabase,
    private val dispatcher: CoroutineDispatcher,
    private val clock: Clock,
) : VaultStore {
    private val state = SyncedState(db)

    override fun observeVaults(accountId: AccountId): Flow<List<VaultRecord>> =
        db.syncQueries.selectVaultKeys(recovery = Property.VAULT_RECOVERY, accountId = accountId.value).asFlow().mapToList(dispatcher)
            .map { rows -> rows.map { VaultRecord(it.entity_id, it.by_password, it.by_recovery) } }
            .distinctUntilChanged()

    override suspend fun save(accountId: AccountId, record: VaultRecord) = withContext(dispatcher) {
        db.transaction {
            state.set(accountId, record.vaultId, Property.VAULT_PASSWORD, record.byPassword, clock.now())
            state.set(accountId, record.vaultId, Property.VAULT_RECOVERY, record.byRecovery, clock.now())
        }
    }
}

package app.kuthuri.domain

import kotlinx.coroutines.flow.Flow

/** A vault's encrypted keys, exchanged between devices like any other setting. Their contents mean nothing here. */
data class VaultRecord(val vaultId: String, val byPassword: String, val byRecovery: String)

interface VaultStore {
    /** Usually at most one. Two devices setting one up at the same moment can lead to more. */
    fun observeVaults(accountId: AccountId): Flow<List<VaultRecord>>

    suspend fun save(accountId: AccountId, record: VaultRecord)
}

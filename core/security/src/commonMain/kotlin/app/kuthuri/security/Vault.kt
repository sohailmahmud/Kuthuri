package app.kuthuri.security

import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Buffer
import okio.Source
import okio.buffer

/** The vault's key, encrypted once under the password and once under the recovery key. Safe to store anywhere. */
data class VaultKeys(val vaultId: String, val byPassword: String, val byRecovery: String)

/** What the vault hides about a file. */
data class SealedInfo(
    val name: String,
    val mimeType: String,
    val modifiedAt: Long?,
    /** Ties this to one encrypted file, so that the details of two files cannot be swapped. */
    internal val salt: ByteArray,
) {
    override fun equals(other: Any?) = other is SealedInfo && other.name == name && other.mimeType == mimeType &&
        other.modifiedAt == modifiedAt && other.salt.contentEquals(salt)

    override fun hashCode() = salt.contentHashCode()
}

class NewVault(val keys: VaultKeys, val recoveryKey: String, val vault: UnlockedVault)

/** Creates and opens vaults. A vault has one random key that never changes; passwords only protect copies of it. */
class VaultCrypto(private val crypto: CryptoPrimitives, private val params: Argon2Params = Argon2Params()) {
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun create(password: String): NewVault {
        val vault = UnlockedVault(Uuid.random().toString(), crypto.randomBytes(KEY_BYTES), crypto)
        val recovery = newRecoveryKey(vault)
        return NewVault(VaultKeys(vault.id, wrapWithPassword(vault, password), recovery.second), recovery.first, vault)
    }

    /** The result replaces [VaultKeys.byPassword]. */
    fun wrapWithPassword(vault: UnlockedVault, password: String): String {
        val header = Buffer().writeByte(VERSION).writeInt(params.memoryKiB).writeInt(params.iterations)
            .writeInt(params.parallelism).write(crypto.randomBytes(SALT_BYTES)).readByteArray()
        val salt = header.copyOfRange(header.size - SALT_BYTES, header.size)
        return wrap(vault, header, crypto.argon2id(password, salt, params), "password")
    }

    /** Returns the key to show to the user, and what replaces [VaultKeys.byRecovery]. */
    fun newRecoveryKey(vault: UnlockedVault): Pair<String, String> {
        val secret = crypto.randomBytes(RecoveryKey.BYTES)
        val header = byteArrayOf(VERSION.toByte())
        return RecoveryKey.format(secret) to wrap(vault, header, recoveryWrapper(vault.id, secret), "recovery")
    }

    /** Null if the password is wrong. */
    fun unlock(keys: VaultKeys, password: String): UnlockedVault? = unwrap(keys.vaultId, keys.byPassword, "password") { header ->
        val fields = Buffer().write(header).apply { skip(1) }
        val stored = Argon2Params(fields.readInt(), fields.readInt(), fields.readInt())
        // It comes from the channel, and a damaged one must not use up all memory.
        if (stored.memoryKiB !in 8..MAX_MEMORY_KIB || stored.iterations !in 1..MAX_PASSES || stored.parallelism !in 1..MAX_PASSES) {
            throw DecryptionException("The vault's key is damaged")
        }
        crypto.argon2id(password, fields.readByteArray(), stored)
    }

    /** Null if the recovery key is wrong. */
    fun recover(keys: VaultKeys, recoveryKey: String): UnlockedVault? {
        val secret = RecoveryKey.parse(recoveryKey) ?: return null
        return unwrap(keys.vaultId, keys.byRecovery, "recovery") { recoveryWrapper(keys.vaultId, secret) }
    }

    /** From [UnlockedVault.exportKey]. */
    fun restore(vaultId: String, key: ByteArray) = UnlockedVault(vaultId, key, crypto)

    // Random and long, so it needs no slow derivation.
    private fun recoveryWrapper(vaultId: String, secret: ByteArray) =
        hkdf(secret, vaultId.encodeToByteArray(), "kuthuri/vault/recovery/1")

    private fun associated(vaultId: String, header: ByteArray, purpose: String) =
        "kuthuri/vault/1/$vaultId/$purpose".encodeToByteArray() + header

    private fun wrap(vault: UnlockedVault, header: ByteArray, wrapper: ByteArray, purpose: String): String {
        val nonce = crypto.randomBytes(NONCE_BYTES)
        val key = vault.exportKey()
        val wrapped = crypto.encrypt(wrapper, nonce, key, key.size, associated(vault.id, header, purpose))
        wrapper.fill(0)
        key.fill(0)
        return base64.encode(header + nonce + wrapped)
    }

    private fun unwrap(vaultId: String, text: String, purpose: String, wrapper: (header: ByteArray) -> ByteArray): UnlockedVault? {
        try {
            val bytes = base64.decode(text)
            val headerBytes = if (purpose == "password") 1 + 12 + SALT_BYTES else 1
            if (bytes.size != headerBytes + NONCE_BYTES + KEY_BYTES + TAG_BYTES || bytes[0].toInt() != VERSION) {
                throw DecryptionException("This vault needs a newer version of the app")
            }
            val header = bytes.copyOf(headerBytes)
            val nonce = bytes.copyOfRange(headerBytes, headerBytes + NONCE_BYTES)
            val wrapped = bytes.copyOfRange(headerBytes + NONCE_BYTES, bytes.size)
            val key = wrapper(header)
            return try {
                val opened = crypto.decrypt(key, nonce, wrapped, wrapped.size, associated(vaultId, header, purpose))
                UnlockedVault(vaultId, opened, crypto)
            } catch (_: DecryptionException) {
                null
            } finally {
                key.fill(0)
            }
        } catch (_: IllegalArgumentException) {
            throw DecryptionException("The vault's key is damaged")
        }
    }

    private companion object {
        const val VERSION = 1
        const val SALT_BYTES = 16
        const val MAX_MEMORY_KIB = 256 * 1024
        const val MAX_PASSES = 16
    }
}

/** Holds the vault's key in memory until [lock]. */
class UnlockedVault internal constructor(val id: String, private val key: ByteArray, private val crypto: CryptoPrimitives) {
    var isLocked = false
        private set

    init {
        require(key.size == KEY_BYTES)
    }

    /** A copy, for protection by the device's own key store. The caller wipes it. */
    fun exportKey(): ByteArray = usable().copyOf()

    fun lock() {
        isLocked = true
        key.fill(0)
    }

    private fun usable(): ByteArray {
        // Otherwise content would be encrypted under a key of zeros.
        check(!isLocked) { "The vault is locked" }
        return key
    }

    fun newInfo(name: String, mimeType: String, modifiedAt: Long?) =
        SealedInfo(name, mimeType, modifiedAt, crypto.randomBytes(SealedStream.SALT_BYTES))

    /** [info] is used for one file only. */
    fun encrypt(content: Source, info: SealedInfo): Source = encrypting(crypto, content, fileKey(info.salt), info.salt)

    /** Fails on the first damaged part, before any of that part is returned. */
    fun decrypt(content: Source, info: SealedInfo): Source {
        val source = content.buffer()
        val salt = SealedStream.readHeader(source)
        if (!salt.contentEquals(info.salt)) throw DecryptionException("This is a different file")
        return decrypting(crypto, source, fileKey(salt), salt)
    }

    /** For previews, which have no details of their own. [name] ties one to its file. */
    fun encryptSmall(content: ByteArray, name: String): ByteArray {
        val nonce = crypto.randomBytes(NONCE_BYTES)
        return nonce + crypto.encrypt(smallKey(), nonce, content, content.size, name.encodeToByteArray())
    }

    fun decryptSmall(sealed: ByteArray, name: String): ByteArray {
        if (sealed.size < NONCE_BYTES + TAG_BYTES) throw DecryptionException("The preview is incomplete")
        val body = sealed.copyOfRange(NONCE_BYTES, sealed.size)
        return crypto.decrypt(smallKey(), sealed.copyOf(NONCE_BYTES), body, body.size, name.encodeToByteArray())
    }

    fun sealInfo(info: SealedInfo): String {
        val wire = InfoWire(info.name, info.mimeType, info.modifiedAt, BASE64.encode(info.salt))
        val plain = JSON.encodeToString(InfoWire.serializer(), wire).encodeToByteArray()
        val nonce = crypto.randomBytes(NONCE_BYTES)
        val idBytes = Uuid.parse(id).toByteArray()
        return BASE64.encode(idBytes + nonce + crypto.encrypt(infoKey(), nonce, plain, plain.size, idBytes))
    }

    /** Null if it belongs to another vault or is damaged. */
    fun openInfo(sealed: String): SealedInfo? {
        return try {
            val bytes = BASE64.decode(sealed)
            val idBytes = Uuid.parse(id).toByteArray()
            if (bytes.size < ID_BYTES + NONCE_BYTES + TAG_BYTES || !bytes.copyOf(ID_BYTES).contentEquals(idBytes)) return null
            val body = bytes.copyOfRange(ID_BYTES + NONCE_BYTES, bytes.size)
            val nonce = bytes.copyOfRange(ID_BYTES, ID_BYTES + NONCE_BYTES)
            val plain = crypto.decrypt(infoKey(), nonce, body, body.size, idBytes)
            val wire = JSON.decodeFromString(InfoWire.serializer(), plain.decodeToString())
            SealedInfo(wire.name, wire.mimeType, wire.modifiedAt, BASE64.decode(wire.salt))
        } catch (_: DecryptionException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun fileKey(salt: ByteArray) = hkdf(usable(), salt, "kuthuri/vault/file/1")

    private fun infoKey() = hkdf(usable(), id.encodeToByteArray(), "kuthuri/vault/info/1")

    private fun smallKey() = hkdf(usable(), id.encodeToByteArray(), "kuthuri/vault/preview/1")

    @Serializable
    private data class InfoWire(
        @SerialName("n") val name: String,
        @SerialName("t") val mimeType: String,
        @SerialName("m") val modifiedAt: Long? = null,
        @SerialName("s") val salt: String,
    )

    companion object {
        private const val ID_BYTES = 16
        private val JSON = Json { ignoreUnknownKeys = true }
        private val BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

        fun plainSize(sealedBytes: Long) = SealedStream.plainSize(sealedBytes)
    }
}

/** 160 random bits in letters and digits that are hard to confuse, in groups of four. */
internal object RecoveryKey {
    const val BYTES = 20
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun format(secret: ByteArray): String {
        val text = StringBuilder()
        var bits = 0
        var count = 0
        for (byte in secret) {
            bits = (bits shl 8) or (byte.toInt() and 0xff)
            count += 8
            while (count >= 5) {
                count -= 5
                text.append(ALPHABET[(bits ushr count) and 31])
            }
            bits = bits and ((1 shl count) - 1)
        }
        return text.chunked(4).joinToString("-")
    }

    /** Null if [text] cannot be a key. */
    fun parse(text: String): ByteArray? {
        val symbols = text.uppercase().filter { it.isLetterOrDigit() }.replace('O', '0').replace('I', '1').replace('L', '1')
        if (symbols.length != BYTES * 8 / 5) return null
        val out = ByteArray(BYTES)
        var bits = 0
        var count = 0
        var next = 0
        for (symbol in symbols) {
            val value = ALPHABET.indexOf(symbol).also { if (it < 0) return null }
            bits = (bits shl 5) or value
            count += 5
            if (count >= 8) {
                count -= 8
                out[next++] = (bits ushr count).toByte()
                bits = bits and ((1 shl count) - 1)
            }
        }
        return out
    }
}

package app.kuthuri.security

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.operations.IvAuthenticatedCipher
import dev.whyoleg.cryptography.random.CryptographyRandom

/** Argon2id, version 1.3. The system has none, so the app passes in the reference implementation. */
fun interface Argon2id {
    /** Returns [length] bytes. */
    fun derive(password: ByteArray, salt: ByteArray, memoryKiB: Int, iterations: Int, parallelism: Int, length: Int): ByteArray
}

/** @param normalize brings accented letters, which keyboards compose differently, into the form called NFKC. */
@OptIn(DelicateCryptographyApi::class) // Nonces are chosen by the vault format.
internal class NativeCrypto(
    provider: CryptographyProvider,
    private val argon2id: Argon2id,
    private val normalize: (String) -> String,
) : CryptoPrimitives {
    private val keys = provider.get(AES.GCM).keyDecoder()

    private fun cipher(key: ByteArray): IvAuthenticatedCipher {
        require(key.size == KEY_BYTES)
        return keys.decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher()
    }

    override fun randomBytes(count: Int): ByteArray = CryptographyRandom.nextBytes(count)

    override fun encrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, length: Int, associated: ByteArray): ByteArray =
        cipher(key).encryptWithIvBlocking(nonce, plaintext.first(length), associated)

    override fun decrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, length: Int, associated: ByteArray): ByteArray {
        if (length < TAG_BYTES) throw damaged()
        val cipher = cipher(key)
        return try {
            cipher.decryptWithIvBlocking(nonce, ciphertext.first(length), associated)
        } catch (_: Exception) {
            // Each provider has its own exception for this.
            throw damaged()
        }
    }

    override fun argon2id(password: String, salt: ByteArray, params: Argon2Params): ByteArray {
        val bytes = normalize(password).encodeToByteArray()
        return try {
            argon2id.derive(bytes, salt, params.memoryKiB, params.iterations, params.parallelism, KEY_BYTES)
                .also { check(it.size == KEY_BYTES) }
        } finally {
            bytes.fill(0)
        }
    }

    private fun damaged() = DecryptionException("The content is damaged or was changed")

    private fun ByteArray.first(length: Int) = if (length == size) this else copyOf(length)
}

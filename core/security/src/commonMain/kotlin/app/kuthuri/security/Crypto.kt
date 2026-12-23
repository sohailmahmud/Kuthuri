package app.kuthuri.security

import okio.ByteString.Companion.toByteString

/** The content is damaged, was tampered with, or belongs to another key. */
class DecryptionException(message: String) : okio.IOException(message)

data class Argon2Params(val memoryKiB: Int = 65_536, val iterations: Int = 3, val parallelism: Int = 1) {
    init {
        // Parameters come from the channel, and must not be able to exhaust the device or weaken a new password.
        require(memoryKiB in 8_192..262_144 && iterations in 1..16 && parallelism in 1..4) { "Unreasonable parameters" }
    }
}

/** What the platform's cryptography library has to provide. Everything else here is built from these. */
interface CryptoPrimitives {
    fun randomBytes(count: Int): ByteArray

    /** AES-256-GCM with a 128-bit tag appended. */
    fun encrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, length: Int, associated: ByteArray): ByteArray

    /** @throws DecryptionException if the tag does not match. */
    fun decrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, length: Int, associated: ByteArray): ByteArray

    /** Returns 32 bytes. */
    fun argon2id(password: String, salt: ByteArray, params: Argon2Params): ByteArray
}

internal const val KEY_BYTES = 32
internal const val NONCE_BYTES = 12
internal const val TAG_BYTES = 16

/** HKDF-SHA256 (RFC 5869) for one block of output. */
internal fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
    val key = secret.toByteString().hmacSha256(salt.toByteString())
    return (info + 1).toByteString().hmacSha256(key).toByteArray()
}

internal fun hkdf(secret: ByteArray, salt: ByteArray, info: String) = hkdf(secret, salt, info.encodeToByteArray())

package app.kuthuri.security

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/** AES comes from the platform, which uses the processor's instructions for it. Argon2 has no platform version. */
object JvmCrypto : CryptoPrimitives {
    private val random = SecureRandom()

    override fun randomBytes(count: Int) = ByteArray(count).also(random::nextBytes)

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, associated: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
            updateAAD(associated)
        }

    override fun encrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, length: Int, associated: ByteArray): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, nonce, associated).doFinal(plaintext, 0, length)

    override fun decrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, length: Int, associated: ByteArray): ByteArray =
        try {
            cipher(Cipher.DECRYPT_MODE, key, nonce, associated).doFinal(ciphertext, 0, length)
        } catch (_: GeneralSecurityException) {
            throw DecryptionException("The content is damaged or was changed")
        }

    override fun argon2id(password: String, salt: ByteArray, params: Argon2Params): ByteArray {
        // Keyboards differ in how they compose accented letters.
        val bytes = Normalizer.normalize(password, Normalizer.Form.NFKC).encodeToByteArray()
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt).withMemoryAsKB(params.memoryKiB).withIterations(params.iterations)
                .withParallelism(params.parallelism).build(),
        )
        return ByteArray(KEY_BYTES).also {
            generator.generateBytes(bytes, it)
            bytes.fill(0)
        }
    }
}

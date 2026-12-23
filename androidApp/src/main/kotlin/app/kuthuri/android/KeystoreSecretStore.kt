package app.kuthuri.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Random secrets for local use, stored encrypted under an AES-GCM key that never leaves the Android Keystore. */
class KeystoreSecretStore(context: Context) {
    private val preferences = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    /**
     * Returns the 32-byte secret called [name], creating it if absent. If the Keystore key has been lost the old value
     * is unrecoverable, so a new one replaces it.
     */
    @Synchronized
    fun getOrCreate(name: String): ByteArray {
        preferences.getString(name, null)?.let { stored ->
            try {
                return decrypt(name, Base64.decode(stored, Base64.NO_WRAP))
            } catch (_: GeneralSecurityException) {
                discardKey()
            } catch (_: ProviderException) {
                discardKey() // How the Keystore reports some of its own failures.
            } catch (_: IllegalArgumentException) {
                // The stored value is damaged, and the key is not.
            }
        }
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val sealed = Base64.encodeToString(encrypt(name, secret), Base64.NO_WRAP)
        preferences.edit(commit = true) { putString(name, sealed) }
        return secret
    }

    private fun encrypt(name: String, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, wrappingKey())
            updateAAD(name.encodeToByteArray())
        }
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun decrypt(name: String, sealed: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            updateAAD(name.encodeToByteArray())
        }
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    /** Android can keep the entry of a key that no longer works, and asking for it would fail each time. */
    private fun discardKey() = KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(ALIAS)

    private fun wrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "kuthuri.local-secrets"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

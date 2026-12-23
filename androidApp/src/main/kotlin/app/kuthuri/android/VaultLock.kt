package app.kuthuri.android

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import app.kuthuri.vault.VaultManager
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Locks the vault once the app has been out of sight for a while. */
class VaultAutoLock(private val vault: VaultManager, private val scope: CoroutineScope) {
    private var hiddenSince: Long? = null
    private var timer: Job? = null

    fun onHidden() {
        hiddenSince = SystemClock.elapsedRealtime()
        timer = scope.launch {
            delay(LOCK_AFTER_MS)
            vault.lock()
        }
    }

    fun onShown() {
        timer?.cancel()
        // Android may have frozen the app, and its timers with it.
        val wasHiddenLong = hiddenSince?.let { SystemClock.elapsedRealtime() - it >= LOCK_AFTER_MS } ?: false
        hiddenSince = null
        if (wasHiddenLong) scope.launch { vault.lock() }
    }

    private companion object {
        /** Long enough to choose files in another app. */
        const val LOCK_AFTER_MS = 60_000L
    }
}

/**
 * Keeps the vault's key encrypted under a Keystore key that Android only uses right after a fingerprint or face was
 * recognised. Adding another fingerprint makes it unusable, and the password is needed again.
 */
class BiometricUnlock(private val context: Context) {
    private val preferences = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            context.getSystemService(BiometricManager::class.java)
                ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    fun isEnabled(vaultId: String) = isSupported && preferences.contains(vaultId)

    fun disable() {
        preferences.edit { clear() }
        KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(ALIAS)
    }

    /** Returns false if the user cancelled. [key] is wiped. */
    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun enable(activity: Context, vaultId: String, key: ByteArray): Boolean {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, newKey()) }
            val allowed = authenticate(activity, cipher) ?: return false
            val stored = Base64.encodeToString(allowed.iv + allowed.doFinal(key), Base64.NO_WRAP)
            preferences.edit { putString(vaultId, stored) }
            return true
        } finally {
            key.fill(0)
        }
    }

    /** Null if the user cancelled, or if the key can no longer be used, in which case this is switched off. */
    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun unlock(activity: Context, vaultId: String): ByteArray? {
        val stored = Base64.decode(preferences.getString(vaultId, null) ?: return null, Base64.NO_WRAP)
        return try {
            val key = KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(ALIAS, null) as? SecretKey
            if (key == null) {
                disable()
                return null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
                .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, stored, 0, IV_BYTES)) }
            authenticate(activity, cipher)?.doFinal(stored, IV_BYTES, stored.size - IV_BYTES)
        } catch (_: GeneralSecurityException) {
            disable()
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build(),
        )
        generateKey()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun authenticate(activity: Context, cipher: Cipher): Cipher? = suspendCancellableCoroutine { waiting ->
        val signal = CancellationSignal()
        waiting.invokeOnCancellation { signal.cancel() }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (waiting.isActive) waiting.resume(result.cryptoObject?.cipher)
            }

            override fun onAuthenticationError(code: Int, message: CharSequence?) {
                if (waiting.isActive) waiting.resume(null)
            }
        }
        BiometricPrompt.Builder(activity)
            .setTitle(activity.getString(R.string.unlock_vault))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton(activity.getString(R.string.cancel), activity.mainExecutor) { _, _ ->
                if (waiting.isActive) waiting.resume(null)
            }
            .build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), signal, activity.mainExecutor, callback)
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "kuthuri.vault-biometric"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

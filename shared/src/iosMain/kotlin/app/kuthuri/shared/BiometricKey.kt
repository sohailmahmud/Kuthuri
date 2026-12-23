@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.NSUserDefaults
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics
import platform.Security.SecAccessControlCreateWithFlags
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAccessControlBiometryCurrentSet
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
import platform.Security.kSecReturnData
import platform.Security.kSecUseAuthenticationContext
import platform.Security.kSecValueData

/**
 * Keeps the vault's key in the Keychain, which only gives it out right after a face or fingerprint was recognised. When
 * these change on the device it is gone, and the password is needed again.
 */
internal class BiometricKey {
    /** Says which vault it is for, without asking for a face. */
    private val defaults = NSUserDefaults.standardUserDefaults

    val isSupported: Boolean get() = LAContext().canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, null)

    fun isEnabled(vaultId: String) = isSupported && defaults.stringForKey(ENABLED) == vaultId

    fun disable() {
        defaults.removeObjectForKey(ENABLED)
        item { SecItemDelete(it) }
    }

    fun store(vaultId: String, key: ByteArray): Boolean {
        disable()
        val access = SecAccessControlCreateWithFlags(
            null, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, kSecAccessControlBiometryCurrentSet, null,
        ) ?: return false
        try {
            val status = item { item ->
                CFDictionaryAddValue(item, kSecAttrAccessControl, access)
                key.toNSData().bridged { CFDictionaryAddValue(item, kSecValueData, it) }
                SecItemAdd(item, null)
            }
            if (status == errSecSuccess) defaults.setObject(vaultId, ENABLED)
            return status == errSecSuccess
        } finally {
            CFRelease(access)
        }
    }

    /** Waits for the user. Null if they cancelled, or if the key is gone, in which case this is switched off. */
    fun load(vaultId: String, reason: String): ByteArray? = memScoped {
        if (!isEnabled(vaultId)) return null
        val result = alloc<CFTypeRefVar>()
        val context = LAContext().apply { localizedReason = reason }
        val status = item { item ->
            context.bridged { CFDictionaryAddValue(item, kSecUseAuthenticationContext, it) }
            CFDictionaryAddValue(item, kSecReturnData, kCFBooleanTrue)
            SecItemCopyMatching(item, result.ptr)
        }
        if (status == errSecItemNotFound) disable()
        if (status != errSecSuccess) return null
        (CFBridgingRelease(result.value) as NSData).toByteArray()
    }

    private fun <T> item(use: (CFMutableDictionaryRef) -> T): T = keychainItem("kuthuri.vault-biometric", "vault", use)

    private companion object {
        const val ENABLED = "biometricVault"
    }
}

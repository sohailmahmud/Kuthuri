@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * Random secrets for local use, in the Keychain. They never leave the device, not even in an encrypted backup of it, and
 * can be read once it was unlocked after starting, because work in the background needs them.
 */
class KeychainSecretStore {
    /** Returns the 32-byte secret called [name], creating it if there is none. */
    fun getOrCreate(name: String): ByteArray {
        find(name)?.let { return it }
        val secret = ByteArray(SECRET_BYTES)
        val status = secret.usePinned { SecRandomCopyBytes(kSecRandomDefault, SECRET_BYTES.convert(), it.addressOf(0)) }
        check(status == errSecSuccess) { "No random numbers ($status)" }
        query(name) { item ->
            CFDictionaryAddValue(item, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            secret.toNSData().bridged { CFDictionaryAddValue(item, kSecValueData, it) }
            requireSuccess(SecItemAdd(item, null))
        }
        return secret
    }

    /** Only null if it does not exist. One that cannot be read now, such as before the first unlock, must not be replaced. */
    private fun find(name: String): ByteArray? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = query(name) { item ->
            CFDictionaryAddValue(item, kSecReturnData, kCFBooleanTrue)
            SecItemCopyMatching(item, result.ptr)
        }
        if (status == errSecItemNotFound) return null
        requireSuccess(status)
        val data = CFBridgingRelease(result.value) as NSData
        data.toByteArray()
    }

    private fun <T> query(name: String, use: (CFMutableDictionaryRef) -> T): T = keychainItem(SERVICE, name, use)

    private fun requireSuccess(status: Int) = check(status == errSecSuccess) { "The Keychain is not available ($status)" }

    private companion object {
        const val SERVICE = "kuthuri.local-secrets"
        const val SECRET_BYTES = 32
    }
}

/** Describes one item for a call to the Keychain. */
internal fun <T> keychainItem(service: String, name: String, use: (CFMutableDictionaryRef) -> T): T {
    val item = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
    try {
        CFDictionaryAddValue(item, kSecClass, kSecClassGenericPassword)
        service.bridged { CFDictionaryAddValue(item, kSecAttrService, it) }
        name.bridged { CFDictionaryAddValue(item, kSecAttrAccount, it) }
        return use(item)
    } finally {
        CFRelease(item)
    }
}

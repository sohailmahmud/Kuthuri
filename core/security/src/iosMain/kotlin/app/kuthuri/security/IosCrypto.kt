package app.kuthuri.security

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.providers.cryptokit.CryptoKit
import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCompatibilityMapping

/** AES comes from CryptoKit, which uses the processor's instructions for it. */
@Suppress("CAST_NEVER_SUCCEEDS") // Every String is an NSString here.
fun iosCrypto(argon2id: Argon2id): CryptoPrimitives =
    NativeCrypto(CryptographyProvider.CryptoKit, argon2id) { (it as NSString).precomposedStringWithCompatibilityMapping }

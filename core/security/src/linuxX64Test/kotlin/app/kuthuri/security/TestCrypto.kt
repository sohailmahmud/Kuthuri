package app.kuthuri.security

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.providers.openssl3.Openssl3

/** Only the encryption is real here. The rest of it comes from iOS and the app. */
internal actual val testCrypto: CryptoPrimitives = NativeCrypto(
    CryptographyProvider.Openssl3,
    { password, salt, _, _, _, _ -> hkdf(password, salt, "test") },
) { it.replace("e\u0301", "\u00e9") }

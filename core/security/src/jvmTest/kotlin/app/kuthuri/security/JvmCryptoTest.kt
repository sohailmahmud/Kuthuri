package app.kuthuri.security

import kotlin.test.Test
import kotlin.test.assertEquals

internal actual val testCrypto: CryptoPrimitives = JvmCrypto

class JvmCryptoTest {
    /** The Argon2 reference implementation: argon2id, v=19, t=2, m=65536, p=1, "password", "somesalt". */
    @Test
    fun argon2MatchesThePublishedTestVector() = assertEquals(
        "09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7",
        JvmCrypto.argon2id("password", "somesalt".encodeToByteArray(), Argon2Params(65_536, 2, 1)).toHexString(),
    )
}

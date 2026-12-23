package app.kuthuri.security

/** As in the app, except for Argon2id, which is written in C and tested with the app. */
internal actual val testCrypto: CryptoPrimitives = iosCrypto { password, salt, _, _, _, _ -> hkdf(password, salt, "test") }

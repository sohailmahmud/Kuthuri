package app.kuthuri.security

import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.buffer
import okio.use

class VaultTest {
    private val hex = HexFormat.of()
    private val vaults = VaultCrypto(JvmCrypto, Argon2Params(memoryKiB = 8_192, iterations = 1))

    private fun UnlockedVault.seal(content: ByteArray, info: SealedInfo): ByteArray =
        encrypt(Buffer().write(content), info).buffer().use { it.readByteArray() }

    private fun UnlockedVault.unseal(sealed: ByteArray, info: SealedInfo): ByteArray =
        decrypt(Buffer().write(sealed), info).buffer().use { it.readByteArray() }

    @Test
    fun matchesPublishedTestVectors() {
        // RFC 5869, test case 1, first 32 bytes.
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf",
            hex.formatHex(hkdf(hex.parseHex("0b".repeat(22)), hex.parseHex("000102030405060708090a0b0c"), hex.parseHex("f0f1f2f3f4f5f6f7f8f9"))),
        )
        // The Argon2 reference implementation: argon2id, v=19, t=2, m=65536, p=1, "password", "somesalt".
        assertEquals(
            "09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7",
            hex.formatHex(JvmCrypto.argon2id("password", "somesalt".toByteArray(), Argon2Params(65_536, 2, 1))),
        )
        // NIST GCM, AES-256, test case 14: 16 zero bytes.
        assertEquals(
            "cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919",
            hex.formatHex(JvmCrypto.encrypt(ByteArray(32), ByteArray(12), ByteArray(16), 16, ByteArray(0))),
        )
    }

    @Test
    fun passwordAndRecoveryKeyBothOpenTheVault() {
        val new = vaults.create("correct horse")
        val key = new.vault.exportKey()
        assertContentEquals(key, assertNotNull(vaults.unlock(new.keys, "correct horse")).exportKey())
        assertNull(vaults.unlock(new.keys, "correct horsf"))
        assertContentEquals(key, assertNotNull(vaults.recover(new.keys, new.recoveryKey)).exportKey())
        val sloppy = new.recoveryKey.lowercase().replace("-", " ").replace('0', 'o').replace('1', 'l')
        assertNotNull(vaults.recover(new.keys, sloppy))
        assertNull(vaults.recover(new.keys, "nonsense"))
        assertNull(vaults.recover(new.keys, new.recoveryKey.replaceFirstChar { if (it == 'A') 'B' else 'A' }))

        val changed = new.keys.copy(byPassword = vaults.wrapWithPassword(new.vault, "caf\u00e9 noir"))
        assertNull(vaults.unlock(changed, "correct horse"))
        assertContentEquals(key, assertNotNull(vaults.unlock(changed, "cafe\u0301 noir")).exportKey())
        // Keys are tied to their vault and purpose.
        assertNull(vaults.unlock(changed.copy(vaultId = "00000000-0000-4000-8000-000000000000"), "caf\u00e9 noir"))
        assertFailsWith<DecryptionException> { vaults.unlock(new.keys.copy(byPassword = new.keys.byRecovery), "x") }
        assertFailsWith<DecryptionException> { vaults.unlock(new.keys.copy(byPassword = "%"), "x") }
    }

    @Test
    fun encryptsFilesOfAnySize() {
        val vault = vaults.create("p").vault
        for (size in listOf(0, 1, 65_535, 65_536, 65_537, 131_072, 1_000_000)) {
            val content = ByteArray(size) { (it * 31).toByte() }
            val info = vault.newInfo("a.jpg", "image/jpeg", 5)
            val sealed = vault.seal(content, info)
            assertContentEquals(content, vault.unseal(sealed, info), "$size bytes")
            assertEquals(size.toLong(), UnlockedVault.plainSize(sealed.size.toLong()))
            if (size >= 1_000) assertTrue(hex.formatHex(content, 0, 32) !in hex.formatHex(sealed))
        }
    }

    @Test
    fun noticesEveryKindOfDamage() {
        val vault = vaults.create("p").vault
        val info = vault.newInfo("a", "b", null)
        val content = ByteArray(200_000) { 7 }
        val sealed = vault.seal(content, info)
        val chunk = 65_536 + 16
        val header = 36
        fun flipped(at: Int) = sealed.copyOf().also { it[at] = (it[at] + 1).toByte() }
        val swapped = sealed.copyOf(header) + sealed.copyOfRange(header + chunk, header + 2 * chunk) +
            sealed.copyOfRange(header, header + chunk) + sealed.copyOfRange(header + 2 * chunk, sealed.size)
        val damaged = mapOf(
            "magic" to flipped(0), "salt" to flipped(10), "first" to flipped(header), "last" to flipped(sealed.size - 1),
            "swapped" to swapped, "cut at a chunk" to sealed.copyOf(header + 2 * chunk),
            "cut inside" to sealed.copyOf(sealed.size - 1), "header only" to sealed.copyOf(header),
            "empty" to ByteArray(0), "appended" to sealed + 0,
        )
        for ((name, bytes) in damaged) assertFailsWith<DecryptionException>(name) { vault.unseal(bytes, info) }
        assertFailsWith<DecryptionException> { vault.unseal(sealed, vault.newInfo("a", "b", null)) }
        assertFailsWith<DecryptionException> { vaults.create("p").vault.unseal(sealed, info) }
    }

    @Test
    fun hidesDetailsAndPreviews() {
        val vault = vaults.create("p").vault
        val info = vault.newInfo("পাসপোর্ট.pdf", "application/pdf", 1_700_000_000_000)
        val sealed = vault.sealInfo(info)
        assertEquals(info, vault.openInfo(sealed))
        assertNotEquals(sealed, vault.sealInfo(info))
        assertNull(vaults.create("p").vault.openInfo(sealed))
        assertNull(vault.openInfo(sealed.dropLast(4) + "AAAA"))
        assertNull(vault.openInfo("?"))
        val preview = vault.encryptSmall(byteArrayOf(1, 2, 3), "v1")
        assertContentEquals(byteArrayOf(1, 2, 3), vault.decryptSmall(preview, "v1"))
        assertFailsWith<DecryptionException> { vault.decryptSmall(preview, "v2") }
    }

    @Test
    fun aLockedVaultRefusesToWork() {
        val vault = vaults.create("p").vault
        val info = vault.newInfo("a", "b", null)
        vault.lock()
        assertFailsWith<IllegalStateException> { vault.encrypt(Buffer(), info) }
        assertFailsWith<IllegalStateException> { vault.sealInfo(info) }
        assertFailsWith<IllegalStateException> { vault.exportKey() }
    }
}

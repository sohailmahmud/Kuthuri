@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.kuthuri.vault

import app.kuthuri.domain.FileScope
import app.kuthuri.security.Argon2Params
import app.kuthuri.security.DecryptionException
import app.kuthuri.security.JvmCrypto
import app.kuthuri.security.VaultCrypto
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.Device
import app.kuthuri.transfers.FakeCloud
import app.kuthuri.transfers.test
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.Path.Companion.toPath
import okio.buffer
import okio.use

class VaultManagerTest {
    private val secret = "a very private sentence"

    private inner class VaultDevice(private val scope: TestScope, cloud: FakeCloud) {
        val device = Device(scope, cloud)
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val vault = VaultManager(
            VaultCrypto(JvmCrypto, Argon2Params(8_192, 1)), device.vaults, device.library, device.store, device.engine,
            device.sync, device.fs, "/vault-previews".toPath(), "/vault-open".toPath(), dispatcher, dispatcher,
        )

        suspend fun status() = vault.status(device.account()).first()

        suspend fun add(name: String, text: String) {
            vault.add(device.account(), name, "text/plain", 7, "jpeg of $name".encodeToByteArray()) { Buffer().writeUtf8(text) }
            device.engine.drain(device.account())
        }

        suspend fun items() = assertNotNull(vault.contents(device.account()).first()).items

        suspend fun fetch(item: VaultItem): okio.Path {
            val account = device.account()
            val fetching = scope.async { vault.fetch(account, item) {} }
            scope.runCurrent()
            device.engine.drain(account)
            return fetching.await()
        }

        suspend fun read(item: VaultItem) = vault.decrypt(fetch(item), item).buffer().use { it.readUtf8() }

        fun localFiles() = device.fs.listRecursively("/".toPath()).filter { device.fs.metadata(it).isRegularFile }.toList()
    }

    @Test
    fun nothingReadableLeavesTheVaultAndAnotherDeviceCanOpenIt() = test { cloud ->
        val a = VaultDevice(this, cloud)
        assertEquals(VaultStatus.NotSetUp, a.status())
        val recoveryKey = a.vault.create(a.device.account(), "password one")
        a.add("passport.txt", secret)
        a.device.upload("normal.txt", "normal")

        val everything = cloud.messages.flatMap { listOfNotNull(it.text.encodeUtf8(), it.content, it.preview) }
        for (word in listOf(secret, "passport", "password one", recoveryKey)) {
            assertTrue(everything.none { it.indexOf(word.encodeUtf8()) >= 0 }, word)
        }
        for (file in a.localFiles()) {
            val bytes = a.device.fs.read(file) { readByteString() }
            assertTrue(bytes.indexOf(secret.encodeUtf8()) < 0 && bytes.indexOf("jpeg of".encodeUtf8()) < 0, "$file")
        }
        // Not in the library either.
        assertEquals(listOf("normal.txt"), a.device.files().map { it.name })
        assertEquals(listOf("normal.txt"), a.device.files(FileScope.In(null)).map { it.name })

        val b = VaultDevice(this, cloud)
        b.device.sync()
        assertTrue(b.status() is VaultStatus.Locked)
        assertNull(b.vault.contents(b.device.account()).first())
        assertFalse(b.vault.unlock(b.device.account(), "password two"))
        assertTrue(b.vault.unlock(b.device.account(), "password one"))
        val item = b.items().single()
        assertEquals("passport.txt" to "text/plain", item.info.name to item.info.mimeType)
        assertEquals(secret.length.toLong(), item.sizeBytes)
        assertEquals(secret, b.read(item))
        assertFailsWith<VaultExistsException> { b.vault.create(b.device.account(), "x") }

        // Previews stay on the device that made them, encrypted.
        assertEquals("jpeg of passport.txt", a.vault.preview(a.items().single())!!.decodeToString())
        assertNull(b.vault.preview(item))
    }

    @Test
    fun aNewPasswordReachesOtherDevicesAndTheRecoveryKeyStillWorks() = test { cloud ->
        val (a, b) = listOf(VaultDevice(this, cloud), VaultDevice(this, cloud))
        val recoveryKey = a.vault.create(a.device.account(), "old password")
        a.add("a.txt", secret)
        b.device.sync()
        assertTrue(b.vault.recover(b.device.account(), recoveryKey.lowercase()))
        b.vault.changePassword(b.device.account(), "new password")
        b.device.sync()
        a.vault.lock()
        a.device.sync()
        assertFalse(a.vault.unlock(a.device.account(), "old password"))
        assertTrue(a.vault.unlock(a.device.account(), "new password"))
        assertEquals(secret, a.read(a.items().single()))
        val newer = a.vault.replaceRecoveryKey(a.device.account())
        assertFalse(a.vault.recover(a.device.account(), recoveryKey))
        assertTrue(a.vault.recover(a.device.account(), newer))
    }

    @Test
    fun lockingRemovesWhatWasDecrypted() = test { cloud ->
        val a = VaultDevice(this, cloud)
        a.vault.create(a.device.account(), "password")
        a.add("../x/a.txt", secret)
        val item = a.items().single()
        val fetched = a.fetch(item)
        val shown = a.vault.decryptTemporarily(fetched, item)
        assertEquals(".._x_a.txt", shown.name)
        assertEquals(secret, a.device.fs.read(shown) { readUtf8() })
        val key = a.vault.exportKey()
        a.vault.lock()
        assertFalse(a.device.fs.exists(shown))
        assertNull(a.vault.contents(a.device.account()).first())
        assertFailsWith<IllegalStateException> { a.vault.decrypt(fetched, item) }
        a.vault.unlockWithKey((a.status() as VaultStatus.Locked).vaultId, key)
        assertEquals(secret, a.read(a.items().single()))
        // A second look needs no download.
        val downloads = a.device.provider.downloads
        a.vault.fetch(a.device.account(), item) {}
        assertEquals(downloads, a.device.provider.downloads)
    }

    @Test
    fun refusesContentSwappedInTheChannel() = test { cloud ->
        val a = VaultDevice(this, cloud)
        a.vault.create(a.device.account(), "password")
        a.add("one.txt", "one")
        a.add("two.txt", "two")
        val (two, one) = a.items().sortedByDescending { it.info.name }
        assertFailsWith<DecryptionException> { a.vault.decrypt(a.fetch(one), two) }
    }

    @Test
    fun deletesForGood() = test { cloud ->
        val a = VaultDevice(this, cloud)
        a.vault.create(a.device.account(), "password")
        a.add("one.txt", "one")
        a.vault.delete(a.device.account(), a.items())
        assertTrue(a.items().isEmpty())
        a.device.engine.drain(a.device.account())
        assertTrue(cloud.messages.none { it.content != null })
        assertTrue(a.device.fs.listOrNull("/vault-previews".toPath()).orEmpty().isEmpty())
        assertTrue(a.device.files(FileScope.Trash).isEmpty())
    }

    @Test
    fun needsAConnectionToSetUp() = test { cloud ->
        val a = VaultDevice(this, cloud)
        cloud.put(app.kuthuri.storage.Tombstone(app.kuthuri.domain.FileId("00000000-0000-4000-8000-000000000001"), emptySet(), a.device.clock.now(), app.kuthuri.domain.DeviceId("00000000-0000-4000-8000-000000000002")), null)
        a.device.provider.enumerateFailsAfter = 0
        assertFailsWith<StorageException.Transient> { a.vault.create(a.device.account(), "password") }
        assertEquals(VaultStatus.NotSetUp, a.status())
    }
}

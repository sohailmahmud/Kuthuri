# Kuthuri

A personal cloud for Android that keeps files in a private channel in your own Telegram account. No application
server. Shared logic is Kotlin Multiplatform so that iOS can follow.

**Status:** The storage engine (sign-in, resumable transfers, SHA-256 verification, duplicate prevention, recovery on
another device), file management (folders, move and copy, search, filters, previews, favorites, tags, trash),
synchronization between devices with version history and conflict handling, and automatic backup of photo folders and
chosen folders. A photo timeline, storage statistics, sharing
through other apps, and an encrypted vault that hides chosen files from Telegram. Everything else in the channel is not encrypted.

## Build

Needs JDK 21 and Android SDK platforms 37.0 and 37.1.

1. Create an API id and hash at <https://my.telegram.org/apps>.
2. Add them to `local.properties`, which is not committed:

   ```properties
   telegram.apiId=123456
   telegram.apiHash=0123456789abcdef0123456789abcdef
   ```

3. Build and install:

   ```bash
   ./gradlew :androidApp:installDebug
   ```

## Test

```bash
./gradlew :core:security:jvmTest :core:storage:jvmTest :core:database:jvmTest :core:database:verifySqlDelightMigration :features:transfers:jvmTest :features:vault:jvmTest :integrations:telegram:android:testDebugUnitTest :androidApp:testDebugUnitTest
```

These need no device or account. `NativeTdlibTest` is skipped unless given a desktop build of TDLib, and
[docs/development/manual-test.md](docs/development/manual-test.md) covers what needs a real account.

Compile the shared modules for iOS (downloads the Kotlin/Native toolchain):

```bash
./gradlew -Pkuthuri.ios=true :features:vault:compileKotlinIosArm64 :core:database:compileKotlinIosArm64
```

## Modules

| Module | Contents |
|---|---|
| `core/domain` | Entities and repository contracts |
| `core/storage` | Storage provider contract, manifest format, hashing |
| `core/database` | SQLDelight index, folders and tags, transfer queue, backup state, migrations |
| `core/security` | Encryption of files and keys for the vault |
| `features/transfers` | Transfer engine, backup, synchronization, previews, connection to storage |
| `features/vault` | The vault: setup, unlocking, adding and reading files |
| `integrations/telegram/android` | TDLib session and storage provider |
| `androidApp` | Compose UI, WorkManager, Keystore |

Modules for later phases are added when they have something in them.

- [Telegram storage format](docs/telegram/storage-format.md)
- [Design notes and open decisions](docs/development/notes.md)

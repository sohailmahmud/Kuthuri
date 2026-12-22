# Kuthuri

A personal cloud for Android that keeps files in a private channel in your own Telegram account. No application
server. Shared logic is Kotlin Multiplatform so that iOS can follow.

**Status:** Milestone 01, the storage engine: sign in, upload, restore with SHA-256 verification, duplicate
prevention, index recovery on another device, and resumable transfers.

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
./gradlew :core:storage:jvmTest :features:transfers:jvmTest :integrations:telegram:android:testDebugUnitTest :androidApp:testDebugUnitTest
```

These need no device or account. `NativeTdlibTest` is skipped unless given a desktop build of TDLib, and
[docs/development/manual-test.md](docs/development/manual-test.md) covers what needs a real account.

Compile the shared modules for iOS (downloads the Kotlin/Native toolchain):

```bash
./gradlew -Pkuthuri.ios=true :features:transfers:compileKotlinIosArm64 :core:database:compileKotlinIosArm64
```

## Modules

| Module | Contents |
|---|---|
| `core/domain` | Entities and repository contracts |
| `core/storage` | Storage provider contract, manifest format, hashing |
| `core/database` | SQLDelight index and transfer queue |
| `features/transfers` | Transfer engine, index recovery, connection to storage |
| `integrations/telegram/android` | TDLib session and storage provider |
| `androidApp` | Compose UI, WorkManager, Keystore |

Modules for later phases are added when they have something in them.

- [Telegram storage format](docs/telegram/storage-format.md)
- [Design notes and open decisions](docs/development/notes.md)

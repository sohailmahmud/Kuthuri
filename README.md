# Kuthuri

A personal cloud for Android that keeps files in a private channel in your own Telegram account. No application
server. The logic is Kotlin Multiplatform. There is an iOS app too, not yet tried on an iPhone: see
[docs/development/ios.md](docs/development/ios.md).

**Status:** Version 0.9.0, ready for a first test on a phone. Everything below is built and covered by automated tests, but has
not yet run on a phone with a real account.

- Storage: sign-in, resumable transfers, SHA-256 verification, duplicate prevention, recovery on another device
- Files: folders, move and copy, search, filters, previews, favorites, tags, trash, photo timeline, storage statistics
- Synchronization between devices, with version history and conflict handling
- Automatic backup of photo folders and chosen folders
- Import from ZIP files and folders, with dates and albums from Google Photos and Telegram chat exports
- A vault whose files are encrypted before Telegram gets them. Everything outside the vault is **not** encrypted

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

## Release

[Making a release](docs/release/releasing.md) covers signing, TDLib from source and rolling out, [Beta](docs/release/beta.md)
who tests what, and [Google Play](docs/release/store.md) and [App Store](docs/release/app-store.md) the stores' questions. Their texts,
and Google Play's pictures, are in `fastlane/`.

## Test

```bash
./gradlew :core:security:jvmTest :core:storage:jvmTest :core:database:jvmTest :core:database:verifySqlDelightMigration :features:transfers:jvmTest :features:vault:jvmTest :features:imports:jvmTest :shared:jvmTest :integrations:telegram:ios:jvmTest :integrations:telegram:android:testDebugUnitTest :androidApp:testDebugUnitTest
```

These need no device or account. `NativeTdlibTest` is skipped unless given a desktop build of TDLib, and
[docs/development/manual-test.md](docs/development/manual-test.md) covers what needs a real account.
The [Android workflow](.github/workflows/android.yml) runs them on every push that touches the app, and builds it.
The screen tests download an Android system image for each version they cover, about 600 MB in all.

[Hardening](docs/development/hardening.md) says what was tested before release and what is left, and
[the terms review](docs/telegram/terms-review.md) what Telegram allows.

[iOS](docs/development/ios.md) has its own commands, and downloads the Kotlin/Native toolchain.

## Modules

| Module | Contents |
|---|---|
| `core/domain` | Entities and repository contracts |
| `core/storage` | Storage provider contract, manifest format, hashing |
| `core/database` | SQLDelight index, folders and tags, transfer queue, backup state, migrations |
| `core/security` | Encryption of files and keys for the vault |
| `features/imports` | ZIP files, and what exports from Google Photos and Telegram say about their files |
| `features/transfers` | Transfer engine, backup, synchronization, previews, connection to storage |
| `features/vault` | The vault: setup, unlocking, adding and reading files |
| `integrations/telegram/shared` | Telegram session and storage provider, compiled into the next two |
| `integrations/telegram/android` | TDLib for Android |
| `integrations/telegram/ios` | TDLib through JSON, for iOS |
| `core/testing` | What tests need from the machine they run on |
| `androidApp` | Compose UI, WorkManager, Keystore |
| `shared` | What the screens of both apps show and do. For iOS also scheduling, photo library, Keychain, background work |
| `iosApp` | SwiftUI |

- [User guide](docs/user-guide.md)
- [Privacy policy](docs/legal/privacy-policy.md) and [licenses](docs/legal/licenses.md), which are also in the app
- [Telegram storage format](docs/telegram/storage-format.md)
- [Design notes and open decisions](docs/development/notes.md)

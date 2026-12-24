# iOS

The app in `iosApp` has the same functions as the Android app, with screens in SwiftUI. It has not been used with a real Telegram
account or on an iPhone yet.

| Part | Where |
|---|---|
| Screens | `iosApp/Sources`, in SwiftUI. They only show state and pass on what was tapped |
| What screens show and do | The models in `shared`, such as `ExplorerModel`, which Android uses too. `Apple…` subclasses add what needs iOS or is awkward to call from Swift |
| Telegram | The same session and storage provider as on Android, in `integrations/telegram/shared`. `integrations/telegram/ios` has Kotlin copies of the TDLib classes they use and turns them into TDLib's JSON |
| Encryption | CryptoKit for AES-GCM, the reference implementation for Argon2id. The vault's format is common code |
| Secrets | `KeychainSecretStore`. Kept on the device, and out of backups of it |
| Photos, folders, ZIP files | `PhotoLibrary` and `AppleSourceScanner` |
| Dates, sizes, previews | `AppleMediaInspector` |
| When to do what | `AutomaticWork`, common code with tests. Android uses WorkManager for this |
| Running in the background | `BackgroundWork` |
| Putting it together | `Kuthuri`, which is what an app creates |

## Build and test

On Linux or a Mac, without Xcode. The shared tests also run as native code on Linux, which behaves as on iOS except for Apple's own
libraries. It needs `libsqlite3-dev`.

```bash
./gradlew -Pkuthuri.ios=true :shared:compileKotlinIosArm64 :core:storage:linuxX64Test :core:security:linuxX64Test :core:database:linuxX64Test :features:imports:linuxX64Test :features:transfers:linuxX64Test :integrations:telegram:ios:linuxX64Test :shared:linuxX64Test
```

With `-Pkuthuri.tdlib.hostLibs=<directory>`, where the directory has a Linux build of `libtdjson.so`, `RealTdlibTest` also speaks to
the real TDLib.

On a Mac with Xcode, and `cmake`, `ninja`, `gperf`, `openssl@3` and `xcodegen` from Homebrew:

1. Build TDLib once. It takes from twenty minutes to two hours, depending on the Mac:

   ```bash
   tools/tdlib/build-ios.sh
   ```

2. Put the API id and hash into `iosApp/Local.xcconfig`, which is not committed:

   ```
   TELEGRAM_API_ID = 123456
   TELEGRAM_API_HASH = 0123456789abcdef0123456789abcdef
   ```

3. Create the Xcode project and open it:

   ```bash
   cd iosApp && xcodegen && open Kuthuri.xcodeproj
   ```

`Observed` follows a Kotlin flow from a view. It casts the values, so the compiler does not notice a wrong type there.
`ScreenTests` does. `SampleTests` goes from signing in to a filled library and vault, in a separate build of the app that has the
pretend Telegram of the shared tests in place of TDLib (`KUTHURI_SAMPLE=true` and the Swift condition `SAMPLE`). Both save pictures
of the screens, which the workflow keeps as `screenshots`.

The [iOS workflow](../../.github/workflows/ios.yml) does this in a simulator on every push that touches shared code.

When TDLib is updated, `TdApi.kt` has to follow `td_api.tl`. `RealTdlibTest` finds names and types TDLib does not know.

## What iOS does differently

- **Background work is up to iOS.** It gives about half a minute after leaving the app, and later wakes it when it sees fit, mostly at
  night while charging. It never does after the user closes the app from the app switcher. A first backup of a large library needs the
  app open. The app must say so and must not promise more.
- **Transfers cannot be handed to the system.** That works for web servers only, and TDLib has its own connection to Telegram. iOS 26
  can let work the user started continue with a progress display. That would suit "Back up now" and is not built.
- **Photos are backed up as originals,** with a Live Photo's video and the raw file if there is one. An edited photo is stored next
  to its original as "(edited)". Originals that are only in iCloud are downloaded first.
- **iOS does not say how large a photo is** before it is read, so the size is not used to notice changes.
- **Only the albums the user picks are read,** and only the photos they share if they choose "Selected Photos".
- **Folders are remembered as bookmarks.** Some cloud storage apps do not give lasting access.
- **TDLib accepts one listener per process.** Create one `Kuthuri`.

## Before a release

- A test on an iPhone with a real account: photo access, iCloud originals, a night of background backup, Keychain after a restart
- An Apple Developer membership, signing, an app icon and the App Store's texts
- The App Store's questions on privacy and on encryption. The app encrypts files itself, with standard methods
- Apple's rule 5.2.2 wants an app that uses another service to be allowed to by that service's terms. The question to Telegram in
  [the terms review](../telegram/terms-review.md) is therefore needed here too

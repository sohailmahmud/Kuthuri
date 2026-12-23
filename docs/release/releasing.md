# Making a release

## Once

1. **Telegram credentials.** Create an API id and hash at <https://my.telegram.org/apps> with the publisher's own account.
   Anyone can read them out of the published app, so they are no secret from users, but do not commit them.
2. **Upload key.** Keep it and its password outside the repository, with a copy somewhere else:

   ```bash
   keytool -genkeypair -keystore ~/kuthuri-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
   ```

   With Play App Signing, which new apps must use, Google holds the key that users' devices check. If the upload key is
   lost or stolen, Google can replace it.
3. **`local.properties`**, which is not committed:

   ```properties
   telegram.apiId=123456
   telegram.apiHash=0123456789abcdef0123456789abcdef
   signing.storeFile=/home/me/kuthuri-upload.jks
   signing.storePassword=...
   signing.keyAlias=upload
   ```

   The key's own password is only needed as `signing.keyPassword` if it differs. A build server can have
   the same lines in `~/.gradle/gradle.properties` instead.
4. **TDLib from Telegram's source.** Takes from half an hour to a few hours, and again only when `tools/tdlib/build.sh` changes:

   ```bash
   tools/tdlib/build.sh
   ```

   The everyday build uses a third-party package of the same TDLib commit. That package handles the whole Telegram session,
   nobody can tell what went into it, and it contains OpenSSL 1.1.1w, which has had no public security fixes since September
   2023. The script uses OpenSSL 3.5, which is supported until 2030, and only downloads that match fixed checksums or commits.

## Each time

1. Raise `versionCode` in `androidApp/build.gradle.kts`, and `versionName` if users should see a new version. Google Play
   never accepts a code twice, even from a test track.
2. Write `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, at most 500 characters.
3. Run the tests in the [README](../../README.md#test), and the steps in [manual-test.md](../development/manual-test.md) on a phone.
4. Build:

   ```bash
   ./gradlew :androidApp:bundleRelease -Pkuthuri.tdlib.source=true
   ```

   It stops if credentials, key or the TDLib from source are missing, or if a library is not in
   `docs/legal/licenses.md`. The result is `androidApp/build/outputs/bundle/release/androidApp-release.aab`.
5. Install the release itself on a phone once. It is minified, and only this shows that it starts. Google Play's internal
   test track does it with the exact files users get.
6. Tag the commit, and keep `androidApp/build/outputs/mapping/release/mapping.txt` for that version. Reports that users share
   can only be read with it:

   ```bash
   $ANDROID_HOME/cmdline-tools/latest/bin/retrace mapping.txt report.txt
   ```

7. Upload to a test track first, then roll out to production in steps, such as 5%, 20%, 50% and all.

## If a release goes wrong

- Halt the rollout in Play Console. Those who have the version keep it.
- An older version cannot be put back over a newer one: raise `versionCode` and release the fix. The local database cannot
  go back to an earlier schema either. A lost or damaged database is rebuilt from Telegram.
- Never change the storage format so that the version before cannot read it. Users update their devices at different times.

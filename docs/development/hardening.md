# Hardening before release

What was tested, what it found, and what still needs a phone. All of it ran on a build machine. No phone, emulator or
Telegram account was available, so nothing here replaces [the manual test](manual-test.md).

## Problems found and fixed

| Problem | Now |
|---|---|
| The app would use a storage channel that other people could read or write in, for example one a stranger had handed over with the right description. | Only a channel without a public link or other members is used. Otherwise the app explains what to do. |
| A Keystore key that Android had made unusable crashed the app at every start. | It is replaced, and the user signs in again. |
| A full disk could crash the app at every start. | It says what is wrong and offers to try again. |
| A backup on a full device used up each file's attempts and then gave up on them. | Files wait for space without losing attempts, and smaller ones still go through. |
| A file above the size limit was copied whole before it was refused, however large. | Copying stops at the limit. |
| Downloading a file needed twice its size in free space. | It needs its size once, and is refused beforehand if there is no room. |
| A short interruption while reading the channel started the reading from the beginning. | Only the interrupted step is repeated. |
| The first frame of an 8K video could use up the app's memory, and the same backup would crash each time. | The frame is read small, and running out of memory only loses the preview. |
| Downloads cut off by a crash stayed in TDLib's cache. | TDLib's own clean-up is switched on. |
| A snapshot of a large library was held in memory as one text. | It is written and read as a stream. |
| Large text broke the labels of the navigation bar. | They shrink to fit. |

## Security

- **Permissions:** no broad storage access. Photo access is asked for only when choosing photo folders. No component can be
  started by other apps except the launcher screen and three of AndroidX's that need system permissions.
- **Files handed to other apps** are limited to restored files and opened vault files, one at a time.
- **Leaving the device:** cloud backup and device transfer are excluded for every kind of data. The app writes no log of its own, and
  TDLib logs only errors.
- **Untrusted input:** 30,000 damaged records, 20,000 damaged journal entries and 3,000 damaged ZIP files are read in each
  test run. None may do anything but be refused.
- **Libraries:** none of the 184 in the release build has a known vulnerability in the OSV database (23 December 2026).
  That does not cover what is compiled into TDLib. The third-party package contains OpenSSL 1.1.1w, unsupported since 2023, so
  releases use TDLib built by `tools/tdlib/build.sh` with OpenSSL 3.5. See [releasing.md](../release/releasing.md).
- **Vault:** see `VaultTest` for published test vectors and every kind of tampering.

## Recovery

`KillTest` kills the app at every single file, database and network operation of seven actions: upload, new version, download,
deletion, sync, removing old snapshots and backup. That is about 600 places. After each it starts again, and the test checks that nothing is lost,
stored twice or left behind, and that a second device agrees.

`LocalDataTest` covers an unreadable database, which is replaced and read again from the channel. Backup settings and changes
that had not been synced are lost in that case.

## Updates

`LocalDataTest` upgrades a filled database from each earlier version with Android's own database code, on Android 8 and 16.
SQLDelight also compares every upgraded schema with a new one.

## Performance

On the build machine, with 256 MB of memory. A phone is several times slower.

| What | Time |
|---|---|
| First read of a channel with 50,000 files, without the network | 8 s |
| Checking a folder of 50,000 unchanged files | 0.4 s |
| Sync without changes | 6 ms |
| Lists and searches among 100,000 files | 2 to 29 ms (the blueprint allows 200 and 500 ms) |
| Reading a snapshot with 200,000 settings | 0.7 s |
| Storing and restoring a file of 2,097,152,000 bytes, without the network | 2 s and 3 s |

Reading the channel takes one request for up to 100 files, so 50,000 files need at least 500 requests. How fast Telegram
allows those is unknown.

The largest file is only tested on request, because it needs about 5 GB of temporary space:

```bash
./gradlew :features:transfers:jvmTest --tests '*LoadTest*' -Pkuthuri.largeFiles=true
```

## Background work

`BackgroundTest` runs the real workers and stops them midway, refuses the foreground service, signs out, drops the connection
and asks for long pauses. It does not cover when Android really lets them run. Manufacturers differ in this, and only phones
can show it.

## Android versions and screens

The screen tests run on Android 8, 11, 13 and 16, plus a small screen with double-size text read from right to left, and a low
wide one. Native libraries are aligned for devices with 16 KB memory pages.

**Release builds:** without Telegram credentials the shrinker removes nearly the whole app, because it can never sign in. To check
a release build, always give it credentials, if only invalid ones. With them, the workers and TDLib's classes keep their names,
as they must. The shrunk app has not been started.

## Needs a phone

- Everything in [the manual test](manual-test.md), above all steps with a real account.
- A release build, started and used, on at least one device each with Android 8, 12 and 15 or later.
- Overnight backups on phones by Samsung and Xiaomi, which limit background work the most.
- Scrolling, start-up time and battery use with a large library.
- A real fingerprint, and a Keystore key lost by changing the screen lock.

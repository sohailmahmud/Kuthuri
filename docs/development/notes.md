# Design notes and open decisions

## Decisions

- **The transfer engine owns retries, not TDLib.** TDLib's message database is off, otherwise it would resend
  unfinished messages after a restart while the engine also retried them.
- **Uploads are staged first.** The file is copied into private storage and hashed in one pass, so the bytes sent are
  the bytes hashed, and a queued upload survives losing access to the original. The cost is temporary disk space equal
  to the file size. Automatic backup stages one file at a time, so it needs room for the largest file, not for all.
- **Retrying checks the channel first.** An upload can finish just before the app dies, so a retried job looks for its
  own version id among recent messages before sending again.
- **Content is found by hash.** Versions do not point at a remote object, so re-uploading lost content repairs every
  version that used it.
- **Losing the Keystore key means signing in again.** TDLib's database cannot be opened without it. The index is
  separate and is kept.

- **Search does not use FTS5.** Android's built-in SQLite leaves it out. Search matches parts of words in lower-cased
  names and tags, which also works for scripts that full-text tokenisers split badly, such as Bengali. With 100,000
  files it took under 25 ms on a build machine. Searching inside documents would need a bundled SQLite.
- **Deleting for good is a queue.** Files disappear at once, and their remote content is removed when online. See
  [the storage format](../telegram/storage-format.md#deleting-for-good).
- **Database upgrades are checked.** `verifySqlDelightMigration` upgrades each recorded schema and compares. After
  changing the schema, add a migration, then record the new version once it ships.
- **Settings are synchronised as values, not as commands.** Each has a timestamp and the newest wins, so entries can
  arrive in any order. Folders, tags and the file list are computed from them in one place, `SyncedState`, and nothing
  else may write those columns. `ConvergenceTest` checks with random offline edits that devices end up the same.
- **File content is never merged or overwritten.** Versions name the ones they were made from. Two made from the same
  one, or one made from a deleted one, are flagged until the user chooses, which adds a version and removes none.
- **Two devices may give files or folders in one place the same name.** Both keep it. Renaming one automatically would
  need every device to pick the same one, and would surprise the user of the other.
- **Snapshots leave out the file index**, which the blueprint lists. Each file's own message already carries it, so a
  copy could only disagree.
- **Only the device that made the newest snapshot removes old ones,** and keeps the two newest and any that may hold the last copy of
  a change. A test compares what a new device learns with and without the removed ones, after random edits and lost messages. An
  earlier version of the app does not notice that some are gone.
- **A backup is not a mirror.** Deleting a file on the phone never deletes its copy. A file the user deletes from the
  library is not backed up again until it changes on the phone.
- **Backup settings stay on the device.** Paths and folder permissions mean nothing on another one. What was backed up
  is remembered per source by path, size and modification time, so an unchanged library is checked without reading it.
- **Backups go to `Backups/<device>/<folder>`.** Moving or renaming that folder, or a file in it, is respected. After a
  reinstall photos are recognised by name and content wherever they are, and other files only in their folder.
- **A changed file becomes a version of the one last backed up,** not of the newest one. If another device changed the
  file in between, the user is asked to choose.
- **A profile's uploads are sent only by that profile's runs,** because it may be limited to Wi-Fi. Transfers the user
  started go first.
- **Photos are backed up with their location.** Android strips it unless `ACCESS_MEDIA_LOCATION` is granted, and a
  backup that loses data is worse. The backup screen says so.
- **Photo permissions are asked for only when choosing photo folders.** Other folders are opened one by one with the
  system's picker, which does not offer the storage's top level or the Download folder. Cloud folders that do not
  report file sizes are not backed up; nor are empty files.
- **The vault is a place of its own.** Its files have no folders, tags or versions, because those would be readable in the
  journal. Moving a library file into it is not offered: the readable copy would already have been in the channel.
- **The vault's key never changes.** Changing the password only makes a new encrypted copy of it, so files need not be
  uploaded again. The storage format says what that means for an old password.
- **Setting up a vault needs a connection,** so that two devices do not create different ones.
- **A file opened in another app is decrypted to a temporary file.** It is removed when the vault locks, which is a
  minute after the app leaves the screen, and when the app starts. Images are shown without writing them anywhere.
- **Sharing sends copies.** A file is downloaded and handed to another app. Links with an expiry, a password, a download
  limit or revocation need a server that enforces them, and the project has none. The private channel cannot give access
  to a single file.
- **Statistics of transfers start with this version,** and count only this device. What is stored remotely is an estimate
  from the local index.
- **The storage channel must be private.** Anyone else in it could read every file, or add records that this app would trust.
  The app stops with an explanation and does not make a new channel, which would look like losing everything.
- **An import is a backup that runs once,** into `Imports/<name>`. It can be interrupted, continues without sending
  anything twice, and reports each file that failed. Photos that a backup already stored are stored again as entries in
  the library, so that albums stay complete, but their content is not uploaded a second time.
- **ZIP files are read in place,** by a small reader of our own. Android's needs a path, which picked files do not have,
  and a library with the same class names as one inside Android could clash with it.
- **Takeout's year folders repeat album photos.** The copy in the year folder is left out if name, size and time match.

- **iOS runs the same Telegram code, not a second version of it.** TDLib gives Android Java classes and iOS JSON. A Kotlin copy of the
  classes that are used closes the gap, so what was tested for one is tested for both. The tests run through JSON as well.
- **Both apps have one design, each in its own toolkit.** It follows Apple's guidelines, is built with SwiftUI on iOS and Compose on
  Android, and its models are common code. Android keeps its back gesture, file pickers, share sheet and system font. Its symbols
  are drawn for this app, because Apple's may only be used on Apple's systems. `Look.kt` and `Page.kt` hold the parts that every
  Android screen is made of. The colours do not follow the wallpaper.
- **Android's sheets are part of the screen, not windows.** Several can lie on top of each other, and they share one message bar.
- **On iOS the app plans its own work.** `AutomaticWork` works out what is due from the database each time, so it does not matter when
  iOS stops or wakes it.

## Open before release

Each of the first four changes what users get, so the publisher chooses. The suggestion is to release without them.

- **Importing from an existing Telegram channel** is not built. It would read messages of a channel the user picks, which
  needs rules for whose content that is and how much to load. *Suggestion: later, once Telegram has answered. Exports of a chat can
  already be imported.*
- **Journal encryption.** The blueprint asks for an encrypted journal. A second device could only read one with a key
  the user carries over, which is the recovery key of the security phase. The vault now has such a key, but not every user
  has a vault. Until then folder and tag names are as
  readable to Telegram as file names already were. *Suggestion: later, and only for those who have a vault. Encrypting it for everyone
  would mean that losing a key loses the order of all files.*
- **Version retention.** The blueprint lists it under backup. Every version is kept until the file is deleted for good.
  Removing old ones needs a deletion record that other devices do not take for a deleted file. *Suggestion: keep all, and later let the
  user remove old ones by hand. Nothing is lost by itself that way.*
- **Local index encryption.** The index is protected by the app sandbox and by the encryption Android applies to all app
  data. The blueprint asks for encrypted sensitive metadata. Vault details already are. For the rest it would take a
  bundled SQLite with encryption, which adds several megabytes and has to be tested on phones. *Suggestion: leave it.*
- **Foreground time limit.** Android 15 and later limit `dataSync` foreground services to 6 hours a day. "Back up now" does not
  use one from Android 14: `BackupJob` is a job for transfers that the user started, which has no such limit. Imports and files added
  by hand still do. Scheduled runs usually may not start a foreground service at all and get about ten minutes at a time, so a file
  that takes longer needs "Back up now". **`BackupJob` was written without Android's build tools. It has to be compiled, get a test in
  `BackgroundTest`, and be tried on a phone.**
- **Google Play's photo policy.** The declaration is written, in [store.md](../release/store.md). Google decides.
- **Telegram terms.** Reviewed in [terms-review.md](../telegram/terms-review.md). Whether Telegram accepts an app that only stores
  files is a question for Telegram itself. [A draft of it](../telegram/question.md) is ready.
- **Apple's question about encryption** needs a judgement. See [app-store.md](../release/app-store.md).

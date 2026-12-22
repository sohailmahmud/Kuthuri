# Design notes and open decisions

## Decisions

- **The transfer engine owns retries, not TDLib.** TDLib's message database is off, otherwise it would resend
  unfinished messages after a restart while the engine also retried them.
- **Uploads are staged first.** The file is copied into private storage and hashed in one pass, so the bytes sent are
  the bytes hashed, and a queued upload survives losing access to the original. The cost is temporary disk space equal
  to the file size. Automatic backup may want to avoid that for large videos.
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

## Open before release

- **Folders, tags, favorites, renames and trash exist only on the device.** They are not yet published to the channel,
  so reinstalling loses them, although the files survive. Phase 5 adds the event journal that carries them.

- **TDLib binary.** It comes from the third-party `tdlibx` package on JitPack. That code handles the user's whole
  Telegram session, so release builds should use a binary built from Telegram's source.
- **Local index encryption.** The index is protected only by the app sandbox. The blueprint asks for encrypted
  sensitive metadata.
- **Foreground time limit.** Android 15 and later limit `dataSync` foreground services to 6 hours a day. The backup
  phase should consider user-initiated data transfer jobs.
- **Telegram terms.** Using Telegram as file storage needs review against its API terms before release.

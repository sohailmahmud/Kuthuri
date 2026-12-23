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
- **Settings are synchronised as values, not as commands.** Each has a timestamp and the newest wins, so entries can
  arrive in any order. Folders, tags and the file list are computed from them in one place, `SyncedState`, and nothing
  else may write those columns. `ConvergenceTest` checks with random offline edits that devices end up the same.
- **File content is never merged or overwritten.** Versions name the ones they were made from. Two made from the same
  one, or one made from a deleted one, are flagged until the user chooses, which adds a version and removes none.
- **Two devices may give files or folders in one place the same name.** Both keep it. Renaming one automatically would
  need every device to pick the same one, and would surprise the user of the other.
- **Snapshots leave out the file index**, which the blueprint lists. Each file's own message already carries it, so a
  copy could only disagree.

## Open before release

- **Journal encryption.** The blueprint asks for an encrypted journal. A second device could only read one with a key
  the user carries over, which is the recovery key of the security phase. Until then folder and tag names are as
  readable to Telegram as file names already were.
- **Old snapshots stay in the channel.** They are small, but nothing removes them.
- **Version retention.** Every version is kept until the file is deleted for good.
- **TDLib binary.** It comes from the third-party `tdlibx` package on JitPack. That code handles the user's whole
  Telegram session, so release builds should use a binary built from Telegram's source.
- **Local index encryption.** The index is protected only by the app sandbox. The blueprint asks for encrypted
  sensitive metadata.
- **Foreground time limit.** Android 15 and later limit `dataSync` foreground services to 6 hours a day. The backup
  phase should consider user-initiated data transfer jobs.
- **Telegram terms.** Using Telegram as file storage needs review against its API terms before release.

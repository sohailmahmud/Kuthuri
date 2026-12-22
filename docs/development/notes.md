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

## Open before release

- **TDLib binary.** It comes from the third-party `tdlibx` package on JitPack. That code handles the user's whole
  Telegram session, so release builds should use a binary built from Telegram's source.
- **Local index encryption.** The index is protected only by the app sandbox. The blueprint asks for encrypted
  sensitive metadata.
- **Full-text search.** Android's built-in SQLite does not include FTS5, which the blueprint specifies. Phase 3 needs
  a bundled SQLite or FTS4.
- **Foreground time limit.** Android 15 and later limit `dataSync` foreground services to 6 hours a day. The backup
  phase should consider user-initiated data transfer jobs.
- **Telegram terms.** Using Telegram as file storage needs review against its API terms before release.

# Telegram storage format, version 1

Everything a device needs to rebuild its index is in the user's private channel.

## Channel

A private channel created by the signed-in user, whose description contains `kuthuri-storage-v1`. Devices find it by
that marker and by ownership, so it can be renamed or archived. If several match, the one with the lowest id is used.

## Messages

| Kind | Telegram message | Meaning |
|---|---|---|
| Object | Document, with the manifest as caption | File content and the version it was uploaded for |
| Reference | Text message holding the manifest | Another version whose content is the object with the same hash |

References are what let duplicate content be stored once while every file name still reaches other devices.
Messages that do not parse as a manifest are ignored.

## Manifest

The line `#kuthuri`, then one line of JSON. All ASCII, at most 1024 characters (the caption limit without Premium).

| Key | Value |
|---|---|
| `v` | Format version, `1`. Readers skip versions they do not know |
| `k` | `o` for object, `r` for reference |
| `f`, `r`, `d` | File, version and device UUIDs |
| `n` | File name, UTF-8 in unpadded URL-safe Base64, because Telegram strips or normalises some Unicode |
| `t` | MIME type |
| `h` | SHA-256 of the content, lower-case hex |
| `s` | Size in bytes |
| `c`, `m` | Created and (optional) modified time, UTC epoch milliseconds |

## Privacy

Content and manifests are **not encrypted** by the app in this version. Telegram can read them. Encrypted manifests
and the encrypted vault are later phases.

## Limits

- 2,097,152,000 bytes per file (4000 parts of 512 KiB). Larger files would need chunking.
- Empty files are refused, because Telegram does not accept them.

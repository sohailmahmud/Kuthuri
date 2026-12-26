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
| Tombstone | Text message holding the manifest | The listed versions of a file were deleted for good |
| Journal entry | Text message, or document with the manifest as caption | One device's changes to how files are organised |
| Snapshot | The same | The organisation as a whole, so a new device need not read every entry |

A photo or video object carries a JPEG preview of at most 320 pixels as the document's thumbnail.

References are what let duplicate content be stored once while every file name still reaches other devices.
Messages that do not parse as a manifest are ignored.

## Manifest

The line `#kuthuri`, then one line of JSON. All ASCII, at most 1024 characters for files (the caption limit without Premium)
and 4096 for the others.

| Key | Value |
|---|---|
| `v` | Format version, `1`. Readers skip versions they do not know |
| `k` | `o` for object, `r` for reference, `d` for tombstone, `e` for journal entry or snapshot |
| `f`, `r`, `d` | File, version and device UUIDs |
| `n` | File name, UTF-8 in unpadded URL-safe Base64, because Telegram strips or normalises some Unicode |
| `t` | MIME type |
| `h` | SHA-256 of the content, lower-case hex |
| `s` | Size in bytes |
| `c`, `m` | Created and (optional) modified time, UTC epoch milliseconds |
| `x`, `w`, `y`, `l` | Optional: time taken, width, height, and duration in milliseconds |
| `p` | Optional: the versions this one was made from |
| `z` | Only for files in the vault: their sealed details, see below |

A tombstone has only `v`, `k`, `f`, `d`, `c`, and in `r` a list of at most 90 version ids. Longer lists take several. Location data found in photos is never put in a manifest, though the
photo itself is stored unchanged.

## Deleting for good

1. Scan the channel, in case another device has started sharing the content.
2. Publish the tombstone.
3. Delete each object whose content no other file uses.

An object stays if another file still uses it, even though its own manifest names the deleted file. If the scan shows
that another device has changed the file or its folder since, the deletion is called off and the file stays in the
trash. A version not listed in the tombstone survives and is flagged for the user.

One gap remains: a device that starts sharing the content between steps 1 and 3 can still lose it.

## Journal

| Key | Value |
|---|---|
| `d` | Device UUID |
| `q` | The entry's number, counting from 1 for each device. 0 marks a snapshot |
| `b` | The payload in unpadded URL-safe Base64, if it is at most 2900 bytes |
| `h`, `s` | Otherwise, the SHA-256 and size of the payload, which is the document |

The payload is gzipped JSON. `c` is a list of changes; a snapshot also has `q`, the number of the last entry of each
device it covers. A change has an entity UUID `e`, property `p`, value `v` (empty for none), stamp `t` and device `d`:

| Property | Value |
|---|---|
| `f.folder`, `f.name`, `f.favorite`, `f.trash` | A file's folder, name, and whether it is a favorite or in the trash (`1`) |
| `f.tag.` + lower-cased tag | The tag as written |
| `d.parent`, `d.name`, `d.trash`, `d.deleted` | The same for a folder. `d.deleted` is for good |
| `v.name` | A device's name |
| `k.password`, `k.recovery` | The vault's key, encrypted. The entity is the vault's id |

For each entity and property the highest stamp wins, then the highest device id. A stamp is the time in milliseconds,
moved forward if needed to exceed every stamp its author has seen, so wrong clocks cannot undo a later change.
Applying changes twice or in another order gives the same result. Readers keep properties they do not know.

What the user sees is computed from these values: a folder whose parent is gone is shown at the top level, and of
folders moved into each other the most recently moved one is.

A device and entry number together identify an entry. After an interruption an entry may be stored twice under one
number. A skipped number means an entry is missing: the reader then reads the whole channel, and if that does not help,
the next snapshot repairs it. Each device publishes a snapshot after 100 entries without one. A snapshot is a single
message, so it is stored either whole or not at all, and it is ignored unless its hash matches.

A device removes old snapshots once it has read back a newer one of its own. The two newest always stay. An older one goes only
if the newest covers, for every device, at least the entries the older one covers; otherwise it may hold changes of an entry that
is gone. Entries, files and tombstones are never removed this way, so a reader must work without any particular snapshot.

## Vault

A vault has a random 256-bit key. All encryption is AES-256-GCM with 12-byte nonces and 16-byte tags, and all derivation
from the key is HKDF-SHA-256. Binary values in text are unpadded URL-safe Base64.

| Value | Layout |
|---|---|
| `k.password` | Version `1`, Argon2id memory in KiB, passes and lanes (4 bytes each), 16-byte salt, nonce, encrypted key |
| `k.recovery` | Version `1`, nonce, encrypted key. The wrapping key is derived from the 160-bit recovery key |
| `z` | Vault id (16 bytes), nonce, then encrypted JSON: name `n`, type `t`, modified time `m`, the file's salt `s` |

The document is `KVF1`, a 32-byte salt from which the file's own key is derived, and the content in chunks of 64 KiB,
each with a tag. A chunk's nonce is 7 zero bytes, its number in 4 bytes, and 1 for the last chunk or else 0. The header is
authenticated with every chunk. Chunks therefore cannot be reordered, dropped, or moved between files.

The manifest of such a file has an empty name, the type `application/octet-stream`, no modified time and no preview.
`h` and `s` are those of the encrypted document. If two devices create a vault at the same moment, the lower id is used.

## Privacy

Content, manifests and the journal are **not encrypted** by the app, except for files in the vault. Telegram can read
them. Of files in the vault Telegram sees their number, sizes and when they were added.

Changing the vault's password does not change its key. The entry with the old copy stays in the channel's history, so
someone who has both that copy and the old password can still open the vault. Anyone with access to the channel can try to
guess the password on their own hardware, which is why its strength matters.

## Limits

- 2,097,152,000 bytes per file (4000 parts of 512 KiB). Larger files would need chunking.
- Empty files are refused, because Telegram does not accept them.

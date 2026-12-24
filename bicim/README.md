# Sekuvo shared formats

This folder is the contract between the Android app (`app/`) and the iOS app
(`ios/`). Everything that leaves a device — a `.vaultbak` backup, a transfer
envelope from `aktar.html`, a QR frame — must open on both platforms, byte
for byte.

The contract is enforced, not described: both test suites read the same
values from `vektorler/`, and a third implementation (Python's
`cryptography`, in `uret.py`) produces them.

| File | What it pins |
|---|---|
| `vektorler/kdf.json` | key derivation |
| `vektorler/aesgcm.json` | sealing, including a tampered blob that must fail |
| `vektorler/zarf.json` | envelopes, their decrypted entries, wrong-password and invalid cases |
| `vektorler/qr.json` | QR frames: multi-frame, single-frame, plain, unparsable and inconsistent sets |
| `vektorler/ikon.json` | the entry `icon`: PNGs a reader must decode, with the hash of their pixels, and malformed ones it must refuse |

Tests: Android `app/src/test/.../backup/OrtakBicimTest.kt` and
`.../ikon/IkonBicimiTest.kt` (`./gradlew testDebugUnitTest`), iOS
`ios/SekuvoCore` (`swift test`). Regenerate with `python3 bicim/uret.py`; salts and IVs are
fixed, so the output is identical on every run and any diff in git means the
format changed.

## 1. Key derivation

PBKDF2-HMAC-SHA256, 32-byte key, 16-byte random salt. The iteration count
travels with what it protects (the envelope's `kdf.iterations`, the
on-device wrap), so every file opens with the count it was written with:

| Writer | Iterations |
|---|---|
| the apps: backups, the master-password wrap (since 1.3) | **600,000** |
| `aktar.html` and `tools/vault-clip.py` after v1.0.0 | **600,000** |
| the apps before 1.3; the tools at v1.0.0 | 310,000 |
| the PIN wrap (§6): fixed, its count is not stored | 310,000 |

Readers accept 10,000–1,000,000 iterations and reject anything else (a
hostile envelope must not lock the device in a long derivation). A missing
`iterations` reads as 310,000, the count every writer used before 1.3.
Raising the writers' count never breaks a reader: an old app opens a new
backup, a new app opens an old one.

The apps warn, and do not refuse, when a backup password is weak: shorter
than 16 characters (Unicode code points) or made of a single kind of
character (lowercase, uppercase, a letter without case, digit, other). For
ASCII this is the rule `aktar.html` and `vault-clip.py` apply before
uploading to the relay.

The password enters as its **UTF-8 bytes**. Android's `PBEKeySpec` agrees for
ASCII; non-ASCII passwords are not yet measured on the Android runtime, which
is why `aktar.html` asks for an ASCII transfer password and why the vectors
carry ASCII passwords only.

## 2. Sealing

AES-256-GCM, 12-byte random IV, 128-bit tag.

```
blob = iv (12 bytes) || ciphertext || tag (16 bytes)
```

A blob of 12 bytes or less, a wrong key and a modified byte all fail the same
way: no plaintext.

Envelopes and backups (§3) carry no associated data. On-device storage (§6)
binds every seal to its place with associated data: the AAD is the UTF-8
bytes of a path such as `sekuvo/v2/tags/<uid>/name`, and a seal opened with
any other AAD, or with none, fails like a wrong key. `vektorler/aesgcm.json`
pins both kinds (`vektorler` without AAD, `aad` with).

## 3. Envelope

Used by `.vaultbak` backups, `aktar.html`, `tools/vault-clip.py` and the QR
payload. UTF-8 JSON:

```json
{
  "app": "vault",
  "version": 1,
  "kdf": { "algo": "PBKDF2WithHmacSHA256", "iterations": 600000, "salt": "<base64, 16 bytes>" },
  "cipher": "AES-256-GCM",
  "data": "<base64 of blob>"
}
```

Readers:

- strip U+FEFF, U+200B and U+200E, trim, and keep the text from the first
  `{` to the last `}` (text pasted from a browser often carries invisible
  characters);
- refuse more than 16 MiB;
- require `"app": "vault"`; `version` and `cipher` are written but not
  checked;
- report two different failures: **wrong password** (the tag does not verify)
  and **invalid format** (anything else).

Base64 is the standard alphabet with padding; readers also accept it
without padding.

## 4. Payload

The decrypted `data` is a JSON object:

```json
{ "entries": [ … ], "tagDefs": [ … ] }
```

### Entry

| Key | Type | When missing |
|---|---|---|
| `type` | `LOGIN` · `EVERYDAY` · `CARD` · `NOTE` | — ; an unknown value reads as `NOTE` |
| `title` | string | `""` |
| `createdAt`, `updatedAt` | epoch milliseconds | the time of import |
| `quick` | bool — usable on the keyboard while the vault is locked | `false` |
| `sortIndex` | int — the user's priority number, 0 = none | `0` |
| `noteKind` | `GENEL` · `BETIK` · `ANAHTAR` · `PARMAK_IZI` · `KURTARMA` · `YAPILANDIRMA` | `GENEL`; unknown reads as `GENEL`; written only when not `GENEL` |
| `anchor` | bool — the tool anchor (SHA-256 of `aktar.html`), hidden from the list | `false`; written only when `true` |
| `tags` | array of tag **names** (ids are device-local) | `[]`; written only when non-empty |
| `data` | object, below | `{}` |

An entry whose body is over 256 KiB (262,144 bytes) is refused on import.
The apps measure the JSON they seal for the entry, the `data` object with
`title` added, as they write it; both platforms write `/` as `\/`. A
writer whose JSON leaves `/` unescaped (Python's `json`, `JSON.stringify`)
counts each `/` twice to measure the same size, as `aktar.html` and
`tools/vault-clip.py` do.

A vault keeps at most one tool anchor, and only a full restore ("replace
all") brings one: the newest `anchor` entry in the payload. An import that
adds entries ignores `anchor` entries and leaves the vault's anchor as it
is. Such payloads usually come from the computer-side tool, and the anchor
is what checks that tool. A payload with no entries besides anchors is
empty and changes nothing.

### `data`

String fields, each written only when non-empty and read as `""` when
missing: `username`, `password`, `url`, `cardholder`, `cardNumber`,
`expiry` (`MMYY`), `cvv`, `iban`, `notes`, `fullName`, `phone`, `email`,
`address`.

| Key | Shape |
|---|---|
| `custom` | `[{"label", "value", "type"?}]`; entries with an empty label are dropped; `type` is one of `text` · `password` · `email` · `phone` · `url` · `number` · `multiline`, omitted for `text`, unknown reads as `text` |
| `passwordChangedAt` | epoch ms, written only when > 0 |
| `brand` | institution logo chosen by the user: a catalog id from `markalar/katalog.json`, or `none` for no logo; omitted = automatic (matched from `url`, then `title`; rule in `markalar/README.md`). An id the reader does not know falls back to automatic. Written only when non-empty |
| `icon` | the user's own picture for the entry, drawn instead of the logo: standard base64 (with padding) of a PNG. Writers write a 128×128 square re-encoded from the cropped picture, so no metadata of the photo survives. Readers decode it with their own code, never with a system image decoder, and accept only this subset: square, side 16–256; bit depth 8, colour type 2 (RGB) or 6 (RGBA), no interlace; chunks exactly `IHDR`, then one or more consecutive `IDAT`, then `IEND`, every CRC checked and nothing after `IEND`; the zlib stream inflates to exactly side × (1 + side × channels) bytes; filter types 0–4; at most 300,000 bytes of PNG. A value the reader cannot read is not drawn (the `brand` rule applies) and is kept unchanged when the entry is saved. Choosing a logo clears it. Written only when non-empty |
| `passwordHistory` | `[{"value", "changedAt"}]`, newest first; entries with an empty value are dropped. `changedAt` is when that password was set, its `passwordChangedAt` at the time; if that was unknown (0), the moment it was replaced. 0 means unknown |

### Tag definition

`{"name", "color", "icon"?}`. `color` is ARGB as a **signed** 32-bit integer
(`0xFF4FC3F7` → `-11549705`). `icon` is one of the twenty keys in
`TagIcons`; an unknown key reads as no icon. Only tags used by the exported
entries are written.

### Compatibility rule

Fields are only ever **added**. An old reader skips what it does not know; a
new reader fills what an old file lacks with the defaults above. The
envelope `version` stays 1.

## 5. QR frames

```
VLT1|i/n|F|data
```

- `i`, `n`: 1-based frame number and total, `1 ≤ i ≤ n ≤ 512`.
- `F`: `Z` = raw DEFLATE (RFC 1951, no zlib header) then base64; `P` =
  base64 of the UTF-8 text. Writers compress and fall back to `P` when
  compression does not shrink the text.
- `data`: this frame's slice of the base64 text, 1,200 characters per frame.

Readers collect frames in any order and assemble only a complete, consistent
set: every frame present, the same `n` and the same `F` everywhere.
Inflation stops at 4 MiB (zip bomb). The assembled text is an envelope (§3).

## 6. On-device keys (for reference, not exchanged)

A random 32-byte `dataKey` seals each entry's `data` JSON and, since 1.3,
its title (§2, "Storage format 2" below). A `KEK` derived from the master
password (§1) seals the `dataKey`. Each platform
stores the wrapped key its own way, together with its salt and iteration
count. A wrap written with fewer iterations than today's (a vault created
before 1.3) is rewritten with a new salt and 600,000 iterations the next
time the vault is opened with the master password; biometric unlock never
sees the password, so it cannot do this. Biometric unlock and the optional
PIN wrap the same `dataKey` again; the PIN is always derived with 310,000
iterations, because neither the PIN wrap nor its check blob records a count.
The master password always opens the vault on its own, so a backup needs
nothing but the file and its password.

### Storage format 2 (since 1.3)

Nothing that names an account is stored in clear. Each row gets a `uid`: 16
random bytes as 32 lowercase hex characters, fixed for the row's life.

| Column | Sealed with | AAD |
|---|---|---|
| `entries.blob`: the `data` JSON (§4) plus `"title"` | `dataKey` | `sekuvo/v2/entries/<uid>/blob/<type>/<anchor 0 or 1>` |
| `entries.quickBlob` (Android keyboard copy): the same plaintext | quick-access Keystore key | `sekuvo/v2/entries/<uid>/quick/<type>` |
| `tags.nameBlob`: the tag name, UTF-8 | `dataKey` | `sekuvo/v2/tags/<uid>/name` |
| `usage_log.blob` (Android) | `dataKey` | `sekuvo/v2/usage_log` |
| `usage_buffer.blob` (Android) | quick-access Keystore key | `sekuvo/v2/usage_buffer` |

`entries.title` and `tags.name` stay empty. A seal moved to another row,
column or table does not open, and neither does an entry whose `type` or
`anchor` column was changed. Type, note kind, flags, order, tag ids and dates
stay in clear: the list cannot be drawn before unlocking anyway, so it is
built in memory from the opened rows.

A row with an empty `uid` is format 1: title or tag name in clear, no AAD
(usage-log rows are told apart by trying the AAD first). Such rows are read
as before and rewritten in format 2, all in one transaction, the first time
the vault is unlocked; the database file is then rewritten (`VACUUM`) so
that the cleared titles do not linger in free pages. A row that cannot be
opened is left as it is. Backups are not affected.

## Changing the format

1. Change `uret.py` and this file together.
2. Regenerate: `python3 bicim/uret.py`.
3. Both test suites must pass, and an old file must still open: add fields,
   never repurpose one.

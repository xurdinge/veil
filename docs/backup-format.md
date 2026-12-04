# Veil backup format v1

Backups are created through **Settings → Data and clearing → Backup and restore**. They work offline and use a user password, independent of Android Keystore, so a different installation can restore them. There is no password reset.

## Included data

The explicit preference allowlist is `Prefs.BACKUP_KEYS`. It covers search engines and shortcuts, menu layout, appearance and language, reader preferences, player gestures, download/export behavior, sniffing, privacy switches, the selected icon and the sanitized custom icon image. Ordinary bookmarks include their group names. Downloads, open tabs, history, translation models, ad-filter caches, permissions, update timestamps and other runtime state are excluded. Android document-tree grants are installation-specific: export directories must be selected on the destination device. Restoring does not erase a valid local export directory; automatic export stays disabled without one.

Ad blocking configuration is always included in ordinary backups. The optional v1 `ubo` object contains enabled and imported subscription lists, custom filters (including picked elements), trusted sites, automatic-update preferences, permanent dynamic rules and other uBO user/advanced settings. The app-wide ad blocking switch remains part of the ordinary preferences. Downloaded filter bodies, compiled caches, counters, temporary rules and request logs are excluded. Merge unions subscription selections, custom-rule lines, trusted sites and permanent rules; incoming scalar settings win. Replace restores the included configuration. Older backups missing this section leave the current uBO configuration intact. An open cover space never reads or backs up ordinary uBO settings. Restore validates the section before writes and snapshots the current configuration for rollback.

Remembered per-site browser identities are opt-in. Retained-login domains are always included as configuration. Ordinary first-party cookies on the explicit search-settings allowlist are included; currently this is Yandex `my`, `yp` and `yandex_gid`. Login cookies are excluded unless **Include saved login cookies** is selected, and then only cookies under the retained-login domains are included. No private-store, partitioned, HTTP authentication, password-manager or local-storage credentials are exported. A server may expire or revoke restored sessions.

Cookie retention has three explicit modes: all, selected sites, and none. Selected mode always uses the ordinary persistent store, including with an empty list, and clears unlisted ordinary cookies and storage at startup/exit and automatic clearing. None uses ephemeral new ordinary tabs and ignores the retained-site list. Private containers and extension storage are excluded from the storage-clearing API. Clear all also clears selected website data; search-settings cookies retain their existing exceptions. The optional `cookie_mode` preference extends v1 without changing the binary format; old v1 files derive the mode from `keep_cookies` and their retained-site list. New backups retain that legacy boolean for schema compatibility.

Download rules (`download_wifi_only`, `download_simultaneous`, `download_connections`, `download_megabytes`) are optional v1 settings with validated ranges. Older backups remain valid without these fields. Site-data inventories and size estimates are never backed up.

Private bookmarks require an unlocked space and a separate opt-in when creating a backup; the ordinary backup page and settings search omit this option while locked. No private keys or downloads are included. After successful backup-password verification, preview includes private bookmark counts even on a fresh installation. Restore then opens the existing hidden setup sheet to create or unlock a destination space. Decrypted private content is never silently discarded because the destination is locked or missing.

`clear_unretained_on_leave` is an optional v1 boolean setting. Missing fields keep the current local preference, so older backups remain readable.

## Binary layout

Backups created while the cover space is open are restricted to that space. This optional v1 schema uses public JSON `{"v":1,"scope":"private"}` and stores only that space’s bookmarks in the existing private slot. No ordinary settings, bookmarks, cookies, credential sites or icons are read. Restore modifies only the currently unlocked space; previews omit global counts. Changing spaces while creating a backup invalidates the result. No passphrase, slot key, decoy configuration or download is exported. Older app versions reject this schema instead of treating it as an ordinary configuration backup.

All integers are unsigned-width big-endian integers, validated before allocation or key derivation.

| Offset | Length | Field |
| --- | --- | --- |
| 0 | 8 | `VEILBAK` followed by NUL |
| 8 | 4 | format version, 1 |
| 12 | 4 | Argon2id memory, 65536 KiB |
| 16 | 4 | Argon2id iterations, 3 |
| 20 | 4 | Argon2id lanes, 1 |
| 24 | 16 | fresh random salt |
| 40 | 12 | fresh random AES-GCM nonce |
| 52 | variable | encrypted padded body, then the 16-byte GCM authentication tag |

Argon2id v0x13 derives 32 key bytes from the password. AES-256-GCM authenticates the complete 52-byte header as additional authenticated data. V1 rejects other KDF parameters before running Argon2, preventing untrusted files from requesting arbitrary memory or CPU work.

The authenticated plaintext contains a 4-byte public gzip length, gzip-compressed UTF-8 public JSON, a **fixed 2 MiB private slot**, then random bytes rounding the plaintext to a 64 KiB multiple. The private slot begins with a 4-byte private gzip length followed by compressed private JSON and random fill. When private bookmarks are excluded the length is zero and the remaining slot is random. Private presence and bookmark count do not change file size for identical public contents. No private flag or count is stored in public JSON. Both empty and populated private exports use the same slot. An oversized private section is rejected, never silently truncated.

Maximum file size is 12 MiB; each decompressed JSON section is limited to 8 MiB. JSON nesting, collections, strings, images, URLs, settings types/ranges and cookie scopes are checked before mutation. Bad passwords, tampering and unsupported formats fail before any settings are written.

## Restore behavior and memory

Preview precedes all writes. Merge retains the first bookmark for each exact URL, combines private bookmarks and site lists, maps colliding custom-engine IDs and deduplicates shortcuts. Both merge and replace apply scalar settings. Replace overwrites only included collections; an excluded identity/private section is left alone. The existing private download index is preserved. Restore snapshots affected data and attempts rollback if a write/helper operation fails; a filesystem failure can also prevent rollback, so it is not a cross-file database transaction.

SAF providers receive only ciphertext. `pickingFiles` prevents automatic clearing and vault locking while a system picker is open. Password widgets disable autofill, saving and personalized learning. Password `CharArray`s, crypto keys, owned plaintext/compression byte buffers and icon buffers are wiped in `finally` blocks. Leaving the backup page or backgrounding the app clears editable passwords and releases previews. No plaintext temporary files are created. Android, the JVM, JSON and crypto providers may allocate internal immutable objects; deterministic erasure of every internal heap copy is not possible. The app does not claim otherwise.

The custom image is restored locally. Creating a new launcher shortcut still uses Android's normal confirmation flow; a backup does not bypass it.

## Checks

`BackupCodecTest` checks portability, authentication failures, parameter rejection, randomization, padding/private-slot invariance and owned-buffer wiping. `BackupIntegrationTest` checks merge/replace, schema rejection, cookie opt-in, private locking, stored settings and session preservation. `BackupUiTest` covers six locales, the existing UI styles, return navigation and SAF lifecycle protection. `node tools/test_backup_cookies.cjs` exercises the extension's cookie selection and private-store isolation without a browser or network.

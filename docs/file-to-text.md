# File-to-Text (FTT) — transferring files as chat text · Spec v1

Status: **experimental**, implemented in the Android app "MeineSchule Expressive". This document is written so that an AI agent / developer can re-implement the feature in the **web app** (or any other client) and stay **wire-compatible**. Everything is plain MeineSchule.digital Messenger API usage (`Messenger/Chat/{id}/Create`, `/Items`, `/Delete`, `Messenger/Chat/Create`, `/Info`, `/MarkAsRead`) — **no server changes**.

Reference implementation (JS, dependency-free, verified against the Android/Kotlin and Python implementations): `docs/examples/filetext.js`. Test vectors: §12. If this text and the vectors disagree, the **vectors win**.

---
## 1. Goals / non-goals
* Send **any file** (any bytes, any type) through the Messenger as **text only** — bypassing the attachment type/size rules.
* Use (nearly) the whole Unicode range per character, including control characters. Measured on the live server (Nov 2026): **all tested classes survive unchanged** (NUL, C0/C1 controls, CR/LF, U+2028/2029, zero-width, bidi controls, noncharacters FFFE/FFFF/FDD0, private use incl. astral, astral planes, combining marks, `< > & " '`, backslash, leading/trailing space) and a **single message of ≥ 384 000 code points** was accepted and returned byte-identical. No server-side normalisation was observed.
* Clients must **always recognise** FTT messages when *receiving* (even if the user never enabled the feature). *Sending* is an opt-in experimental setting.
* The main chat must stay clean: file parts live in a hidden **helper chat** ("shadow chat"); the main chat only gets a short **reference message**. Files are **never auto-downloaded**.
* Non-goals: encryption, confidentiality (anyone in the chat can read the parts), resume of interrupted uploads, deduplication.

## 2. Constants
| Name | Value |
|---|---|
| `START` | `U+27E6` + `MSDF:` → `⟦MSDF:` |
| `HEAD_END` | `U+27E7` `⟧` |
| `END` | `U+27E6` + `/MSDF` + `U+27E7` → `⟦/MSDF⟧` |
| `SHADOW_PREFIX` | `⟦MSDF-CH:` |
| `REF_START` | `⟦MSDF-REF:` |
| default code points per part message (`partCp`) | **1500** (user setting, 500 … 3 000 000) |
| default max file size | **20 MB** (user setting 1 … 100 MB) |
| max parts per file | **5000** |
| default for "send files as text" | **off** (receiving is always on) |

## 3. Binary container (before text encoding)
All integers big-endian.
```
offset  size  field
0       4     dataLen    uint32, length of file data in bytes
4       1     nameLen    uint8, byte length of UTF-8 file name (name truncated to 200 bytes)
5       n     name       UTF-8 (sanitised file name, no path)
5+n     dataLen  data    the file bytes
5+n+dataLen 4 crc32      CRC-32 (IEEE 802.3 / zlib / java.util.zip.CRC32) over ALL preceding bytes (offset 0 .. 5+n+dataLen-1)
```
Call this byte string `all`.

### 3a. Container v2 (optional Deflate compression, added Nov 2026)
If compressing the data saves ≥ 3 % **and** ≥ 16 bytes, a sender uses v2; otherwise it MUST write the v1 layout above (so old clients keep working for incompressible files).
```
0   4   storedLen   uint32 = length of the STORED (compressed) data
4   1   0xFE        marker (v1 nameLen is ≤ 200, so 0xFE is unambiguous)
5   1   flags       bit 0 = data is raw Deflate (RFC 1951, no zlib/gzip header; JS CompressionStream('deflate-raw'), Java Deflater(level, nowrap=true), Python zlib wbits=-15)
6   1   nameLen
7   n   name        UTF-8
7+n storedLen  data (compressed if flag bit 0)
…   4   crc32       over ALL preceding bytes (of the stored form)
```
Receivers: if byte 4 is `0xFE` parse v2, else v1; after CRC check inflate if flag bit 0 (reject if the output exceeds 512 MB → "broken"). Clients that do not know v2 read the 0xFE as a name length and report the file as corrupt (checksum/length mismatch) — acceptable, no garbage file is produced. Unknown flag bits: ignore. Compression is skipped for data < 64 bytes.

## 4. Text encoding: 20 bits per code point
1. Read `all` as a bit stream (MSB first). Cut it into **20-bit groups** `v` (0 … 1 048 575). The last group is **zero-padded on the right**. (Padding bits are ignored when decoding because `dataLen` defines the end.)
2. Map each group to a Unicode code point, **skipping the surrogate hole** U+D800–U+DFFF (not representable in UTF-8/JSON):
   * `cp = v` if `v < 0xD800`
   * `cp = v + 0x800` otherwise (result range U+E000 … U+1007FF)
3. Decode is the inverse: `cp < 0xD800 → v = cp`; `0xE000 ≤ cp` and `cp − 0x800 < 2^20 → v = cp − 0x800`; **anything else (surrogates, > U+1007FF) = corrupt → "broken"**.

Efficiency: 20 bit / code point = 2.5 file bytes per character (Base64: 0.75). In UTF-8 a character is mostly 4 bytes, so the wire size is larger than Base64's; the benefit is in *characters per message*.

String handling warning (JS/Java): code points above U+FFFF are **surrogate pairs** in UTF-16 strings. Iterate by code point (`for (const ch of s)`, `codePointAt`, `String.fromCodePoint`), never by `.length`/`charAt`. `partCp` counts **code points**, not UTF-16 units. Build large strings in slices (`String.fromCodePoint(...arr)` overflows the stack for >~100k args).

### 4a. Alternative encoding "few bytes" (ASCII mode, added Nov 2026)
Two sender-selectable encodings of the same container bytes (section 3); the **receiver detects the mode from the part header** (section 5, 4th field `a`) and must support both.
| Mode | Header | Bits per char | UTF-8 size vs. file | Use |
|---|---|---|---|---|
| **chars** (default) | `⟦MSDF:id.i.N⟧` | 20 | about +57 % | fewest characters per file |
| **bytes** | `⟦MSDF:id.i.N.a⟧` | 6.33 | about +26 % | metered network / data saver |

*Alphabet* (87 chars, ascending code point): ASCII 0x21-0x7E **without** `"` `&` `'` `+` `<` `>` `\` (JSON/HTML-escape-prone). Index = position in that list.
*Packing*: bit stream (MSB first) cut into **19-bit** groups (last zero-padded); each group `v` becomes **3 chars**: `A[v/87^2] A[(v/87)%87] A[v%87]`. Decoding: chars in triples, `v = a*87^2 + b*87 + c`; `v >= 2^19`, a char outside the alphabet or a payload length not divisible by 3 means **broken**. Part sizes (`partCp`) are rounded down to a multiple of 3 (min 3) when sending.
*Compression* (3a) applies to both modes. Clients choose the mode with a setting `textMode`: `auto` (default: *bytes* if the OS reports data saver or a metered network - Android `isActiveNetworkMetered` / Data Saver, web `navigator.connection.saveData` / `type==='cellular'` - else *chars*), `chars`, `bytes`. A header with `.a` is unknown to old clients, which ignore the part as normal text.

## 5. Part messages
The code point stream is split into chunks of at most `partCp` code points (at least one chunk, even for empty payload). Chunk *i* (1-based) of *N* becomes one chat message:
```
⟦MSDF:<id>.<i>.<N>⟧<payload code points>⟦/MSDF⟧
```
* `<id>`: 6 random chars `[a-z0-9]`, identical for all parts of one file.
* Parsing (receiver): `content.trim()` must **start with `START`** and **end with `END`**; header = text between `START` and the **first** `HEAD_END` (the payload may contain U+27E7 itself, the header never does); header splits on `.` into exactly 3 fields; `1 ≤ i ≤ N`. Otherwise it is a normal text message.
* Sender must not trim/alter the payload; the server returned it unchanged in all tests. The surrounding markers make leading/trailing whitespace in the payload irrelevant to detection.
* Parts may arrive in any order and be fetched in any order; assemble by `i`.

Assembly: concatenate payloads of parts 1..N in order, decode to bytes (§4), then validate: `len ≥ 9`, `end = 5+nameLen+dataLen`, `end+4 ≤ len`, CRC matches. States: **done**, **missing** (have < N), **broken** (bad code point / length / CRC).

## 6. Helper ("shadow") chat per main chat
Parts are **not** sent into the main chat (would spam members and notifications). For every main chat `C` there is a helper chat `S(C)`:
* **Name**: `⟦MSDF-CH:<mainChatId lower-case>⟧` (`HEAD_END` terminated). `shadowMainId(name)` returns the id or null.
* **Members**: same as `C` (the server adds the creator itself). Create with `POST Messenger/Chat/Create` `{ "recipients": [...], "name": "<name above>", "useExisting": false, "authorsLimited": false }`. `recipients` use the server format `key=DisplayName` (e.g. `U:USER:<id>=Max Muster`, groups too). Obtain them from `GET Messenger/Chat/{C}/Info` → `recipients` (strings `key=name` or objects `{key,text}`); **remove the current user's own key** (`U:USER:<meId>`); fail if empty. `useExisting:false` is required so a distinct chat is made even for 1:1 chats.
* **Discovery**: whenever the chat list (`Messenger/Index`) is loaded, every chat whose name matches `SHADOW_PREFIX…HEAD_END` is a helper chat: register `mainId → {shadowIds}` (a set — two members may race and create two; always search **all**), and **remove it from the visible chat list** (also from home-page chat teasers/search). The user must not see it as a separate chat — it is "merged" into the main chat.
* **Unread handling**: helper chats must not produce badges/notifications. When discovered with `unread > 0`, immediately call `POST Messenger/Chat/{S}/MarkAsRead` with an empty body (= all). Also do this before computing the unread total used for notifications / app badge. (Remaining limitation: the official app and server-side counters still see it briefly, and the official app shows the helper chat as a normal chat.)
* **Creation on demand**: `ensureShadow(C)`: registry lookup → refresh chat list → create. If creation fails (no permission, empty recipients …) **fall back**: send the parts into the main chat `C` itself (old mode, still decodable by §5) and tell the user.

## 7. Reference message in the main chat
After **all** parts were sent to `S(C)`, send exactly one message to `C`:
```
📦 <name> (<ceil-ish KB> KB) – Datei als Text
⟦MSDF-REF:<id>.<N>.<bytes>.<urlencoded name>⟧
```
* KB text = `floor(bytes/1024)+1`. First line is for humans/other apps; only the marker line is machine-read.
* Marker: header between `REF_START` and the first `HEAD_END`; fields `id`, `N` (part count), `bytes` (file size), `name` = **everything after the third `.`** (the encoded name may contain `.`). Decoders must accept both `%20` and `+` for space (Android sends `+`, JS `encodeURIComponent` sends `%20`).
* `contains(REF_START)` (anywhere in the text) identifies a reference message. Messages containing it must be rendered as a **file card**, not as text. In quotes/replies, chat-list teasers and notifications show a placeholder such as "Datei als Text" instead of the raw marker.
* Security rationale: the reference is sent **last** and **into the visible chat** so members see that a file was shared and by whom; parts can never appear without a visible reference.

## 8. Receiving UI (reference card)
States per `id` (client-side map): *idle*, *loading(have,total)*, *done(file)*, *error(msg)*.
* Card shows file name, size, "N Teile", button **"Datei laden"**. **No automatic download** — not on open, not on scroll.
* On tap → `loadRef`:
  1. look up helper chats for this main chat (§6; refresh the chat list once if none known; else error "parts not found");
  2. for every helper chat, page through `GET Messenger/Chat/{S}/Items?page=p&pagesize=10` (newest first; max 500 pages; stop when a page is empty/short or all N parts were found); parse each message with §5, keep those with matching `id`; update progress `have/N`;
  3. assemble (§5). Success → show **Save** and **Open** actions (write bytes to Downloads / offer download in the browser; for "open" use a Blob URL with the file's MIME type from its extension). `missing` → error "only x of N parts found"; `broken` → "corrupt (checksum mismatch)".
* Cache the assembled bytes (Android: cache dir `textfiles/<id>`; web: IndexedDB/Cache API keyed by `<mainChatId>:<id>`) and restore without network next time.
* Legacy/fallback part messages that appear **directly in a chat** (§6 fallback) are shown as small cards "Datei als Text · Teil i von N"; the card on the **last** part (i = N) shows Save/Open once all N parts of that id are loaded and valid; otherwise "Unvollständig: x von N – load older messages" or "Beschädigt".
* The helper chat messages themselves are never rendered anywhere.

## 9. Sending flow
Preconditions: setting "send files as text" on; file size ≤ *maxFileSize* setting; parts ≤ 5000.
1. Read bytes; sanitise name (strip path, replace control chars/`/\:*?"<>|`); encode (§3–§5) with `partCp` from settings → list of messages.
2. Confirm dialog: file name, size, number of parts, warning that it is experimental and that users of the original app will see the helper chat and unreadable text.
3. Insert a **pending** reference card in the main chat (optimistic UI) with a progress bar.
4. `ensureShadow(C)`; send parts **sequentially, in order**, via `POST Messenger/Chat/{S}/Create` `{ "content": <part> }`; update progress `sent/N`. On any error: abort, mark pending card failed, show message (already sent parts stay; no reference is sent).
5. Send the reference message (§7) to `C`; replace the pending card; mark the file as *done* locally (sender can Save/Open immediately).

## 10. Deleting a file as a whole
Message action "Ganze Datei löschen" (shown on reference messages and on legacy part messages, only if the user may delete). After confirmation:
1. For every helper chat of `C`: page through `Items` (as in §8) collecting ids of messages whose part-`id` matches (stop when N found); delete them via `DELETE`/Delete API in batches of ≤ 50 ids (`Messenger/Chat/{S}/Delete` — same call the app uses for deleting messages).
2. In the main chat: delete the reference message **and** any legacy part messages with that `id` (batches ≤ 50).
3. Drop client state and the cache entry for that `id`.
Deletion works only for messages the user is allowed to delete (own messages / chat owner); others' parts stay, which is harmless (reference gone).

## 11. Settings (all persisted per user)
| Key | UI | Default | Notes |
|---|---|---|---|
| `textFiles` | switch "Dateien als Text senden" | `false` | only controls **sending**; receiving is always active |
| `textMode` | Automatisch / Wenig Zeichen / Wenig Daten | `auto` | section 4a |
| `textMaxMb` | slider 1, 2, 5, 10, 20, 50, 100 MB | 20 | largest file the user may send |
| `textPartCp` | slider 500, 1500, 5000, 20000, 50000, 100000, 200000, 500000, 1 000 000, 3 000 000 | 1500 | code points per part message; show "≈ partCp·2.5/1024 KB per message" |

**Transmission test tool** (Settings → Experimental → "Übertragung testen"): user picks a chat they can post in; two tests that send real messages and **delete them again**, warning that members may get notifications:
* *Full character test* ("Alle Zeichen"): send `"A" + chunk + "Z"` for all code points U+0000–U+10FFFF except surrogates in chunks of 20 000; compare read-back; on mismatch bisect (halve) to the exact changed code points (cap ≈ 700 messages), report the changed ranges or "all 1 112 064 unchanged". Delete every probe message afterwards.
* *Character test*: for each class send `"A" + sample + "Z"` (plus `" x "` for edge spaces), read back via `Items`, compare, report ✓ unchanged / ✗ changed (show hex of what came back) / rejected (error text).
* *Length test*: messages `⟦MSDF:test.1.1⟧ + random 20-bit payload (n code points) + ⟦/MSDF⟧`; start at 1500, **double** until it fails or reaches 3.2 M, then bisect between last OK and first failure until the gap < max(50, lo/40). A probe = send → wait 400 ms → read back via `Items?page=1&pagesize=15` → compare content equal → delete. Report the limit (or "≥ n, no limit found") and offer "adopt 90 % (max 200 000) as `textPartCp`".

## 12. Test vectors (must match exactly)
Constants: `id = "abc123"`.

**V1** — `encode("hallo.txt", bytes("Hello"), partCp=1500, id="abc123")` → exactly 1 message.
* `all` (hex): `000000050968616c6c6f2e74787448656c6c6ff1568206`
  (`00000005` dataLen, `09` nameLen, `68616c6c6f2e747874` "hallo.txt", `48656c6c6f` "Hello", `f1568206` CRC-32)
* payload code points (hex): `0 509 68e16 c746f 2ef47 87c48 65ec6 c77f1 57020 60800`
* message = `⟦MSDF:abc123.1.1⟧` + those 10 code points + `⟦/MSDF⟧`

**V2** — `encode("a.bin", bytes(0..9), partCp=5, id="zz9")` → 2 messages (`⟦MSDF:zz9.1.2⟧…`, `⟦MSDF:zz9.2.2⟧…`)
* `all`: `0000000a05612e62696e00010203040506070809c58a1113`
* all code points: `0 a05 61ae6 2716e 10 | 20b04 5060 71009 c60a1 11b00` (part 1 = first five, part 2 = last five)

**V3** — reference: `refMessage("abc123", 7, 12345, "Mein Bild.v2 (1).png")` = `"📦 Mein Bild.v2 (1).png (13 KB) – Datei als Text\n⟦MSDF-REF:abc123.7.12345.Mein%20Bild.v2%20%281%29.png⟧"`; parsing it yields `{id:"abc123", total:7, bytes:12345, name:"Mein Bild.v2 (1).png"}` (the Android app emits `Mein+Bild.v2+%281%29.png`, must parse equally).

**V4** — `shadowName("AB12-CD")` = `⟦MSDF-CH:ab12-cd⟧`; `shadowMainId("⟦MSDF-CH:ab12-cd⟧")` = `ab12-cd`; `shadowMainId("Klasse 10c")` = null.

**V6** — v2 decode: code points (hex) `0 16fe 1057 23674 78f4f 350cd ca49d 75908 504d2 95954 f098e 59472 68a0 308de 4baf8 20800` as the payload of a single part (id `v3`, 1 of 1) must assemble to name `r.txt`, data = `"Hello, Welt! "` repeated 50 times (650 bytes; stored 22 bytes deflated). Compressed bytes differ between Deflate implementations, so only **decoding** is a test vector; encoders just need to produce valid raw Deflate.

**V7** - few-bytes mode: `encode("hallo.txt", "Hello", partCp=1500, id="abc123", fewBytes)` = `⟦MSDF:abc123.1.1.a⟧!!!!%e?Grbb^ig!5@j.,ZMA8iA2(H)⟦/MSDF⟧`. The same part with `"` instead of `@` must be **broken**.

**V5** - corruption: flip any single payload code point (e.g. replace the first by `x`, or by a surrogate/U+110000) → state **broken**; drop a part → **missing**.

Round-trip property test: random bytes of sizes 0,1,2,3,4,5,9,10,11,100,3749,3750,3751,20000 (and all 256 byte values, and runs of 0xFF — they hit the surrogate gap mapping) must encode → shuffle parts → assemble → identical bytes and name.

## 13. Edge cases & notes for implementers
* **Empty file**: `dataLen=0` → still ≥ 1 part.
* **Names**: non-ASCII names are fine (UTF-8 in container, percent-encoded in the reference). Truncate at 200 **bytes** (may cut a multi-byte char; decoders must tolerate with replacement chars).
* **Memory**: 20 MB file → ~8 M code points → keep arrays typed (`Uint32Array`) and stream parts; don't keep every part string alive longer than needed.
* **Rate limits/ordering**: send parts strictly sequentially; the Messenger orders by creation time. Add ~0 ms delay normally; back off on HTTP 429.
* **Server message limit** measured ≥ 384 000 code points (~1.5 MB UTF-8). Do not hard-code; use the test tool and the `textPartCp` setting. Very large messages are unwieldy for clients — the Android test tool recommends ≤ 200 000.
* **Interoperability promise**: any FTT message produced by one client must be readable by every other client implementing this spec; unknown/future versions would use a different `START` (e.g. `⟦MSDF2:`) so v1 clients ignore them.
* **Original app users** see the helper chat and unreadable text; that is accepted for an experimental feature.
* Android source of truth: `data/TextFile.kt` (codec, refs), `data/Repositories.kt` (`index`/`ensureShadow`), `ui/screens/ChatScreen.kt` (`ChatController.sendTextFile/loadRef/deleteFile`, `RefCard`), `ui/screens/TextTestScreen.kt`, unit tests `TextFileTest.kt`.

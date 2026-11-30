# End-to-end encryption for 1:1 chats (E2E v1) · Spec

Status: **experimental**, implemented in the Android app "MeineSchule Expressive" and the web client "MSDClient". Written so that another client can re-implement it **wire-compatibly**. No server changes: everything is ordinary Messenger messages (`Chat/{id}/Create`, `/Items`, …) plus the helper ("shadow") chat of `file-to-text.md` §6.

Reference code: `src/e2e.js` (WebCrypto, MSDClient) and `data/E2e.kt` (JCA, Android). **The test vectors in §9 win over this text.**

## 1. Scope and honest limits
* **Only chats with exactly one other person** (recipients minus self = exactly one `U:USER:…` entry). Never in groups/classes/info channels.
* **Only the text of messages** is encrypted. Attachments, "files as text" parts and reference messages stay **unencrypted**. Sender, time, message length, read state and reactions are visible to the server.
* **No forward secrecy / no post-compromise security**: the key per message is derived from the two long-term keys (static-static ECDH) plus a random per-message salt. Whoever obtains a long-term private key can read all messages of that pair. (Advantage: the sender can read its own messages later, no plaintext copy has to be stored.)
* **Authenticity is pairwise**: AES-GCM under a key both sides can derive proves "one of the two chat members wrote this", not which one. Ratcheting (Signal-style) is intentionally out of scope.
* **Key authenticity needs out-of-band verification** (safety number, §6). Without it the school server/an admin could swap keys in the helper chat (trust on first use).

## 2. Cryptography
| Item | Choice |
|---|---|
| Key agreement | ECDH, curve **P-256** (secp256r1), static identity key per client |
| Public key encoding | SEC1 **uncompressed** point, 65 bytes (`0x04‖X‖Y`), shown as **base64url without padding** (87 chars) |
| Private key encoding | PKCS#8 (only for the backup, §7) |
| Per message key | `HKDF-SHA256(ikm = ECDH x-coordinate (32 B), salt = 16 random bytes, info = UTF-8("MSDF-E2E-v1\|" + lowercase(chatId)), L = 32)` (RFC 5869; one block: `T1 = HMAC(PRK, info‖0x01)`) |
| Cipher | **AES-256-GCM**, 12-byte random nonce, 128-bit tag |
| AAD | UTF-8(`"MSDF-E2E-v1\|" + lowercase(chatId) + "\|" + senderFp + "\|" + recipientFp`) |
| Key id `fp(pub)` | `base64url(SHA-256(pub65)[0..6])` – 8 chars |
| Safety number | sort the two base64url public keys as strings, decode, `SHA-256(first‖second)`, first 12 bytes as upper-case hex in 6 groups of 4 separated by spaces |

The chat id is part of `info` and AAD (lower-cased) → a ciphertext cannot be replayed into another chat.

## 3. Encrypted message
```
🔒 Verschlüsselte Nachricht
⟦MSDF-E2E:1.<senderFp>.<recipientFp>.<base64url( salt16 ‖ nonce12 ‖ ciphertext ‖ tag16 )>⟧
```
* The first line is for humans / other apps; receivers find the marker with `indexOf("⟦MSDF-E2E:")` up to the first `⟧`; header fields split on `.` must be exactly 4 with version `1`.
* **Decrypt**: if `senderFp == fp(myPub)` then the peer key is the one with id `recipientFp`; else if `recipientFp == fp(myPub)` the peer key has id `senderFp`; otherwise undecryptable. Look the peer key up in the per-chat **keyring** (§5). Missing key / GCM failure → show `🔒 Nachricht kann nicht entschlüsselt werden (Schlüssel fehlt).`, never the raw ciphertext.
* The reply quote (`replyToMessage.content`) is the original ciphertext → decrypt it the same way (fallback `🔒 Verschlüsselte Nachricht`). Chat-list teasers, notifications and search show `🔒 Verschlüsselte Nachricht` instead of the marker.
* **Send**: only when the chat is *on* (§4) and the text is non-empty. A client **must not** send plaintext in a chat whose peer key change is awaiting confirmation (§4).

## 4. Key exchange / switching ("handshake")
Announcements are messages in the chat's **helper chat** (file-to-text §6; created on demand with `useExisting=false`, hidden from lists):
```
⟦MSDF-KEY:1.<base64url public key>.<flag>⟧        flag 1 = "I want to write encrypted", 0 = "I stopped"
```
Each client keeps per chat: `want` (I want E2E), `peerWants` (latest announcement of the peer has flag 1), `cur` (fp of the accepted peer key), `keys` (keyring: fp → pub, **all** keys ever accepted for this chat), `verified`, `seen` (id of the last handled announcement). **Encryption is on ⇔ `want && peerWants && cur != null`.**

Polling: when a 1:1 chat is open, read page 1 (size 10) of the helper chat on open and every ~12 s; take the **newest message not written by me** that parses as a key announcement (`annId` = its message id). Without helper chat: refresh the chat list at most once per 60 s; create the helper chat only when `want` is set.

On the newest peer announcement `(pub, flag, annId)`, `f = fp(pub)`:
1. `flag = 0`: if `cur == f` set `peerWants = false`; remember `seen = annId`; drop any pending request. (I keep `want`, but the chat is off, so I send plaintext again.)
2. `flag = 1` and `cur == f`: `peerWants = true`; drop pending.
3. `flag = 1`, `cur == null` and (`want` **or** (`autoAccept` and `seen != annId`)): **accept**: `cur = f`, `keys += f`, `peerWants = true`, `want = true`, `seen = annId`; if I did not have `want` before, **publish my own announcement** (flag 1).
4. `flag = 1`, `cur == null`, otherwise (auto-accept off, or I declined `seen == annId`): show a **pending request** (accept / decline). Decline stores `seen = annId`.
5. `flag = 1`, `cur != null`, `cur != f` (**key changed**): never accept automatically. Show a warning with the new safety number; the user may accept (then `cur = f`, `verified = false`, publish my announcement) or decline. While such a change is pending and `want` is set, sending is **blocked**.

User actions: *enable* = `want = true`, publish `(myPub, 1)`, then poll once (accepts an already waiting request). *disable* = `want = false`, publish `(myPub, 0)`. `autoAccept` (default **on**) is a local setting.
A fresh install / reset (§7) clears all chat states; a peer then sees a changed key (case 5).

Receiving encrypted messages never depends on state – decryption only needs the keyring.

## 5. Local storage
* **Identity** (long-term key pair), per user & device: Android – PKCS#8 encrypted with a non-exportable **Android-Keystore AES-GCM key** (`msd_e2e_wrap`), public key in clear (SharedPreferences, backup disabled). Web – the private key as a **non-extractable `CryptoKey`** in IndexedDB (`e2:id:<userId>`), public key raw next to it.
* **Per chat state** (`want, pw/peerWants, cur, keys, ver, seen`) – only public keys and flags: Android SharedPreferences JSON, web IndexedDB (`e2:chats:<userId>`).
* **No plaintext is stored** (not needed, see §1). Losing the private key (app data cleared, browser storage wiped, identity reset) makes older messages permanently unreadable.

## 6. Verification UI (required behaviour)
A chat-detail dialog shows the safety number (§2) and a "verified" toggle, the own key id, the limits of §1 and the enable/disable switch; a banner explains pending / waiting states ("waiting for …, messages are sent unencrypted meanwhile"). Encrypted messages get a 🔒 marker next to the time, undecryptable ones ⚠.

## 7. Own devices / backup
Every client install has its own key pair. A person using two clients (e.g. app + web) must share **one** identity, otherwise the peer encrypts to whichever key was announced last. Therefore: **backup** (Android app only; web keys are non-extractable): `MSDFKEY1.<salt16>.<nonce12>.<ct>` (base64url parts), `ct = AES-256-GCM(key = PBKDF2-HMAC-SHA256(password, salt, 200 000 iterations, 32 B), nonce, plaintext = len(pub)(1 byte) ‖ pub ‖ PKCS#8)`. Import replaces the identity and clears all chat states. After importing, both devices announce the same key. *Reset identity* creates a fresh pair.

## 8. Edge cases
* Messages from before the switch stay plaintext; messages after the switch are encrypted; after disabling, new messages are plaintext again but all old ciphertexts remain decryptable.
* A peer using the original app / an unsupported client sees the label line and unreadable text; it will never answer the handshake, so the chat stays in "waiting".
* Maximum plaintext follows the normal message limit (ciphertext is ≈ 4/3 + 70 chars).

## 9. Test vectors
Keys (base64url): 
`A.pkcs8 = MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgcDpJYoA2UZ59E5mEx4TyUj7a-Ash5OG_TUO5l6b2NGehRANCAAQc6nGhmGILLSzCyHcPRAdYF2RmJ9g_0-j2BR2OMyi0ajLD219wFH962r6Npt6zqhvHMidjQgbyaEadiU-XsE8k`
`A.pub = BBzqcaGYYgstLMLIdw9EB1gXZGYn2D_T6PYFHY4zKLRqMsPbX3AUf3ravo2m3rOqG8cyJ2NCBvJoRp2JT5ewTyQ`
`B.pkcs8 = MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQg86CXVldJeLHCxW2TmEzKNcXV-7GiOQq0XBfekyechXehRANCAATa2HmOW4zlmn2ZNY9UrYMLEQZKb7lu-U6uSjDWIKTgChX-8toD2ltmIAlfYyprZNLRrKnJDoOpZ4vvZONQOquy`
`B.pub = BNrYeY5bjOWafZk1j1StgwsRBkpvuW75Tq5KMNYgpOAKFf7y2gPaW2YgCV9jKmtk0tGsqckOg6lni-9k41A6q7I`

**V1** – `encrypt(A → B, chatId "AB12-cd", "Hallo Welt ✓ 😀", salt = 00 01 … 0f, nonce = 64 65 … 6f)` equals the `msg` string in `test/e2e.test.mjs` (identical in `E2eTest.kt`); decrypting it as B (keyring `{fp(A): A.pub}`, chatId `ab12-CD`) and as A (keyring `{fp(B): B.pub}`) yields the plaintext.
**V2** – failures: other chat id, empty keyring, one flipped ciphertext char → error.
**V3** – `fp(A.pub) = ` see test; `safety(A,B) = safety(B,A)`.
**V4** – key announcement round trip; `⟦MSDF-KEY:1.AAAA.1⟧` is rejected (not a 65-byte point).
**V5** – backup `MSDFKEY1…` decrypts with the right password, fails with a wrong one.

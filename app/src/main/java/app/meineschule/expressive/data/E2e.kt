package app.meineschule.expressive.data

import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.*
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ende-zu-Ende-Verschlüsselung für 1:1-Chats (v1), kompatibel mit der Web-App. Spezifikation: docs/e2e.md.
 * ECDH P-256 (statisch/statisch) → HKDF-SHA256 (Salt je Nachricht, Info = Chat-ID) → AES-256-GCM.
 * Weil beide Seiten denselben Schlüssel ableiten können, kann auch der Absender seine eigenen Nachrichten wieder lesen.
 */
object E2e {
    const val MSG_START = "⟦MSDF-E2E:"; const val KEY_START = "⟦MSDF-KEY:"; const val END = "⟧"; const val LABEL = "🔒 Verschlüsselte Nachricht"; private const val VER = "MSDF-E2E-v1"
    class Identity(val priv: PrivateKey, val pub: ByteArray) { val pkcs8: ByteArray get() = priv.encoded }
    class Msg(val sender: String, val recipient: String, val data: String)
    class KeyAnnounce(val pub: ByteArray, val flag: Boolean)

    private val rnd = SecureRandom()
    fun b64u(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64u(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    private fun sha256(vararg p: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").also { d -> p.forEach { d.update(it) } }.digest()
    private val params: ECParameterSpec by lazy { AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java) }

    /** Kurz-ID eines öffentlichen Schlüssels (8 Zeichen). */
    fun fp(pub: ByteArray): String = b64u(sha256(pub).copyOf(6))
    /** Sicherheitsnummer beider Schlüssel (Reihenfolge egal): 6 Gruppen à 4 Hex-Zeichen. */
    fun safety(a: ByteArray, b: ByteArray): String { val (x, y) = listOf(b64u(a), b64u(b)).sorted().map(::unb64u); return sha256(x, y).copyOf(12).joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ") }

    private fun fixed32(v: java.math.BigInteger): ByteArray { val b = v.toByteArray(); return when { b.size == 32 -> b; b.size > 32 -> b.copyOfRange(b.size - 32, b.size); else -> ByteArray(32 - b.size) + b } }
    private fun rawOf(k: ECPublicKey) = byteArrayOf(4) + fixed32(k.w.affineX) + fixed32(k.w.affineY)
    private fun pubKey(raw: ByteArray): PublicKey { require(raw.size == 65 && raw[0] == 4.toByte()) { "Ungültiger Schlüssel" }
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(java.math.BigInteger(1, raw.copyOfRange(1, 33)), java.math.BigInteger(1, raw.copyOfRange(33, 65))), params)) }
    fun newIdentity(): Identity { val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rnd) }.generateKeyPair(); return Identity(kp.private, rawOf(kp.public as ECPublicKey)) }
    fun identityOf(pkcs8: ByteArray, pub: ByteArray) = Identity(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)), pub)

    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    private fun aesKey(me: Identity, peer: ByteArray, salt: ByteArray, chatId: String): SecretKeySpec {
        val z = KeyAgreement.getInstance("ECDH").apply { init(me.priv); doPhase(pubKey(peer), true) }.generateSecret()
        val prk = hmac(salt, z); return SecretKeySpec(hmac(prk, "$VER|${chatId.lowercase()}".toByteArray() + byteArrayOf(1)), "AES") }
    private fun aad(chatId: String, s: String, r: String) = "$VER|${chatId.lowercase()}|$s|$r".toByteArray()

    fun encrypt(me: Identity, peer: ByteArray, chatId: String, text: String, salt: ByteArray = ByteArray(16).also(rnd::nextBytes), nonce: ByteArray = ByteArray(12).also(rnd::nextBytes)): String {
        val s = fp(me.pub); val r = fp(peer)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aesKey(me, peer, salt, chatId), GCMParameterSpec(128, nonce)); updateAAD(aad(chatId, s, r)) }.doFinal(text.toByteArray())
        return "$LABEL\n${MSG_START}1.$s.$r.${b64u(salt + nonce + c)}$END" }
    fun parseMsg(content: String?): Msg? { val t = content ?: return null; val i = t.indexOf(MSG_START); if (i < 0) return null; val e = t.indexOf(END, i); if (e < 0) return null
        val h = t.substring(i + MSG_START.length, e).split('.'); return if (h.size == 4 && h[0] == "1") Msg(h[1], h[2], h[3]) else null }
    fun isMsg(content: String?) = content != null && content.contains(MSG_START)
    /** [keys]: fp → öffentlicher Schlüssel aller bekannten Schlüssel des Gegenübers. Wirft bei fehlendem Schlüssel oder Manipulation. */
    fun decrypt(me: Identity, keys: Map<String, ByteArray>, chatId: String, content: String): String {
        val m = parseMsg(content) ?: error("kein E2E-Format"); val mine = fp(me.pub)
        val peer = when (mine) { m.sender -> keys[m.recipient]; m.recipient -> keys[m.sender]; else -> error("Nachricht ist für einen anderen Schlüssel") } ?: error("Schlüssel des Gegenübers unbekannt")
        val raw = unb64u(m.data); require(raw.size >= 44) { "zu kurz" }
        return String(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, aesKey(me, peer, raw.copyOfRange(0, 16), chatId), GCMParameterSpec(128, raw.copyOfRange(16, 28))); updateAAD(aad(chatId, m.sender, m.recipient)) }.doFinal(raw, 28, raw.size - 28)) }

    /** Schlüsselankündigung im Hilfs-Chat: flag = „ich möchte verschlüsselt schreiben“ (false = beendet). */
    fun keyMsg(pub: ByteArray, flag: Boolean) = "${KEY_START}1.${b64u(pub)}.${if (flag) 1 else 0}$END"
    fun parseKey(content: String?): KeyAnnounce? { val t = content ?: return null; val i = t.indexOf(KEY_START); if (i < 0) return null; val e = t.indexOf(END, i); if (e < 0) return null
        val h = t.substring(i + KEY_START.length, e).split('.'); if (h.size != 3 || h[0] != "1") return null
        val pub = runCatching { unb64u(h[1]) }.getOrNull() ?: return null; return if (pub.size == 65 && pub[0] == 4.toByte()) KeyAnnounce(pub, h[2] == "1") else null }

    /** Sicherung der Identität: Passwort → PBKDF2-SHA256 (200 000) → AES-GCM. Format `MSDFKEY1.<salt>.<nonce>.<ct>`. */
    private fun pbKey(pass: String, salt: ByteArray) = SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pass.toCharArray(), salt, 200_000, 256)).encoded, "AES")
    fun backup(id: Identity, pass: String, salt: ByteArray = ByteArray(16).also(rnd::nextBytes), nonce: ByteArray = ByteArray(12).also(rnd::nextBytes)): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, pbKey(pass, salt), GCMParameterSpec(128, nonce)) }.doFinal(byteArrayOf(id.pub.size.toByte()) + id.pub + id.pkcs8)
        return "MSDFKEY1.${b64u(salt)}.${b64u(nonce)}.${b64u(c)}" }
    fun importBackup(text: String, pass: String): Identity {
        val p = text.trim().split('.'); require(p.size == 4 && p[0] == "MSDFKEY1") { "Kein Schlüssel-Backup" }
        val d = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, pbKey(pass, unb64u(p[1])), GCMParameterSpec(128, unb64u(p[2]))) }.doFinal(unb64u(p[3])) } catch (_: GeneralSecurityException) { error("Passwort falsch oder Backup beschädigt") }
        val n = d[0].toInt() and 0xFF; return identityOf(d.copyOfRange(1 + n, d.size), d.copyOfRange(1, 1 + n)) }
}

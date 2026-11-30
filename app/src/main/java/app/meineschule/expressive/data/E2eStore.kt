package app.meineschule.expressive.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Lokaler Speicher der Verschlüsselung: Identität (privater Schlüssel durch den Android-Keystore geschützt) und Zustand je Chat. Details: docs/e2e.md */
class E2eStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("e2e", Context.MODE_PRIVATE)
    /** Zustand je Chat. [want] = ich will verschlüsseln, [peerWants] = das Gegenüber will verschlüsseln, [cur] = Kurz-ID des akzeptierten Schlüssels, [seen] = ID der zuletzt behandelten Ankündigung. */
    data class ChatState(val want: Boolean = false, val peerWants: Boolean = false, val cur: String? = null, val keys: Map<String, String> = emptyMap(), val verified: Boolean = false, val seen: String? = null) {
        val on get() = want && peerWants && cur != null
    }
    /** Offene Anfrage des Gegenübers: neuer Schlüssel ([changed] = Schlüssel hat sich geändert, nicht automatisch annehmen). */
    data class Pending(val pub: ByteArray, val changed: Boolean, val annId: String)

    val version = MutableStateFlow(0)
    val pending = MutableStateFlow<Map<String, Pending>>(emptyMap())
    @Volatile var autoAccept: Boolean = sp.getBoolean("auto", true); set(v) { field = v; sp.edit().putBoolean("auto", v).apply() }
    private val states = HashMap<String, ChatState>()
    private fun bump() { version.value++ }

    // ---- Identität ----
    private fun wrapKey(): SecretKey { val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("msd_e2e_wrap", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(KeyGenParameterSpec.Builder("msd_e2e_wrap", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()) }.generateKey() }
    private fun save(id: E2e.Identity) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey()) }
        sp.edit().putString("priv", E2e.b64u(c.iv + c.doFinal(id.pkcs8))).putString("pub", E2e.b64u(id.pub)).apply() }
    @Volatile private var ident: E2e.Identity? = null
    /** Eigene Identität; wird beim ersten Zugriff erzeugt. */
    val identity: E2e.Identity get() = ident ?: synchronized(this) { ident ?: load().also { ident = it } }
    private fun load(): E2e.Identity {
        val p = sp.getString("priv", null); val pub = sp.getString("pub", null)
        if (p != null && pub != null) runCatching { val raw = E2e.unb64u(p)
            val pk = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, raw, 0, 12)) }.doFinal(raw, 12, raw.size - 12)
            return E2e.identityOf(pk, E2e.unb64u(pub)) }
        return E2e.newIdentity().also { save(it) } }
    val fingerprint: String get() = E2e.fp(identity.pub)
    fun hasIdentity() = sp.contains("priv")
    /** Neue Identität erzeugen (alte Nachrichten, die damit verschlüsselt wurden, sind danach nicht mehr lesbar) oder aus Backup einsetzen. */
    fun replaceIdentity(id: E2e.Identity) { synchronized(this) { save(id); ident = id }; sp.edit().remove("chats").apply(); synchronized(states) { states.clear() }; pending.value = emptyMap(); bump() }
    fun resetIdentity() = replaceIdentity(E2e.newIdentity())

    // ---- Zustand je Chat ----
    private fun parse(j: JsonObject) = ChatState(j["want"]?.jsonPrimitive?.booleanOrNull ?: false, j["pw"]?.jsonPrimitive?.booleanOrNull ?: false, j["cur"]?.jsonPrimitive?.contentOrNull,
        (j["keys"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap(), j["ver"]?.jsonPrimitive?.booleanOrNull ?: false, j["seen"]?.jsonPrimitive?.contentOrNull)
    private fun allJson(): JsonObject = runCatching { Json.parseToJsonElement(sp.getString("chats", "{}") ?: "{}").jsonObject }.getOrDefault(JsonObject(emptyMap()))
    fun state(chatId: String): ChatState = synchronized(states) { states.getOrPut(chatId.lowercase()) { (allJson()[chatId.lowercase()] as? JsonObject)?.let(::parse) ?: ChatState() } }
    fun update(chatId: String, f: (ChatState) -> ChatState) { val k = chatId.lowercase()
        synchronized(states) { val n = f(state(k)); states[k] = n
            val j = buildJsonObject { allJson().forEach { (id, v) -> if (id != k) put(id, v) }
                put(k, buildJsonObject { put("want", n.want); put("pw", n.peerWants); n.cur?.let { put("cur", it) }; put("keys", JsonObject(n.keys.mapValues { JsonPrimitive(it.value) })); put("ver", n.verified); n.seen?.let { put("seen", it) } }) }
            sp.edit().putString("chats", j.toString()).apply() }
        bump() }
    fun isOn(chatId: String) = state(chatId).on
    fun peerPub(chatId: String): ByteArray? = state(chatId).let { s -> s.cur?.let { s.keys[it] }?.let(E2e::unb64u) }
    fun keyring(chatId: String): Map<String, ByteArray> = state(chatId).keys.mapValues { E2e.unb64u(it.value) }

    fun encrypt(chatId: String, text: String): String { val peer = peerPub(chatId) ?: error("Kein Schlüssel des Gegenübers"); return E2e.encrypt(identity, peer, chatId, text) }
    /** Entschlüsselt oder gibt null zurück (Schlüssel fehlt / manipuliert). */
    fun decrypt(chatId: String, content: String): String? = runCatching { E2e.decrypt(identity, keyring(chatId), chatId, content) }.getOrNull()

    /**
     * Auswertung der neuesten Ankündigung des Gegenübers (aus dem Hilfs-Chat). [annId] = Nachrichten-ID.
     * @return true, wenn wir jetzt unsere eigene Ankündigung (Schlüssel + „ja“) veröffentlichen müssen.
     */
    fun onPeerAnnounce(chatId: String, ann: E2e.KeyAnnounce, annId: String): Boolean {
        val fpA = E2e.fp(ann.pub); val s = state(chatId); val k = chatId.lowercase(); var publish = false
        if (!ann.flag) { if (s.peerWants && s.cur == fpA) update(chatId) { it.copy(peerWants = false) }; if (s.seen != annId) update(chatId) { it.copy(seen = annId) }; clearPending(k); return false }
        when {
            s.cur == fpA -> { if (!s.peerWants) update(chatId) { it.copy(peerWants = true) }; clearPending(k) }
            s.cur == null && (s.want || (autoAccept && s.seen != annId)) -> { accept(chatId, ann.pub, annId); publish = !s.want }
            s.seen == annId -> {}   // bereits abgelehnt
            else -> pending.value = pending.value + (k to Pending(ann.pub, s.cur != null, annId))
        }
        return publish }
    private fun clearPending(k: String) { if (pending.value.containsKey(k)) pending.value = pending.value - k }
    /** Schlüssel des Gegenübers übernehmen (auch bei Schlüsselwechsel, dann ist er wieder unverifiziert). */
    fun accept(chatId: String, pub: ByteArray, annId: String) { val f = E2e.fp(pub); val k = chatId.lowercase()
        update(chatId) { it.copy(cur = f, keys = it.keys + (f to E2e.b64u(pub)), peerWants = true, want = true, verified = if (it.cur == f) it.verified else false, seen = annId) }; clearPending(k) }
    fun decline(chatId: String) { val k = chatId.lowercase(); pending.value[k]?.let { p -> update(chatId) { it.copy(seen = p.annId) } }; clearPending(k) }
    fun safetyNumber(chatId: String): String? = peerPub(chatId)?.let { E2e.safety(identity.pub, it) }
}

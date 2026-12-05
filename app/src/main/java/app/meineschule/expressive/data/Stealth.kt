package app.meineschule.expressive.data

/**
 * „Stealth v1“ – technische Marker (`⟦MSDF-…⟧`) für normale Clients unsichtbar machen. Spezifikation: docs/stealth.md (drahtkompatibel zum Web-Client).
 *
 * Senden (hier): Verfahren ZW (§2a) – Marker als Zero-Width-Zeichen hinter einem lesbaren Text; lange Marker weichen auf VS (Art 1) aus.
 * Empfangen: ZW und VS (Art 1 Nachricht, 2 Name, 4 Hilfs-Chat) werden in das Alt-Format zurückübersetzt. Dateiteile (Art 3) werden noch nicht gelesen.
 */
object Stealth {
    /** Einstellung „Nachrichten verstecken“ (gesetzt von [app.meineschule.expressive.Prefs]). */
    @Volatile var hideMsg = false
    /** Wird aufgerufen, wenn der Server die unsichtbaren Zeichen verändert hat: Option wieder ausschalten. */
    @Volatile var onAutoOff: (() -> Unit)? = null
    fun autoOff() { hideMsg = false; onAutoOff?.invoke() }

    const val KIND_TEXT = 1; const val KIND_NAME = 2; const val KIND_PART = 3; const val KIND_SHADOW = 4
    private const val MIN_RUN = 9; private const val MARK = "⟦MSDF-"; private const val ZW_MIN = 31; private const val ZW_MAX = 30000
    private val MAGIC = byteArrayOf(0x4D, 0x53, 0x44, 0x46)
    private const val ZW1 = '​'; private const val ZW0 = '‌'; private const val ZWS = '‍'
    private fun isZw(c: Char) = c == ZW1 || c == ZW0 || c == ZWS

    // ---- VS: 1 Byte je Zeichen (§2) ----
    private fun toCp(b: Int) = if (b < 16) 0xFE00 + b else 0xE0100 + b - 16
    private fun fromCp(cp: Int) = when (cp) { in 0xFE00..0xFE0F -> cp - 0xFE00; in 0xE0100..0xE01EF -> cp - 0xE0100 + 16; else -> -1 }
    fun hideBytes(kind: Int, body: ByteArray): String { val sb = StringBuilder(); for (b in MAGIC) sb.appendCodePoint(toCp(b.toInt() and 255)); sb.appendCodePoint(toCp(kind)); for (b in body) sb.appendCodePoint(toCp(b.toInt() and 255)); return sb.toString() }

    class Found(val kind: Int, val body: ByteArray, val start: Int, val end: Int, val run: String)
    fun find(s: String): Found? {
        if (s.length < MIN_RUN) return null
        var i = 0
        while (i < s.length) {
            if (fromCp(s.codePointAt(i)) < 0) { i += Character.charCount(s.codePointAt(i)); continue }
            val start = i; val bytes = ArrayList<Int>()
            while (i < s.length) { val cp = s.codePointAt(i); val b = fromCp(cp); if (b < 0) break; bytes += b; i += Character.charCount(cp) }
            if (bytes.size < MIN_RUN) continue
            if (bytes.size >= 5 && bytes[0] == 0x4D && bytes[1] == 0x53 && bytes[2] == 0x44 && bytes[3] == 0x46)
                return Found(bytes[4], ByteArray(bytes.size - 5) { bytes[5 + it].toByte() }, start, i, s.substring(start, i))
        }
        return null
    }

    // ---- ZW (§2a, parano-web-kompatibel) ----
    fun zwEncode(text: String): String { val out = StringBuilder()
        for ((i, ch) in text.withIndex()) for (k in 15 downTo 0) { if (i != 0 || k != 15) out.append(ZWS); out.append(if ((ch.code shr k) and 1 == 1) ZW1 else ZW0) }
        return out.toString() }
    private class Zw(val text: String, val sig: String, val complete: Boolean)
    private fun zwDecode(s: String): Zw? {
        val z = s.filter { isZw(it) }; if (z.length < ZW_MIN) return null
        var u = 0; var n = 0; val text = StringBuilder()
        for (part in z.split(ZWS)) { when (part) { ZW1.toString() -> u = (u shl 1) or 1; ZW0.toString() -> u = u shl 1; else -> return null }
            if (++n == 16) { text.append(u.toChar()); u = 0; n = 0 } }
        val t = text.toString()
        if (t.isEmpty() || !(t.startsWith(MARK) || (t.length < MARK.length && MARK.startsWith(t)))) return null
        return Zw(t, z, t.endsWith("⟧"))
    }

    /** Unsichtbare Zeichen entfernen (Vorschauen, Benachrichtigungen). */
    fun strip(s: String): String { var r = s; find(r)?.let { r = r.removeRange(it.start, it.end) }; return if (zwDecode(r) != null) r.filterNot { isZw(it) } else r }

    /** Alt-Format (`… ⟦MSDF-…⟧` am Ende) → lesbarer Text + unsichtbarer Marker. Ohne Marker unverändert. */
    fun conceal(legacy: String, visible: String = ""): String {
        val i = legacy.indexOf(MARK); if (i < 0) return legacy
        val vis = (legacy.substring(0, i).trimEnd().ifEmpty { visible }).trim(); val marker = legacy.substring(i)
        return if (marker.length * 32 <= ZW_MAX) vis + zwEncode(marker) else vis + hideBytes(KIND_TEXT, marker.toByteArray(Charsets.UTF_8))
    }

    /** Gegenstück: Nachrichten-Inhalt → Alt-Format (sichtbarer Text + '\n' + Marker). */
    fun reveal(s: String): String {
        if (s.length < MIN_RUN) return s
        val f = find(s)
        if (f == null) { val z = zwDecode(s) ?: return s; val v = s.filterNot { isZw(it) }.trim(); return if (!z.complete) v else if (v.isNotEmpty()) v + "\n" + z.text else z.text }
        return when (f.kind) {
            KIND_TEXT -> { val vis = (s.substring(0, f.start) + s.substring(f.end)).trim(); val txt = String(f.body, Charsets.UTF_8)
                if (!txt.endsWith("⟧")) vis else if (vis.isNotEmpty()) vis + "\n" + txt else txt }
            KIND_NAME -> String(f.body, Charsets.UTF_8)
            else -> s }
    }
    /** Chat-Namen: zusätzlich Art 4 (Hilfs-Chat) → `⟦MSDF-CH:<guid>⟧`. */
    fun revealName(s: String): String {
        val f = find(s) ?: return s
        if (f.kind == KIND_SHADOW && f.body.size >= 16) { val h = f.body.take(16).joinToString("") { "%02x".format(it) }
            return "⟦MSDF-CH:${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}⟧" }
        return reveal(s)
    }
    /** Kam der unsichtbare Lauf unverändert vom Server zurück? (Schutz, falls der Server solche Zeichen entfernt/verändert.) */
    fun intact(back: String, sent: String): Boolean {
        val a = find(back); val b = find(sent); if (a != null || b != null) return a != null && b != null && a.run == b.run
        val x = zwDecode(back); val y = zwDecode(sent); return x != null && y != null && x.sig == y.sig
    }
}

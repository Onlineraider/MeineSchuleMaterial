package app.meineschule.expressive.data

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * Experimentell: Dateien als reinen Text übertragen. Jeweils 20 Bit der Datei werden auf einen Unicode-Codepoint abgebildet
 * (U+0000–U+D7FF und U+E000–U+1007FF; die Surrogate D800–DFFF sind in UTF-8/JSON nicht darstellbar). Das nutzt praktisch den ganzen Unicode-Raum,
 * einschließlich Steuerzeichen – jedoch kann ein Server solche Zeichen verändern; deshalb enthält jede Datei eine CRC32-Prüfsumme.
 *
 * Nachricht: `⟦MSDF:<id>.<teil>.<gesamt>⟧` + Nutzdaten + `⟦/MSDF⟧`. Die Erkennung beim Empfang ist immer aktiv, nur das Senden ist optional.
 * Nutzdaten (vor der Codierung): Länge(4 Byte) · Namenslänge(1) · Name(UTF-8) · Daten · CRC32 über alles davor (4).
 */
object TextFile {
    const val START = "⟦MSDF:"; const val HEAD_END = '⟧'; const val END = "⟦/MSDF⟧"
    const val PART_CODEPOINTS = 1500
    const val MAX_MESSAGES = 5000   // Obergrenze je Datei (Teile liegen in einem Zusatz-Chat, nicht im Hauptchat)

    data class Part(val id: String, val idx: Int, val total: Int, val payload: String, val ascii: Boolean = false)
    data class Decoded(val name: String, val data: ByteArray)
    sealed interface State { data class Done(val file: Decoded) : State; data class Missing(val have: Int, val total: Int) : State; data object Broken : State }

    /** „Wenig Daten“-Modus: 87 ASCII-Zeichen (0x21–0x7E ohne " & ' + < > \), je 3 Zeichen = 19 Bit (≈ +26 % statt +57 % Bytes). Header-Feld `.a`. */
    private val ALPHA: String = (0x21..0x7E).map { it.toChar() }.filter { it !in "\"&'+<>\\" }.joinToString("")
    private val ALPHA_IDX = IntArray(128) { -1 }.also { a -> ALPHA.forEachIndexed { i, c -> a[c.code] = i } }
    private const val B = 87
    private fun toCp(v: Int) = if (v < 0xD800) v else v + 0x800
    private fun fromCp(cp: Int): Int = when { cp < 0xD800 -> cp; cp >= 0xE000 && cp - 0x800 < (1 shl 20) -> cp - 0x800; else -> -1 }

    fun isFileMessage(content: String?) = content != null && (content.trimStart().startsWith(START) || content.contains(REF_START))

    // ---- Zusatz-Chat („Schatten-Chat“) je Hauptchat: trägt die Dateiteile; der Name verrät dem Client, zu welchem Chat er gehört ----
    const val SHADOW_PREFIX = "\u27E6MSDF-CH:"; const val REF_START = "\u27E6MSDF-REF:"
    fun shadowName(mainId: String) = SHADOW_PREFIX + mainId.lowercase() + HEAD_END
    fun shadowMainId(name: String?): String? = name?.trim()?.takeIf { it.startsWith(SHADOW_PREFIX) && it.endsWith(HEAD_END) }?.removePrefix(SHADOW_PREFIX)?.removeSuffix(HEAD_END.toString())?.lowercase()?.takeIf { it.isNotBlank() }

    /** Verweis im Hauptchat: lesbarer Text für andere Apps + Marker für diese App. Die Dateiteile selbst werden erst auf Tipp geladen. */
    data class Ref(val id: String, val total: Int, val bytes: Int, val name: String)
    fun refMessage(id: String, total: Int, bytes: Int, name: String) = "\uD83D\uDCE6 $name (${bytes / 1024 + 1} KB) – Datei als Text\n$REF_START$id.$total.$bytes.${java.net.URLEncoder.encode(name, "UTF-8")}$HEAD_END"
    fun parseRef(content: String?): Ref? {
        val c = content ?: return null; val s = c.indexOf(REF_START); if (s < 0) return null
        val e = c.indexOf(HEAD_END, s); if (e < 0) return null
        val h = c.substring(s + REF_START.length, e).split('.', limit = 4); if (h.size != 4) return null
        return Ref(h[0], h[1].toIntOrNull() ?: return null, h[2].toIntOrNull() ?: return null, runCatching { java.net.URLDecoder.decode(h[3], "UTF-8") }.getOrDefault(h[3]))
    }

    fun parse(content: String): Part? {
        val t = content.trim(); if (!t.startsWith(START) || !t.endsWith(END)) return null
        val he = t.indexOf(HEAD_END, START.length); if (he < 0) return null
        val h = t.substring(START.length, he).split('.'); if (h.size != 3 && !(h.size == 4 && h[3] == "a")) return null
        val idx = h[1].toIntOrNull() ?: return null; val total = h[2].toIntOrNull() ?: return null
        if (idx < 1 || total < 1 || idx > total) return null
        return Part(h[0], idx, total, t.substring(he + 1, t.length - END.length), h.size == 4)
    }

    /** Datei → Textnachrichten (jeweils höchstens [PART_CODEPOINTS] Zeichen Nutzdaten). */
    fun encode(name: String, data: ByteArray, partCp: Int = PART_CODEPOINTS, fixedId: String? = null, compress: Boolean = false, fewBytes: Boolean = false): List<String> {
        val nb = name.toByteArray().let { if (it.size > 200) it.copyOf(200) else it }
        val z = if (compress) deflate(data) else null   // nur wenn es sich lohnt, sonst bleibt es das alte (v1) Format
        val body = ByteArrayOutputStream().apply {
            if (z == null) { write(ByteBuffer.allocate(4).putInt(data.size).array()); write(nb.size); write(nb); write(data) }
            else { write(ByteBuffer.allocate(4).putInt(z.size).array()); write(V2); write(FLAG_DEFLATE); write(nb.size); write(nb); write(z) }
        }.toByteArray()
        val crc = CRC32().apply { update(body) }.value.toInt()
        val all = body + ByteBuffer.allocate(4).putInt(crc).array()
        val id = fixedId ?: (1..6).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
        if (fewBytes) {
            val sb = CharArray(((all.size * 8 + 18) / 19) * 3); var n = 0; var buf = 0L; var bits = 0
            fun put(v: Int) { sb[n++] = ALPHA[v / (B * B)]; sb[n++] = ALPHA[(v / B) % B]; sb[n++] = ALPHA[v % B] }
            for (b in all) { buf = (buf shl 8) or (b.toLong() and 0xFF); bits += 8; while (bits >= 19) { put(((buf shr (bits - 19)) and 0x7FFFF).toInt()); bits -= 19; buf = buf and ((1L shl bits) - 1) } }
            if (bits > 0) put(((buf shl (19 - bits)) and 0x7FFFF).toInt())
            val size = (partCp.coerceAtLeast(3) / 3) * 3; val total = (n + size - 1) / size
            return (0 until total).map { i -> val from = i * size; START + id + "." + (i + 1) + "." + total + ".a" + HEAD_END + String(sb, from, minOf(size, n - from)) + END }
        }
        val cps = IntArray((all.size * 8 + 19) / 20); var n = 0; var buf = 0L; var bits = 0
        for (b in all) { buf = (buf shl 8) or (b.toLong() and 0xFF); bits += 8; while (bits >= 20) { cps[n++] = toCp(((buf shr (bits - 20)) and 0xFFFFF).toInt()); bits -= 20; buf = buf and ((1L shl bits) - 1) } }
        if (bits > 0) cps[n++] = toCp(((buf shl (20 - bits)) and 0xFFFFF).toInt())
        val size = partCp.coerceAtLeast(1); val total = (n + size - 1) / size
        return (0 until total).map { i -> val from = i * size; val len = minOf(size, n - from); START + id + "." + (i + 1) + "." + total + HEAD_END + String(cps, from, len) + END }
    }
    /** v2: Namenslängen-Byte 0xFE, dann Flags (Bit 0 = Deflate roh), Namenslänge, Name, gespeicherte Daten. v1-Clients sehen daran „beschädigt“. */
    const val V2 = 0xFE; const val FLAG_DEFLATE = 1; const val MAX_INFLATED = 512L * 1024 * 1024
    fun deflate(data: ByteArray): ByteArray? {
        if (data.size < 64) return null
        val d = java.util.zip.Deflater(9, true); d.setInput(data); d.finish(); val out = ByteArrayOutputStream(data.size / 2 + 64); val buf = ByteArray(65536)
        while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n); if (out.size() >= data.size - 16) { d.end(); return null } }
        d.end(); return out.toByteArray().takeIf { it.size < data.size * 0.97 && it.size <= data.size - 16 }
    }
    fun inflate(z: ByteArray): ByteArray? {
        val i = java.util.zip.Inflater(true); i.setInput(z); val out = ByteArrayOutputStream(z.size * 3); val buf = ByteArray(65536)
        try { while (!i.finished()) { val n = i.inflate(buf); if (n == 0 && (i.needsInput() || i.needsDictionary())) return null; out.write(buf, 0, n); if (out.size() > MAX_INFLATED) return null } } catch (_: java.util.zip.DataFormatException) { return null } finally { i.end() }
        return out.toByteArray()
    }
    /** Anzahl Nachrichten, ohne zu codieren (für die Vorab-Prüfung). */
    fun estimateParts(dataBytes: Int, nameBytes: Int, partCp: Int): Int { val cp = ((9L + nameBytes + dataBytes) * 8 + 19) / 20; val s = partCp.coerceAtLeast(1); return ((cp + s - 1) / s).toInt().coerceAtLeast(1) }
    /** Zufällige Nutzdaten aus dem gesamten Codierungsraum (für den Übertragungstest). */
    fun randomPayload(n: Int, rnd: java.util.Random = java.util.Random()): String { val a = IntArray(n) { toCp(rnd.nextInt(1 shl 20)) }; return String(a, 0, n) }

    /** Setzt alle Teile mit gleicher Kennung zusammen. */
    fun assemble(parts: List<Part>): State = try { assembleUnsafe(parts) } catch (_: OutOfMemoryError) { State.Broken }
    private fun assembleUnsafe(parts: List<Part>): State {
        val total = parts.first().total; val byIdx = parts.associateBy { it.idx }
        if (byIdx.size < total) return State.Missing(byIdx.size, total)
        val ascii = parts.first().ascii; val w = if (ascii) 19 else 20
        val bytes = ByteArrayOutputStream(parts.sumOf { it.payload.length } * 20 / 16 / 2 + 16); var buf = 0L; var bits = 0
        fun push(v: Int) { buf = (buf shl w) or v.toLong(); bits += w; while (bits >= 8) { bytes.write(((buf shr (bits - 8)) and 0xFF).toInt()); bits -= 8; buf = buf and ((1L shl bits) - 1) } }
        var tri = 0; var tn = 0
        for (i in 1..total) { val p = byIdx[i] ?: return State.Broken; if (p.ascii != ascii) return State.Broken; var k = 0
            while (k < p.payload.length) {
                if (ascii) { val c = p.payload[k++].code; val d = if (c < 128) ALPHA_IDX[c] else -1; if (d < 0) return State.Broken; tri = tri * B + d; if (++tn == 3) { if (tri >= (1 shl 19)) return State.Broken; push(tri); tri = 0; tn = 0 } }
                else { val cp = p.payload.codePointAt(k); k += Character.charCount(cp); val v = fromCp(cp); if (v < 0) return State.Broken; push(v) } } }
        if (tn != 0) return State.Broken
        val a = bytes.toByteArray(); if (a.size < 9) return State.Broken
        val len = ByteBuffer.wrap(a, 0, 4).int; val nl0 = a[4].toInt() and 0xFF
        val v2 = nl0 == V2; if (v2 && a.size < 12) return State.Broken
        val flags = if (v2) a[5].toInt() and 0xFF else 0; val nl = if (v2) a[6].toInt() and 0xFF else nl0; val hdr = (if (v2) 7 else 5) + nl
        val end = hdr + len; if (len < 0 || nl > 200 || end + 4 > a.size) return State.Broken
        val crc = CRC32().apply { update(a, 0, end) }.value.toInt(); if (crc != ByteBuffer.wrap(a, end, 4).int) return State.Broken
        var data = a.copyOfRange(hdr, end); if (flags and FLAG_DEFLATE != 0) data = inflate(data) ?: return State.Broken
        return State.Done(Decoded(String(a, hdr - nl, nl), data))
    }
}

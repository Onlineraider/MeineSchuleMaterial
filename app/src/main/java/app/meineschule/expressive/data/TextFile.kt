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

    data class Part(val id: String, val idx: Int, val total: Int, val payload: String)
    data class Decoded(val name: String, val data: ByteArray)
    sealed interface State { data class Done(val file: Decoded) : State; data class Missing(val have: Int, val total: Int) : State; data object Broken : State }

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
        val h = t.substring(START.length, he).split('.'); if (h.size != 3) return null
        val idx = h[1].toIntOrNull() ?: return null; val total = h[2].toIntOrNull() ?: return null
        if (idx < 1 || total < 1 || idx > total) return null
        return Part(h[0], idx, total, t.substring(he + 1, t.length - END.length))
    }

    /** Datei → Textnachrichten (jeweils höchstens [PART_CODEPOINTS] Zeichen Nutzdaten). */
    fun encode(name: String, data: ByteArray, partCp: Int = PART_CODEPOINTS, fixedId: String? = null): List<String> {
        val nb = name.toByteArray().let { if (it.size > 200) it.copyOf(200) else it }
        val body = ByteArrayOutputStream().apply { write(ByteBuffer.allocate(4).putInt(data.size).array()); write(nb.size); write(nb); write(data) }.toByteArray()
        val crc = CRC32().apply { update(body) }.value.toInt()
        val all = body + ByteBuffer.allocate(4).putInt(crc).array()
        val cps = IntArray((all.size * 8 + 19) / 20); var n = 0; var buf = 0L; var bits = 0
        for (b in all) { buf = (buf shl 8) or (b.toLong() and 0xFF); bits += 8; while (bits >= 20) { cps[n++] = toCp(((buf shr (bits - 20)) and 0xFFFFF).toInt()); bits -= 20; buf = buf and ((1L shl bits) - 1) } }
        if (bits > 0) cps[n++] = toCp(((buf shl (20 - bits)) and 0xFFFFF).toInt())
        val id = fixedId ?: (1..6).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
        val size = partCp.coerceAtLeast(1); val total = (n + size - 1) / size
        return (0 until total).map { i -> val from = i * size; val len = minOf(size, n - from); START + id + "." + (i + 1) + "." + total + HEAD_END + String(cps, from, len) + END }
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
        val bytes = ByteArrayOutputStream(parts.sumOf { it.payload.length } * 20 / 16 / 2 + 16); var buf = 0L; var bits = 0
        for (i in 1..total) { val p = byIdx[i] ?: return State.Broken; var k = 0
            while (k < p.payload.length) { val cp = p.payload.codePointAt(k); k += Character.charCount(cp); val v = fromCp(cp); if (v < 0) return State.Broken
                buf = (buf shl 20) or v.toLong(); bits += 20; while (bits >= 8) { bytes.write(((buf shr (bits - 8)) and 0xFF).toInt()); bits -= 8; buf = buf and ((1L shl bits) - 1) } } }
        val a = bytes.toByteArray(); if (a.size < 9) return State.Broken
        val len = ByteBuffer.wrap(a, 0, 4).int; val nl = a[4].toInt() and 0xFF
        val end = 5 + nl + len; if (len < 0 || end + 4 > a.size) return State.Broken
        val crc = CRC32().apply { update(a, 0, end) }.value.toInt(); if (crc != ByteBuffer.wrap(a, end, 4).int) return State.Broken
        return State.Done(Decoded(String(a, 5, nl), a.copyOfRange(5 + nl, end)))
    }
}

package app.meineschule.expressive

import app.meineschule.expressive.data.Stealth
import org.junit.Assert.*
import org.junit.Test

class StealthTest {
    private fun cps(s: String) = s.codePoints().toArray().joinToString(" ") { Integer.toHexString(it).uppercase() }
    @Test fun vsVector() { assertEquals("E013D E0143 E0134 E0136 FE01 E01D2 E018F E0196 E0131 E01D2 E018F E0197", cps(Stealth.hideBytes(1, "⟦A⟧".toByteArray()))) }
    @Test fun zwMatchesSpec() { // unabhängig nachgebaut: 'A' = 0x0041 = 0000000001000001
        val exp = "0000000001000001".map { if (it == '1') '​' else '‌' }.joinToString("‍")
        assertEquals(exp, Stealth.zwEncode("A")); assertEquals(31, exp.length) }
    @Test fun roundTripZw() { val legacy = "⟦MSDF-KEY:1.abcDEF-_.1⟧"; val c = Stealth.conceal(legacy, "🔑 Schlüsselaustausch")
        assertTrue(c.startsWith("🔑 Schlüsselaustausch")); assertEquals("🔑 Schlüsselaustausch\n$legacy", Stealth.reveal(c)); assertEquals("🔑 Schlüsselaustausch", Stealth.strip(c)) }
    @Test fun refKeepsFirstLine() { val l = "📦 a.pdf (1 KB) – Datei als Text\n⟦MSDF-REF:x.1.2.n⟧"; assertEquals(l, Stealth.reveal(Stealth.conceal(l))) }
    @Test fun longFallsBackToVs() { val l = "⟦MSDF-E2E:" + "a".repeat(2000) + "⟧"; val c = Stealth.conceal(l, "🔒 Verschlüsselte Nachricht"); assertNotNull(Stealth.find(c)); assertEquals("🔒 Verschlüsselte Nachricht\n$l", Stealth.reveal(c)) }
    @Test fun normalTextUntouched() { for (t in listOf("Hallo", "👨‍👩‍👧 Familie", "❤️", "")) assertEquals(t, Stealth.reveal(t)) }
    @Test fun truncatedPreviewShowsVisibleOnly() { val c = Stealth.conceal("⟦MSDF-E2E:abcdefghij⟧", "🔒 Verschlüsselte Nachricht"); assertEquals("🔒 Verschlüsselte Nachricht", Stealth.reveal(c.substring(0, c.length - 40))) }
    @Test fun shadowName() { val g = "01234567-89ab-cdef-0123-456789abcdef"; val b = g.replace("-", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertEquals("⟦MSDF-CH:$g⟧", Stealth.revealName("🛠 MSD-Client Hilfschat" + Stealth.hideBytes(Stealth.KIND_SHADOW, b))) }
    @Test fun intactDetectsChange() { val c = Stealth.conceal("⟦MSDF-KEY:1.a.1⟧", "k"); assertTrue(Stealth.intact(c, c)); assertFalse(Stealth.intact(c.replace("‍", ""), c)); assertFalse(Stealth.intact("k", c)) }
}

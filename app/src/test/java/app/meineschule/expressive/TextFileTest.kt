package app.meineschule.expressive

import app.meineschule.expressive.data.TextFile
import org.junit.Assert.*
import org.junit.Test

class TextFileTest {
    private fun roundTrip(data: ByteArray, name: String = "Datei ä.bin"): TextFile.State {
        val parts = TextFile.encode(name, data).map { TextFile.parse(it)!! }
        return TextFile.assemble(parts.shuffled())
    }
    @Test fun roundTripRandomAndEdgeSizes() {
        val r = java.util.Random(42)
        for (n in listOf(0, 1, 2, 3, 4, 5, 9, 10, 11, 100, 3749, 3750, 3751, 20000)) {
            val d = ByteArray(n).also { r.nextBytes(it) }
            val s = roundTrip(d); assertTrue("n=$n $s", s is TextFile.State.Done)
            val f = (s as TextFile.State.Done).file; assertArrayEquals(d, f.data); assertEquals("Datei ä.bin", f.name)
        }
    }
    @Test fun allByteValuesAndSurrogateGap() {
        val d = ByteArray(256 * 40) { (it % 256).toByte() }; val s = roundTrip(d); assertArrayEquals(d, (s as TextFile.State.Done).file.data)
        val ff = ByteArray(5000) { 0xFF.toByte() }; assertArrayEquals(ff, (roundTrip(ff) as TextFile.State.Done).file.data)
    }
    @Test fun messagesAreValidUtf16AndDetectable() {
        val msgs = TextFile.encode("a.bin", ByteArray(4000) { (it * 31).toByte() })
        msgs.forEach { m -> assertTrue(TextFile.isFileMessage(m)); assertEquals(m, String(m.toByteArray(Charsets.UTF_8), Charsets.UTF_8)) }
        assertFalse(TextFile.isFileMessage("Hallo Welt")); assertNull(TextFile.parse("Hallo"))
    }
    @Test fun detectsCorruptionAndMissingParts() {
        val msgs = TextFile.encode("a.bin", ByteArray(9000) { it.toByte() }); val parts = msgs.map { TextFile.parse(it)!! }
        assertTrue(TextFile.assemble(parts.drop(1)) is TextFile.State.Missing)
        val bad = parts.toMutableList(); bad[0] = bad[0].copy(payload = bad[0].payload.replaceFirst(bad[0].payload.substring(0, 1), "x"))
        assertTrue(TextFile.assemble(bad) is TextFile.State.Broken)
    }
    @Test fun trimmedWhitespaceAroundStillParses() { assertNotNull(TextFile.parse("  \n" + TextFile.encode("a", byteArrayOf(1, 2, 3))[0] + " \n")) }
    @Test fun refAndShadowNames() {
        val m = TextFile.refMessage("abc123", 7, 12345, "Mein Bild.v2 (1).png"); val r = TextFile.parseRef(m)!!
        assertEquals("abc123", r.id); assertEquals(7, r.total); assertEquals(12345, r.bytes); assertEquals("Mein Bild.v2 (1).png", r.name)
        assertTrue(TextFile.isFileMessage(m)); assertNull(TextFile.parseRef("Hallo"))
        val n = TextFile.shadowName("AB12-CD"); assertEquals("ab12-cd", TextFile.shadowMainId(n)); assertNull(TextFile.shadowMainId("Klasse 10c"))
    }
}

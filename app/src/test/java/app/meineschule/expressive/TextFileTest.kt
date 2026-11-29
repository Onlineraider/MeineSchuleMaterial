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
    @Test fun specVectors() {
        fun cps(m: String) = TextFile.parse(m)!!.payload.codePoints().toArray().joinToString(" ") { Integer.toHexString(it) }
        val v1 = TextFile.encode("hallo.txt", "Hello".toByteArray(), 1500, "abc123")
        assertEquals(1, v1.size)
        assertEquals("0 509 68e16 c746f 2ef47 87c48 65ec6 c77f1 57020 60800", cps(v1[0]))
        val v2 = TextFile.encode("a.bin", ByteArray(10) { it.toByte() }, 5, "zz9")
        assertEquals(2, v2.size)
        assertEquals("0 a05 61ae6 2716e 10", cps(v2[0])); assertEquals("20b04 5060 71009 c60a1 11b00", cps(v2[1]))
        assertTrue(v2[0].startsWith("\u27E6MSDF:zz9.1.2\u27E7"))
    }
    @Test fun v2DeflateVectorAndRoundtrip() {
        val cps = intArrayOf(0x0,0x16fe,0x1057,0x23674,0x78f4f,0x350cd,0xca49d,0x75908,0x504d2,0x95954,0xf098e,0x59472,0x68a0,0x308de,0x4baf8,0x20800)
        val part = TextFile.Part("v3", 1, 1, String(cps, 0, cps.size))
        val r = TextFile.assemble(listOf(part)) as TextFile.State.Done
        assertEquals("r.txt", r.file.name); assertArrayEquals("Hello, Welt! ".repeat(50).toByteArray(), r.file.data)
        val big = ByteArray(50_000) { (it % 7).toByte() }
        val enc = TextFile.encode("k.bin", big, 1500, compress = true); assertTrue(enc.size < 12)
        val d = TextFile.assemble(enc.map { TextFile.parse(it)!! }.reversed()) as TextFile.State.Done; assertArrayEquals(big, d.file.data)
        val rnd = ByteArray(5000).also { java.util.Random(1).nextBytes(it) }
        val e2 = TextFile.encode("r.bin", rnd, 1500, compress = true); assertEquals(TextFile.encode("r.bin", rnd, 1500, "x").size, e2.size)  // nicht komprimierbar → altes Format
    }
    @Test fun fewBytesMode() {
        val m = TextFile.encode("hallo.txt", "Hello".toByteArray(), 1500, "abc123", fewBytes = true)
        assertEquals(1, m.size); assertEquals("\u27E6MSDF:abc123.1.1.a\u27E7!!!!%e?Grbb^ig!5@j.,ZMA8iA2(H)\u27E6/MSDF\u27E7", m[0])
        val rnd = java.util.Random(7)
        for (n in listOf(0, 1, 2, 3, 9, 10, 100, 3749, 20_000, 70_000)) {
            val d = ByteArray(n).also { rnd.nextBytes(it) }; if (n > 5) java.util.Arrays.fill(d, 2, minOf(n, 40), 0xFF.toByte())
            val enc = TextFile.encode("ä.bin", d, 100, fewBytes = true, compress = true).map { TextFile.parse(it)!! }.reversed()
            assertTrue(enc.all { it.ascii && it.payload.length % 3 == 0 })
            val r = TextFile.assemble(enc) as TextFile.State.Done; assertArrayEquals(d, r.file.data); assertEquals("ä.bin", r.file.name)
        }
        val bad = TextFile.parse(m[0].replace("!5@", "!5\""))!!; assertEquals(TextFile.State.Broken, TextFile.assemble(listOf(bad)))
    }
}

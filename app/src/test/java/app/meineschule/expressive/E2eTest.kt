package app.meineschule.expressive

import app.meineschule.expressive.data.E2e
import org.junit.Assert.*
import org.junit.Test

class E2eTest {
    // Vektor aus der Web-App (test/e2e.test.mjs): Schlüssel A/B, Salt 0..15, Nonce 100..111, Chat "AB12-cd"
    private val aPkcs8 = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgcDpJYoA2UZ59E5mEx4TyUj7a-Ash5OG_TUO5l6b2NGehRANCAAQc6nGhmGILLSzCyHcPRAdYF2RmJ9g_0-j2BR2OMyi0ajLD219wFH962r6Npt6zqhvHMidjQgbyaEadiU-XsE8k"; private val aPub = "BBzqcaGYYgstLMLIdw9EB1gXZGYn2D_T6PYFHY4zKLRqMsPbX3AUf3ravo2m3rOqG8cyJ2NCBvJoRp2JT5ewTyQ"; private val bPkcs8 = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQg86CXVldJeLHCxW2TmEzKNcXV-7GiOQq0XBfekyechXehRANCAATa2HmOW4zlmn2ZNY9UrYMLEQZKb7lu-U6uSjDWIKTgChX-8toD2ltmIAlfYyprZNLRrKnJDoOpZ4vvZONQOquy"; private val bPub = "BNrYeY5bjOWafZk1j1StgwsRBkpvuW75Tq5KMNYgpOAKFf7y2gPaW2YgCV9jKmtk0tGsqckOg6lni-9k41A6q7I"
    private val msg = "🔒 Verschlüsselte Nachricht\n⟦MSDF-E2E:1.alJnVI3l.h8jnxuD5.AAECAwQFBgcICQoLDA0OD2RlZmdoaWprbG1ub7E53aIkKPEkpCupGZMzXgjMYow8pExJwiBsgMW_XqjtI7aB⟧"
    private val bk = "MSDFKEY1.AAECAwQFBgcICQoLDA0ODw.ZGVmZ2hpamtsbW5v.c6MkxhWUO8zC_9YGMcW2UtKUgI-XGaMn59_u9R2eoCcJ13o2ZuSvtR4s6QnD6YEzHAga0ItwxjQe9nY4U54ltmPdeX5L0yEx_dN22GRM2it3sjOxgSNq9WxI_ak0UCwJqo_OoywHmvvwq6ZjMfbaHLKvC7Q52s4sURMOCWqkcKQxmD8brwomiaPgXbMJbiCcwSXyWNEwePzb3riaqgq_eupWKGt4pKnpoNWz6huskZmaJXEbVyML2Yi-I0AwJr21aYnE2HvdRgsdysE42XN1AXQuFJfe00qThP9Iqw"
    private val a get() = E2e.identityOf(E2e.unb64u(aPkcs8), E2e.unb64u(aPub)); private val b get() = E2e.identityOf(E2e.unb64u(bPkcs8), E2e.unb64u(bPub))

    @Test fun webVectorDecryptsAndMatchesExactly() {
        val salt = ByteArray(16) { it.toByte() }; val nonce = ByteArray(12) { (100 + it).toByte() }
        assertEquals(msg, E2e.encrypt(a, b.pub, "AB12-cd", "Hallo Welt ✓ \uD83D\uDE00", salt, nonce))
        assertEquals("Hallo Welt ✓ \uD83D\uDE00", E2e.decrypt(b, mapOf(E2e.fp(a.pub) to a.pub), "ab12-CD", msg))
        assertEquals("Hallo Welt ✓ \uD83D\uDE00", E2e.decrypt(a, mapOf(E2e.fp(b.pub) to b.pub), "AB12-cd", msg))   // Absender liest eigene Nachricht
        assertEquals("alJnVI3l", E2e.fp(a.pub)); assertEquals("2588 FD5D 023C 263B 3659 FD81", E2e.safety(a.pub, b.pub)); assertEquals("2588 FD5D 023C 263B 3659 FD81", E2e.safety(b.pub, a.pub))
    }
    @Test fun rejectsWrongChatMissingKeyAndTampering() {
        val keys = mapOf(E2e.fp(a.pub) to a.pub)
        assertThrows(Exception::class.java) { E2e.decrypt(b, keys, "anderer-chat", msg) }
        assertThrows(Exception::class.java) { E2e.decrypt(b, emptyMap(), "ab12-cd", msg) }
        val i = msg.length - 6; val bad = msg.substring(0, i) + (if (msg[i] == 'A') 'B' else 'A') + msg.substring(i + 1)
        assertThrows(Exception::class.java) { E2e.decrypt(b, keys, "ab12-cd", bad) }
    }
    @Test fun roundtripFreshIdentities() {
        val x = E2e.newIdentity(); val y = E2e.newIdentity(); val long = "x".repeat(5000) + "ä😀"
        val m = E2e.encrypt(x, y.pub, "c1", long); assertTrue(E2e.isMsg(m))
        assertEquals(long, E2e.decrypt(y, mapOf(E2e.fp(x.pub) to x.pub), "c1", m)); assertEquals(long, E2e.decrypt(x, mapOf(E2e.fp(y.pub) to y.pub), "c1", m))
    }
    @Test fun keyAnnounceAndBackup() {
        val k = E2e.parseKey(E2e.keyMsg(a.pub, true))!!; assertTrue(k.flag); assertArrayEquals(a.pub, k.pub); assertFalse(E2e.parseKey(E2e.keyMsg(a.pub, false))!!.flag); assertNull(E2e.parseKey("⟦MSDF-KEY:1.AAAA.1⟧"))
        val imp = E2e.importBackup(bk, "geheim"); assertArrayEquals(a.pub, imp.pub)
        assertEquals("ok", E2e.decrypt(b, mapOf(E2e.fp(a.pub) to a.pub), "c", E2e.encrypt(imp, b.pub, "c", "ok")))
        assertThrows(Exception::class.java) { E2e.importBackup(bk, "falsch") }
        assertTrue(E2e.importBackup(E2e.backup(a, "pw"), "pw").pub.contentEquals(a.pub))
    }
}

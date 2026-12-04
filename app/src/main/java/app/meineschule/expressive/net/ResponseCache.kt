package app.meineschule.expressive.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Erzwingt im Datensparmodus einen echten Netzwerkabruf (Nutzer hat „Aktualisieren“ gewählt). */
class ForceNet : AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<ForceNet> }

/** Sammelt, ob/seit wann Daten aus dem lokalen Speicher kamen (für die Anzeige „Gespeichert · Stand …“). */
class CacheProbe : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CacheProbe>
    @Volatile var oldest: Long? = null
    fun hit(ts: Long) { val o = oldest; if (o == null || ts < o) oldest = ts }
}

class CacheHit(val ts: Long, val value: JsonElement?)

/**
 * Dauerhafter Antwort-Speicher (app-privat, `filesDir`) – nur im Datensparmodus aktiv.
 * Format je Datei: erste Zeile Zeitstempel (ms), danach das JSON. Begrenzt auf ca. 24 MB (älteste zuerst entfernt).
 */
class ResponseCache(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun file(key: String) = File(dir, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(40))

    suspend fun read(key: String): CacheHit? = withContext(Dispatchers.IO) {
        try {
            val f = file(key); if (!f.isFile) return@withContext null
            val t = f.readText(); val nl = t.indexOf('\n'); if (nl < 0) return@withContext null
            CacheHit(t.substring(0, nl).toLong(), t.substring(nl + 1).let { if (it == "null") null else json.parseToJsonElement(it) })
        } catch (e: Exception) { null }
    }

    suspend fun write(key: String, value: JsonElement?) = withContext(Dispatchers.IO) {
        try { dir.mkdirs(); val f = file(key); val tmp = File(dir, f.name + ".tmp")
            tmp.writeText("${System.currentTimeMillis()}\n${value?.toString() ?: "null"}"); tmp.renameTo(f); trim() } catch (e: Exception) { }
    }

    private fun trim() {
        val all = dir.listFiles()?.filter { it.isFile } ?: return; var sum = all.sumOf { it.length() }
        if (sum <= 24L * 1024 * 1024) return
        for (f in all.sortedBy { it.lastModified() }) { if (sum <= 18L * 1024 * 1024) break; sum -= f.length(); f.delete() }
    }

    fun clear() { dir.listFiles()?.forEach { it.delete() } }
}

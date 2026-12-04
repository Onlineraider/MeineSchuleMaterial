package app.meineschule.expressive.net

import app.meineschule.expressive.core.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Stundenplan über das separate, cookie-authentifizierte Webportal.
 * Die Portal-Sitzung wird über die dokumentierte One-Time-Token-Brücke
 * (`Account/Login?token=…&inapp=1&returnurl=/{school}/schedule`) aufgebaut – ohne Passwort.
 * Cookies liegen nur im Arbeitsspeicher dieses Clients (kein Disk-Cache), Redirects nur innerhalb derselben Origin.
 */
class PortalClient(private val api: ApiClient, base: OkHttpClient, private val origin: String) {
    private class MemoryJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { val l = store.getOrPut(url.host) { mutableListOf() }; synchronized(l) { cookies.forEach { c -> l.removeAll { it.name == c.name }; if (c.expiresAt > System.currentTimeMillis()) l.add(c) } } }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = store[url.host]?.let { l -> synchronized(l) { l.filter { it.matches(url) } } } ?: emptyList()
        fun clear() = store.clear()
    }
    private val jar = MemoryJar()
    private val originHost = origin.toHttpUrl().host
    private val client = base.newBuilder().cookieJar(jar).followRedirects(false).followSslRedirects(false).build()
    @Volatile private var establishedFor: String? = null

    private val mutex = Mutex(); @Volatile private var epoch = 0
    fun reset() { jar.clear(); establishedFor = null }
    /** Sitzung genau einmal aufbauen (auch bei vielen gleichzeitigen Anfragen auf langsamem Netz). [staleEpoch]: Aufbau nur, wenn niemand sonst inzwischen neu aufgebaut hat. */
    private suspend fun ensure(school: String, staleEpoch: Int? = null) = mutex.withLock {
        if (establishedFor != school || (staleEpoch != null && staleEpoch == epoch)) { establish(school); epoch++ }
    }

    private suspend fun getFollowing(start: HttpUrl, hops: Int = 6): Response {
        var url = start
        repeat(hops) { i ->
            val res = client.newCall(Request.Builder().url(url).header("Accept", "application/json, text/html").build()).await()
            if (res.isRedirect) {
                val next = res.header("Location")?.let { res.request.url.resolve(it) }; res.close()
                if (next == null || next.host != originHost || next.scheme != "https") throw ApiException(ErrorKind.Forbidden, "Unerwarteter Redirect")
                if (i > 0 && Regex("/account/(login|accessdenied)", RegexOption.IGNORE_CASE).containsMatchIn(next.encodedPath)) throw ApiException(ErrorKind.Forbidden, "Portal-Zugriff verweigert")
                url = next
            } else return res
        }
        throw ApiException(ErrorKind.Server, "Zu viele Weiterleitungen")
    }

    private suspend fun establish(school: String) {
        reset()
        val ott = J(api.post(api.global("OneTimeToken"))).str("token") ?: throw ApiException(ErrorKind.Server, "Kein One-Time-Token erhalten")
        val url = "$origin/Account/Login".toHttpUrl().newBuilder().addQueryParameter("token", ott).addQueryParameter("inapp", "1").addQueryParameter("returnurl", "/$school/schedule").build()
        getFollowing(url).use { }
        establishedFor = school
    }

    /** JSON der Stundenplanwoche, die [date] enthält. [studentId] optional (Schüleransicht). */
    suspend fun scheduleJson(school: String, date: LocalDate, studentId: String?, cog: String? = null, view: String? = null): JsonElement =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { scheduleJsonImpl(school, date, studentId, cog, view) }
    private suspend fun scheduleJsonImpl(school: String, date: LocalDate, studentId: String?, cog: String?, view: String?): JsonElement {
        suspend fun fetch(): JsonElement {
            val url = "$origin/${Urls.seg(school)}/schedule".toHttpUrl().newBuilder().addQueryParameter("handler", "Schedule").addQueryParameter("date", date.toString())
                .addQueryParameter("cog", cog.orEmpty()).addQueryParameter("t", "").addQueryParameter("s", studentId.orEmpty()).addQueryParameter("view", view.orEmpty()).build()
            getFollowing(url).use { r ->
                val text = r.body?.string().orEmpty()
                val isJson = r.header("Content-Type")?.contains("json", true) == true
                if (!r.isSuccessful || !isJson) throw ApiException(ErrorKind.Forbidden, "Portal hat kein JSON geliefert")
                return Json.parseToJsonElement(text)
            }
        }
        val key = "portal:$school:$date:${studentId.orEmpty()}:${cog.orEmpty()}:${view.orEmpty()}"
        val c = api.cache.takeIf { LowData.on }; val ctx = currentCoroutineContext()
        if (c != null && ctx[ForceNet] == null) c.read(key)?.let { ctx[CacheProbe]?.hit(it.ts); it.value?.let { v -> return v } }
        ensure(school); val ep = epoch
        return try {
            try { fetch() } catch (e: ApiException) {
                if (e.kind != ErrorKind.Forbidden) throw e
                ensure(school, ep); fetch() // abgelaufene Portal-Sitzung: einmal neu aufbauen
            }.also { v -> if (c != null && app.meineschule.expressive.data.parseSchedule(v).days.isNotEmpty()) c.write(key, v) }
        } catch (e: ApiException) {
            if (c != null && e.kind == ErrorKind.Network) c.read(key)?.let { ctx[CacheProbe]?.hit(it.ts); it.value?.let { v -> return v } }
            throw e
        }
    }

    /** HTML der Portal-Seite „Stundenplan/Vertretungen“ für einen Tag (Tabelle „Änderungen“ + Hinweise). Wird in [ChangesParser] ausgewertet. */
    suspend fun changesHtml(school: String, date: LocalDate): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { changesHtmlImpl(school, date) }
    private suspend fun changesHtmlImpl(school: String, date: LocalDate): String {
        suspend fun fetch(): String {
            val url = "$origin/${Urls.seg(school)}/schedule".toHttpUrl().newBuilder().addQueryParameter("date", date.toString()).addQueryParameter("cog", "").addQueryParameter("t", "").addQueryParameter("s", "").addQueryParameter("view", "").build()
            getFollowing(url).use { r -> val t = r.body?.string().orEmpty(); if (!r.isSuccessful || !t.contains("<", false)) throw ApiException(ErrorKind.Forbidden, "Portal hat keine Seite geliefert"); return t }
        }
        ensure(school); val ep = epoch
        return try { fetch() } catch (e: ApiException) { if (e.kind != ErrorKind.Forbidden) throw e; ensure(school, ep); fetch() }
    }
}

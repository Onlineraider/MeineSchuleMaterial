package app.meineschule.expressive.net

import app.meineschule.expressive.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** Zentraler API-Client: Basis-URL, Bearer (via Interceptor), JSON, einheitliche Fehler, Cancellation, Timeouts. */
class ApiClient(private val client: OkHttpClient, val origin: String) {
    /** Dauerhafter Antwort-Speicher für den Datensparmodus (gesetzt vom AppContainer). */
    @Volatile var cache: ResponseCache? = null
    private val noCache = Regex("Messenger/(Items|UserInfo|Info)/|Messenger/UserInfo|OneTimeToken|Auth")
    /** Aktueller Schul-Tag (Auth.School). Wird bei Schulwechsel gesetzt. */
    @Volatile var school: String? = null
    private val api = "$origin/Api/v1.0"
    private val jsonMt = "application/json; charset=utf-8".toMediaType()

    // Globale Routen: {origin}/Api/v1.0/App/App/...   Schulbezogen: {origin}/Api/v1.0/App/{school}/...
    fun global(p: String) = "$api/App/App/${p.trimStart('/')}"
    fun scoped(p: String): String = "$api/App/${Urls.seg(requireSchool())}/${p.trimStart('/')}"
    /** Download-/Bildrouten liegen unter /{school}/... (nicht im App-Präfix). */
    fun web(p: String): String = "$origin/${Urls.seg(requireSchool())}/${p.trimStart('/')}"
    fun account(p: String) = "$api/Account/${p.trimStart('/')}"
    private fun requireSchool() = school ?: throw ApiException(ErrorKind.Client, "Keine Schule gewählt")

    suspend fun request(builder: Request.Builder): Response {
        val res = try { client.newCall(builder.header("Accept", "application/json").build()).await() }
        catch (e: CancellationException) { throw e }
        catch (e: ApiException) { throw e }
        catch (e: IOException) { throw (e.cause as? ApiException) ?: ApiException(ErrorKind.Network, "Netzwerkfehler", cause = e) }
        if (!res.isSuccessful) { val s = res.code; res.close(); throw ApiException.fromStatus(s) }
        return res
    }

    private suspend fun json(builder: Request.Builder): JsonElement? = withContext(Dispatchers.IO) { request(builder).use { r ->
        val text = try { r.body?.string().orEmpty() } catch (e: IOException) { throw ApiException(ErrorKind.Network, "Netzwerkfehler", cause = e) }
        if (text.isBlank()) null else runCatching { Json.parseToJsonElement(text) }.getOrElse { JsonPrimitive(text) }
    } }

    /**
     * Im Datensparmodus: gespeicherte Antwort zuerst (egal wie alt), Netzwerk nur bei Nutzer-Aktualisierung ([ForceNet]) oder wenn nichts gespeichert ist;
     * bei Netzwerkfehler gilt die gespeicherte Antwort als Rückfall.
     */
    suspend fun get(url: String): JsonElement? {
        val c = cache; val use = LowData.on && c != null && !noCache.containsMatchIn(url)
        val ctx = currentCoroutineContext()
        if (use && ctx[ForceNet] == null) c!!.read(url)?.let { ctx[CacheProbe]?.hit(it.ts); return it.value }
        return try { json(Request.Builder().url(url).get()).also { if (use) c!!.write(url, it) } }
        catch (e: ApiException) { if (use && e.kind == ErrorKind.Network) c!!.read(url)?.let { ctx[CacheProbe]?.hit(it.ts); return it.value }; throw e }
    }
    suspend fun post(url: String, body: JsonElement? = null): JsonElement? =
        json(Request.Builder().url(url).post((body?.toString() ?: "").toRequestBody(jsonMt)))
    suspend fun patch(url: String, body: JsonElement): JsonElement? = json(Request.Builder().url(url).patch(body.toString().toRequestBody(jsonMt)))
    suspend fun delete(url: String): JsonElement? = json(Request.Builder().url(url).delete())
    suspend fun upload(url: String, bytes: ByteArray, mime: String, fileName: String): JsonElement? {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", Urls.safeFileName(fileName), bytes.toRequestBody(mime.toMediaType())).build()
        return json(Request.Builder().url(url).post(body))
    }
    suspend fun bytes(url: String): ByteArray = withContext(Dispatchers.IO) { request(Request.Builder().url(url).get().header("Accept", "*/*")).use { try { it.body?.bytes() ?: ByteArray(0) } catch (e: IOException) { throw ApiException(ErrorKind.Network, "Netzwerkfehler", cause = e) } } }
}

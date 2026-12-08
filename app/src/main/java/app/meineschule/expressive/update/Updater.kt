package app.meineschule.expressive.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.meineschule.expressive.BuildConfig
import app.meineschule.expressive.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class UpdateInfo(val version: String, val notes: String, val apkUrl: String, val size: Long, val sha256Url: String?, val page: String)

sealed interface UState {
    data object Idle : UState
    data object Checking : UState
    data class UpToDate(val at: Long) : UState
    data class Available(val info: UpdateInfo) : UState
    data class Downloading(val percent: Int) : UState
    data object Installing : UState
    data class Failed(val message: String) : UState
}

/**
 * Update-Prüfung über die GitHub-Releases und Installation per PackageInstaller (Session-API).
 * Nur in Release-Builds aktiv: Die Debug-Variante hat eine andere Paket-ID und würde sonst durch die Release-App „ersetzt“ werden.
 */
object Updater {
    const val REPO = "Onlineraider/MeineSchuleMaterial"
    const val ACTION = "app.meineschule.expressive.INSTALL_STATUS"
    val enabled get() = !BuildConfig.DEBUG
    val state = MutableStateFlow<UState>(UState.Idle)

    /** Der gemeinsame Client folgt aus Sicherheitsgründen keinen Weiterleitungen (Bearer); GitHub leitet Downloads aber auf CDN-Adressen um. Hier wird gar kein Token gesendet. */
    private fun client() = Http.plain().newBuilder().followRedirects(true).followSslRedirects(true).readTimeout(120, java.util.concurrent.TimeUnit.SECONDS).build()

    /** „1.2.3“, „v1.2.3-rc1“ → [1,2,3] */
    fun parse(v: String): List<Int> = Regex("""\d+""").findAll(v.removePrefix("v").substringBefore('-')).map { it.value.toIntOrNull() ?: 0 }.toList().let { l -> List(3) { l.getOrElse(it) { 0 } } }
    fun isNewer(remote: String, local: String): Boolean {
        val a = parse(remote); val b = parse(local)
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /** Nur den eigentlichen Änderungstext zeigen (ohne Signatur-/Installationsblock und Changelog-Link des Release-Workflows). */
    fun cleanNotes(b: String): String = b.lineSequence().takeWhile { !it.startsWith("Signatur:") && !it.startsWith("Installation:") && !it.contains("Full Changelog") }
        .filterNot { Regex("""^Version [\d.]+ \(versionCode \d+\)\.?$""").matches(it.trim()) }.joinToString("\n").trim()

    /** Fragt das neueste (Nicht-Vorab-)Release ab. Gibt `null` zurück, wenn aktuell. Wirft bei Netzwerk-/Formatfehlern. */
    suspend fun check(current: String = BuildConfig.VERSION_NAME): UpdateInfo? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest").header("Accept", "application/vnd.github+json").build()
        client().newCall(req).execute().use { r ->
            if (r.code == 404) throw IllegalStateException("Kein Release gefunden (Repository privat oder noch kein Release veröffentlicht).")
            if (!r.isSuccessful) throw IllegalStateException("GitHub antwortet mit ${r.code}.")
            val j = JSONObject(r.body?.string().orEmpty())
            val tag = j.optString("tag_name"); if (tag.isBlank()) throw IllegalStateException("Unerwartete Antwort.")
            val assets = j.optJSONArray("assets") ?: return@use null
            var apk: JSONObject? = null; var sha: String? = null
            for (i in 0 until assets.length()) { val a = assets.getJSONObject(i); val n = a.optString("name")
                if (n.endsWith(".apk")) apk = apk ?: a else if (n.endsWith(".apk.sha256") || n.endsWith(".sha256")) sha = a.optString("browser_download_url") }
            if (apk == null || !isNewer(tag, current)) return@use null
            UpdateInfo(tag.removePrefix("v"), cleanNotes(j.optString("body")), apk.optString("browser_download_url"), apk.optLong("size"), sha, j.optString("html_url"))
        }
    }

    suspend fun runCheck(ctx: Context): UpdateInfo? {
        state.value = UState.Checking
        return try { val i = check(); state.value = if (i != null) UState.Available(i) else UState.UpToDate(System.currentTimeMillis()); (ctx.applicationContext as app.meineschule.expressive.MsdApp).container.prefs.lastUpdateCheck = System.currentTimeMillis(); i }
        catch (e: Throwable) { state.value = UState.Failed(e.message ?: "Prüfung fehlgeschlagen"); null }
    }

    /** Lädt die APK in den Cache, prüft Größe, SHA-256 (falls veröffentlicht) und Paketname/Versionscode. */
    suspend fun download(ctx: Context, info: UpdateInfo, report: Boolean = true): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "update-${info.version}.apk")
        val http = client()
        val md = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("Download fehlgeschlagen (${r.code}).")
            val body = r.body ?: throw IllegalStateException("Leere Antwort."); val total = body.contentLength().takeIf { it > 0 } ?: info.size
            var done = 0L; var last = -1
            body.byteStream().use { inp -> out.outputStream().use { o -> val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n < 0) break; o.write(buf, 0, n); md.update(buf, 0, n); done += n
                    if (report && total > 0) { val p = (done * 100 / total).toInt(); if (p != last) { last = p; state.value = UState.Downloading(p) } } } } }
            if (info.size > 0 && out.length() != info.size) { out.delete(); throw IllegalStateException("Download unvollständig.") }
        }
        info.sha256Url?.let { u -> runCatching { http.newCall(Request.Builder().url(u).build()).execute().use { it.body?.string() } }.getOrNull()?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.lowercase()?.takeIf { it.length == 64 }?.let { want ->
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != want) { out.delete(); throw IllegalStateException("Prüfsumme stimmt nicht – Datei verworfen.") } } }
        val pi = ctx.packageManager.getPackageArchiveInfo(out.absolutePath, 0)
        if (pi == null || pi.packageName != ctx.packageName) { out.delete(); throw IllegalStateException("Die Datei gehört nicht zu dieser App.") }
        out
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()
    fun permissionIntent(ctx: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Installiert über eine PackageInstaller-Session. Ab Android 12 ohne Rückfrage, wenn das System es erlaubt (Update einer bereits
     * von uns installierten App); sonst meldet der [InstallReceiver] die nötige Bestätigung. Android 13+: Paketquelle „Sonstige“ wird gesetzt.
     */
    suspend fun install(ctx: Context, apk: File) = withContext(Dispatchers.IO) {
        state.value = UState.Installing
        val inst = ctx.packageManager.packageInstaller
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName); setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_OTHER)
        }
        val id = inst.createSession(p)
        inst.openSession(id).use { s ->
            apk.inputStream().use { i -> s.openWrite("update.apk", 0, apk.length()).use { o -> i.copyTo(o); s.fsync(o) } }
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pi.intentSender)
        }
    }

    /** Komplett: laden + installieren; Fehler landen in [state]. */
    suspend fun downloadAndInstall(ctx: Context, info: UpdateInfo) {
        try {
            install(ctx, download(ctx, info))
            kotlinx.coroutines.delay(90_000)   // Rückmeldung des Systems ausgeblieben?
            if (state.value is UState.Installing) state.value = UState.Failed("Keine Rückmeldung vom System. Prüfe, ob eine Installationsabfrage offen ist, und versuche es erneut.")
        } catch (e: Throwable) { if (e is kotlinx.coroutines.CancellationException) throw e; state.value = UState.Failed(e.message ?: "Update fehlgeschlagen") }
    }
}

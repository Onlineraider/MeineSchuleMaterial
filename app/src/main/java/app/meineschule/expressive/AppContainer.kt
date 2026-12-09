package app.meineschule.expressive

import app.meineschule.expressive.net.DebugLog
import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import app.meineschule.expressive.auth.*
import app.meineschule.expressive.core.*
import app.meineschule.expressive.data.*
import app.meineschule.expressive.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Persönliche, nicht geheime Einstellungen (Tokens/Zugangsdaten liegen ausschließlich im Keystore-SecureStore). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    enum class Mode { System, Light, Dark }
    enum class Seed(val label: String, val hueShift: Float) { Teal("Teal", 0f), Blue("Blau", 50f), Violet("Violett", 105f), Rose("Rose", 170f), Amber("Bernstein", -120f) }

    val mode = MutableStateFlow(runCatching { Mode.valueOf(sp.getString("mode", "System")!!) }.getOrDefault(Mode.System))
    val dynamicColor = MutableStateFlow(sp.getBoolean("dynamic", true))
    val seed = MutableStateFlow(runCatching { Seed.valueOf(sp.getString("seed", "Teal")!!) }.getOrDefault(Seed.Teal))
    val notifications = MutableStateFlow(sp.getBoolean("notify", false))
    val biometricLock = MutableStateFlow(sp.getBoolean("bio", false))
    val school = MutableStateFlow(sp.getString("school", null))
    val shareBase = MutableStateFlow(sp.getString("shareBase", DeepLinks.DEFAULT_SHARE_BASE)!!)
    val debug = MutableStateFlow(sp.getBoolean("debug", false).also { DebugLog.enabled.value = it })
    fun setDebug(v: Boolean) { debug.value = v; DebugLog.enabled.value = v; sp.edit().putBoolean("debug", v).apply(); if (!v) DebugLog.clear() }
    /** Übersetzungssprache: "system" (Standard = Systemsprache), "none" (Original) oder ein Sprachschlüssel der Schule. */
    val language = MutableStateFlow(sp.getString("language", "system")!!)
    fun setLanguage(v: String) { language.value = v; sp.edit().putString("language", v).apply() }
    /** Zu verwendende Übersetzung (null = Original) – bei „system“ nur, wenn die Schule die Systemsprache anbietet. */
    fun translation(langs: List<app.meineschule.expressive.data.Language>, pref: String = language.value): String? = when (pref) {
        "none" -> null
        "system" -> java.util.Locale.getDefault().language.lowercase().let { sys -> langs.firstOrNull { it.key.lowercase().take(2) == sys && sys != "de" }?.key }
        else -> langs.firstOrNull { it.key == pref }?.key
    }
    /** Zwischengespeicherte Verfügbarkeit von Diensten je Schule („Mehr“ blendet ungenutzte aus). null = unbekannt → anzeigen. */
    fun avail(school: String, mod: String): Boolean? = if (sp.contains("avail.$school.$mod")) sp.getBoolean("avail.$school.$mod", true) else null
    fun setAvail(school: String, mod: String, v: Boolean) { sp.edit().putBoolean("avail.$school.$mod", v).apply() }
    /** Manuelle Fach-Anpassungen (Kürzel-Zuordnung, Chat-Zuordnung), je Gerät. */
    val subjectOv = MutableStateFlow(loadOv())
    private fun loadOv(): SubjectOverrides {
        val alias = mutableMapOf<String, String>(); val inc = mutableMapOf<String, MutableSet<String>>(); val exc = mutableMapOf<String, MutableSet<String>>()
        (sp.getString("subjectOv", "") ?: "").lines().forEach { l -> val p = l.split('\t'); if (p.size == 3) when (p[0]) { "A" -> alias[p[1]] = p[2]; "+" -> inc.getOrPut(p[1]) { mutableSetOf() } += p[2]; "-" -> exc.getOrPut(p[1]) { mutableSetOf() } += p[2] } }
        return SubjectOverrides(alias, inc, exc)
    }
    private fun saveOv(o: SubjectOverrides) {
        subjectOv.value = o
        val l = o.alias.map { "A\t${it.key}\t${it.value}" } + o.inc.flatMap { (k, v) -> v.map { "+\t$k\t$it" } } + o.exc.flatMap { (k, v) -> v.map { "-\t$k\t$it" } }
        sp.edit().putString("subjectOv", l.joinToString("\n")).apply()
    }
    /** Kürzel einem Fach zuordnen (null = Zuordnung entfernen). */
    fun setAlias(abbr: String, subject: String?) { val k = SubjectMatch.key(SubjectMatch.base(abbr)); if (k.isEmpty()) return; val o = subjectOv.value; saveOv(o.copy(alias = if (subject == null) o.alias - k else o.alias + (k to subject))) }
    /** Chat-Zuordnung: 1 = erzwingen, -1 = ausschließen, 0 = automatisch. */
    fun setChat(subject: String, chatId: String, mode: Int) {
        val o = subjectOv.value
        fun upd(m: Map<String, Set<String>>, on: Boolean) = m.toMutableMap().also { it[subject] = (m[subject].orEmpty() - chatId).let { s -> if (on) s + chatId else s } }
        saveOv(o.copy(inc = upd(o.inc, mode == 1), exc = upd(o.exc, mode == -1)))
    }
    val lowData = MutableStateFlow(sp.getBoolean("lowData", false).also { app.meineschule.expressive.net.LowData.set(it) })
    fun setLowData(v: Boolean) { lowData.value = v; app.meineschule.expressive.net.LowData.set(v); sp.edit().putBoolean("lowData", v).apply() }
    val dataGuard = MutableStateFlow(sp.getBoolean("dataGuard", false))
    fun setDataGuard(v: Boolean) { dataGuard.value = v; sp.edit().putBoolean("dataGuard", v).apply() }
    val avatars = MutableStateFlow(sp.getBoolean("avatars", true))
    fun setShareBase(v: String) { shareBase.value = v; sp.edit().putString("shareBase", v).apply() }
    fun setAvatars(v: Boolean) { avatars.value = v; sp.edit().putBoolean("avatars", v).apply() }
    /** Lernstände der Unterrichtszeiten (Portal liefert keine Uhrzeiten) */
    /** Zuletzt vom Portal gelieferte Startzeiten (für die Standard-Stundenzeiten, auch außerhalb des Stundenplans). */
    var portalStarts: String get() = sp.getString("portalStarts", "") ?: ""; set(v) { sp.edit().putString("portalStarts", v).apply() }
    /** Stundenzeiten: eigene Zeiten, sonst Portal-Startzeiten (Länge = kleinster Abstand zweier Starts), sonst Standard. */
    fun effectiveTimes(starts: List<String> = emptyList()): List<TimeRange> {
        LessonTimes.parse(lessonTimes.takeIf { it != null }).takeIf { lessonTimes != null }?.let { return it }
        val s = starts.ifEmpty { portalStarts.split(',').filter { it.isNotBlank() } }
        return if (s.isNotEmpty()) LessonTimes.fromStarts(s).ifEmpty { LessonTimes.DEFAULT } else LessonTimes.DEFAULT
    }
    var lessonTimes: String? get() = sp.getString("lessonTimes", null); set(v) { sp.edit().putString("lessonTimes", v).apply() }

    fun setMode(v: Mode) { mode.value = v; sp.edit().putString("mode", v.name).apply() }
    fun setDynamic(v: Boolean) { dynamicColor.value = v; sp.edit().putBoolean("dynamic", v).apply() }
    fun setSeed(v: Seed) { seed.value = v; sp.edit().putString("seed", v.name).apply() }
    fun setNotifications(v: Boolean) { notifications.value = v; sp.edit().putBoolean("notify", v).apply() }
    fun setBiometric(v: Boolean) { biometricLock.value = v; sp.edit().putBoolean("bio", v).apply() }
    fun setSchool(tag: String?) { school.value = tag; sp.edit().putString("school", tag).apply() }
    /** Zufällige, pro Installation feste App-ID im Format der Web-App (`MSDAPP:<uuid>`); kein Geheimnis. */
    val appId: String = sp.getString("appId", null) ?: "MSDAPP:${java.util.UUID.randomUUID()}".also { sp.edit().putString("appId", it).apply() }
    fun clear() { val id = appId; sp.edit().clear().putString("appId", id).apply(); school.value = null }
    /** Erinnerungen an anstehende Tests inkl. Nachholbedarf (lokal, WorkManager). */
    /** Experimentell: Dateien als Text senden (Empfang ist immer aktiv). */
    val textFiles = MutableStateFlow(sp.getBoolean("textFiles", false))
    fun setTextFiles(v: Boolean) { textFiles.value = v; sp.edit().putBoolean("textFiles", v).apply() }
    /** Zeichen pro Textnachricht beim Senden von Dateien als Text (per Übertragungstest ermittelbar). */
    val textPartCp = MutableStateFlow(sp.getInt("textPartCp", 1500))
    fun setTextPartCp(n: Int) { textPartCp.value = n; sp.edit().putInt("textPartCp", n).apply() }
    /** Größte erlaubte Datei (MB) beim Senden als Text. */
    /** Kodierung beim Senden: "chars" = wenig Zeichen (Standard), "bytes" = wenig Daten, "auto" = bei Datensparmodus/getaktetem Netz wenig Daten, sonst wenig Zeichen. */
    val hideMsg = MutableStateFlow(sp.getBoolean("hideMsg", false).also { app.meineschule.expressive.data.Stealth.hideMsg = it })
    fun setHideMsg(v: Boolean) { hideMsg.value = v; app.meineschule.expressive.data.Stealth.hideMsg = v; sp.edit().putBoolean("hideMsg", v).apply() }
    val textMode = MutableStateFlow(sp.getString("textMode", "auto") ?: "auto")
    fun setTextMode(m: String) { textMode.value = m; sp.edit().putString("textMode", m).apply() }
    fun fewBytesNow(ctx: android.content.Context): Boolean = when (textMode.value) { "bytes" -> true; "chars" -> false; else -> runCatching { val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java); cm.isActiveNetworkMetered || cm.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED }.getOrDefault(false) }
    val textMaxMb = MutableStateFlow(sp.getInt("textMaxMb", 20))
    fun setTextMaxMb(n: Int) { textMaxMb.value = n; sp.edit().putInt("textMaxMb", n).apply() }
    val testReminders = MutableStateFlow(sp.getBoolean("testReminders", false))
    fun setTestReminders(v: Boolean) { testReminders.value = v; sp.edit().putBoolean("testReminders", v).apply() }
    val testLead = MutableStateFlow(sp.getInt("testLead", 2))
    fun setTestLead(d: Int) { testLead.value = d; sp.edit().putInt("testLead", d).apply() }
    val autoUpdate = MutableStateFlow(sp.getBoolean("autoUpdate", true))
    fun setAutoUpdate(v: Boolean) { autoUpdate.value = v; sp.edit().putBoolean("autoUpdate", v).apply() }
    var lastUpdateCheck: Long get() = sp.getLong("updCheck", 0L); set(v) { sp.edit().putLong("updCheck", v).apply() }
    var notifiedUpdate: String? get() = sp.getString("updNotified", null); set(v) { sp.edit().putString("updNotified", v).apply() }
    var autoUpdateTried: String? get() = sp.getString("updTried", null); set(v) { sp.edit().putString("updTried", v).apply() }
    val calTarget = MutableStateFlow(sp.getLong("calTarget", 0L))
    fun setCalTarget(v: Long) { calTarget.value = v; sp.edit().putLong("calTarget", v).apply() }
    val calSync = MutableStateFlow(sp.getBoolean("calSync", false))
    fun setCalSync(v: Boolean) { calSync.value = v; sp.edit().putBoolean("calSync", v).apply() }
    var calSyncInfo: String? get() = sp.getString("calSyncInfo", null); set(v) { sp.edit().putString("calSyncInfo", v).apply() }
    val liveDay = MutableStateFlow(sp.getBoolean("liveDay", true))
    fun setLiveDay(v: Boolean) { liveDay.value = v; sp.edit().putBoolean("liveDay", v).apply() }
    val planChanges = MutableStateFlow(sp.getBoolean("planChanges", false))
    fun setPlanChanges(v: Boolean) { planChanges.value = v; sp.edit().putBoolean("planChanges", v).apply() }
    fun planSig(key: String): String? = sp.getString("plansig:$key", null)
    fun setPlanSig(key: String, v: String) { sp.edit().putString("plansig:$key", v).apply() }
    fun wasReminded(key: String) = (sp.getStringSet("reminded", emptySet()) ?: emptySet()).contains(key)
    fun markReminded(key: String) { val s = (sp.getStringSet("reminded", emptySet()) ?: emptySet()).toMutableSet(); s += key; sp.edit().putStringSet("reminded", s.toList().takeLast(200).toSet()).apply() }
    var lastNotifiedUnread: Int get() = sp.getInt("lastUnread", 0); set(v) { sp.edit().putInt("lastUnread", v).apply() }
}

class AppContainer(val context: Context) {
    val origin: String = BuildConfig.MSD_ORIGIN
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = Prefs(context)
    val store: SecureStore = KeystoreSecureStore(context)
    private val plain = Http.plain()
    val auth = AuthManager(plain, "$origin/Api/v1.0", prefs.appId, store, scope)
    val originHost: String = origin.substringAfter("://").substringBefore('/').substringBefore(':')
    val authedClient = Http.authed(plain, auth, originHost)      // Bearer nur für die eigene Origin (auch für Coil)
    val api = ApiClient(authedClient, origin).also { it.cache = app.meineschule.expressive.net.ResponseCache(java.io.File(context.filesDir, "rcache")) }
    val portal = PortalClient(api, plain, origin)                // Cookie-Portal: bewusst OHNE Bearer-Interceptor
    val e2e = E2eStore(context).also { app.meineschule.expressive.data.Stealth.onAutoOff = { prefs.setHideMsg(false) } }
    val repos = Repos(api, portal, e2e)
    val contacts = Contacts(repos)
    val subjects = Subjects(this)
    val hub = Hub(origin, auth, scope)
    val session = Session(this)
    @Volatile var inForeground = false
    /** Von außen eingehende Links/Teilen-Inhalte; wird im angemeldeten Zustand konsumiert. */
    val pendingLink = MutableStateFlow<DeepLink?>(null)
    /** Termin, auf den der Kalender beim nächsten Öffnen springen soll (aus „Nächste Termine“, Fächern …). */
    val calendarFocus = MutableStateFlow<app.meineschule.expressive.data.CalendarEvent?>(null)
}

/** Aktive Schule, Profil, Schulstatus. Beim Schulwechsel werden alle schulbezogenen Daten verworfen. */
class Session(private val c: AppContainer) {
    val profile = MutableStateFlow<Profile?>(null)
    val school = MutableStateFlow<SchoolInfo?>(null)
    val tag = MutableStateFlow<String?>(null)
    val state = MutableStateFlow<SchoolState?>(null)
    /** Wird bei jedem Schulwechsel erhöht → Screens laden neu und zeigen keine Daten der vorherigen Schule. */
    val generation = MutableStateFlow(0)

    suspend fun bootstrap() {
        val p = c.repos.school.profile(); profile.value = p; c.repos.meId = p.userId
        val wanted = c.prefs.school.value ?: c.auth.savedSchool
        val chosen = p.schools.firstOrNull { it.tag == wanted }?.tag ?: p.schools.firstOrNull()?.tag
        if (chosen != null) activate(chosen)
    }
    private suspend fun activate(t: String) {
        c.api.school = t; c.portal.reset(); c.contacts.reset(); tag.value = t; school.value = null; state.value = null
        c.prefs.setSchool(t); c.auth.rememberSchool(t)
        generation.update { it + 1 }
        coroutineScope { launch { school.value = runCatching { c.repos.school.index() }.getOrNull() }; launch { state.value = runCatching { c.repos.school.state() }.getOrNull() } }
        val st = school.value?.students.orEmpty(); val gen = generation.value
        if (app.meineschule.expressive.net.LowData.on) return   // Datensparmodus: keine Hintergrund-Vorabrufe
        c.scope.launch { st.take(3).forEach { s -> runCatching { c.subjects.sync(s.id) } } }
        c.scope.launch { runCatching { c.contacts.harvest(st, c.repos.messenger.index()) }; if (generation.value != gen) c.contacts.reset() }
    }
    suspend fun switchSchool(t: String) { if (t != tag.value) activate(t) }
    suspend fun refreshState() { if (tag.value != null) state.value = runCatching { c.repos.school.state() }.getOrNull() ?: state.value }
    fun clear() { profile.value = null; school.value = null; state.value = null; tag.value = null; c.api.school = null; c.portal.reset() }
}

val LocalApp = compositionLocalOf<AppContainer> { error("AppContainer fehlt") }

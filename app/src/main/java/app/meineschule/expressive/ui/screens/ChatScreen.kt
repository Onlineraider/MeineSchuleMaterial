package app.meineschule.expressive.ui.screens

import app.meineschule.expressive.net.LowData
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.meineschule.expressive.LocalApp
import app.meineschule.expressive.core.*
import app.meineschule.expressive.data.*
import app.meineschule.expressive.ui.components.*
import app.meineschule.expressive.ui.theme.MsdShapes
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

val REACTION_EMOJIS = listOf("👍", "😂", "❤️", "🙏", "👎", "😢", "😠")
private val PICKER_EMOJIS = "😀 😃 😄 😁 😆 😅 😂 🙂 😉 😊 😍 🥰 😘 😎 🤔 😐 😴 😢 😭 😡 🤯 😱 🤗 🙄 👍 👎 👏 🙏 💪 👋 🤝 👌 🎉 🎂 ❤️ 💙 💚 🔥 ⭐ ✅ ❌ ❓ ❗ 📚 ✏️ 🎒 🏫 ⏰ 🌟".split(" ")

private fun tempId(): String { val a = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"; val r = java.security.SecureRandom(); return buildString { repeat(40) { append(a[r.nextInt(a.length)]) } } }

/** Zustand/Logik eines Chats: Items → ItemsBefore → ItemsAfter, keine Duplikate, optimistisches Senden, Aktualisierung per Polling. */
class ChatController(uiScope: CoroutineScope, private val repos: Repos, val chatId: String, private val cacheDir: java.io.File? = null) {
    /** Netzwerk, Entschlüsselung und Parsen laufen abseits des Hauptthreads (sonst „hängt“ die UI bei langsamem Netz). */
    private val scope: CoroutineScope = CoroutineScope(uiScope.coroutineContext + Dispatchers.Default)
    sealed interface RefState { data class Loading(val have: Int, val total: Int) : RefState; data class Done(val file: TextFile.Decoded) : RefState; data class Error(val msg: String) : RefState }
    val refStates = mutableStateMapOf<String, RefState>()
    var sendProgress by mutableStateOf<Pair<Int, Int>?>(null); private set
    private fun cacheFile(id: String) = cacheDir?.let { java.io.File(it, "textfiles").apply { mkdirs() }.resolve(Urls.safeFileName(id)) }
    /** Schon früher geladene Datei aus dem Cache holen (kein Netzwerk). */
    fun restore(ref: TextFile.Ref) { if (refStates.containsKey(ref.id)) return
        scope.launch(Dispatchers.IO) { cacheFile(ref.id)?.takeIf { it.exists() }?.let { f -> runCatching { refStates[ref.id] = RefState.Done(TextFile.Decoded(ref.name, f.readBytes())) } } } }
    /** Dateiteile erst auf Tipp aus dem Zusatz-Chat laden und zusammensetzen. */
    fun loadRef(ref: TextFile.Ref, onError: (String) -> Unit) {
        if (refStates[ref.id] is RefState.Loading || refStates[ref.id] is RefState.Done) return
        refStates[ref.id] = RefState.Loading(0, ref.total)
        scope.launch(Dispatchers.IO) {
            try {
                var shadows = repos.shadowChats[chatId.lowercase()].orEmpty().toList()
                if (shadows.isEmpty()) { repos.messenger.refreshShadows(); shadows = repos.shadowChats[chatId.lowercase()].orEmpty().toList() }
                if (shadows.isEmpty()) throw IllegalStateException("Die Dateiteile wurden nicht gefunden.")
                val found = HashMap<Int, TextFile.Part>()
                for (sid in shadows) { var page = 1
                    while (page <= 500 && found.size < ref.total) {
                        val l = repos.messenger.items(sid, page, 10); if (l.isEmpty()) break
                        l.forEach { m -> TextFile.parse(m.content)?.takeIf { it.id == ref.id }?.let { found[it.idx] = it } }
                        refStates[ref.id] = RefState.Loading(found.size, ref.total); if (l.size < 10) break; page++ }
                    if (found.size >= ref.total) break }
                if (found.isEmpty()) throw IllegalStateException("Die Dateiteile wurden nicht gefunden.")
                when (val st = TextFile.assemble(found.values.toList())) {
                    is TextFile.State.Done -> { refStates[ref.id] = RefState.Done(st.file); cacheFile(ref.id)?.let { runCatching { it.writeBytes(st.file.data) } } }
                    is TextFile.State.Missing -> throw IllegalStateException("Nur ${st.have} von ${st.total} Teilen gefunden.")
                    TextFile.State.Broken -> throw IllegalStateException("Datei beschädigt (Prüfsumme stimmt nicht).")
                }
            } catch (e: Throwable) { refStates[ref.id] = RefState.Error(e.message ?: "Laden fehlgeschlagen"); onError(e.message ?: "Laden fehlgeschlagen") }
        }
    }
    /** Ganze Text-Datei löschen: alle Teile im Zusatz-Chat (und ggf. im Hauptchat) plus den Verweis. */
    fun deleteFile(fileId: String, total: Int, refMsg: Message?, onError: (String) -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                for (sid in repos.shadowChats[chatId.lowercase()].orEmpty().toList()) {
                    val ids = mutableListOf<String>(); var page = 1
                    while (page <= 500 && ids.size < total) { val l = repos.messenger.items(sid, page, 10); if (l.isEmpty()) break
                        l.filter { TextFile.parse(it.content)?.id == fileId }.forEach { ids += it.id }; if (l.size < 10) break; page++ }
                    ids.chunked(50).forEach { repos.messenger.delete(sid, it) }
                }
                val main = (store.list.filter { TextFile.parse(it.content)?.id == fileId }.map { it.id } + listOfNotNull(refMsg?.id)).distinct().filter { !it.startsWith("tmp:") }
                main.chunked(50).forEach { repos.messenger.delete(chatId, it) }
                store.remove(main); refStates.remove(fileId); cacheFile(fileId)?.delete(); bump()
            } catch (e: Throwable) { onError(e.asApi().userText) }
        }
    }
    /** Datei als Text: Teile in den Zusatz-Chat, im Hauptchat nur ein Verweis (zur Sicherheit/Übersicht). Fällt auf den Hauptchat zurück, wenn kein Zusatz-Chat möglich ist. */
    private suspend fun <T> sendWithRetry(block: suspend () -> T): T {
        var wait = 1500L; var last: Throwable? = null
        repeat(4) { try { return block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { last = e; if (it < 3) { kotlinx.coroutines.delay(wait); wait *= 2 } } }
        throw last!!
    }
    fun sendTextFile(name: String, bytes: ByteArray, parts: List<String>, onError: (String) -> Unit) {
        val id = TextFile.parse(parts[0])!!.id; val ref = TextFile.refMessage(id, parts.size, bytes.size, name)
        val local = UUID.randomUUID().toString(); store.addPending(local, ref, null); bump()
        scope.launch {
            try {
                val shadow = try { repos.messenger.ensureShadow(chatId) } catch (e: Throwable) { onError("Zusatz-Chat nicht möglich (${e.asApi().userText}) – sende im selben Chat."); null }
                sendProgress = 0 to parts.size
                if (shadow == null) { store.remove(listOf("tmp:$local")); sendTexts(parts, onError); return@launch }
                parts.forEachIndexed { i, p -> sendWithRetry { repos.messenger.send(shadow, p) }; sendProgress = (i + 1) to parts.size }
                val sent = repos.messenger.send(chatId, ref); store.remove(listOf("tmp:$local")); store.merge(listOf(sent))
                refStates[id] = RefState.Done(TextFile.Decoded(name, bytes))
            } catch (e: Throwable) { store.fail(local); onError(e.asApi().userText) } finally { sendProgress = null; bump() }
        }
    }
    private val store = MessageStore()
    var version by mutableIntStateOf(0); private set
    var loading by mutableStateOf(true); private set
    var loadingOlder by mutableStateOf(false); private set
    var error by mutableStateOf<ApiException?>(null); private set
    val messages: List<Message> get() { version; return store.list }
    val reachedStart: Boolean get() = store.oldestReached
    private fun bump() { version++ }
    private val PAGE = 30

    fun loadInitial() = scope.launch {
        loading = true; error = null
        try { store.clear(); store.merge(repos.messenger.items(chatId, 1, PAGE)); if (store.list.size < PAGE) store.oldestReached = true; markRead() }
        catch (e: Throwable) { error = e.asApi() } finally { loading = false; bump() }
    }
    fun loadOlder() { if (loadingOlder || store.oldestReached || store.firstId == null) return
        scope.launch { loadingOlder = true
            try { val older = repos.messenger.before(chatId, store.firstId!!); if (store.merge(older) == 0) store.oldestReached = true } catch (_: Throwable) {} finally { loadingOlder = false; bump() } } }
    /** Neue Nachrichten + aktuelle Reaktionen der letzten Seite. */
    fun refresh() = scope.launch {
        try { var ch = false; store.lastId?.let { id -> if (store.merge(repos.messenger.after(chatId, id)) > 0) { ch = true; markRead() } }
            val cur = repos.messenger.items(chatId, 1, PAGE); if (cur.any { c -> store.get(c.id)?.reactions != c.reactions }) ch = true; store.merge(cur); if (ch) bump() } catch (_: Throwable) {}
    }
    private suspend fun markRead() { val ids = store.list.filter { !it.pending && !it.isRead }.map { it.id }; runCatching { repos.messenger.markRead(chatId, ids) }; ids.forEach { id -> store.update(id) { it.copy(isRead = true) } } }

    /** Text und/oder Dateien senden. Eine Datei pro Nachricht (Upload → Create mit tempId), Text hängt an der ersten. */
    fun send(text: String, files: List<Triple<ByteArray, String, String>>, replyTo: String?, onError: (String) -> Unit) {
        val parts = if (files.isEmpty()) listOf<Triple<ByteArray, String, String>?>(null) else files
        parts.forEachIndexed { i, f ->
            val local = UUID.randomUUID().toString(); val body = if (i == 0) text else ""
            store.addPending(local, body, f?.third); bump()
            scope.launch {
                try {
                    val tid = f?.let { tempId().also { t -> repos.messenger.upload(chatId, t, it.first, it.second, it.third) } }
                    val sent = repos.messenger.send(chatId, body, tid, if (i == 0) replyTo else null)
                    store.remove(listOf("tmp:$local")); store.merge(listOf(sent))
                } catch (e: Throwable) { store.fail(local); onError(e.asApi().userText) } finally { bump() }
            }
        }
    }
    /** Mehrere reine Textnachrichten nacheinander senden (z. B. Teile einer als Text codierten Datei). */
    fun sendTexts(texts: List<String>, onError: (String) -> Unit) {
        val locals = texts.map { t -> UUID.randomUUID().toString().also { l -> store.addPending(l, t, null) } }
        bump()
        scope.launch { for ((i, t) in texts.withIndex()) { try { val sent = repos.messenger.send(chatId, t, null, null); store.remove(listOf("tmp:${locals[i]}")); store.merge(listOf(sent)); bump() } catch (e: Throwable) { store.fail(locals[i]); onError(e.asApi().userText); bump(); break } } }
    }
    fun retry(m: Message, onError: (String) -> Unit) { store.remove(listOf(m.id)); send(m.content, emptyList(), null, onError) }
    fun delete(ids: List<String>, onError: (String) -> Unit) = scope.launch { try { repos.messenger.delete(chatId, ids); store.remove(ids); bump() } catch (e: Throwable) { onError(e.asApi().userText) } }
    fun react(m: Message, emoji: String?, onError: (String) -> Unit) = scope.launch {
        val old = m.myVote; val target = emoji?.takeIf { it != old }
        store.update(m.id) { it.copy(reactions = applyVote(it.reactions, old, target), myVote = target) }; bump()
        try { repos.messenger.react(chatId, m.id, target) } catch (e: Throwable) { store.update(m.id) { m }; bump(); onError(e.asApi().userText) }
    }
    private fun applyVote(list: List<Reaction>, old: String?, new: String?): List<Reaction> {
        var l = list.mapNotNull { r -> if (r.emoji == old && r.mine) (if (r.count <= 1) null else r.copy(count = r.count - 1, mine = false)) else r }
        if (new != null) l = if (l.any { it.emoji == new }) l.map { if (it.emoji == new) it.copy(count = it.count + 1, mine = true) else it } else l + Reaction(new, 1, true, emptyList())
        return l
    }
}

private sealed interface Row { data class Day(val label: String) : Row; data class Msg(val m: Message, val first: Boolean, val last: Boolean) : Row }

@Composable
fun ChatScreen(chatId: String, nav: NavHostController) {
    val app = LocalApp.current; val scope = rememberSafeScope(); val ctx = LocalContext.current; val cs = MaterialTheme.colorScheme; val clip = LocalClipboardManager.current
    val me = app.session.profile.collectAsState().value?.userId
    val chat = rememberLoader(chatId) { app.repos.messenger.chat(chatId) }
    val ctl = remember(chatId) { ChatController(scope, app.repos, chatId, ctx.cacheDir).also { it.loadInitial() } }
    val snack = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }; var replyTo by remember { mutableStateOf<Message?>(null) }; var picked by remember { mutableStateOf(listOf<Triple<ByteArray, String, String>>()) }
    var actionFor by remember { mutableStateOf<Message?>(null) }; var deleteFor by remember { mutableStateOf<Message?>(null) }; var deleteFileFor by remember { mutableStateOf<Message?>(null) }; var emojiFor by remember { mutableStateOf<Message?>(null) }
    var showInfo by remember { mutableStateOf(false) }; var confirmDeleteChat by remember { mutableStateOf(false) }; var emojiPanel by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf(false) }; var query by remember { mutableStateOf("") }; var menu by remember { mutableStateOf(false) }
    fun toast(t: String) { scope.launch { snack.showSnackbar(t) } }
    val c = (chat.state as? UiState.Ready)?.data
    // Ende-zu-Ende-Verschlüsselung (nur 1:1-Chats): Schlüsselaustausch im Hilfs-Chat, siehe docs/e2e.md
    val e2s = app.e2e; val e2ver by e2s.version.collectAsState(); val e2pend by e2s.pending.collectAsState(); var e2ok by remember(chatId) { mutableStateOf(false) }; var e2dlg by remember { mutableStateOf(false) }
    val e2st = remember(e2ver, chatId) { e2s.state(chatId) }; val e2pending = e2pend[chatId.lowercase()]
    LaunchedEffect(chatId) { if (LowData.on) return@LaunchedEffect; e2ok = runCatching { app.repos.messenger.e2eAvailable(chatId) }.getOrDefault(false); if (e2ok) while (isActive) { runCatching { app.repos.messenger.e2eSync(chatId) }; delay(12_000) } }
    LaunchedEffect(e2st.on, e2st.cur) { if (e2ok && e2st.cur != null) ctl.loadInitial() }

    // Aktualisierung alle 15 s, solange der Chat sichtbar ist (die Web-App nutzt dasselbe Verfahren), plus SignalR-Ereignis, falls verfügbar
    LaunchedEffect(chatId) { while (isActive && !LowData.on) { delay(15_000); ctl.refresh() } }
    LaunchedEffect(chatId) { app.hub.events.collect { if (it.chatId == chatId) ctl.refresh() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val (bytes, mime, name) = Files.read(ctx, uri); val err = Urls.validateUpload(bytes.size.toLong(), mime)
        if (err != null) toast(err) else picked = picked + Triple(bytes, mime!!, name)
    }

    val textFilesOn by app.prefs.textFiles.collectAsState()
    var tfSend by remember { mutableStateOf<Triple<ByteArray, String, List<String>>?>(null) }
    val pickText = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val (bytes, _, name) = withContext(Dispatchers.IO) { Files.read(ctx, uri) }
                if (bytes.size > app.prefs.textMaxMb.value * 1024L * 1024L) { toast("Datei zu groß (Einstellung: höchstens ${app.prefs.textMaxMb.value} MB)."); return@launch }
                val safe = Urls.safeFileName(name)
                val parts = withContext(Dispatchers.Default) { TextFile.encode(safe, bytes, app.prefs.textPartCp.value, compress = true, fewBytes = app.prefs.fewBytesNow(ctx)) }
                if (parts.size > TextFile.MAX_MESSAGES) { toast("Das wären ${parts.size} Nachrichten – erlaubt sind höchstens ${TextFile.MAX_MESSAGES}. Erhöhe die Zeichen pro Nachricht in den Einstellungen."); return@launch }
                tfSend = Triple(bytes, name, parts)
            } catch (e: Throwable) { toast(if (e is OutOfMemoryError) "Zu wenig Arbeitsspeicher für diese Datei – nimm eine kleinere." else "Datei konnte nicht gelesen werden.") }
        }
    }
    // Als Text gesendete Dateien: Teile je Kennung einsammeln und zusammensetzen
    // Zusammensetzen (Inflate/Decode) ist teuer → pro Datei nur neu rechnen, wenn sich die Teilezahl ändert.
    val assembled = remember(chatId) { HashMap<String, Pair<Int, TextFile.State>>() }
    val textFiles = remember(ctl.version) { ctl.messages.mapNotNull { m -> TextFile.parse(m.content)?.let { m.id to it } }.groupBy({ it.second.id }, { it.second }).mapValues { (id, l) ->
        assembled[id]?.takeIf { it.first == l.size && it.second !is TextFile.State.Missing }?.second ?: TextFile.assemble(l).also { assembled[id] = l.size to it } } }
    val rows = remember(ctl.version, query) {
        val q = query.trim().lowercase()
        val own = { m: Message -> m.own ?: (me != null && m.authorId == me) }
        val out = mutableListOf<Row>()
        val all = if (q.isEmpty()) ctl.messages else ctl.messages.filter { "${it.content} ${it.authorName.orEmpty()} ${it.attachmentName.orEmpty()}".lowercase().contains(q) }
        MessageStore.groupByDay(all).forEach { g -> out += Row.Day(g.label); g.items.forEachIndexed { i, m -> val prev = g.items.getOrNull(i - 1); val next = g.items.getOrNull(i + 1)
            out += Row.Msg(m.copy(own = own(m)), prev == null || prev.authorId != m.authorId || own(prev) != own(m), next == null || next.authorId != m.authorId || own(next) != own(m)) } }
        out.reversed()
    }
    var flash by remember { mutableStateOf<String?>(null) }; var jumpTo by remember { mutableStateOf<Message?>(null) }; var fullText by remember { mutableStateOf<String?>(null) }; var told by remember { mutableStateOf(false) }
    LaunchedEffect(jumpTo, rows) {
        val src = jumpTo ?: return@LaunchedEffect
        var idx = src.replyId?.let { rid -> rows.indexOfFirst { it is Row.Msg && it.m.id.equals(rid, true) } } ?: -1
        if (idx < 0) { // Fallback: Zitat-Text mit älteren Nachrichten vergleichen (falls die ID im Zitat fehlt/anders ist)
            val q = src.replyContent?.trimEnd('…', ' ')?.takeIf { it.isNotBlank() && it != "Anhang" }
            val si = rows.indexOfFirst { it is Row.Msg && it.m.id == src.id }
            if (q != null && si >= 0) idx = rows.withIndex().firstOrNull { (i, r) -> i > si && r is Row.Msg && r.m.content.isNotBlank() && (r.m.content == q || r.m.content.startsWith(q)) }?.index ?: -1
        }
        if (idx >= 0) { jumpTo = null; val id = (rows[idx] as Row.Msg).m.id; told = false; listState.animateScrollToItem(idx, -(listState.layoutInfo.viewportSize.height / 3)); flash = id; kotlinx.coroutines.delay(2500); flash = null }
        else if (ctl.reachedStart) { jumpTo = null; told = false; toast("Die ursprüngliche Nachricht ist nicht mehr vorhanden") } else { if (!told) { told = true; toast("Suche die ursprüngliche Nachricht …") }; ctl.loadOlder() }
    }
    val nearEnd by remember { derivedStateOf { val l = listState.layoutInfo; (l.visibleItemsInfo.lastOrNull()?.index ?: 0) >= l.totalItemsCount - 4 } }
    LaunchedEffect(nearEnd, ctl.version, query) { if (nearEnd || query.isNotBlank()) ctl.loadOlder() }

    Scaffold(
        containerColor = cs.surface, snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") } },
                    title = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.clickable { showInfo = true }) {
                        PersonAvatar(c?.name ?: "Chat", size = 40.dp, key = chatId); Column { Text(c?.name ?: "Chat", maxLines = 1, style = MaterialTheme.typography.titleMedium)
                            val sub = when { e2st.on -> "🔒 Ende-zu-Ende verschlüsselt"; c?.canPost == false -> "Schreiben nicht erlaubt"; c?.isOwner == true -> "Du bist Besitzer"; else -> c?.categoryName }
                            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1) } } },
                    actions = {
                        if (e2ok) IconButton({ e2dlg = true }) { Icon(if (e2st.on) Icons.Rounded.Lock else Icons.Rounded.LockOpen, "Verschlüsselung", tint = if (e2st.on) cs.primary else cs.onSurfaceVariant) }
                        if (LowData.on) IconButton({ ctl.refresh() }) { Icon(Icons.Rounded.Refresh, "Chat aktualisieren") }
                        IconButton({ find = !find; if (!find) query = "" }) { Icon(Icons.Rounded.Search, "Im Verlauf suchen") }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Weitere Optionen") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Chat-Info") }, { menu = false; showInfo = true }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                            DropdownMenuItem({ Text("Bearbeiten") }, { menu = false; nav.navigate("newchat?edit=$chatId") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                            DropdownMenuItem({ Text(if (c?.silent == true) "Ton an" else "Stummschalten") }, { menu = false; scope.launch { runCatching { app.repos.messenger.mute(chatId, c?.silent != true) }; chat.reload() } }, leadingIcon = { Icon(Icons.Rounded.NotificationsOff, null) })
                            DropdownMenuItem({ Text(if (c?.pinned == true) "Lösen" else "Anheften") }, { menu = false; scope.launch { runCatching { app.repos.messenger.pin(chatId, c?.pinned != true) }; chat.reload() } }, leadingIcon = { Icon(Icons.Rounded.PushPin, null) })
                            DropdownMenuItem({ Text("Als ungelesen markieren") }, { menu = false; scope.launch { runCatching { app.repos.messenger.markUnread(chatId) }; nav.popBackStack() } }, leadingIcon = { Icon(Icons.Rounded.MarkEmailUnread, null) })
                            if (c?.isOwner == true) DropdownMenuItem({ Text("Chat löschen", color = cs.error) }, { menu = false; confirmDeleteChat = true }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = cs.error) })
                        } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = cs.surfaceContainer),
                )
                if (e2ok) E2eBanner(c?.name ?: "Dein Gegenüber", e2st, e2pending, { scope.launch { runCatching { app.repos.messenger.e2eAcceptPending(chatId) }.onFailure { toast(it.message ?: "Fehler") } } }, { e2s.decline(chatId) }, { e2dlg = true })
                if (find) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), placeholder = { Text("In diesem Chat suchen …") }, singleLine = true, shape = CircleShape, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) Text("${rows.count { it is Row.Msg }} Treffer", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelMedium) })
            }
        },
        bottomBar = {
            if (c?.canPost != false) Column(Modifier.background(cs.surface).navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                replyTo?.let { r -> Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(16.dp)).background(cs.secondaryContainer).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.Reply, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Antwort an ${r.authorName ?: "Nachricht"}: ${(if (TextFile.isFileMessage(r.content)) "Datei als Text" else r.content.take(160)).ifBlank { r.attachmentName.orEmpty() }}", Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodyMedium); IconButton(onClick = { replyTo = null }) { Icon(Icons.Rounded.Close, "Antwort verwerfen") } } }
                if (picked.isNotEmpty()) Row(Modifier.padding(bottom = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { picked.forEach { p -> InputChip(true, { picked = picked - p }, { Text(Urls.safeFileName(p.third), maxLines = 1) }, leadingIcon = { Icon(Icons.Rounded.AttachFile, null, Modifier.size(18.dp)) }, trailingIcon = { Icon(Icons.Rounded.Close, "Entfernen", Modifier.size(18.dp)) }) } }
                if (emojiPanel) Row(Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(16.dp)).background(cs.surfaceContainerHigh).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) { PICKER_EMOJIS.forEach { e -> Text(e, Modifier.clickable { input += e }.padding(6.dp), style = MaterialTheme.typography.titleLarge) } }
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(onClick = { emojiPanel = !emojiPanel }, Modifier.size(48.dp)) { Icon(Icons.Rounded.SentimentSatisfied, "Emoji wählen") }
                    IconButton(onClick = { pick.launch("*/*") }, Modifier.size(48.dp)) { Icon(Icons.Rounded.AttachFile, "Anhang hinzufügen") }
                    if (textFilesOn) IconButton(onClick = { pickText.launch("*/*") }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Science, "Datei als Text senden (experimentell)") }
                    TextField(input, { input = it.take(MAX_LEN) }, Modifier.weight(1f), placeholder = { Text("Nachricht schreiben …") }, maxLines = 5, shape = RoundedCornerShape(26.dp),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, unfocusedContainerColor = cs.surfaceContainerHigh, focusedContainerColor = cs.surfaceContainerHigh))
                    FilledIconButton(onClick = { ctl.send(input.trim(), picked, replyTo?.id, ::toast); input = ""; picked = emptyList(); replyTo = null; emojiPanel = false }, Modifier.size(52.dp), enabled = input.isNotBlank() || picked.isNotEmpty(), shape = RoundedCornerShape(18.dp)) { Icon(Icons.AutoMirrored.Rounded.Send, "Senden") }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                ctl.loading && ctl.messages.isEmpty() -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { repeat(5) { SkeletonBox(Modifier.fillMaxWidth(if (it % 2 == 0) .6f else .45f).height(48.dp).align(if (it % 2 == 0) Alignment.Start else Alignment.End), RoundedCornerShape(22.dp)) } }
                ctl.error != null && ctl.messages.isEmpty() -> ErrorState(ctl.error!!) { ctl.loadInitial() }
                ctl.messages.isEmpty() -> EmptyState(Icons.Rounded.ChatBubbleOutline, "Noch keine Nachrichten", "Schreib die erste Nachricht.")
                else -> LazyColumn(Modifier.fillMaxSize(), state = listState, reverseLayout = true, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    itemsIndexed(rows, key = { _, r -> when (r) { is Row.Day -> "d:${r.label}"; is Row.Msg -> "m:${r.m.id}" } }) { _, r ->
                        when (r) {
                            is Row.Day -> Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { Text(r.label, Modifier.clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant) }
                            is Row.Msg -> Bubble(r, chatId, query, onLong = { actionFor = r.m }, onRetry = { ctl.retry(r.m, ::toast) }, onReact = { e -> ctl.react(r.m, e, ::toast) }, onMore = { emojiFor = r.m }, ref = TextFile.parseRef(r.m.content), refState = TextFile.parseRef(r.m.content)?.let { ctl.refStates[it.id] }, sending = if (r.m.pending && !r.m.failed) ctl.sendProgress else null, onRef = { TextFile.parseRef(r.m.content)?.let { ctl.loadRef(it, ::toast) } }, onRestore = { TextFile.parseRef(r.m.content)?.let { ctl.restore(it) } }, tf = TextFile.parse(r.m.content)?.let { p -> textFiles[p.id]?.let { st -> Triple(p, st, r.m) } }, flash = flash == r.m.id, onQuote = { query = ""; jumpTo = r.m }, onFull = { fullText = r.m.content },
                                onAuthor = { r.m.authorId?.let { id -> nav.navigate("person?u=${Urls.seg(id)}&n=${Urls.seg(r.m.authorName.orEmpty())}") } })
                        }
                    }
                    if (ctl.loadingOlder) item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp) } }
                }
            }
        }
    }

    actionFor?.let { m -> ModalBottomSheet({ actionFor = null }, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) { Column(Modifier.padding(bottom = 24.dp)) {
        fun close(f: () -> Unit) { actionFor = null; f() }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            REACTION_EMOJIS.forEach { e -> FilterChip(m.myVote == e, { close { ctl.react(m, e, ::toast) } }, { Text(e, style = MaterialTheme.typography.titleMedium) }) }
            FilledTonalIconButton({ close { emojiFor = m } }) { Icon(Icons.Rounded.AddReaction, "Weitere Reaktionen") }
        }
        if (c?.canPost != false) ListItem({ Text("Antworten") }, Modifier.clickable { close { replyTo = m } }, leadingContent = { Icon(Icons.AutoMirrored.Rounded.Reply, null) })
        if (m.hasAttachment) {
            ListItem({ Text("Anhang speichern") }, Modifier.clickable { close { scope.launch { try { toast(Files.save(ctx, app.api.bytes(app.repos.messenger.downloadUrl(chatId, m.attachmentId!!)), m.attachmentName ?: "Anhang")) } catch (e: Throwable) { toast("Speichern fehlgeschlagen") } } } }, leadingContent = { Icon(Icons.Rounded.Download, null) })
            ListItem({ Text("In anderer App öffnen") }, Modifier.clickable { close { scope.launch { try { Files.open(ctx, app.api.bytes(app.repos.messenger.downloadUrl(chatId, m.attachmentId!!)), m.attachmentName ?: "Anhang") } catch (e: Throwable) { toast("Öffnen fehlgeschlagen") } } } }, leadingContent = { Icon(Icons.Rounded.OpenInNew, null) })
        }
        if (m.content.isNotBlank()) ListItem({ Text("Text kopieren") }, Modifier.clickable { close { clip.setText(AnnotatedString(m.content)); toast("Kopiert") } }, leadingContent = { Icon(Icons.Rounded.ContentCopy, null) })
        if ((TextFile.parseRef(m.content) != null || TextFile.parse(m.content) != null) && (m.canDelete || m.own == true || c?.isOwner == true)) ListItem({ Text("Ganze Datei löschen", color = cs.error) }, Modifier.clickable { close { deleteFileFor = m } }, leadingContent = { Icon(Icons.Rounded.DeleteSweep, null, tint = cs.error) })
        if (m.canDelete || m.own == true || c?.isOwner == true) ListItem({ Text("Löschen", color = cs.error) }, Modifier.clickable { close { deleteFor = m } }, leadingContent = { Icon(Icons.Rounded.Delete, null, tint = cs.error) })
    } } }
    emojiFor?.let { m -> ModalBottomSheet({ emojiFor = null }, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.padding(16.dp).padding(bottom = 24.dp)) { Text("Reagieren", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(8.dp))
            FlowRowCompat { PICKER_EMOJIS.forEach { e -> Text(e, Modifier.clip(CircleShape).clickable { emojiFor = null; ctl.react(m, e, ::toast) }.padding(10.dp), style = MaterialTheme.typography.headlineSmall) } }
            if (m.myVote != null) TextButton({ emojiFor = null; ctl.react(m, null, ::toast) }) { Text("Meine Reaktion entfernen") } } } }
    tfSend?.let { (bytes, name, parts) -> AlertDialog({ tfSend = null }, confirmButton = { TextButton({ ctl.sendTextFile(name, bytes, parts, ::toast); tfSend = null }) { Text("Senden") } }, dismissButton = { TextButton({ tfSend = null }) { Text("Abbrechen") } },
        title = { Text("Datei als Text senden?") }, text = { Text("„${Urls.safeFileName(name)}“ (${bytes.size / 1024 + 1} KB) wird in ${parts.size} Teil${if (parts.size == 1) "" else "e"} zerlegt und über einen Hilfs-Chat mit denselben Teilnehmenden übertragen. In diesem Chat erscheint nur ein Verweis; andere müssen die Datei bewusst laden. Experimentell: Nutzer der Original-App sehen den Hilfs-Chat und unleserlichen Text.") }) }
    deleteFileFor?.let { m -> val r = TextFile.parseRef(m.content); val p = TextFile.parse(m.content)
        ConfirmDialog("Ganze Datei löschen?", "Alle Teile der Datei und der Verweis werden gelöscht, soweit du dazu berechtigt bist.", "Löschen", { ctl.deleteFile(r?.id ?: p!!.id, r?.total ?: p!!.total, m, ::toast) }, { deleteFileFor = null }, destructive = true) }
    if (e2dlg) E2eDialog(c?.name ?: "Chat", chatId, e2st, e2s.safetyNumber(chatId), e2s.fingerprint, { e2dlg = false },
        { on -> scope.launch { runCatching { if (on) app.repos.messenger.e2eEnable(chatId) else app.repos.messenger.e2eDisable(chatId) }.onFailure { toast(it.message ?: "Fehler") } } }, { v -> e2s.update(chatId) { it.copy(verified = v) } })
    deleteFor?.let { m -> ConfirmDialog("Nachricht löschen?", "Die Nachricht wird gelöscht, soweit du dazu berechtigt bist.", "Löschen", { ctl.delete(listOf(m.id), ::toast) }, { deleteFor = null }, destructive = true) }
    fullText?.let { t -> val chunks = remember(t) { t.chunked(1500) }
        ModalBottomSheet({ fullText = null }) { androidx.compose.foundation.text.selection.SelectionContainer { LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp)) { items(chunks.size) { Text(chunks[it], style = MaterialTheme.typography.bodyLarge) } } } } }
    if (confirmDeleteChat) ConfirmDialog("Chat löschen?", "„${c?.name}“ wird für alle gelöscht. Das kann nicht rückgängig gemacht werden.", "Löschen", { scope.launch { try { app.repos.messenger.deleteChat(chatId); nav.popBackStack() } catch (e: Throwable) { toast(e.asApi().userText) } } }, { confirmDeleteChat = false }, destructive = true)
    if (showInfo) ChatInfoSheet(chatId, c, onDismiss = { showInfo = false }, nav = nav)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FlowRowCompat(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.Center) { content() }

@Composable private fun ChatInfoSheet(chatId: String, chat: Chat?, onDismiss: () -> Unit, nav: NavHostController) {
    val app = LocalApp.current; val cs = MaterialTheme.colorScheme
    val info = rememberLoader(chatId) {
        // `Info` und `Edit` zusammenführen (Empfänger und Autoren), Doppelte über den Schlüssel entfernen.
        val i = app.repos.messenger.info(chatId)
        val edit = runCatching { app.repos.messenger.edit(chatId) }.getOrNull()
        fun parse(j: app.meineschule.expressive.core.J?) = j?.arr("recipients", "members", "participants", "users", "authors").orEmpty().map { x -> (x.raw as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let(::parseRecord)?.let { Recipient(it.first, it.second, null, null) } ?: Recipient(x.str("key", "id", "userId").orEmpty(), x.str("text", "displayName", "name").orEmpty(), null, null) }.filter { it.key.isNotBlank() }
        val members = (parse(i) + parse(edit)).distinctBy { it.key.lowercase() }
        members.forEach { app.contacts.add(it.key, it.text) }; app.contacts.resolveNames()
        members.map { it.copy(text = it.text.ifBlank { app.contacts.name(it.key).orEmpty() }) }
    }
    val groupRe = remember { Regex("^(?:P:)?(SC|SG):[^:]+:(.+)$", RegexOption.IGNORE_CASE) }
    var expanded by remember { mutableStateOf<String?>(null) }
    val facts = listOfNotNull(
        chat?.takeIf { it.isOwner || !it.creatorName.isNullOrBlank() }?.let { Triple("Besitzer", if (it.isOwner) "Du" else it.creatorName.orEmpty(), if (it.isOwner) null else it.creatorId) },
        chat?.created?.let { Triple("Erstellt", Dates.parse(it)?.let { d -> Dates.dayShort(d.toLocalDate()) + " " + Dates.time(d) } ?: it, null) },
        chat?.let { Triple("Schreibrechte", if (it.authorsLimited) "Nur Chat-Ersteller / Autoren" else "Alle Teilnehmer", null) },
        chat?.let { c -> listOfNotNull(if (c.pinned) "angeheftet" else null, if (c.silent) "stumm" else null).joinToString(", ").takeIf { it.isNotEmpty() }?.let { Triple("Status", it, null) } },
    )
    ModalBottomSheet(onDismiss, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        // Eine einzige LazyColumn: kein verschachteltes Scrollen, jede Zeile bekommt ihre eigene Höhe.
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            item { Text(chat?.name ?: "Chat", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(8.dp)) }
            chat?.categoryName?.let { item { SuggestionChip({}, { Text(it) }, Modifier.padding(horizontal = 8.dp)) } }
            items(facts) { (k, v, uid) ->
                Row(Modifier.fillMaxWidth().then(if (uid != null) Modifier.clickable { onDismiss(); nav.navigate("person?u=${Urls.seg(uid)}&n=${Urls.seg(v)}") } else Modifier).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(k, Modifier.width(120.dp), color = cs.onSurfaceVariant); Text(v, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = if (uid != null) cs.primary else Color.Unspecified) }
            }
            when (val st = info.state) {
                UiState.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 8.dp)) }
                is UiState.Failed -> item { Column { Text(st.error.userText, Modifier.padding(8.dp), color = cs.error); TextButton({ info.reload() }) { Text("Erneut versuchen") } } }
                is UiState.Ready -> {
                    val members = st.data
                    item { SectionTitle("Teilnehmer (${members.size})") }
                    if (members.isEmpty()) item { Text("Keine Teilnehmer geliefert.", Modifier.padding(8.dp), color = cs.onSurfaceVariant) }
                    itemsIndexed(members, key = { _, r -> r.key }) { i, r ->
                        val n = r.text.ifBlank { r.key }; val person = Regex("^(U|P):", RegexOption.IGNORE_CASE).containsMatchIn(r.key); val g = groupRe.find(r.key)
                        Column {
                            GroupedItem(i, members.size, n, supporting = if (person) "Person" else "Gruppe / Rolle",
                                leading = { PersonAvatar(n, if (r.key.startsWith("U:USER:", true)) app.repos.school.avatarUrl(r.key.substring(7)) else null, key = r.key) },
                                trailing = if (g != null) { { IconButton({ expanded = if (expanded == r.key) null else r.key }) { Icon(if (expanded == r.key) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, "Mitglieder") } } } else null,
                                onClick = { onDismiss(); nav.navigate("person?k=${Urls.seg(r.key)}&n=${Urls.seg(n)}") })
                            if (g != null && expanded == r.key) GroupMembers(g.groupValues[1].uppercase(), g.groupValues[2].substringBefore("="), onDismiss, nav)
                        }
                    }
                }
            }
        }
    }
}

/** Mitglieder einer Klasse/Gruppe (lädt erst beim Aufklappen). */
@Composable private fun GroupMembers(scope: String, id: String, onDismiss: () -> Unit, nav: NavHostController) {
    val app = LocalApp.current; val cs = MaterialTheme.colorScheme
    val l = rememberLoader(scope, id) { app.repos.school.studentsOf(scope, id) }
    Column(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 8.dp)) {
        when (val st = l.state) {
            UiState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(8.dp))
            is UiState.Failed -> Text("Mitglieder nicht lesbar", Modifier.padding(8.dp), color = cs.onSurfaceVariant)
            is UiState.Ready -> {
                if (st.data.isEmpty()) Text("Keine Mitglieder geliefert.", Modifier.padding(8.dp), color = cs.onSurfaceVariant)
                st.data.forEachIndexed { i, s -> GroupedItem(i, st.data.size, s.name, supporting = s.cls, leading = { PersonAvatar(s.name, key = s.id) }, onClick = { onDismiss(); nav.navigate("person?k=${Urls.seg("P:STUDENT:" + s.id)}&n=${Urls.seg(s.name)}") }) }
            }
        }
    }
}

/** Verweis auf eine als Text übertragene Datei: Laden erst auf Tipp, dann Speichern/Öffnen. */
@Composable private fun RefCard(ref: TextFile.Ref, st: ChatController.RefState?, sending: Pair<Int, Int>?, own: Boolean, cs: ColorScheme, onLoad: () -> Unit, onRestore: () -> Unit) {
    val ctx = LocalContext.current; val fg = if (own) cs.onPrimaryContainer else cs.onSurface
    LaunchedEffect(ref.id) { onRestore() }
    Column(Modifier.padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.AttachFile, null, Modifier.size(20.dp), tint = fg)
            Column { Text(ref.name, style = MaterialTheme.typography.titleSmall, color = fg, maxLines = 2); Text("${ref.bytes / 1024 + 1} KB · ${ref.total} Teile", style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = .8f)) }
        }
        when {
            sending != null -> { LinearProgressIndicator(progress = { sending.first / sending.second.toFloat() }, Modifier.fillMaxWidth()); Text("Wird übertragen: ${sending.first} von ${sending.second} Teilen", style = MaterialTheme.typography.bodySmall, color = fg) }
            st is ChatController.RefState.Done -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ try { Toast.makeText(ctx, Files.save(ctx, st.file.data, st.file.name), Toast.LENGTH_SHORT).show() } catch (_: Throwable) { Toast.makeText(ctx, "Speichern fehlgeschlagen", Toast.LENGTH_SHORT).show() } }, shapes = ButtonDefaults.shapes()) { Text("Speichern") }
                OutlinedButton({ runCatching { Files.open(ctx, st.file.data, st.file.name) } }, shapes = ButtonDefaults.shapes()) { Text("Öffnen") } }
            st is ChatController.RefState.Loading -> { LinearProgressIndicator(progress = { if (st.total == 0) 0f else st.have / st.total.toFloat() }, Modifier.fillMaxWidth()); Text("Lädt: ${st.have} von ${st.total} Teilen", style = MaterialTheme.typography.bodySmall, color = fg) }
            else -> { if (st is ChatController.RefState.Error) Text(st.msg, style = MaterialTheme.typography.bodySmall, color = cs.error)
                FilledTonalButton(onLoad, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (st is ChatController.RefState.Error) "Erneut laden" else "Datei laden") } }
        }
    }
}

/** Karte statt Zeichensalat: Teil x/n; beim letzten Teil mit Speichern/Öffnen, sobald alle Teile geladen und die Prüfsumme stimmt. */
@Composable private fun TextFileCard(p: TextFile.Part, st: TextFile.State, own: Boolean, cs: ColorScheme) {
    val ctx = LocalContext.current; val fg = if (own) cs.onPrimaryContainer else cs.onSurface
    Column(Modifier.padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Science, null, Modifier.size(18.dp), tint = fg)
            Text(if (st is TextFile.State.Done && p.idx == p.total) st.file.name else "Datei als Text · Teil ${p.idx} von ${p.total}", style = MaterialTheme.typography.titleSmall, color = fg)
        }
        when (st) {
            is TextFile.State.Done -> if (p.idx == p.total) {
                Text("${st.file.data.size / 1024 + 1} KB · Prüfsumme stimmt", style = MaterialTheme.typography.bodySmall, color = fg)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ try { Toast.makeText(ctx, Files.save(ctx, st.file.data, st.file.name), Toast.LENGTH_SHORT).show() } catch (_: Throwable) { Toast.makeText(ctx, "Speichern fehlgeschlagen", Toast.LENGTH_SHORT).show() } }, shapes = ButtonDefaults.shapes()) { Text("Speichern") }
                    OutlinedButton({ runCatching { Files.open(ctx, st.file.data, st.file.name) } }, shapes = ButtonDefaults.shapes()) { Text("Öffnen") }
                }
            }
            is TextFile.State.Missing -> if (p.idx == p.total) Text("Unvollständig: ${st.have} von ${st.total} Teilen geladen – scrolle nach oben, um ältere Nachrichten zu laden.", style = MaterialTheme.typography.bodySmall, color = fg)
            TextFile.State.Broken -> if (p.idx == p.total) Text("Beschädigt: Die Prüfsumme stimmt nicht (der Server oder ein Teil hat Zeichen verändert).", style = MaterialTheme.typography.bodySmall, color = cs.error)
        }
    }
}

private const val MAX_LEN = 4000
private const val BUBBLE_MAX = 1200

/** URLs im Text antippbar machen (nur http/https). */
private val URL_RE = Regex("""\b(?:https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)
private fun linkify(text: String, hl: String, linkColor: Color, hlColor: Color) = buildAnnotatedString {
    var last = 0
    fun plain(s: String) { if (hl.isBlank()) append(s) else { var i = 0; val l = s.lowercase(); while (i < s.length) { val k = l.indexOf(hl.lowercase(), i); if (k < 0) { append(s.substring(i)); break }; append(s.substring(i, k)); withStyle(SpanStyle(background = hlColor)) { append(s.substring(k, k + hl.length)) }; i = k + hl.length } } }
    for (m in URL_RE.findAll(text)) {
        plain(text.substring(last, m.range.first)); var u = m.value; val tail = Regex("""[.,;:!?)\]}'"»”]+$""").find(u)?.value.orEmpty(); if (tail.isNotEmpty()) u = u.dropLast(tail.length)
        val href = if (u.startsWith("www.", true)) "https://$u" else u
        if (Urls.safeExternal(href) != null) { pushStringAnnotation("URL", href); withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(u) }; pop() } else append(u)
        append(tail); last = m.range.last + 1
    }
    plain(text.substring(last))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Bubble(r: Row.Msg, chatId: String, query: String, onLong: () -> Unit, onRetry: () -> Unit, onReact: (String?) -> Unit, onMore: () -> Unit, onAuthor: () -> Unit, flash: Boolean = false, onQuote: () -> Unit = {}, onFull: () -> Unit = {}, tf: Triple<TextFile.Part, TextFile.State, Message>? = null, ref: TextFile.Ref? = null, refState: ChatController.RefState? = null, sending: Pair<Int, Int>? = null, onRef: () -> Unit = {}, onRestore: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme; val m = r.m; val own = m.own == true; val ctx = LocalContext.current; val app = LocalApp.current; val scope = rememberSafeScope()
    var viewer by remember { mutableStateOf(false) }
    fun open() { val id = m.attachmentId ?: return; scope.launch { runCatching { Files.open(ctx, app.api.bytes(app.repos.messenger.downloadUrl(chatId, id)), m.attachmentName ?: "Anhang") } } }
    Row(Modifier.fillMaxWidth().padding(top = if (r.first) 8.dp else 2.dp), horizontalArrangement = if (own) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom) {
        if (!own) Box(Modifier.width(40.dp).clickable(enabled = r.last && m.authorId != null, onClick = onAuthor)) { if (r.last) PersonAvatar(m.authorName ?: "?", m.authorId?.let { app.repos.school.avatarUrl(it) }, 32.dp, key = m.authorId ?: m.authorName ?: "") }
        Column(Modifier.widthIn(max = 300.dp)) {
            Column(Modifier.clip(if (own) MsdShapes.BubbleOut else MsdShapes.BubbleIn).background(animateColorAsState(if (flash) cs.primary.copy(alpha = .55f).compositeOver(if (own) cs.primaryContainer else cs.surfaceContainerHigh) else if (own) cs.primaryContainer else cs.surfaceContainerHigh, label = "flash").value)
                .then(if (flash) Modifier.border(2.dp, cs.primary, if (own) MsdShapes.BubbleOut else MsdShapes.BubbleIn) else Modifier).combinedClickable(onClick = { if (m.failed) onRetry() }, onLongClick = onLong).padding(horizontal = 14.dp, vertical = 8.dp)) {
                if (!own && r.first && !m.authorName.isNullOrBlank()) Text(m.authorName, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                if (m.replyId != null || m.replyContent != null) Text(m.replyContent.orEmpty().let { if (TextFile.isFileMessage(it)) "Datei als Text" else it.take(200) }.ifBlank { "Anhang" }, Modifier.padding(vertical = 2.dp).clip(RoundedCornerShape(8.dp)).background(cs.surface.copy(alpha = .5f)).clickable(onClick = onQuote).padding(horizontal = 8.dp, vertical = 4.dp), maxLines = 2, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                if (m.hasAttachment) {
                    if (m.attachmentIsImage) LazyImage(app.repos.messenger.downloadUrl(chatId, m.attachmentId!!), m.attachmentName, Modifier.padding(vertical = 4.dp).fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(14.dp)), ContentScale.Crop, afterLoad = Modifier.combinedClickable(onClick = { viewer = true }, onLongClick = onLong))
                    else AssistChip(onClick = { open() }, label = { Text(m.attachmentName ?: "Anhang", maxLines = 1) }, leadingIcon = { Icon(Icons.Rounded.AttachFile, null, Modifier.size(18.dp)) })
                    if (m.attachmentIsImage && viewer) ImageZoomDialog(app.repos.messenger.downloadUrl(chatId, m.attachmentId!!), m.attachmentName ?: "Bild") { viewer = false }
                } else if (m.pending && m.attachmentName != null) AssistChip(onClick = {}, label = { Text(m.attachmentName, maxLines = 1) }, leadingIcon = { Icon(Icons.Rounded.AttachFile, null, Modifier.size(18.dp)) })
                if (ref != null) RefCard(ref, refState, sending, own, cs, onRef, onRestore)
                else if (tf != null) TextFileCard(tf.first, tf.second, own, cs)
                else if (m.content.isNotBlank()) {
                    val long = m.content.length > BUBBLE_MAX; val txt = linkify(if (long) m.content.take(BUBBLE_MAX).trimEnd() + "…" else m.content, query.trim(), cs.primary, cs.tertiaryContainer)
                    val uri = androidx.compose.ui.platform.LocalUriHandler.current
                    androidx.compose.foundation.text.ClickableText(txt, style = MaterialTheme.typography.bodyLarge.copy(color = if (own) cs.onPrimaryContainer else cs.onSurface), onClick = { off -> txt.getStringAnnotations("URL", off, off).firstOrNull()?.let { runCatching { uri.openUri(it.item) } } ?: onLong() }, maxLines = 30, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (long) TextButton(onFull, contentPadding = PaddingValues(0.dp)) { Text("Ganze Nachricht lesen") }
                }
                if (r.last) Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (m.failed) "Senden fehlgeschlagen – tippen zum Wiederholen" else (if (m.enc == 1) "🔒 " else if (m.enc == 2) "⚠ " else "") + Dates.parse(m.at)?.let { Dates.time(it) }.orEmpty(), style = MaterialTheme.typography.labelSmall, color = if (m.failed) cs.error else cs.onSurfaceVariant)
                    if (own) Icon(if (m.failed) Icons.Rounded.ErrorOutline else if (m.pending) Icons.Rounded.Schedule else Icons.Rounded.DoneAll, null, Modifier.padding(start = 4.dp).size(14.dp), tint = if (m.failed) cs.error else cs.onSurfaceVariant)
                }
            }
            if (m.reactions.isNotEmpty()) FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                m.reactions.forEach { re -> AssistChip(onClick = { onReact(if (re.mine) null else re.emoji) }, label = { Text(if (re.count > 1) "${re.emoji} ${re.count}" else re.emoji) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = if (re.mine) cs.secondaryContainer else cs.surfaceContainerHigh), modifier = Modifier.height(30.dp)) }
            }
        }
    }
}


@Composable private fun E2eBanner(name: String, st: E2eStore.ChatState, pending: E2eStore.Pending?, onAccept: () -> Unit, onDecline: () -> Unit, onDetails: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val text = when {
        pending?.changed == true -> "⚠ Der Schlüssel von $name hat sich geändert. Prüfe die Sicherheitsnummer, bevor du weiter verschlüsselt schreibst."
        pending != null -> "$name möchte Ende-zu-Ende verschlüsselt schreiben."
        st.want && !st.peerWants -> "Warte darauf, dass $name die Verschlüsselung aktiviert. Bis dahin werden Nachrichten unverschlüsselt gesendet."
        !st.want && st.peerWants && st.cur != null -> "$name hat die Verschlüsselung aktiviert. Deine Nachrichten werden unverschlüsselt gesendet."
        else -> return
    }
    Column(Modifier.fillMaxWidth().background(if (pending?.changed == true) cs.errorContainer else cs.secondaryContainer).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (pending?.changed == true) cs.onErrorContainer else cs.onSecondaryContainer)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (pending != null) { TextButton(onAccept) { Text(if (pending.changed) "Neuen Schlüssel akzeptieren" else "Aktivieren") }; TextButton(onDecline) { Text("Ablehnen") } }
            TextButton(onDetails) { Text("Details") }
        }
    }
}

@Composable private fun E2eDialog(name: String, chatId: String, st: E2eStore.ChatState, safety: String?, myFp: String, onClose: () -> Unit, onToggle: (Boolean) -> Unit, onVerified: (Boolean) -> Unit) {
    AlertDialog(onDismissRequest = onClose, confirmButton = { TextButton(onClose) { Text("Schließen") } }, icon = { Icon(Icons.Rounded.Lock, null) }, title = { Text("Verschlüsselung") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when { st.on -> "Aktiv: Deine Textnachrichten an $name sind Ende-zu-Ende verschlüsselt."; st.want -> "Angefordert – $name hat noch nicht zugestimmt (nutzt $name diese App oder die Web-App mit Verschlüsselung?)."; else -> "Aus. Wenn du sie einschaltest und $name dieselbe Funktion nutzt, wird automatisch umgestellt." }, style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Verschlüsselt schreiben", Modifier.weight(1f)); Switch(st.want, onToggle) }
            if (safety != null) { Text("Sicherheitsnummer", style = MaterialTheme.typography.titleSmall); Text(safety, style = MaterialTheme.typography.titleMedium, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                Text("Vergleicht diese Nummer mit $name über einen anderen Weg (persönlich, Telefon). Stimmt sie überein, kann niemand dazwischen sitzen.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Als geprüft markieren", Modifier.weight(1f)); Switch(st.verified, onVerified) } }
            Text("Dein Schlüssel: $myFp", style = MaterialTheme.typography.labelSmall)
            Text("Verschlüsselt werden nur Textnachrichten. Anhänge und „Dateien als Text“ bleiben unverschlüsselt. Der Absender und die Länge einer Nachricht bleiben sichtbar.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    })
}

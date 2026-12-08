package app.meineschule.expressive.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.meineschule.expressive.LocalApp
import app.meineschule.expressive.core.Dates
import app.meineschule.expressive.core.J
import app.meineschule.expressive.core.asApi
import app.meineschule.expressive.data.Message
import app.meineschule.expressive.ui.components.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private data class Sent(val chatId: String, val chatName: String, val m: Message)
private data class QuotaField(val key: String, val value: Double?, val text: String)

private fun fmtBytes(v: Double): String { val u = listOf("B", "KB", "MB", "GB", "TB"); var x = v; var i = 0; while (x >= 1024 && i < u.lastIndex) { x /= 1024; i++ }; return if (i == 0) "${x.toLong()} B" else "%.1f %s".format(java.util.Locale.GERMANY, x, u[i]) }

/** Liest alle einfachen Felder (auch eine Ebene tief) aus `Messenger/UserInfo` – die genauen Feldnamen sind nicht dokumentiert, daher werden alle angezeigt. */
private fun fields(root: kotlinx.serialization.json.JsonElement?): List<QuotaField> = buildList {
    fun walk(o: JsonObject, prefix: String) { o.forEach { (k, v) -> when (v) {
        is JsonPrimitive -> if (v.content != "null") add(QuotaField(prefix + k, v.content.toDoubleOrNull(), v.content))
        is JsonObject -> walk(v, "$prefix$k.")
        else -> {} } } }
    (root as? JsonObject)?.let { walk(it, "") }
}

/** Kontingent des Messengers (verbraucht / frei) und alle selbst gesendeten Anhänge über alle Chats. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(nav: NavHostController) {
    val app = LocalApp.current; val ctx = LocalContext.current; val scope = rememberSafeScope(); val cs = MaterialTheme.colorScheme
    val gen by app.session.generation.collectAsState()
    var quota by remember { mutableStateOf<List<QuotaField>?>(null) }; var quotaErr by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf<List<Sent>>(emptyList()) }; var done by remember { mutableStateOf(0) }; var total by remember { mutableStateOf(0) }; var scanning by remember { mutableStateOf(true) }
    var view by remember { mutableStateOf<Sent?>(null) }; var showRaw by remember { mutableStateOf(false) }; val debug by app.prefs.debug.collectAsState(); val lowData by app.prefs.lowData.collectAsState(); var scanGo by remember { mutableStateOf(!lowData) }
    val snack = remember { SnackbarHostState() }; var delTarget by remember { mutableStateOf<Sent?>(null) }
    delTarget?.let { t -> AlertDialog(onDismissRequest = { delTarget = null }, title = { Text("Anhang löschen?") },
        text = { Text("„${t.m.attachmentName ?: "Anhang"}“ in ${t.chatName} wird gelöscht. Dabei wird die gesamte Nachricht entfernt, zu der der Anhang gehört – für alle im Chat.") },
        confirmButton = { TextButton({ delTarget = null; scope.launch { try { app.repos.messenger.delete(t.chatId, listOf(t.m.id)); sent = sent.filterNot { it.chatId == t.chatId && it.m.id == t.m.id }; snack.showSnackbar("Gelöscht") } catch (e: Throwable) { snack.showSnackbar(e.asApi().userText) } } }) { Text("Löschen", color = cs.error) } },
        dismissButton = { TextButton({ delTarget = null }) { Text("Abbrechen") } }) }
    LaunchedEffect(gen, scanGo) {
        try { quota = fields(app.api.get(app.api.scoped("Messenger/UserInfo"))) } catch (e: Throwable) { quotaErr = e.message ?: "Kontingent nicht lesbar" }
        if (!scanGo) return@LaunchedEffect
        scanning = true; sent = emptyList(); done = 0
        try {
            val chats = app.repos.messenger.index(); total = chats.size; val gate = Semaphore(if (lowData) 1 else 4)
            coroutineScope { chats.map { c -> async { gate.withPermit {
                val found = mutableListOf<Sent>()
                try { var page = 1; while (page <= 60) { val l = app.repos.messenger.items(c.id, page, 30); l.filter { it.own == true && it.hasAttachment }.forEach { found += Sent(c.id, c.name, it) }; if (l.size < 30) break; page++ } } catch (_: Throwable) {}
                sent = (sent + found).sortedByDescending { it.m.at.orEmpty() }; done++
            } } }.awaitAll() }
        } catch (_: Throwable) {}
        scanning = false
    }
    view?.let { s -> val url = app.repos.messenger.downloadUrl(s.chatId, s.m.attachmentId!!); if (s.m.attachmentIsImage) ImageZoomDialog(url, s.m.attachmentName ?: "Bild") { view = null } else { LaunchedEffect(s) { try { Files.open(ctx, app.api.bytes(url), s.m.attachmentName ?: "Anhang") } catch (_: Throwable) { snack.showSnackbar("Öffnen fehlgeschlagen") }; view = null } } }
    PageScaffold(title = "Speicher & Anhänge", subtitle = if (scanning) "Suche gesendete Anhänge … ($done/$total Chats)" else "${sent.size} gesendete Anhänge", onBack = { nav.popBackStack() }, snackbarHost = { SnackbarHost(snack) }) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding() + 8.dp, bottom = 32.dp)) {
            item { SectionTitle("Kontingent") }
            item {
                Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(cs.surfaceContainer).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val q = quota
                    when {
                        q == null && quotaErr == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        quotaErr != null -> Text(quotaErr!!, color = cs.error)
                        else -> {
                            fun pick(re: Regex) = q!!.firstOrNull { it.value != null && re.containsMatchIn(it.key) }
                            val used = pick(Regex("used|usage|verbrauch|consum|current|taken", RegexOption.IGNORE_CASE)); val lim = pick(Regex("quota|limit|max|total|capacity|allow|available", RegexOption.IGNORE_CASE)); val free = pick(Regex("remain|free|left|rest", RegexOption.IGNORE_CASE))
                            val bytes = q!!.any { Regex("byte|size|storage|space", RegexOption.IGNORE_CASE).containsMatchIn(it.key) } || (lim?.value ?: 0.0) > 100_000
                            val mb = q!!.any { it.key.contains("mega", true) }
                            fun f(v: Double) = if (mb) (if (v >= 1024) "%.2f GB".format(java.util.Locale.GERMANY, v / 1024) else if (v % 1.0 == 0.0) "${v.toLong()} MB" else "%.1f MB".format(java.util.Locale.GERMANY, v)) else if (bytes) fmtBytes(v) else (if (v % 1.0 == 0.0) v.toLong().toString() else "%.1f".format(v))
                            val l = lim?.value ?: if (used?.value != null && free?.value != null) used.value + free.value else null
                            val u = used?.value ?: if (l != null && free?.value != null) l - free.value else null
                            val r = free?.value ?: if (l != null && u != null) l - u else null
                            if (u != null && l != null && l > 0) {
                                LinearProgressIndicator(progress = { (u / l).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(10.dp).clip(CircleShape))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column { Text("Verbraucht", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant); Text(f(u), style = MaterialTheme.typography.titleLarge) }
                                    Column(horizontalAlignment = Alignment.End) { Text("Noch frei", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant); Text(r?.let { f(it) } ?: "–", style = MaterialTheme.typography.titleLarge) }
                                }
                                Text("von ${f(l)} insgesamt", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                            } else Text(if (q.isEmpty() || !debug) "Der Server liefert keine eindeutigen Kontingent-Angaben." else "Der Server liefert kein eindeutiges Kontingent – hier die gelieferten Werte:", style = MaterialTheme.typography.bodyMedium)
                            if (debug) TextButton({ showRaw = !showRaw }, contentPadding = PaddingValues(0.dp)) { Text(if (showRaw) "Rohwerte ausblenden" else "Alle gelieferten Werte anzeigen") }
                            if (debug && (showRaw || (u == null || l == null))) q.forEach { Text("${it.key}: ${it.text}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
                        }
                    }
                }
            }
            item { SectionTitle("Von mir gesendete Anhänge") }
            if (!scanGo) item { Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Datensparmodus: Das Suchen lädt die Nachrichten aller Chats und braucht viel Datenvolumen.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                FilledTonalButton({ scanGo = true }, shapes = ButtonDefaults.shapes()) { Text("Anhänge trotzdem suchen") } } }
            if (scanning) item { LinearProgressIndicator(progress = { if (total == 0) 0f else done / total.toFloat() }, Modifier.padding(horizontal = 16.dp).fillMaxWidth()) }
            if (scanGo && !scanning && sent.isEmpty()) item { EmptyState(Icons.Rounded.AttachFile, "Keine Anhänge", "Du hast in deinen Chats noch keine Dateien oder Bilder gesendet.") }
            itemsIndexed(sent, key = { _, s -> s.chatId + s.m.id }) { i, s ->
                GroupedItem(i, sent.size, s.m.attachmentName ?: "Anhang", modifier = Modifier.animateItem(), supporting = listOfNotNull(s.chatName, Dates.parse(s.m.at)?.let { Dates.dayShort(it.toLocalDate()) }).joinToString(" · "),
                    leading = { if (s.m.attachmentIsImage) LazyImage(app.repos.messenger.downloadUrl(s.chatId, s.m.attachmentId!!), null, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)), ContentScale.Crop, compact = true) else TileIcon(Icons.Rounded.AttachFile) },
                    trailing = { var menu by remember { mutableStateOf(false) }
                        Box { IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Mehr") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Speichern") }, { menu = false; scope.launch { try { snack.showSnackbar(Files.save(ctx, app.api.bytes(app.repos.messenger.downloadUrl(s.chatId, s.m.attachmentId!!)), s.m.attachmentName ?: "Anhang")) } catch (_: Throwable) { snack.showSnackbar("Speichern fehlgeschlagen") } } }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                                DropdownMenuItem({ Text("Im Chat anzeigen") }, { menu = false; nav.navigate("chat/${s.chatId}") }, leadingIcon = { Icon(Icons.Rounded.Forum, null) })
                                DropdownMenuItem({ Text("Löschen", color = cs.error) }, { menu = false; delTarget = s }, enabled = s.m.canDelete, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = cs.error) })
                            } } },
                    onClick = { view = s })
            }
        }
    }
}

package app.meineschule.expressive.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.meineschule.expressive.LocalApp
import app.meineschule.expressive.data.Chat
import app.meineschule.expressive.data.TextFile
import app.meineschule.expressive.ui.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun hex(s: String, max: Int = 10): String { val l = s.codePoints().toArray().toList(); return l.take(max).joinToString(" ") { "U+%04X".format(it) } + if (l.size > max) " …(${l.size})" else "" }

/** Findet heraus, welche Zeichen der Server unverändert durchlässt und wie lang eine Nachricht höchstens sein darf. Die Testnachrichten werden danach wieder gelöscht. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun TextTestScreen(nav: NavHostController) {
    val app = LocalApp.current; val scope = rememberSafeScope(); val cs = MaterialTheme.colorScheme
    val gen by app.session.generation.collectAsState()
    var chats by remember { mutableStateOf<List<Chat>>(emptyList()) }; var chat by remember { mutableStateOf<Chat?>(null) }
    var busy by remember { mutableStateOf(false) }; val log = remember { mutableStateListOf<String>() }
    var best by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(gen) { chats = runCatching { app.repos.messenger.index().filter { it.canPost } }.getOrDefault(emptyList()) }

    /** Eine Testnachricht senden, zurücklesen, vergleichen, löschen. */
    suspend fun probe(chatId: String, text: String): Pair<Boolean, String> {
        val sent = try { app.repos.messenger.send(chatId, text) } catch (e: Throwable) { return false to "abgelehnt: ${e.message?.take(80) ?: e::class.simpleName}" }
        var back: String? = null
        try { delay(400); back = app.repos.messenger.items(chatId, 1, 15).firstOrNull { it.id == sent.id }?.content ?: sent.content } catch (_: Throwable) { back = sent.content }
        runCatching { app.repos.messenger.delete(chatId, listOf(sent.id)) }
        return if (back == text) true to "unverändert" else false to "verändert → ${if (back.isNullOrEmpty()) "leer" else hex(back, 8)} (${back?.codePointCount(0, back.length)} statt ${text.codePointCount(0, text.length)} Zeichen)"
    }

    fun charTest() { val c = chat ?: return; busy = true; log.clear(); scope.launch {
        val samples = listOf("NUL" to "\u0000", "Steuerzeichen C0 (U+0001–U+0008)" to "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008", "Steuerzeichen C0 (U+000B–U+001F)" to "\u000B\u000C\u000E\u000F\u0010\u0011\u001B\u001F", "TAB" to "\t", "LF" to "\n", "CR" to "\r", "CR+LF" to "\r\n", "DEL und C1 (U+007F–U+009F)" to "\u007F\u0080\u0085\u009F",
            "Zeilen-/Absatztrenner (U+2028/2029)" to "  ", "Nullbreite (U+200B–U+200F)" to "​‌‍‎‏", "Bidi-Steuerung (U+202A–U+202E)" to "‪‫‬‭‮", "Nichtzeichen (U+FDD0, U+FFFE, U+FFFF)" to "﷐￾￿",
            "Private Use (U+E000, U+F8FF)" to "", "Private Use astral (U+F0000, U+100000)" to String(intArrayOf(0xF0000, 0x100000), 0, 2), "Astral (U+10000, U+1F600)" to String(intArrayOf(0x10000, 0x1F600), 0, 2), "Kombinierend (e + U+0301)" to "é", "HTML-Zeichen < > & \" '" to "<>&\"'", "Backslash und \\u00e9" to "\\ \\u00e9 \\n")
        for ((label, s) in samples) { val (ok, info) = probe(c.id, "A${s}Z"); log += (if (ok) "✓ " else "✗ ") + label + ": " + info; delay(300) }
        val (ok, info) = probe(c.id, " x "); log += (if (ok) "✓ " else "⚠ ") + "Leerzeichen am Rand: " + info
        log += "Fertig."; busy = false } }

    /** Alle Unicode-Zeichen (außer Surrogaten) in Blöcken senden; bei Abweichung per Halbierung die genauen Zeichen finden. */
    fun fullTest() { val c = chat ?: return; busy = true; log.clear(); scope.launch {
        val bad = ArrayList<Int>(); var probes = 0; var aborted = false
        fun chunk(from: Int, to: Int): String { val b = StringBuilder(); for (cp in from until to) if (cp !in 0xD800..0xDFFF) b.appendCodePoint(cp); return b.toString() }
        suspend fun check(from: Int, to: Int) {
            if (aborted || (from >= 0xD800 && to <= 0xE000)) return
            if (probes >= 700) { aborted = true; return }; probes++
            val (ok, _) = probe(c.id, "A" + chunk(from, to) + "Z"); if (ok) return
            if (to - from <= 1) { bad += from; return }
            val mid = (from + to) / 2; check(from, mid); check(mid, to)
        }
        var i = 0; var n = 0
        while (i < 0x110000 && !aborted) { val j = minOf(0x110000, i + 20_000); check(i, j); i = j; n++; if (n % 8 == 0) log += "… bis U+%05X geprüft (${bad.size} Abweichungen)".format(i); delay(200) }
        if (aborted) log += "✗ Abgebrochen: zu viele Abweichungen/Anfragen (${bad.size} Zeichen bisher gefunden)."
        if (bad.isEmpty() && !aborted) log += "✓ Alle 1 112 064 Unicode-Zeichen kamen unverändert zurück."
        else { val r = ArrayList<String>(); var s0 = -1; var prev = -2; for (cp in bad.sorted() + listOf(Int.MAX_VALUE)) { if (cp != prev + 1) { if (s0 >= 0) r += if (s0 == prev) "U+%04X".format(s0) else "U+%04X–U+%04X".format(s0, prev); s0 = cp }; prev = cp }
            log += "✗ Verändert werden ${bad.size} Zeichen: " + r.take(40).joinToString(", ") + if (r.size > 40) " …" else "" }
        log += "Fertig ($probes Testnachrichten)."; busy = false } }

    fun lengthTest() { val c = chat ?: return; busy = true; log.clear(); best = null; scope.launch {
        fun msg(n: Int) = TextFile.START + "test.1.1" + TextFile.HEAD_END + TextFile.randomPayload(n) + TextFile.END
        var lo = 0; var hi = -1; var n = 1500
        while (n <= 3_200_000 && hi < 0) { val (ok, info) = probe(c.id, msg(n)); log += "${if (ok) "✓" else "✗"} $n Zeichen: $info"; if (ok) { lo = n; n *= 2 } else hi = n; delay(300) }
        if (hi > 0) { while (hi - lo > maxOf(50, lo / 40)) { val mid = (lo + hi) / 2; val (ok, info) = probe(c.id, msg(mid)); log += "${if (ok) "✓" else "✗"} $mid Zeichen: $info"; if (ok) lo = mid else hi = mid; delay(300) } }
        if (lo > 0) { best = lo; log += (if (hi < 0) "Ergebnis: Auch $lo Zeichen gehen noch – eine Obergrenze wurde im Test nicht gefunden (≈ ${lo * 5 / 2 / 1024} KB Datei je Nachricht)." else "Ergebnis: bis etwa $lo Zeichen pro Nachricht funktionieren (≈ ${lo * 5 / 2 / 1024} KB Datei je Nachricht).") } else log += "Schon 1500 Zeichen funktionieren nicht – Zeichentest prüfen."
        busy = false } }

    PageScaffold(title = "Übertragungstest", subtitle = "Zeichen und Nachrichtenlänge", onBack = { nav.popBackStack() }) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding() + 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { InfoBanner("Der Test sendet echte Nachrichten in den gewählten Chat und löscht sie sofort wieder. Mitglieder können dafür Benachrichtigungen bekommen – wähle am besten einen Chat, in dem nur du schreibst oder der dir egal ist.", Icons.Rounded.Warning, warn = true, modifier = Modifier.padding(horizontal = 16.dp)) }
            item { SectionTitle("Chat für den Test") }
            itemsIndexed(chats, key = { _, c -> c.id }) { i, c -> GroupedItem(i, chats.size, c.name, supporting = c.categoryName, leading = { TileIcon(Icons.Rounded.Chat) }, trailing = { RadioButton(chat?.id == c.id, { chat = c }) }, onClick = { chat = c }) }
            item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ charTest() }, enabled = chat != null && !busy, shapes = ButtonDefaults.shapes()) { Text("Zeichentest") }
                    FilledTonalButton({ fullTest() }, enabled = chat != null && !busy, shapes = ButtonDefaults.shapes()) { Text("Alle Zeichen") }
                    FilledTonalButton({ lengthTest() }, enabled = chat != null && !busy, shapes = ButtonDefaults.shapes()) { Text("Längentest") }
                }
            }
            if (busy) item { LinearProgressIndicator(Modifier.padding(horizontal = 16.dp).fillMaxWidth()) }
            best?.let { b -> item { Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(cs.primaryContainer).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Mindestens ≈ $b Zeichen pro Nachricht möglich", style = MaterialTheme.typography.titleMedium, color = cs.onPrimaryContainer)
                val rec = (b * 9 / 10).coerceIn(500, 200_000)
                Button({ app.prefs.setTextPartCp(rec); log += "Als Standard übernommen: $rec Zeichen pro Nachricht." }, shapes = ButtonDefaults.shapes()) { Text("$rec Zeichen als Standard übernehmen") }
                Text("Empfehlung: 90 % des Werts, höchstens 200 000 – größere Nachrichten sind für Server, Handy und Chat-Liste unhandlich.", style = MaterialTheme.typography.bodySmall, color = cs.onPrimaryContainer)
            } } }
            if (log.isNotEmpty()) item { SectionTitle("Ergebnis") }
            if (log.isNotEmpty()) item { Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(cs.surfaceContainer).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                log.forEach { l -> Text(l, style = MaterialTheme.typography.bodyMedium, color = if (l.startsWith("✗")) cs.error else cs.onSurface) } } }
        }
    }
}

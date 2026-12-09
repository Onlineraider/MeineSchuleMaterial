package app.meineschule.expressive.ui.screens

import app.meineschule.expressive.data.CalendarSync
import app.meineschule.expressive.work.CalendarSyncWorker
import android.Manifest
import app.meineschule.expressive.work.LiveDay
import app.meineschule.expressive.update.UState
import app.meineschule.expressive.update.Updater
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.meineschule.expressive.AppContainer
import app.meineschule.expressive.BuildConfig
import app.meineschule.expressive.LocalApp
import app.meineschule.expressive.Prefs
import app.meineschule.expressive.ui.components.*
import app.meineschule.expressive.work.PlanAlerts
import app.meineschule.expressive.net.DataGuardVpn
import app.meineschule.expressive.work.Notifier
import app.meineschule.expressive.work.Reminders
import app.meineschule.expressive.net.DebugLog
import app.meineschule.expressive.data.E2e
import app.meineschule.expressive.data.LessonTimes
import app.meineschule.expressive.data.TextFile
import kotlinx.coroutines.launch

/** Vollständiges Abmelden: Tokens, Sitzung, Hub, Hintergrundjobs und heruntergeladene Dateien werden entfernt. */
fun fullLogout(app: AppContainer) {
    app.hub.stop()
    Notifier.schedule(app.context, false)
    Files.clearCache(app.context)
    app.api.cache?.clear()
    DataGuardVpn.stop(app.context); app.prefs.setDataGuard(false)
    app.session.clear()
    app.auth.logout()            // setzt den Zustand auf „abgemeldet“ → Login-Bildschirm; löscht gespeicherte Sitzung
    app.prefs.setSchool(null)
    app.store.wipe()
}

@Composable
fun SettingsScreen(onBack: () -> Unit, nav: androidx.navigation.NavHostController) {
    val app = LocalApp.current; val ctx = LocalContext.current
    val mode by app.prefs.mode.collectAsState(); val dynamic by app.prefs.dynamicColor.collectAsState(); val seed by app.prefs.seed.collectAsState()
    val notify by app.prefs.notifications.collectAsState(); val bio by app.prefs.biometricLock.collectAsState()
    var remembered by remember { mutableStateOf(app.auth.remember) }
    var dlg by remember { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> app.prefs.setNotifications(ok) }
    val canBio = remember { BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS }

    val debug by app.prefs.debug.collectAsState(); var taps by remember { mutableIntStateOf(0) }; var lastTap by remember { mutableLongStateOf(0L) }
    val scope = rememberSafeScope()
    PageScaffold("Einstellungen", null, onBack, snackbarHost = { SnackbarHost(snack) }, onTitleClick = {
        val now = System.currentTimeMillis(); taps = if (now - lastTap < 1500) taps + 1 else 1; lastTap = now
        if (taps >= 7) { taps = 0; app.prefs.setDebug(!debug); scope.launch { snack.showSnackbar(if (!debug) "Debug-Modus aktiviert" else "Debug-Modus beendet") } }
    }) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = 32.dp)) {
            if (debug) {
                item { SectionTitle("Debug") }
                item { SwitchRow("Debug-Modus aktiv", "Server-Antworten werden nur im Arbeitsspeicher protokolliert (ohne Tokens/Passwörter). Zum Beenden 7× auf „Einstellungen“ tippen.", true, true, Icons.Rounded.BugReport) { app.prefs.setDebug(it) } }
                item { Box(Modifier.padding(horizontal = 16.dp)) { FilledTonalButton({ nav.navigate("debuglog") }, Modifier.fillMaxWidth()) { Icon(Icons.Rounded.DataObject, null); Spacer(Modifier.width(8.dp)); Text("Antwort-Log ansehen (${DebugLog.entries.collectAsState().value.size})") } } }
            item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionRow("Übertragung testen", "Zeichentest und maximale Nachrichtenlänge ermitteln. Aktuell: ${app.prefs.textPartCp.value} Zeichen pro Nachricht.", Icons.Rounded.Science) { nav.navigate("texttest") }
                    val crash = remember { runCatching { java.io.File(ctx.filesDir, "last_crash.txt").takeIf { it.exists() }?.readText() }.getOrNull() }
                    if (crash != null) ActionRow("Letzten Absturz teilen", crash.lineSequence().firstOrNull() ?: "", Icons.Rounded.Info) { ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, crash), "Absturzbericht")) }
            } }
            }
            item { SectionTitle("Erinnerungen") }
            item {
                val on by app.prefs.testReminders.collectAsState(); val lead by app.prefs.testLead.collectAsState()
                val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> app.prefs.setTestReminders(ok); Reminders.schedule(ctx, ok) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow("Erinnerung an Tests", "Meldet anstehende Tests und was du wegen Fehlzeiten im Fach nachholen musst. Lokal, etwa alle 4 Stunden geprüft; setzt „Angemeldet bleiben“ voraus.", on, true, Icons.Rounded.Notifications) { v ->
                        if (v && Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS) else { app.prefs.setTestReminders(v); Reminders.schedule(ctx, v) }
                    }
                    if (on) Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(1 to "1 Tag", 2 to "2 Tage", 3 to "3 Tage", 7 to "1 Woche").forEach { (d, l) -> FilterChip(lead == d, { app.prefs.setTestLead(d) }, { Text(l) }) } }
                }
            }
            item {
                val on by app.prefs.liveDay.collectAsState()
                val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> app.prefs.setLiveDay(ok); LiveDay.setEnabled(ctx, ok) }
                SwitchRow("Live-Aktivität für den Schultag", "Zeigt Stunde, Pause und Restzeit sowie den Fortschritt des Tages (je Stunde ein Abschnitt) als Live-Benachrichtigung – ab Android 16 als Live-Update auf dem Sperrbildschirm und in der Statusleiste. Läuft nur zwischen 15 Min. vor der ersten Stunde und Schulende.", on, true, Icons.Rounded.Timelapse) { v ->
                    if (v && Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS) else { app.prefs.setLiveDay(v); LiveDay.setEnabled(ctx, v) }
                }
            }
            item {
                val on by app.prefs.planChanges.collectAsState()
                val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> app.prefs.setPlanChanges(ok); PlanAlerts.schedule(ctx, ok) }
                SwitchRow("Änderungen für morgen", "Meldet Entfall, Vertretung und Raumwechsel für den nächsten Schultag – und wenn sich etwas noch ändert. Lokal, etwa alle 2 Stunden geprüft; setzt „Angemeldet bleiben“ voraus.", on, true, Icons.Rounded.EventRepeat) { v ->
                    if (v && Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS) else { app.prefs.setPlanChanges(v); PlanAlerts.schedule(ctx, v) }
                }
            }
            item { SectionTitle("Systemkalender") }
            item { CalendarSyncSettings() }
            item { SectionTitle("App-Updates") }
            item { UpdateSettings() }
            item { SectionTitle("Datensparen") }
            item {
                val low by app.prefs.lowData.collectAsState(); val guard by app.prefs.dataGuard.collectAsState()
                val guardOn by DataGuardVpn.state.collectAsState()
                val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
                    if (r.resultCode == android.app.Activity.RESULT_OK) { DataGuardVpn.start(ctx); app.prefs.setDataGuard(true) } else app.prefs.setDataGuard(false) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow("Datensparmodus (langsame Verbindung)", "Für sehr langsames Internet (ca. 64 kbit/s): Alles Geladene wird gespeichert und nicht automatisch neu geladen – du aktualisierst selbst („Aktualisieren“ bzw. nach unten ziehen). Bilder nur nach Tippen, keine Avatare, keine Dauerverbindung, keine Hintergrundabfragen und Benachrichtigungen, lange Timeouts, wenig parallele Anfragen.", low, true, Icons.Rounded.DataSaverOn) { app.prefs.setLowData(it); if (it) app.hub.stop() else app.hub.start() }
                    if (low) ActionRow("Gespeicherte Daten löschen", "Löscht den Antwort-Speicher; beim nächsten Öffnen wird neu geladen.", Icons.Rounded.DeleteSweep) { app.api.cache?.clear(); android.widget.Toast.makeText(ctx, "Gelöscht", android.widget.Toast.LENGTH_SHORT).show() }
                    if (low) SwitchRow("Datenwächter (lokales VPN)", "Sperrt das Internet für alle anderen Apps, nur MeineSchule darf online. Es gibt keine Gegenstelle, nichts wird umgeleitet oder mitgelesen. Andere Apps (Messenger, Updates, Streaming) haben solange kein Netz.", guardOn, true, Icons.Rounded.Shield) { v ->
                        if (v) { val i = DataGuardVpn.permissionIntent(ctx); if (i != null) vpnLauncher.launch(i) else { DataGuardVpn.start(ctx); app.prefs.setDataGuard(true) } }
                        else { DataGuardVpn.stop(ctx); app.prefs.setDataGuard(false) } }
                }
            }
            item { SectionTitle("Stundenzeiten") }
            item {
                var custom by remember { mutableStateOf(app.prefs.lessonTimes != null) }; var edit by remember { mutableStateOf(false) }
                val eff = app.prefs.effectiveTimes()
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("Eigene Zeiten verwenden", style = MaterialTheme.typography.titleMedium); Text(if (custom) "Du hast eigene Unterrichtszeiten festgelegt." else "Standard: Startzeiten deines Schulportals. Die Stundenlänge (${app.prefs.portalStarts.split(',').filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { LessonTimes.lessonLength(it) } ?: 45} Min.) wird aus dem kleinsten Abstand zweier Startzeiten erkannt.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Switch(custom, { on -> custom = on; if (on) { if (app.prefs.lessonTimes == null) app.prefs.lessonTimes = LessonTimes.serialize(eff); edit = true } else app.prefs.lessonTimes = null })
                    }
                    Text(eff.mapIndexed { i, t -> "${i + 1}. ${t.from}–${t.to}" }.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (custom) FilledTonalButton({ edit = true }, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.Schedule, null); Spacer(Modifier.width(8.dp)); Text("Zeiten bearbeiten") }
                }
                if (edit) TimesDialog(eff, { v -> app.prefs.lessonTimes = LessonTimes.serialize(v); edit = false }, { edit = false; if (app.prefs.lessonTimes == null) custom = false })
            }
            item { SectionTitle("Experimentell") }
            item { val tf by app.prefs.textFiles.collectAsState()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { val hideMsg by app.prefs.hideMsg.collectAsState()
                    SwitchRow("Nachrichten verstecken", "Verschlüsselte Nachrichten, Schlüsselaustausch und Datei-Verweise erscheinen im offiziellen Client nur als kurzer Text (🔒 Verschlüsselte Nachricht) statt als Zeichensalat – die technischen Daten stecken in unsichtbaren Zeichen (Stealth v1, kompatibel zum Web-Client). Kein Schutz, nur Tarnung; sichtbar bleiben die Nachrichten trotzdem. Ältere Clients ohne Stealth-Unterstützung sehen dann nur den kurzen Text.", hideMsg, true, Icons.Rounded.VisibilityOff) { app.prefs.setHideMsg(it) }
                    SwitchRow("Dateien als Text senden", "Wandelt eine Datei in Text-Nachrichten um (fast alle Unicode-Zeichen, mit Prüfsumme). Empfangen und Wiederherstellen solcher Nachrichten funktioniert immer, auch wenn dies aus ist. Server oder andere Apps können Zeichen verändern.", tf, true, Icons.Rounded.Science) { app.prefs.setTextFiles(it) }
                    val cp by app.prefs.textPartCp.collectAsState(); val mb by app.prefs.textMaxMb.collectAsState()
                    if (tf) SettingsCard {
                    StepSlider("Maximale Dateigröße", listOf(1, 2, 5, 10, 20, 50, 100), mb, { "$it MB" }) { app.prefs.setTextMaxMb(it) }
                    StepSlider("Zeichen pro Nachricht", listOf(500, 1500, 5000, 20000, 50000, 100000, 200000, 500000, 1000000, 3000000), cp, { if (it >= 1000) "%,d".format(java.util.Locale.GERMANY, it) else "$it" }) { app.prefs.setTextPartCp(it) }
                    val mode by app.prefs.textMode.collectAsState()
                    Text("Kodierung", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("auto" to "Automatisch", "chars" to "Wenig Zeichen", "bytes" to "Wenig Daten").forEach { (k, l) -> FilterChip(mode == k, { app.prefs.setTextMode(k) }, { Text(l) }) } }
                    Text(when (mode) { "chars" -> "Wenig Zeichen: 20 Bit je Zeichen, viel Inhalt pro Nachricht, aber ca. +57 % Datenmenge."; "bytes" -> "Wenig Daten: nur ASCII-Zeichen, ca. +26 % Datenmenge, dafür ca. dreimal so viele Zeichen."; else -> "Automatisch: Bei Datensparmodus oder getaktetem Netz (mobile Daten) „Wenig Daten“, sonst „Wenig Zeichen“." }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
                    Text("≈ ${cp * 5 / 2 / 1024} KB Datei je Nachricht · höchstens ${TextFile.MAX_MESSAGES} Nachrichten je Datei.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
            }
            item { SectionTitle("Verschlüsselung (experimentell)") }
            item { E2eSettings() }
            item { SectionTitle("Sprache") }
            item {
                val langs = (app.session.school.collectAsState().value?.languages).orEmpty(); val cur by app.prefs.language.collectAsState(); var open by remember { mutableStateOf(false) }
                val opts = listOf("system" to "Systemsprache (Standard)", "none" to "Original (keine Übersetzung)") + langs.map { it.key to it.name }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExposedDropdownMenuBox(open, { open = it }) {
                        OutlinedTextField(opts.firstOrNull { it.first == cur }?.second ?: cur, {}, readOnly = true, label = { Text("Übersetzung von Beiträgen & Terminen") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) }, modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(open, { open = false }) { opts.forEach { (k, n) -> DropdownMenuItem({ Text(n) }, { app.prefs.setLanguage(k); open = false }) } }
                    }
                    Text(if (langs.isEmpty()) "Deine Schule bietet keine Übersetzungen an." else "Gilt überall in der App. Bei „Systemsprache“ wird übersetzt, sobald die Schule deine Gerätesprache anbietet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { SectionTitle("Darstellung") }
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        val opts = listOf(Prefs.Mode.System to "System", Prefs.Mode.Light to "Hell", Prefs.Mode.Dark to "Dunkel")
                        opts.forEachIndexed { i, (m, l) -> SegmentedButton(mode == m, { app.prefs.setMode(m) }, SegmentedButtonDefaults.itemShape(i, opts.size)) { Text(l) } }
                    }
                }
            }
            item { SwitchRow("Dynamische Farben", if (Build.VERSION.SDK_INT >= 31) "Farben aus deinem Hintergrundbild (Material You)" else "Ab Android 12 verfügbar – es wird die Ausweichpalette genutzt", dynamic && Build.VERSION.SDK_INT >= 31, Build.VERSION.SDK_INT >= 31, Icons.Rounded.Palette) { app.prefs.setDynamic(it) } }
            item {
                val usingFallback = !dynamic || Build.VERSION.SDK_INT < 31
                Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                    Text("Ausweichfarbe", style = MaterialTheme.typography.titleSmall, color = if (usingFallback) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                        items(Prefs.Seed.entries) { s ->
                            val sel = s == seed
                            FilterChip(sel, { app.prefs.setSeed(s) }, { Text(s.label) }, enabled = usingFallback, leadingIcon = { if (sel) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) })
                        }
                    }
                }
            }

            item { SectionTitle("Benachrichtigungen") }
            item {
                SwitchRow("Hinweis bei neuen Nachrichten", "Lokal, ohne Inhalt. Echtes Push (FCM) ist nicht eingerichtet; im Hintergrund wird etwa alle 15 Minuten geprüft – das setzt „Angemeldet bleiben“ voraus.", notify, true, Icons.Rounded.Notifications) { on ->
                    if (on && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else app.prefs.setNotifications(on)
                }
            }

            item { SectionTitle("Sicherheit & Datenschutz") }
            item {
                SwitchRow("Angemeldet bleiben", if (remembered) "Die Sitzung liegt verschlüsselt im Android-Keystore. Es wird nie ein Passwort gespeichert." else "Aus: Nach dem Beenden der App musst du dich neu anmelden.", remembered, true, Icons.Rounded.Key) { on ->
                    if (on) dlg = "remember" else { app.auth.forgetStored(); remembered = false; Notifier.schedule(ctx, false) }
                }
            }
            item { SwitchRow("App-Sperre", if (canBio) "Entsperren per Fingerabdruck, Gesicht oder Geräte-PIN" else "Auf diesem Gerät ist keine Bildschirmsperre/Biometrie eingerichtet", bio && canBio, canBio, Icons.Rounded.Fingerprint) { app.prefs.setBiometric(it) } }
            item { ActionRow("Gespeicherte Anmeldung löschen", "Entfernt die Sitzung aus dem Keystore; du bleibst bis zum Beenden angemeldet.", Icons.Rounded.NoEncryption, enabled = remembered) { dlg = "forget" } }
            item { ActionRow("Lokale Daten bereinigen", "Löscht heruntergeladene Anhänge und den Bildcache.", Icons.Rounded.CleaningServices) { Files.clearCache(ctx); app.context.cacheDir.listFiles()?.forEach { it.deleteRecursively() } } }
            item { ActionRow("Abmelden", "Beendet die Sitzung und löscht alle lokal gespeicherten Anmeldedaten.", Icons.Rounded.Logout, danger = true) { dlg = "logout" } }

            item { SectionTitle("Über die App") }
            item {
                Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Inoffizieller Client für MeineSchule.digital. Version ${BuildConfig.VERSION_NAME}. Server: ${app.originHost}", style = MaterialTheme.typography.bodyMedium)
                    Text("Datenschutz: Die App spricht ausschließlich per HTTPS mit deinem Schulserver. Tokens und Passwörter werden nicht protokolliert; Passwörter werden nie gespeichert. Berechtigungen entscheidet immer der Server.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("API-Grundlage: reverse-engineerte Dokumentation (MSD-API-SPEC). Nicht dokumentierte Funktionen sind in der App nicht enthalten. Open-Source-Bibliotheken: Jetpack Compose, OkHttp, Coil, Jsoup, SignalR-Java-Client, kotlinx.serialization, WorkManager (alle Apache-2.0).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    when (dlg) {
        "remember" -> ConfirmDialog("Angemeldet bleiben?", "Deine Sitzung wird verschlüsselt auf diesem Gerät gespeichert, bis du sie löschst oder dich abmeldest. Nur auf eigenen Geräten verwenden.", "Speichern", { app.auth.enableRemember(); remembered = true }, { dlg = null })
        "forget" -> ConfirmDialog("Gespeicherte Anmeldung löschen?", "Beim nächsten App-Start musst du dich neu anmelden.", "Löschen", { app.auth.forgetStored(); remembered = false; Notifier.schedule(ctx, false) }, { dlg = null }, destructive = true)
        "logout" -> ConfirmDialog("Abmelden?", "Die Sitzung wird beendet und lokale Anmeldedaten werden gelöscht.", "Abmelden", { fullLogout(app) }, { dlg = null }, destructive = true)
    }
}

@Composable private fun SwitchRow(title: String, text: String, checked: Boolean, enabled: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, onChange: (Boolean) -> Unit) {
    GroupedItem(0, 1, title, supporting = text, leading = { TileIcon(icon) }, trailing = { Switch(checked, onChange, enabled = enabled) }, onClick = if (enabled) ({ onChange(!checked) }) else null, modifier = Modifier.padding(vertical = 2.dp))
}
/** Regler mit festen Stufen. */
@Composable private fun StepSlider(label: String, values: List<Int>, current: Int, fmt: (Int) -> String, onChange: (Int) -> Unit) {
    val idx = values.indexOfFirst { it >= current }.let { if (it < 0) values.lastIndex else it }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label, style = MaterialTheme.typography.titleMedium); Text(fmt(current), style = MaterialTheme.typography.titleSmall) }
        Slider(idx.toFloat(), { onChange(values[it.toInt().coerceIn(0, values.lastIndex)]) }, valueRange = 0f..values.lastIndex.toFloat(), steps = values.size - 2)
    }
}

@Composable private fun ActionRow(title: String, text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    GroupedItem(0, 1, title, supporting = text, leading = { TileIcon(icon, container = if (danger) cs.errorContainer else cs.secondaryContainer, content = if (danger) cs.onErrorContainer else cs.onSecondaryContainer) }, onClick = if (enabled) onClick else null, modifier = Modifier.padding(vertical = 2.dp))
}


/** Ende-zu-Ende-Verschlüsselung: Schlüsselverwaltung. Funktionsweise siehe docs/e2e.md. */
@Composable private fun E2eSettings() {
    val app = LocalApp.current; val ctx = LocalContext.current; val e2 = app.e2e; val ver by e2.version.collectAsState(); var auto by remember { mutableStateOf(e2.autoAccept) }
    var dlg by remember { mutableStateOf<String?>(null) }; var pw by remember { mutableStateOf("") }; var text by remember { mutableStateOf("") }; var msg by remember { mutableStateOf<String?>(null) }
    val fp = remember(ver) { runCatching { e2.fingerprint }.getOrDefault("nicht verfügbar") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBanner("Ende-zu-Ende-Verschlüsselung gibt es nur in Chats mit genau einer weiteren Person, die ebenfalls diese App oder die Web-App nutzt. Du schaltest sie im Chat über das Schloss-Symbol ein; die andere Seite wird automatisch umgestellt.", Icons.Rounded.Lock, modifier = Modifier.padding(horizontal = 0.dp))
        SwitchRow("Anfragen automatisch annehmen", "Wenn jemand Verschlüsselung anfragt, wird sofort umgestellt. Aus: du wirst vorher gefragt. Ein geänderter Schlüssel wird nie automatisch angenommen.", auto, true, Icons.Rounded.Lock) { auto = it; e2.autoAccept = it }
        ActionRow("Mein Schlüssel", fp, Icons.Rounded.Info) { }
        ActionRow("Schlüssel-Backup erstellen", "Mit Passwort geschützt – nötig, um auf einem zweiten Gerät (z. B. Web-App) dieselben Chats zu lesen.", Icons.Rounded.Save) { pw = ""; dlg = "export" }
        ActionRow("Schlüssel-Backup einspielen", "Ersetzt deinen Schlüssel; bisherige Chat-Einstellungen gehen verloren.", Icons.Rounded.Download) { pw = ""; text = ""; dlg = "import" }
        ActionRow("Neuen Schlüssel erzeugen", "Alte verschlüsselte Nachrichten sind danach nicht mehr lesbar.", Icons.Rounded.DeleteSweep) { dlg = "reset" }
        msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp)) }
    }
    when (dlg) {
        "export" -> AlertDialog({ dlg = null }, title = { Text("Backup-Passwort") }, text = { OutlinedTextField(pw, { pw = it }, label = { Text("Passwort (mind. 8 Zeichen)") }, singleLine = true) },
            confirmButton = { TextButton({ if (pw.length >= 8) { val b = E2e.backup(e2.identity, pw); dlg = null
                ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, b), "Schlüssel-Backup")); msg = "Backup erstellt. Bewahre Text und Passwort getrennt auf." } }) { Text("Erstellen") } },
            dismissButton = { TextButton({ dlg = null }) { Text("Abbrechen") } })
        "import" -> AlertDialog({ dlg = null }, title = { Text("Backup einspielen") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedTextField(text, { text = it }, label = { Text("Backup-Text (MSDFKEY1…)") }); OutlinedTextField(pw, { pw = it }, label = { Text("Passwort") }, singleLine = true) } },
            confirmButton = { TextButton({ runCatching { E2e.importBackup(text, pw) }.onSuccess { e2.replaceIdentity(it); msg = "Schlüssel eingespielt."; dlg = null }.onFailure { msg = it.message ?: "Fehler"; dlg = null } }) { Text("Einspielen") } },
            dismissButton = { TextButton({ dlg = null }) { Text("Abbrechen") } })
        "reset" -> ConfirmDialog("Neuen Schlüssel erzeugen?", "Alle bisher verschlüsselten Nachrichten und die Verschlüsselung in allen Chats gehen verloren. Dein Gegenüber bekommt eine Warnung wegen des geänderten Schlüssels.", "Erzeugen", { e2.resetIdentity(); msg = "Neuer Schlüssel erzeugt."; dlg = null }, { dlg = null }, destructive = true)
    }
}


/** Karte für zusammengehörige Einstellungs-Regler (M3: große Rundung, surfaceContainer, gleichmäßiger Innenabstand). */
@Composable private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}


/** Update-Prüfung und -Installation (GitHub-Releases). In Debug-Builds nur Anzeige – siehe [Updater]. */
@Composable private fun UpdateSettings() {
    val app = LocalApp.current; val ctx = LocalContext.current; val scope = rememberSafeScope()
    val st by Updater.state.collectAsState(); val auto by app.prefs.autoUpdate.collectAsState()
    var canInstall by remember { mutableStateOf(Updater.canInstall(ctx)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) { val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) canInstall = Updater.canInstall(ctx) }; lifecycle.addObserver(o); onDispose { lifecycle.removeObserver(o) } }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsCard {
            Text("Installiert: ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
            val cs = MaterialTheme.colorScheme
            when (val s = st) {
                is UState.Idle -> Text(if (app.prefs.lastUpdateCheck > 0) "Zuletzt geprüft: " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(app.prefs.lastUpdateCheck)) else "Noch nicht geprüft.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                is UState.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text("Suche nach Updates …", style = MaterialTheme.typography.bodyMedium) }
                is UState.UpToDate -> Text("Du hast die neueste Version.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                is UState.Available -> {
                    Text("Version ${s.info.version} ist verfügbar (${"%.1f".format(s.info.size / 1048576.0)} MB)", style = MaterialTheme.typography.titleSmall, color = cs.primary)
                    if (s.info.notes.isNotBlank()) Text(s.info.notes.take(600), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    if (!canInstall) InfoBanner("Zum Installieren muss MeineSchule einmalig „Apps installieren“ erlaubt werden.", warn = true)
                    Button(onClick = { if (!canInstall) ctx.startActivity(Updater.permissionIntent(ctx)) else scope.launch { Updater.downloadAndInstall(ctx, s.info) } }, shapes = ButtonDefaults.shapes()) { Text(if (canInstall) "Herunterladen & installieren" else "Installation erlauben") }
                }
                is UState.Downloading -> { LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth()); Text("Lade herunter … ${s.percent} %", style = MaterialTheme.typography.bodySmall) }
                is UState.Installing -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text("Installiere … die App startet danach neu.", style = MaterialTheme.typography.bodyMedium) }
                is UState.Failed -> Text(s.message, style = MaterialTheme.typography.bodyMedium, color = cs.error)
            }
            if (!Updater.enabled) Text("Debug-Version: Updates werden nur geprüft, nicht installiert (die Release-App hat eine andere Paket-ID).", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            val busy = st is UState.Checking || st is UState.Downloading || st is UState.Installing
            OutlinedButton(onClick = { scope.launch { Updater.runCheck(ctx) } }, enabled = !busy, shapes = ButtonDefaults.shapes()) { Text("Nach Updates suchen") }
        }
        SwitchRow("Automatisch aktualisieren", "Prüft alle 12 Stunden im WLAN (nie über mobile Daten, nie im Datensparmodus) und installiert neue Versionen selbst. Android fragt eventuell einmal nach, dann kommt eine Benachrichtigung zum Bestätigen.", auto, Updater.enabled, Icons.Rounded.SystemUpdate) { app.prefs.setAutoUpdate(it) }
    }
}


/** Einseitige Übertragung der MeineSchule-Termine in den Systemkalender (eigener lokaler Kalender „MeineSchule“). */
@Composable private fun CalendarSyncSettings() {
    val app = LocalApp.current; val ctx = LocalContext.current; val scope = rememberSafeScope(); val cs = MaterialTheme.colorScheme
    val on by app.prefs.calSync.collectAsState(); var busy by remember { mutableStateOf(false) }; var msg by remember { mutableStateOf<String?>(null) }; var info by remember { mutableStateOf(app.prefs.calSyncInfo) }
    fun run() { scope.launch { busy = true; msg = null
        try { val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.repos.calendar.index().let { CalendarSync.sync(ctx, it) } }
            app.prefs.calSyncInfo = "${System.currentTimeMillis()}|$n"; info = app.prefs.calSyncInfo
        } catch (e: Throwable) { msg = e.message ?: "Synchronisation fehlgeschlagen" } finally { busy = false } } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) { app.prefs.setCalSync(true); CalendarSyncWorker.schedule(ctx, true); run() } else { app.prefs.setCalSync(false); msg = "Ohne Kalender-Berechtigung ist keine Synchronisation möglich." } }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SwitchRow("Mit Systemkalender synchronisieren", "Überträgt die Termine aus MeineSchule in einen eigenen Kalender „MeineSchule“ deiner Kalender-App (z. B. Google Kalender) – nur in diese Richtung, Änderungen dort wirken nicht zurück. Abgleich beim Öffnen des Kalenders und alle 6 Stunden.", on, true, Icons.Rounded.EventRepeat) { v ->
            if (v) { if (CalendarSync.has(ctx)) { app.prefs.setCalSync(true); CalendarSyncWorker.schedule(ctx, true); run() } else perm.launch(CalendarSync.permissions) }
            else { app.prefs.setCalSync(false); CalendarSyncWorker.schedule(ctx, false) } }
        if (on) SettingsCard {
            val tg = remember(on) { CalendarSync.targets(ctx) }; val cur by app.prefs.calTarget.collectAsState(); var open by remember { mutableStateOf(false) }
            val label = tg.firstOrNull { it.id == cur }?.let { it.name + " (" + it.account + ")" } ?: "Eigener Kalender „MeineSchule“"
            ExposedDropdownMenuBox(open, { open = it }) {
                OutlinedTextField(label, {}, readOnly = true, label = { Text("Ziel-Kalender") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) }, modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                ExposedDropdownMenu(open, { open = false }) {
                    (listOf<Pair<Long, String>>(0L to "Eigener Kalender „MeineSchule“") + tg.map { it.id to it.name + " (" + it.account + ")" }).forEach { (id, nm) ->
                        DropdownMenuItem({ Text(nm) }, { open = false; if (id != cur) { CalendarSync.remove(ctx, cur); app.prefs.setCalTarget(id); run() } }) } }
            }
            Text("Google Kalender zeigt den eigenen lokalen Kalender auf manchen Geräten nicht an. Dann wähle hier dein Google-Konto als Ziel: Die Termine landen direkt dort und werden mit deinem Konto synchronisiert – nur in diese Richtung, Änderungen an eigenen Terminen dort werden beim nächsten Abgleich überschrieben.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            val (at, n) = info?.split('|')?.let { it.getOrNull(0)?.toLongOrNull() to it.getOrNull(1) } ?: (null to null)
            Text(if (at != null) "Zuletzt: " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at)) + " · $n Termine" else "Noch nicht synchronisiert.", style = MaterialTheme.typography.bodyMedium)
            msg?.let { Text(it, color = cs.error, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ run() }, enabled = !busy, shapes = ButtonDefaults.shapes()) { Text(if (busy) "Synchronisiere …" else "Jetzt synchronisieren") }
                OutlinedButton({ CalendarSync.remove(ctx); app.prefs.setCalSync(false); CalendarSyncWorker.schedule(ctx, false); app.prefs.calSyncInfo = null; info = null }, shapes = ButtonDefaults.shapes()) { Text("Kalender entfernen") }
            }
        } else msg?.let { Text(it, Modifier.padding(horizontal = 8.dp), color = cs.error, style = MaterialTheme.typography.bodySmall) }
    }
}

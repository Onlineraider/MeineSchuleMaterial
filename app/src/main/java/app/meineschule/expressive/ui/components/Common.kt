package app.meineschule.expressive.ui.components

import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.meineschule.expressive.core.ApiException
import app.meineschule.expressive.core.ErrorKind
import app.meineschule.expressive.core.asApi
import app.meineschule.expressive.ui.theme.MsdShapes
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// ---------------- Zustände ----------------
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Ready<T>(val data: T) : UiState<T>
    data class Failed(val error: ApiException) : UiState<Nothing>
}

/** Lade-Holder: zeigt vorhandene Daten weiter an, während neu geladen wird (kein Flackern, Offline-freundlich). */
class Loader<T>(private val scope: CoroutineScope, private val load: suspend () -> T) {
    var state by mutableStateOf<UiState<T>>(UiState.Loading); private set
    var refreshing by mutableStateOf(false); private set
    /** Zeitpunkt der ältesten gespeicherten Antwort, die für diese Ansicht benutzt wurde (nur Datensparmodus), sonst null. */
    var cachedAt by mutableStateOf<Long?>(null); private set
    private var job: Job? = null
    init { run(false) }
    /** Nutzer-Aktualisierung: im Datensparmodus ein echter Netzwerkabruf. */
    fun reload() = run(true)
    private fun run(force: Boolean) {
        job?.cancel(); refreshing = true
        job = scope.launch {
            try { val probe = app.meineschule.expressive.net.CacheProbe(); val v = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO + (if (force) probe + app.meineschule.expressive.net.ForceNet() else probe)) { load() }; state = UiState.Ready(v); cachedAt = probe.oldest }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { if (state !is UiState.Ready) state = UiState.Failed(e.asApi()) }
            finally { refreshing = false }
        }
    }
    /** Lokale Änderung ohne Netzwerk (z. B. nach Aktionen). */
    fun update(f: (T) -> T) { (state as? UiState.Ready<T>)?.let { state = UiState.Ready(f(it.data)) } }
}

/** Wie rememberCoroutineScope, aber nicht abgefangene Fehler in launch { } lassen die App nicht mehr abstürzen: sie werden protokolliert. */
@Composable fun rememberSafeScope(): kotlinx.coroutines.CoroutineScope = rememberCoroutineScope { kotlinx.coroutines.CoroutineExceptionHandler { _, e -> if (e !is kotlinx.coroutines.CancellationException) android.util.Log.e("MSD", "Unbehandelter Fehler in Coroutine", e) } }

@Composable fun <T> rememberLoader(vararg keys: Any?, load: suspend () -> T): Loader<T> {
    val scope = rememberSafeScope()
    return remember(*keys) { Loader(scope, load) }
}

/** Einheitliche Darstellung: Skeleton → Inhalt / Leerzustand / Fehler, mit Pull-to-Refresh. */
@Composable fun <T> StateHost(
    loader: Loader<T>, modifier: Modifier = Modifier, isEmpty: (T) -> Boolean = { false }, empty: @Composable () -> Unit = {},
    skeleton: @Composable () -> Unit = { SkeletonList() }, content: @Composable (T) -> Unit,
) {
    val toolbarExpanded = LocalToolbarExpanded.current; val refreshing = loader.refreshing && loader.state is UiState.Ready; val pull = rememberPullToRefreshState()
    // Standard-Schwelle: normales Hochscrollen/Flingen zum Listenanfang löst nicht versehentlich „Neu laden“ aus.
    Box(modifier.pullToRefresh(refreshing, pull, enabled = loader.state is UiState.Ready && toolbarExpanded()) { loader.reload() }) {
        Box(Modifier.fillMaxSize()) {
        when (val s = loader.state) {
            UiState.Loading -> skeleton()
            is UiState.Failed -> ErrorState(s.error, onRetry = { loader.reload() })
            is UiState.Ready -> Column(Modifier.fillMaxSize()) {
                loader.cachedAt?.let { ts -> Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Gespeichert · Stand " + java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM. HH:mm")), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ loader.reload() }) { Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Aktualisieren") } } }
                Box(Modifier.weight(1f).fillMaxWidth()) { if (isEmpty(s.data)) empty() else content(s.data) }
            }
        }
        }
        PullToRefreshDefaults.LoadingIndicator(state = pull, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter))
    }
}

// ---------------- Skeleton ----------------
@Composable fun shimmerBrush(): Brush {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-300f, 900f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "x")
    val base = MaterialTheme.colorScheme.surfaceContainerHigh; val hi = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .9f)
    return Brush.linearGradient(listOf(base, hi, base), start = androidx.compose.ui.geometry.Offset(x, 0f), end = androidx.compose.ui.geometry.Offset(x + 300f, 120f))
}
@Composable fun SkeletonBox(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(12.dp)) { Box(modifier.clip(shape).background(shimmerBrush())) }
@Composable fun SkeletonList(count: Int = 6, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 16.dp).semantics { contentDescription = "Lädt" }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(count) { SkeletonBox(Modifier.fillMaxWidth().height(72.dp), MsdShapes.listShape(it, count)) }
    }
}

// ---------------- Empty / Error ----------------
@Composable fun EmptyState(icon: ImageVector, title: String, text: String? = null, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null, error: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(136.dp, 116.dp), contentAlignment = Alignment.Center) { // alles um die Mitte zentriert // dekorative Form-Komposition (je Zustand anders gefärbt)
            Box(Modifier.align(Alignment.Center).size(104.dp, 92.dp).clip(RoundedCornerShape(46.dp, 54.dp, 40.dp, 60.dp)).background(if (error) cs.errorContainer else cs.primaryContainer))
            Box(Modifier.align(Alignment.TopEnd).size(44.dp).rotate(14f).clip(RoundedCornerShape(14.dp)).background(cs.tertiaryContainer))
            Box(Modifier.align(Alignment.BottomStart).size(24.dp).clip(CircleShape).background(cs.secondaryContainer))
            Icon(icon, null, Modifier.size(44.dp), tint = if (error) cs.onErrorContainer else cs.onPrimaryContainer)
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(8.dp)); action() }
    }
}
@Composable fun ErrorState(e: ApiException, onRetry: (() -> Unit)? = null) {
    val icon = when (e.kind) { ErrorKind.Network -> Icons.Rounded.CloudOff; ErrorKind.Forbidden -> Icons.Rounded.Lock; ErrorKind.NotFound, ErrorKind.Unsupported -> Icons.Rounded.Info; ErrorKind.Auth, ErrorKind.Session -> Icons.Rounded.Key; else -> Icons.Rounded.Warning }
    EmptyState(icon, e.title, e.userText, error = true, action = if (e.retryable && onRetry != null) ({ FilledTonalButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Erneut versuchen") } }) else null)
}

// ---------------- Seiten-Gerüst ----------------
/** Ist die große Überschrift ganz aufgeklappt? Nur dann darf Pull-to-Refresh ziehen – sonst klappt der Zug nach unten zuerst die Überschrift wieder auf. */
val LocalToolbarExpanded = androidx.compose.runtime.compositionLocalOf<() -> Boolean> { { true } }
/** Seite mit großer, kollabierender Überschrift (Display-Typografie). */
@Composable fun PageScaffold(
    title: String, subtitle: String? = null, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {}, snackbarHost: @Composable () -> Unit = {}, onTitleClick: (() -> Unit)? = null, content: @Composable (PaddingValues) -> Unit,
) {
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = { Column(if (onTitleClick != null) Modifier.clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onTitleClick) else Modifier) { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis); if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) } },
                navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") } },
                actions = actions, scrollBehavior = behavior,
                colors = TopAppBarDefaults.largeTopAppBarColors(containerColor = MaterialTheme.colorScheme.surface, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        floatingActionButton = floatingActionButton, snackbarHost = snackbarHost,
        content = { pad -> androidx.compose.runtime.CompositionLocalProvider(LocalToolbarExpanded provides { behavior.state.collapsedFraction == 0f }) { content(pad) } },
    )
}

@Composable fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f)); trailing?.invoke()
    }
}

// ---------------- Listen ----------------
/** Gruppierte Listenzeile: äußere Ecken groß, innere klein (Material-3-Expressive-„Segmented List“). */
@Composable fun GroupedItem(
    index: Int, count: Int, title: String, modifier: Modifier = Modifier, supporting: String? = null, meta: String? = null, leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null, unread: Boolean = false, strike: Boolean = false, container: Color = MaterialTheme.colorScheme.surfaceContainer, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, inset: androidx.compose.ui.unit.Dp = 16.dp,
) {
    val shape = MsdShapes.listShape(index, count); val cs = MaterialTheme.colorScheme
    // Sanfter Einstieg (gestaffelt, nur die ersten Einträge) und federndes Drück-Feedback – Material-3-Expressive-Bewegung.
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; val pressed by src.collectIsPressedAsState()
    val press by androidx.compose.animation.core.animateFloatAsState(if (pressed) .97f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    val enter = remember { androidx.compose.animation.core.Animatable(if (index < 6) 0f else 1f) }
    LaunchedEffect(Unit) { if (enter.value < 1f) { kotlinx.coroutines.delay(index * 40L); enter.animateTo(1f, androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing)) } }
    val base = modifier.graphicsLayer { alpha = enter.value; translationY = (1f - enter.value) * 28.dp.toPx(); scaleX = press; scaleY = press }
        .padding(horizontal = inset).padding(bottom = 2.dp).fillMaxWidth().clip(shape).background(container)
    Row(
        (if (onClick != null) base.combinedClickable(interactionSource = src, indication = androidx.compose.material3.ripple(), onClick = onClick, onLongClick = onLongClick) else base).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = if (unread) FontWeight.ExtraBold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textDecoration = if (strike) androidx.compose.ui.text.style.TextDecoration.LineThrough else null, color = if (strike) cs.onSurfaceVariant else cs.onSurface)
            if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (meta != null) Text(meta, style = MaterialTheme.typography.labelMedium, color = if (unread) cs.primary else cs.onSurfaceVariant)
        trailing?.invoke()
    }
}
fun LazyListScope.groupedItems(count: Int, item: @Composable (Int) -> Unit) { items(count) { item(it) } }

@Composable fun TileIcon(icon: ImageVector, modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.secondaryContainer, content: Color = MaterialTheme.colorScheme.onSecondaryContainer, shape: Shape = MsdShapes.Tile) {
    Box(modifier.size(48.dp).clip(shape).background(container), contentAlignment = Alignment.Center) { Icon(icon, null, tint = content) }
}

/** Avatare haben je Person eine stabile, unterschiedliche Form und Tönung. Bild über den authentifizierten Coil-Loader. */
@Composable fun PersonAvatar(name: String, imageUrl: String? = null, size: androidx.compose.ui.unit.Dp = 48.dp, key: String = name) {
    val cs = MaterialTheme.colorScheme; val h = key.hashCode().let { if (it < 0) -it else it }
    val shape: Shape = listOf<Shape>(CircleShape, RoundedCornerShape(16.dp), MsdShapes.Cookie, RoundedCornerShape(topStartPercent = 38, topEndPercent = 62, bottomEndPercent = 45, bottomStartPercent = 55))[(h / 3) % 4]
    val (bg, fg) = listOf(cs.primaryContainer to cs.onPrimaryContainer, cs.tertiaryContainer to cs.onTertiaryContainer, cs.secondaryContainer to cs.onSecondaryContainer)[h % 3]
    Box(Modifier.size(size).clip(shape).background(bg), contentAlignment = Alignment.Center) {
        Text(name.trim().split(Regex("\\s+")).take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }, color = fg, style = MaterialTheme.typography.titleMedium)
        val show by app.meineschule.expressive.LocalApp.current.prefs.avatars.collectAsState()
        val low by app.meineschule.expressive.LocalApp.current.prefs.lowData.collectAsState()
        if (imageUrl != null && show && !low) AsyncImage(ImageRequest.Builder(LocalContext.current).data(imageUrl).build(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}

@Composable fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss, shape = RoundedCornerShape(28.dp),
        icon = if (destructive) ({ Icon(Icons.Rounded.DeleteForever, null, tint = MaterialTheme.colorScheme.error) }) else null,
        title = { Text(title) }, text = { Text(text) },
        confirmButton = { Button(onClick = { onDismiss(); onConfirm() }, shapes = ButtonDefaults.shapes(), colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable fun LoadingButton(text: String, loading: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Button(onClick = onClick, enabled = enabled && !loading, modifier = modifier.heightIn(min = 56.dp), shapes = ButtonDefaults.shapes()) {
        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onPrimary) else if (icon != null) Icon(icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp)); Text(text)
    }
}

@Composable fun InfoBanner(text: String, icon: ImageVector = Icons.Rounded.Info, warn: Boolean = false, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (warn) cs.errorContainer else cs.tertiaryContainer).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (warn) cs.onErrorContainer else cs.onTertiaryContainer)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (warn) cs.onErrorContainer else cs.onTertiaryContainer)
    }
}

/** Bild groß ansehen (Doppeltipp/Zwei-Finger-Zoom, Tippen außerhalb schließt) – mit „Speichern“ und „In anderer App öffnen“. */
@Composable fun ImageZoomDialog(url: String, name: String, onDismiss: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }; var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val app = app.meineschule.expressive.LocalApp.current; val ctx = LocalContext.current; val scope = rememberSafeScope()
    val fileName = if (name.substringAfterLast('.', "").length in 2..4) name else "$name.jpg"
    fun act(save: Boolean) { scope.launch { try { val b = app.api.bytes(url); if (save) android.widget.Toast.makeText(ctx, Files.save(ctx, b, fileName), android.widget.Toast.LENGTH_SHORT).show() else Files.open(ctx, b, fileName) } catch (e: Throwable) { android.widget.Toast.makeText(ctx, "Das hat nicht geklappt", android.widget.Toast.LENGTH_SHORT).show() } } }
    androidx.compose.ui.window.Dialog(onDismiss, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .94f)).clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onDismiss), contentAlignment = Alignment.Center) {
            AsyncImage(ImageRequest.Builder(ctx).data(url).build(), name, Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 6f); offset = if (scale > 1f) offset + pan else androidx.compose.ui.geometry.Offset.Zero } }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = androidx.compose.ui.geometry.Offset.Zero } else scale = 3f }, onTap = { }) }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }, contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            Text(name, Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 28.dp, end = 72.dp), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            IconButton(onDismiss, Modifier.align(Alignment.TopEnd).padding(12.dp)) { Icon(Icons.Rounded.Close, "Schließen", tint = androidx.compose.ui.graphics.Color.White) }
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({ act(true) }, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Speichern") }
                FilledTonalButton({ act(false) }, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("In App öffnen") }
            }
        }
    }
}


/** Bild, das im Datensparmodus erst nach Tippen geladen wird (kein automatischer Abruf, keine Vorschau). */
@Composable fun LazyImage(url: String, description: String?, modifier: Modifier, contentScale: androidx.compose.ui.layout.ContentScale, compact: Boolean = false, afterLoad: Modifier = Modifier) {
    val app = app.meineschule.expressive.LocalApp.current; val low by app.prefs.lowData.collectAsState()
    var go by remember(url) { mutableStateOf(false) }
    if (!low || go) { AsyncImage(ImageRequest.Builder(LocalContext.current).data(url).build(), description, modifier.then(afterLoad), contentScale = contentScale); return }
    val cs = MaterialTheme.colorScheme
    Box(modifier.heightIn(min = if (compact) 0.dp else 72.dp).background(cs.surfaceContainerHigh).clickable { go = true }, contentAlignment = Alignment.Center) {
        if (compact) Icon(Icons.Rounded.Image, "Bild laden", tint = cs.onSurfaceVariant)
        else Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Icon(Icons.Rounded.Image, null, tint = cs.onSurfaceVariant); Text("Bild laden", color = cs.onSurfaceVariant, style = MaterialTheme.typography.labelLarge) }
    }
}

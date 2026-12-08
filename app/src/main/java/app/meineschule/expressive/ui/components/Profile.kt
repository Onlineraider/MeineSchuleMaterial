package app.meineschule.expressive.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.meineschule.expressive.core.Urls

/** Navigationscontroller für Bildschirme/Sheets, die zu Profilen springen sollen (in Nav.kt bereitgestellt). */
val LocalNavController = compositionLocalOf<NavHostController?> { null }

fun NavHostController.openProfile(userId: String, name: String?) { navigate("person?u=${Urls.seg(userId)}&n=${Urls.seg(name.orEmpty())}") }

/** „von Name“ als Chip; führt zum Profil, sofern die Nutzerkennung bekannt ist. */
@Composable fun CreatorChip(name: String?, userId: String?, prefix: String = "von ", onNavigate: (() -> Unit)? = null) {
    if (name.isNullOrBlank()) return
    val nav = LocalNavController.current
    AssistChip(onClick = { if (!userId.isNullOrBlank()) { onNavigate?.invoke(); nav?.openProfile(userId, name) } }, enabled = !userId.isNullOrBlank() && nav != null,
        label = { Text(prefix + name) }, leadingIcon = { Icon(Icons.Rounded.Person, null, Modifier.size(18.dp)) })
}

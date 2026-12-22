package pl.lambada.songsync.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

val Purple80 = Color(0xFFD0BCFF)
val PurpleGrey80 = Color(0xFFCCC2DC)
val Pink80 = Color(0xFFEFB8C8)

val Purple40 = Color(0xFF6650a4)
val PurpleGrey40 = Color(0xFF625b71)
val Pink40 = Color(0xFF7D5260)

/** The lyric status colours: lighter on a dark theme, so they stand out from the background. */
object StatusColors {
    private val onDark: Boolean
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val good: Color @Composable @ReadOnlyComposable get() = if (onDark) Color(0xFF7BD88F) else Color(0xFF2E7D32)
    val check: Color @Composable @ReadOnlyComposable get() = if (onDark) Color(0xFFFFCA5C) else Color(0xFFB26A00)
    val missing: Color @Composable @ReadOnlyComposable get() = if (onDark) Color(0xFFFF8A80) else Color(0xFFC62828)
}

package dev.openfold.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF0F4C5C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCDE7EE),
    onPrimaryContainer = Color(0xFF042029),
    secondary = Color(0xFF2B6E75),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD6EEF0),
    onSecondaryContainer = Color(0xFF0C2A2E),
    tertiary = Color(0xFFB35C1E),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F8F9),
    onBackground = Color(0xFF131B1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF131B1E),
    surfaceVariant = Color(0xFFE6ECEE),
    onSurfaceVariant = Color(0xFF425156),
    outline = Color(0xFFBFCBD0),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7AD0E3),
    onPrimary = Color(0xFF003542),
    primaryContainer = Color(0xFF0F4C5C),
    onPrimaryContainer = Color(0xFFCDE7EE),
    secondary = Color(0xFF9ACFD4),
    onSecondary = Color(0xFF07363B),
    secondaryContainer = Color(0xFF1E4D52),
    onSecondaryContainer = Color(0xFFD6EEF0),
    tertiary = Color(0xFFFFB784),
    onTertiary = Color(0xFF4E2500),
    background = Color(0xFF0E1416),
    onBackground = Color(0xFFE2EAEC),
    surface = Color(0xFF151D20),
    onSurface = Color(0xFFE2EAEC),
    surfaceVariant = Color(0xFF212C30),
    onSurfaceVariant = Color(0xFFAEBEC3),
    outline = Color(0xFF3E4E54),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF93000A)
)

@Composable
fun OpenFoldTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

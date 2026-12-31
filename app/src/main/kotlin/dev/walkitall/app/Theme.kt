package dev.walkitall.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Every role that the app's components use is set, because Material fills in purple for the others.

private val light = lightColorScheme(
    primary = Color(0xFF9C4300), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBCA), onPrimaryContainer = Color(0xFF331200),
    secondary = Color(0xFF765848), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDBCA), onSecondaryContainer = Color(0xFF2B160A),
    tertiary = Color(0xFF1C5D99), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD2E4FF), onTertiaryContainer = Color(0xFF001C37),
    background = Color(0xFFFFF8F6), onBackground = Color(0xFF221A15),
    surface = Color(0xFFFFF8F6), onSurface = Color(0xFF221A15),
    surfaceVariant = Color(0xFFF4DED4), onSurfaceVariant = Color(0xFF52443C),
    surfaceTint = Color(0xFF9C4300),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFF1EB),
    surfaceContainer = Color(0xFFFCEAE3), surfaceContainerHigh = Color(0xFFF6E5DD),
    surfaceContainerHighest = Color(0xFFF0DFD7),
    outline = Color(0xFF85736B), outlineVariant = Color(0xFFD7C2B8),
    inverseSurface = Color(0xFF382E29), inverseOnSurface = Color(0xFFFFEDE6), inversePrimary = Color(0xFFFFB68F),
)

private val dark = darkColorScheme(
    primary = Color(0xFFFFB68F), onPrimary = Color(0xFF542100),
    primaryContainer = Color(0xFF773200), onPrimaryContainer = Color(0xFFFFDBCA),
    secondary = Color(0xFFE6BEAB), onSecondary = Color(0xFF432B1D),
    secondaryContainer = Color(0xFF5C4032), onSecondaryContainer = Color(0xFFFFDBCA),
    tertiary = Color(0xFFA0CAFD), onTertiary = Color(0xFF003259),
    tertiaryContainer = Color(0xFF00497E), onTertiaryContainer = Color(0xFFD2E4FF),
    background = Color(0xFF19120E), onBackground = Color(0xFFF0DFD7),
    surface = Color(0xFF19120E), onSurface = Color(0xFFF0DFD7),
    surfaceVariant = Color(0xFF52443C), onSurfaceVariant = Color(0xFFD7C2B8),
    surfaceTint = Color(0xFFFFB68F),
    surfaceContainerLowest = Color(0xFF140D09), surfaceContainerLow = Color(0xFF221A15),
    surfaceContainer = Color(0xFF261E19), surfaceContainerHigh = Color(0xFF312823),
    surfaceContainerHighest = Color(0xFF3D332D),
    outline = Color(0xFF9F8D84), outlineVariant = Color(0xFF52443C),
    inverseSurface = Color(0xFFF0DFD7), inverseOnSurface = Color(0xFF382E29), inversePrimary = Color(0xFF9C4300),
)

@Composable
fun WalkItAllTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(if (darkTheme) dark else light, content = content)

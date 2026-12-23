package dev.paddock.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.paddock.R
import dev.paddock.data.Appearance
import dev.paddock.data.Settings
import dev.paddock.data.TerminalFont
import dev.paddock.terminal.LocalTerminalColors
import dev.paddock.terminal.TerminalColors

private val mapleMono = FontFamily(Font(R.font.maple_mono_regular), Font(R.font.maple_mono_bold, FontWeight.Bold))
private val jetBrainsMono = FontFamily(Font(R.font.jetbrains_mono_regular), Font(R.font.jetbrains_mono_bold, FontWeight.Bold))

val TerminalFont.family: FontFamily
    get() = when (this) {
        TerminalFont.MAPLE -> mapleMono
        TerminalFont.JETBRAINS -> jetBrainsMono
        TerminalFont.SYSTEM -> FontFamily.Monospace
    }

/** The terminal font in use. */
val LocalTerminalFont = staticCompositionLocalOf<FontFamily> { FontFamily.Monospace }

private val light = lightColorScheme(
    primary = Color(0xFF3F5BD8), onPrimary = Color.White,
    secondaryContainer = Color(0xFFE6E8F7), onSecondaryContainer = Color(0xFF26326F),
    tertiaryContainer = Color(0xFFFFF1E6), onTertiaryContainer = Color(0xFF6F3400),
    background = Color(0xFFF6F6FB), onBackground = Color(0xFF1B1B21),
    surface = Color(0xFFF6F6FB), onSurface = Color(0xFF1B1B21),
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE6E8F2), surfaceContainerLow = Color.White,
    onSurfaceVariant = Color(0xFF5B5D6B), outlineVariant = Color(0xFFEFEFF5),
)

private val dark = darkColorScheme(
    primary = Color(0xFF89B4FA), onPrimary = Color(0xFF11111B),
    secondaryContainer = Color(0xFF313244), onSecondaryContainer = Color(0xFFCDD6F4),
    tertiaryContainer = Color(0xFF3B2A22), onTertiaryContainer = Color(0xFFFFDCC2),
    background = Color(0xFF181825), onBackground = Color(0xFFCDD6F4),
    surface = Color(0xFF181825), onSurface = Color(0xFFCDD6F4),
    surfaceContainer = Color(0xFF242436), surfaceContainerHigh = Color(0xFF313244), surfaceContainerLow = Color(0xFF242436),
    onSurfaceVariant = Color(0xFF9399B2), outlineVariant = Color(0xFF313244),
)

/** The app's colors and the terminal theme for the appearance the person chose. */
@Composable
fun PaddockTheme(settings: Settings, content: @Composable () -> Unit) {
    val isDark = settings.isDark()
    val name = if (isDark) settings.darkTheme else settings.lightTheme
    val terminal = remember(name) { TerminalColors.named(name) }
    MaterialTheme(if (isDark) dark else light) { CompositionLocalProvider(LocalTerminalColors provides terminal, LocalTerminalFont provides settings.font.family, content = content) }
}

@Composable
fun Settings.isDark(): Boolean = when (appearance) {
    Appearance.AUTO -> isSystemInDarkTheme()
    Appearance.LIGHT -> false
    Appearance.DARK -> true
}

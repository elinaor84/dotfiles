package dev.paddock.terminal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import io.github.xchacha20_poly1305.libghostty.GhosttyTheme
import io.github.xchacha20_poly1305.libghostty.extras.GhosttyThemeStore

/** A terminal theme, with the shades the bars and keys around the terminal take from it. */
class TerminalColors(val theme: GhosttyTheme) {
    val background = theme.background?.let { Color(it) } ?: Color(0xFF1E1E2E)
    val isDark = background.luminance() < 0.5f
    val text = theme.foreground?.let { Color(it) } ?: if (isDark) Color.White else Color.Black
    val deep = lerp(background, Color.Black, if (isDark) 0.35f else 0.08f)
    val bar = lerp(background, Color.Black, if (isDark) 0.2f else 0.04f)
    val key = lerp(background, text, 0.12f)
    val dim = lerp(text, background, 0.35f)
    val ansi = List(16) { index -> theme.palette[index]?.let { Color(it) } ?: text }
    val accent = ansi[4]

    /** Readable on [accent]. */
    val onAccent = if (accent.luminance() > 0.35f) Color.Black else Color.White

    companion object {
        private val none = GhosttyTheme(null, null, null, null, null, List(256) { null })

        fun named(name: String) = TerminalColors(GhosttyThemeStore.loadTheme(name) ?: none)
    }
}

val LocalTerminalColors = staticCompositionLocalOf<TerminalColors> { error("no terminal colors") }

/** The terminal theme in use. */
val Term: TerminalColors
    @Composable @ReadOnlyComposable
    get() = LocalTerminalColors.current

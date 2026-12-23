package dev.paddock.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

private val escape = Regex("\u001b(?:\\[([0-9;:?<>=]*)([@-~])|\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[PX^_][^\u001b]*\u001b\\\\|[()#][0-9A-Za-z]|.)")

/** Draws a screen written as escape sequences with its colors. It is a preview, so it reads only text and color. */
fun styledScreen(vt: String, colors: TerminalColors): AnnotatedString = buildAnnotatedString {
    var style = SpanStyle()
    var inverse = false
    var at = 0
    fun text(end: Int) {
        if (end <= at) return
        val shown = if (inverse) style.copy(color = colors.background, background = if (style.color == Color.Unspecified) colors.text else style.color) else style
        withStyle(shown) { append(vt.substring(at, end).replace("\r", "")) }
    }
    for (match in escape.findAll(vt)) {
        text(match.range.first)
        at = match.range.last + 1
        if (match.groupValues[2] != "m") continue
        val codes = match.groupValues[1].split(';', ':').map { it.toIntOrNull() ?: 0 }
        var i = 0
        fun extended(): Color? = when (codes.getOrNull(i + 1)) {
            5 -> codes.getOrNull(i + 2)?.let { indexed(it, colors) }.also { i += 2 }
            2 -> codes.drop(i + 2).take(3).takeIf { it.size == 3 }?.let { (r, g, b) -> Color(r, g, b) }.also { i += 4 }
            else -> null
        }
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> { style = SpanStyle(); inverse = false }
                1 -> style = style.copy(fontWeight = FontWeight.Bold)
                22 -> style = style.copy(fontWeight = null)
                7 -> inverse = true
                27 -> inverse = false
                in 30..37 -> style = style.copy(color = colors.ansi[code - 30])
                in 90..97 -> style = style.copy(color = colors.ansi[code - 82])
                38 -> extended()?.let { style = style.copy(color = it) }
                39 -> style = style.copy(color = Color.Unspecified)
                in 40..47 -> style = style.copy(background = colors.ansi[code - 40])
                in 100..107 -> style = style.copy(background = colors.ansi[code - 92])
                48 -> extended()?.let { style = style.copy(background = it) }
                49 -> style = style.copy(background = Color.Unspecified)
            }
            i++
        }
    }
    text(vt.length)
}

private fun indexed(index: Int, colors: TerminalColors): Color = when (index) {
    in 0..15 -> colors.ansi[index]
    in 16..231 -> {
        fun level(step: Int) = if (step == 0) 0 else 55 + step * 40
        val cube = index - 16
        Color(level(cube / 36), level(cube / 6 % 6), level(cube % 6))
    }
    else -> (8 + (index - 232) * 10).coerceIn(0, 255).let { Color(it, it, it) }
}

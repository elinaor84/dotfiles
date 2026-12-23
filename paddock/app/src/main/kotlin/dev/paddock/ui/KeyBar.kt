package dev.paddock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.paddock.data.BarKey
import dev.paddock.data.Settings
import dev.paddock.terminal.Term
import io.github.xchacha20_poly1305.libghostty.GhosttyKey
import io.github.xchacha20_poly1305.libghostty.GhosttyMods
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyExtraKeysState
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyExtraKeysState.StickyState
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyStickyModifiers
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyTerminalState

/** The keys a phone keyboard lacks. They share the width, and scroll once they would get too narrow. */
@Composable
fun KeyBar(settings: Settings, view: GhosttyTerminalState, sticky: GhosttyExtraKeysState) {
    val isControlOn = sticky.ctrl.collectAsState().value != StickyState.INACTIVE
    val isAltOn = sticky.alt.collectAsState().value != StickyState.INACTIVE
    val haptics = LocalHapticFeedback.current
    val keys = settings.keys
    if (keys.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth().background(Term.bar).padding(10.dp, 7.dp)) {
        val width = ((maxWidth - GAP * (keys.size - 1)) / keys.size).coerceAtLeast(MIN_WIDTH)
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(GAP)) {
            for (key in keys) {
                KeyCap(key, width, isOn = key == BarKey.CTRL && isControlOn || key == BarKey.ALT && isAltOn) {
                    if (settings.keyHaptics) haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                    press(key, view, sticky)
                }
            }
        }
    }
}

@Composable
fun KeyCap(key: BarKey, width: Dp = MIN_WIDTH, isOn: Boolean = false, onClick: (() -> Unit)? = null) {
    val color = if (isOn) Term.onAccent else Term.text
    Box(
        Modifier.width(width).height(40.dp).clip(RoundedCornerShape(11.dp)).background(if (isOn) Term.accent else Term.key)
            .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).semantics { contentDescription = key.title },
        Alignment.Center,
    ) {
        if (key == BarKey.KEYBOARD) KeyboardIcon(color) else Text(key.label, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

private fun press(key: BarKey, view: GhosttyTerminalState, sticky: GhosttyExtraKeysState) {
    when (key) {
        BarKey.CTRL -> sticky.toggleCtrl()
        BarKey.ALT -> sticky.toggleAlt()
        BarKey.KEYBOARD -> view.showKeyboard()
        BarKey.PASTE -> view.paste()
        BarKey.SHIFT_TAB -> view.holding(GhosttyMods.SHIFT) { sendKey(GhosttyKey.TAB) }
        BarKey.ESC -> view.sendKey(GhosttyKey.ESCAPE)
        BarKey.TAB -> view.sendKey(GhosttyKey.TAB)
        BarKey.LEFT -> view.sendKey(GhosttyKey.ARROW_LEFT)
        BarKey.DOWN -> view.sendKey(GhosttyKey.ARROW_DOWN)
        BarKey.UP -> view.sendKey(GhosttyKey.ARROW_UP)
        BarKey.RIGHT -> view.sendKey(GhosttyKey.ARROW_RIGHT)
        BarKey.HOME -> view.sendKey(GhosttyKey.HOME)
        BarKey.END -> view.sendKey(GhosttyKey.END)
        BarKey.PAGE_UP -> view.sendKey(GhosttyKey.PAGE_UP)
        BarKey.PAGE_DOWN -> view.sendKey(GhosttyKey.PAGE_DOWN)
        else -> key.control?.let { letter -> view.holding(GhosttyMods.CTRL) { sendText(letter) } } ?: view.sendText(key.label)
    }
}

/** Sends something with [mods] held, whatever the sticky keys say. */
private fun GhosttyTerminalState.holding(mods: Int, send: GhosttyTerminalState.() -> Unit) {
    val before = stickyModifiers
    stickyModifiers = object : GhosttyStickyModifiers {
        override fun currentMods() = mods
        override fun consumeModifiers() = Unit
    }
    send()
    stickyModifiers = before
}

private val GAP = 6.dp

/** Lets the usual nine keys fit a phone 360 dp wide. */
private val MIN_WIDTH = 32.dp

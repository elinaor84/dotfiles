package dev.paddock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.paddock.rex.HostState
import dev.paddock.rex.Pane
import dev.paddock.rex.PaneId
import dev.paddock.rex.ProgramState
import dev.paddock.rex.ProgramStatus
import java.time.Duration
import java.time.Instant

data class Program(val name: String, val glyph: String, val color: Color, val isShell: Boolean = false, val isAgent: Boolean = false)

private val shells = setOf("zsh", "bash", "fish", "sh", "login", "nu")
private val known = mapOf(
    "claude" to Program("Claude Code", "✻", Color(0xFFD97757), isAgent = true),
    "codex" to Program("Codex", "C", Color(0xFF3A3A40), isAgent = true),
    "gemini" to Program("Gemini", "G", Color(0xFF4C7DF0), isAgent = true),
    "opencode" to Program("OpenCode", "O", Color(0xFF6B5BD2), isAgent = true),
    "nvim" to Program("Neovim", "N", Color(0xFF1F9BD1)),
    "vim" to Program("Vim", "V", Color(0xFF2E8B57)),
    "lazygit" to Program("Lazygit", "L", Color(0xFF3FA45B)),
    "visor" to Program("Visor", "V", Color(0xFF7A5AF0)),
    "tuicr" to Program("tuicr", "T", Color(0xFFC25B8A)),
    "droidstream" to Program("Android mirror", "A", Color(0xFF3B9C5A)),
)
private val others = listOf(0xFF5B7BD5, 0xFF8A6FC9, 0xFFB2703B, 0xFF3E9188, 0xFFB0566F).map { Color(it) }

fun Pane?.program(): Program {
    val command = this?.status?.app?.lowercase() ?: this?.process?.command?.lowercase().orEmpty()
    return known[command.removeSuffix("-code").removeSuffix("-cli")] ?: when {
        command.isEmpty() -> Program("Terminal", "›_", Color(0xFF555A6E), isShell = true)
        command in shells -> Program(command, "›_", Color(0xFF555A6E), isShell = true)
        else -> Program(command, command.take(1).uppercase(), others[command.hashCode().mod(others.size)])
    }
}

/** What to call a pane: the name its tab was given, else its program. */
fun HostState.nameOf(pane: PaneId): String {
    val program = panes[pane.block].program().name
    val window = session(pane.session)?.windowOf(pane.block)
    val name = window?.name ?: return program
    return if (window.terminals.size > 1) "$name · $program" else name
}

/** Whether what is typed is a message to an agent. A shell in front takes commands, whatever ran before it. */
fun Pane?.takesMessages(): Boolean = program().isAgent && this?.process?.command?.lowercase() !in shells

fun Pane?.folder(): String {
    val folder = this?.process?.cwd ?: return ""
    val home = home ?: return folder
    return if (folder == home || folder.startsWith("$home/")) "~" + folder.removePrefix(home) else folder
}

/** What the program says it is doing, else the title it set. */
fun Pane?.summary(): String {
    val status = this?.status
    return status?.msg?.ifBlank { null } ?: status?.title?.ifBlank { null } ?: this?.title?.takeUnless { program().isShell }.orEmpty()
}

fun ProgramStatus.age(now: Instant): String {
    val at = runCatching { Instant.parse(updatedAt) }.getOrNull() ?: return ""
    val minutes = Duration.between(at, now).toMinutes().coerceAtLeast(0)
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "${minutes}m"
        minutes < 60 * 24 -> "${minutes / 60}h"
        else -> "${minutes / (60 * 24)}d"
    }
}

@Composable
fun ProgramIcon(program: Program, size: Dp = 38.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 3)).background(program.color), Alignment.Center) {
        Text(program.glyph, color = Color.White, fontSize = (size.value * 0.44f).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun StatusBadge(status: ProgramStatus?) {
    val (label, container, content) = when (status?.state) {
        ProgramState.BLOCKED -> Triple("Blocked", Color(0xFFFFDCC2), Color(0xFF6F3400))
        ProgramState.DONE -> Triple("Done", Color(0xFFCDEED3), Color(0xFF0C5223))
        ProgramState.FAILED -> Triple("Failed", Color(0xFFFFD9DC), Color(0xFF7A1020))
        ProgramState.WORKING -> Triple(status.progress?.let { "$it%" } ?: "Working", Color(0xFFDDE3FF), Color(0xFF26326F))
        else -> return
    }
    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(container)) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), color = content, style = MaterialTheme.typography.labelMedium)
    }
}

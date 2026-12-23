package dev.paddock.data

/** A key the bar above the message box can hold. */
enum class BarKey(val label: String, val title: String) {
    ESC("esc", "Escape"),
    TAB("tab", "Tab"),
    SHIFT_TAB("⇧tab", "Shift Tab"),
    CTRL("ctrl", "Control, for the next key"),
    ALT("alt", "Alt, for the next key"),
    CTRL_C("^C", "Control C, stop"),
    CTRL_D("^D", "Control D, end of input"),
    CTRL_Z("^Z", "Control Z, suspend"),
    CTRL_R("^R", "Control R, search history"),
    CTRL_L("^L", "Control L, redraw"),
    CTRL_U("^U", "Control U, delete the line"),
    LEFT("←", "Left"),
    DOWN("↓", "Down"),
    UP("↑", "Up"),
    RIGHT("→", "Right"),
    HOME("home", "Home"),
    END("end", "End"),
    PAGE_UP("pg↑", "Page up"),
    PAGE_DOWN("pg↓", "Page down"),
    SLASH("/", "Slash"),
    PIPE("|", "Pipe"),
    TILDE("~", "Tilde"),
    DASH("-", "Dash"),
    PASTE("paste", "Paste"),
    KEYBOARD("⌨", "Show the keyboard");

    /** The letter a control shortcut sends. */
    val control: String? get() = label.takeIf { it.length == 2 && it[0] == '^' }?.substring(1)?.lowercase()

    companion object {
        val defaults = listOf(ESC, TAB, CTRL, CTRL_C, LEFT, DOWN, UP, RIGHT, KEYBOARD)
    }
}

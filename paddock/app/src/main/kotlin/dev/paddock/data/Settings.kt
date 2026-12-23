package dev.paddock.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class Appearance(val label: String) { AUTO("Auto"), LIGHT("Light"), DARK("Dark") }

enum class TerminalFont(val label: String) { MAPLE("Maple"), JETBRAINS("JetBrains"), SYSTEM("System") }

/** Everything the person chose. Each value is kept on disk, and the screens that read it follow it. */
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var addresses by saved("addresses", emptyList(), { it.joinToString("\n") }, { it.split('\n').filter(String::isNotEmpty) })

    var appearance by saved("appearance", Appearance.AUTO, { it.name }, Appearance::valueOf)
    var lightTheme by saved("light_theme", DEFAULT_THEME, { it }, { it })
    var darkTheme by saved("dark_theme", DEFAULT_THEME, { it }, { it })
    var font by saved("font", TerminalFont.MAPLE, { it.name }, TerminalFont::valueOf)
    var fontSize by saved("font_size_sp", 12f, Float::toString, String::toFloat)

    var keys by saved("keys", BarKey.defaults, { keys -> keys.joinToString(",") { it.name } }, { names -> names.split(',').map(BarKey::valueOf) })
    var autocorrect by saved("autocorrect", true, Boolean::toString, String::toBoolean)
    var keyHaptics by saved("key_haptics", true, Boolean::toString, String::toBoolean)

    var alertNeedsYou by saved("alert_needs_you", true, Boolean::toString, String::toBoolean)
    var alertFinished by saved("alert_finished", true, Boolean::toString, String::toBoolean)

    var appLock by saved("app_lock", true, Boolean::toString, String::toBoolean)

    private fun <T> saved(key: String, default: T, write: (T) -> String, read: (String) -> T) = Saved(store, key, default, write, read)

    private class Saved<T>(
        private val store: SharedPreferences,
        private val key: String,
        default: T,
        private val write: (T) -> String,
        read: (String) -> T,
    ) : ReadWriteProperty<Any?, T> {
        // A value an older version wrote may no longer be one this version knows.
        private var value by mutableStateOf(store.getString(key, null)?.let { runCatching { read(it) }.getOrNull() } ?: default)

        override fun getValue(thisRef: Any?, property: KProperty<*>) = value

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            this.value = value
            store.edit { putString(key, write(value)) }
        }
    }

    companion object {
        const val DEFAULT_THEME = "Catppuccin Mocha"
    }
}

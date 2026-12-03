package app.veil

import androidx.compose.runtime.mutableStateListOf
import app.veil.ui.SettingsPage

/**
 * A screen that takes part in back navigation. Back (the system gesture, a top-bar arrow, or
 * dismissing a sheet) returns to the previous screen. The menu is consumed as an entry point.
 *
 * [window] screens are drawn in their own dialog window. A dialog window always floats above the
 * main window, so such a screen is drawn only while it is the topmost entry; anything opened above
 * it hides it until the user comes back.
 */
sealed class Screen(val window: Boolean) {
    data object Menu : Screen(true)
    data object Tabs : Screen(true)
    data object Sniff : Screen(true)
    data object SiteInfo : Screen(true)
    data object Zoom : Screen(true)
    data object Identity : Screen(true)
    data object VaultSetup : Screen(true)
    data object Scan : Screen(true)
    data object Qr : Screen(true)
    data object Share : Screen(true)
    data object ReaderSettings : Screen(false)
    data object Downloads : Screen(false)
    data object Vault : Screen(false)
    data object MenuEditor : Screen(false)
    data class Settings(val page: SettingsPage?) : Screen(false)
}

class NavEntry(val id: Long, val screen: Screen)

class Navigator(private val onLeave: (Screen) -> Unit) {
    private var nextId = 1L
    val entries = mutableStateListOf<NavEntry>()
    val top: Screen? get() = entries.lastOrNull()?.screen
    val isEmpty: Boolean get() = entries.isEmpty()

    fun has(screen: Screen) = entries.any { it.screen == screen }
    fun any(predicate: (Screen) -> Boolean) = entries.any { predicate(it.screen) }

    /**
     * Opens [screen] above the current one. A screen that can exist only once and is already open
     * further down is returned to instead, which drops whatever was opened above it.
     */
    fun open(screen: Screen) {
        if (screen != Screen.Menu) close(Screen.Menu)
        if (screen !is Screen.Settings) {
            val index = entries.indexOfFirst { it.screen == screen }
            if (index >= 0) { while (entries.lastIndex > index) removeAt(entries.lastIndex); return }
        }
        entries.add(NavEntry(nextId++, screen))
    }

    /** Returns to the previous screen. False when nothing is open. */
    fun back(): Boolean {
        if (entries.isEmpty()) return false
        removeAt(entries.lastIndex)
        return true
    }

    fun close(screen: Screen) = closeIf { it == screen }
    fun closeIf(predicate: (Screen) -> Boolean) {
        for (i in entries.indices.reversed()) if (i <= entries.lastIndex && predicate(entries[i].screen)) removeAt(i)
    }
    fun clear() { while (entries.isNotEmpty()) removeAt(entries.lastIndex) }

    /** Replaces the whole stack, used when returning from a tab that was opened from a screen. */
    fun restore(screens: List<Screen>) { clear(); screens.forEach { entries.add(NavEntry(nextId++, it)) } }
    fun snapshot(): List<Screen> = entries.map { it.screen }

    private fun removeAt(index: Int) { onLeave(entries.removeAt(index).screen) }
}

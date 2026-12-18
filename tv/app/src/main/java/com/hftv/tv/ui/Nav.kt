package com.hftv.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

sealed interface Screen {
    data object Login : Screen
    data object Home : Screen
    data object Account : Screen
    data object Search : Screen
    /** The choices of custom search, for the search page below it on the stack. */
    class Filter(val search: SearchState) : Screen
    /** parentId = null: the whole library of that type, across all of the user's libraries. */
    data class Library(
        val parentId: String?, val title: String, val collectionType: String?, val recursive: Boolean = true,
        /** Only these genres ("Horror|Thriller"), for a row's "عرض الكل". */
        val genres: String? = null,
    ) : Screen
    /** Every title of one row, for the rows that are not simply a genre. */
    class Row(val spec: com.hftv.tv.data.ShelfSpec) : Screen
    /** The Movies, Series or Anime page: rows by genre, like Home. */
    data class Browse(val page: com.hftv.tv.data.Page) : Screen
    data class Details(val itemId: String) : Screen
    data class Player(val itemId: String, val startTicks: Long? = null) : Screen
    data class Crash(val text: String) : Screen
}

/**
 * One screen on the back stack. Its [store] keeps the screen's data, scroll positions and
 * last focused item while another screen is on top, so going back lands on the same item.
 */
class Entry(val screen: Screen) {
    val id: Int = nextId++
    val store = HashMap<String, Any>()

    /** Key of the item that had focus last. */
    var lastFocused: String? = null

    /** Key of the item that should take focus as soon as it is on screen. */
    var pendingFocus by mutableStateOf<String?>(null)

    /** After data loads: make sure something will take focus. */
    fun ensureFocus(keys: List<String>) {
        if (keys.isEmpty()) return
        val p = pendingFocus
        if (p != null && p !in keys) pendingFocus = keys.first()
        else if (p == null && lastFocused == null) pendingFocus = keys.first()
    }

    private companion object { var nextId = 0 }
}

class Navigator(start: Screen) {
    val stack = mutableStateListOf(Entry(start))
    val top: Entry get() = stack.last()

    fun push(screen: Screen) {
        stack.add(Entry(screen))
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        top.pendingFocus = top.lastFocused
        return true
    }

    /** Swaps the top screen for another, e.g. Movies → Series. */
    fun replace(screen: Screen) {
        stack[stack.lastIndex] = Entry(screen)
    }

    fun reset(screen: Screen) {
        stack.clear()
        stack.add(Entry(screen))
    }
}

val LocalNav = staticCompositionLocalOf<Navigator> { error("no navigator") }
val LocalEntry = compositionLocalOf<Entry> { error("no entry") }

/** Like remember, but the value lives as long as the screen is on the back stack. */
@Suppress("UNCHECKED_CAST")
@Composable
fun <T : Any> rememberInEntry(key: String, init: () -> T): T {
    val entry = LocalEntry.current
    return remember(entry, key) { entry.store.getOrPut(key, init) as T }
}

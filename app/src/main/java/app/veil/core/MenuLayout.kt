package app.veil.core

import app.veil.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

data class MenuFeature(val id: String, @param:androidx.annotation.StringRes private val groupId: Int, val introduced: Int = 0) {
    val group get() = tr(groupId)
}

object MenuCatalog {
    const val VERSION = 11
    val features = listOf(
        MenuFeature("refresh",R.string.ui_web), MenuFeature("forward",R.string.ui_web,1), MenuFeature("bookmark",R.string.ui_web),
        MenuFeature("share",R.string.ui_web), MenuFeature("copy_link",R.string.ui_web), MenuFeature("desktop",R.string.ui_web),
        MenuFeature("translate",R.string.ui_web,4), MenuFeature("find",R.string.ui_web,8), MenuFeature("zoom",R.string.ui_web,9),
        MenuFeature("reader",R.string.ui_tools,6),
        MenuFeature("sniff",R.string.ui_tools), MenuFeature("downloads",R.string.ui_tools),
        MenuFeature("adblock",R.string.ui_tools), MenuFeature("scan",R.string.ui_tools),
        MenuFeature("qrcode",R.string.ui_tools,10),
        MenuFeature("theme",R.string.ui_display_and_privacy), MenuFeature("eink",R.string.ui_display_and_privacy,7),
        MenuFeature("extreme_privacy",R.string.ui_display_and_privacy,11),
        MenuFeature("autoclear",R.string.ui_display_and_privacy), MenuFeature("panic",R.string.ui_display_and_privacy),
        MenuFeature("new_tab",R.string.ui_other,1), MenuFeature("menu_edit",R.string.ui_other,2), MenuFeature("collapse",R.string.ui_other), MenuFeature("settings",R.string.ui_other),
        MenuFeature("exit",R.string.ui_other,5),
    )
    val ids = features.map { it.id }.toSet()
}

/** page == -1 denotes the fixed row. Null entries are real, stable empty positions. */
data class MenuSlot(val page: Int, val index: Int) {
    val fixed get() = page == -1
    val sectionLabel get() = if (fixed) tr(R.string.ui_fixed_row) else tr(R.string.ui_page ,(page + 1).toString())
    val label get() = tr(R.string.ui_cell ,(sectionLabel).toString(), (index + 1).toString())
}

data class MenuLayout(val pages: List<List<String?>>, val fixed: List<String?>) {
    val slots get() = pages.flatMapIndexed { page, row -> row.indices.map { MenuSlot(page,it) } } + fixed.indices.map { MenuSlot(-1,it) }
    val used get() = (pages.flatten() + fixed).filterNotNull().toSet()
    val available get() = MenuCatalog.features.filter { it.id !in used }
    operator fun get(slot: MenuSlot): String? = if (slot.fixed) fixed.getOrNull(slot.index) else pages.getOrNull(slot.page)?.getOrNull(slot.index)
    fun firstEmpty(page: Int? = null) = slots.firstOrNull { (page == null || it.page == page) && get(it) == null }
    private fun replace(slot: MenuSlot, id: String?): MenuLayout = if (slot.fixed) copy(fixed = fixed.mapIndexed { i,v -> if (i == slot.index) id else v })
        else copy(pages = pages.mapIndexed { p,row -> if (p == slot.page) row.mapIndexed { i,v -> if (i == slot.index) id else v } else row })
    fun remove(slot: MenuSlot): MenuLayout? = if (get(slot) == null || get(slot) == "settings") null else replace(slot,null)
    fun swap(source: MenuSlot, target: MenuSlot): MenuLayout? {
        if (source !in slots || target !in slots || source == target || get(source) == null) return null
        if (get(source) == "settings" && !target.fixed || get(target) == "settings" && !source.fixed) return null
        return replace(source,get(target)).replace(target,get(source))
    }
    fun place(id: String, target: MenuSlot): MenuLayout? {
        if (id !in MenuCatalog.ids || id in used || target !in slots || get(target) == "settings" || id == "settings" && !target.fixed) return null
        return replace(target,id)
    }
    fun adjacent(source: MenuSlot, direction: Int): MenuLayout? = slots.getOrNull(slots.indexOf(source) + direction)?.let { swap(source,it) }
    fun addPage(): MenuLayout? = if (pages.size < 3) copy(pages = pages + listOf(List(8) { null })) else null
    fun compact(): MenuLayout = copy(pages = pages.filter { row -> row.any { it != null } }.ifEmpty { listOf(List(8) { null }) })
    fun json(): String = JSONObject().put("v",1).put("pages",JSONArray().apply {
        pages.forEach { row -> put(JSONArray().apply { row.forEach { put(it ?: JSONObject.NULL) } }) }
    }).put("fixed",JSONArray().apply { fixed.forEach { put(it ?: JSONObject.NULL) } }).toString()

    companion object {
        fun defaults() = MenuLayout(listOf(
            listOf("refresh","copy_link","share","downloads","theme","adblock","translate","sniff"),
            listOf("bookmark","scan","desktop","autoclear","new_tab","forward","menu_edit","eink"),
        ),listOf("panic","settings","exit","collapse"))

        fun upgrade(previous: MenuLayout): MenuLayout {
            val oldDefault = MenuLayout(listOf(
                listOf("refresh","copy_link","share","downloads","theme","adblock","desktop","sniff"),
                listOf("bookmark","scan","menu_edit","translate",null,null,null,null),
            ),listOf("autoclear","settings","panic","collapse"))
            val pictured = defaults().copy(fixed = listOf("panic","settings",null,"collapse"))
            if (previous == oldDefault || previous == pictured) return defaults()
            if ("exit" in previous.used) return previous
            return previous.firstEmpty(-1)?.let { previous.place("exit",it) } ?: previous
        }
        fun normalize(pages: List<List<String?>>, fixed: List<String?>): MenuLayout {
            val seen = mutableSetOf<String>()
            fun clean(id: String?) = id?.takeIf { it in MenuCatalog.ids && seen.add(it) }
            val cleanedPages = pages.take(3).ifEmpty { listOf(emptyList()) }.map { row -> List(8) { clean(row.getOrNull(it)) } }.toMutableList()
            val cleanedFixed = MutableList(4) { clean(fixed.getOrNull(it)) }
            if ("settings" !in cleanedFixed) {
                val page = cleanedPages.indexOfFirst { "settings" in it }
                val index = if (page >= 0) cleanedPages[page].indexOf("settings") else -1
                val target = cleanedFixed.indexOf(null).takeIf { it >= 0 } ?: 3
                val displaced = cleanedFixed[target]
                cleanedFixed[target] = "settings"
                if (page >= 0) cleanedPages[page] = cleanedPages[page].mapIndexed { i,id -> if (i == index) displaced else id }
            }
            return MenuLayout(cleanedPages,cleanedFixed)
        }
        fun read(text: String): MenuLayout = runCatching {
            val o = JSONObject(text)
            require(o.getInt("v") == 1)
            val pages = o.getJSONArray("pages")
            val fixed = o.getJSONArray("fixed")
            fun row(a: JSONArray?, count: Int) = List(count) { a?.opt(it) as? String }
            normalize((0 until minOf(pages.length(),3)).map { row(pages.optJSONArray(it),8) },row(fixed,4))
        }.getOrElse { defaults() }
    }
}

/** One persisted snapshot per action. Undo is limited to the current editing session. */
class MenuLayoutStore(private val prefs: Prefs) {
    var layout by mutableStateOf(MenuLayout.read(prefs.menuLayout))
        private set
    private val history = ArrayDeque<MenuLayout>()
    var undoCount by mutableIntStateOf(0)
        private set
    val unseen get() = layout.available.any { it.introduced > prefs.menuSeenVersion }
    init {
        if (prefs.menuCatalogVersion < 5) layout = MenuLayout.upgrade(layout)
        // Insert the replacement for the old pencil once; later user removals stay removed.
        if (prefs.menuCatalogVersion < 2 && "menu_edit" !in layout.used) {
            val next = if (layout.firstEmpty() == null) layout.addPage() ?: layout else layout
            next.firstEmpty()?.let { layout = next.place("menu_edit",it) ?: next }
        }
        if (prefs.menuCatalogVersion < 4 && "translate" !in layout.used) {
            val next = if (layout.firstEmpty() == null) layout.addPage() ?: layout else layout
            next.firstEmpty()?.let { layout = next.place("translate",it) ?: next }
        }
        if (prefs.menuCatalogVersion < 7 && "eink" !in layout.used) {
            val next = if (layout.firstEmpty() == null) layout.addPage() ?: layout else layout
            next.firstEmpty()?.let { layout = next.place("eink",it) ?: next }
        }
        prefs.menuCatalogVersion = MenuCatalog.VERSION
        prefs.menuLayout = layout.json()
    }
    private fun write(value: MenuLayout) { layout = value; prefs.menuLayout = value.json() }
    fun change(value: MenuLayout?): Boolean {
        if (value == null) return false
        val valid = MenuLayout.normalize(value.pages,value.fixed)
        if (valid == layout) return false
        history.addLast(layout)
        if (history.size > 20) history.removeFirst()
        undoCount = history.size
        write(valid); return true
    }
    fun undo(): Boolean {
        val previous = history.removeLastOrNull() ?: return false
        undoCount = history.size; write(previous); return true
    }
    fun begin() { history.clear(); undoCount = 0 }
    fun reload() { layout = MenuLayout.read(prefs.menuLayout); begin() }
    fun seen() { prefs.menuSeenVersion = MenuCatalog.VERSION }
    fun finish() { write(layout.compact()); history.clear(); undoCount = 0 }
}

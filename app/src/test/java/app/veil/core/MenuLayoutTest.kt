package app.veil.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MenuLayoutTest {
    @Test fun defaultsMatchTheExistingMenuAndDownloadsAreOneFeature() {
        val menu = MenuLayout.defaults()
        assertEquals(listOf("refresh","copy_link","share","downloads","theme","adblock","translate","sniff"),menu.pages[0])
        assertEquals(listOf("bookmark","scan","desktop","autoclear","new_tab","forward","menu_edit","eink"),menu.pages[1])
        assertEquals(listOf("panic","settings","exit","collapse"),menu.fixed)
        assertEquals(listOf("find","zoom","reader","qrcode","extreme_privacy"),menu.available.map { it.id })
        assertEquals(11,MenuCatalog.features.first { it.id == "extreme_privacy" }.introduced)
        assertEquals(10,MenuCatalog.features.first { it.id == "qrcode" }.introduced)
        assertEquals(6,MenuCatalog.features.first { it.id == "reader" }.introduced)
        assertFalse(MenuCatalog.ids.contains("download")); assertFalse(MenuCatalog.ids.contains("vault")); assertFalse(MenuCatalog.ids.contains("captions"))
    }
    @Test fun removingLeavesAHoleAndAddingFindsTheFirstHole() {
        val menu = MenuLayout.defaults()
        val next = menu.remove(MenuSlot(0,1))!!
        assertNull(next[MenuSlot(0,1)]); assertEquals(menu.pages[0].drop(2),next.pages[0].drop(2))
        assertEquals(MenuSlot(0,1),next.firstEmpty())
        val added = next.remove(MenuSlot(1,5))!!.place("forward",next.firstEmpty()!!)!!
        assertEquals("forward",added[MenuSlot(0,1)]); assertTrue(added.available.any { it.id == "copy_link" })
    }
    @Test fun settingsCanMoveButCannotBeRemovedOrReplacedFromThePool() {
        val menu = MenuLayout.defaults(); val settings = MenuSlot(-1,1)
        assertNull(menu.remove(settings)); assertNull(menu.place("forward",settings))
        assertNull(menu.swap(settings,MenuSlot(0,1)))
        assertNull(menu.swap(MenuSlot(0,1),settings))
        val swapped = menu.swap(settings,MenuSlot(-1,0))!!
        assertEquals("settings",swapped[MenuSlot(-1,0)]); assertEquals(menu.used,swapped.used)
        assertNull(swapped.adjacent(MenuSlot(-1,0),-1))
    }
    @Test fun adjacentMovesCrossPagesAndTheFixedRow() {
        val menu = MenuLayout.defaults()
        val across = menu.adjacent(MenuSlot(0,7),1)!!
        assertEquals("sniff",across[MenuSlot(1,0)]); assertEquals("bookmark",across[MenuSlot(0,7)])
        val last = menu.remove(MenuSlot(1,5))!!.place("forward",MenuSlot(1,7))!!.adjacent(MenuSlot(1,7),1)!!
        assertEquals("forward",last[MenuSlot(-1,0)]); assertEquals("panic",last[MenuSlot(1,7)])
        assertNull(menu.adjacent(MenuSlot(0,0),-1)); assertNull(menu.adjacent(MenuSlot(-1,3),1))
    }
    @Test fun pageLimitsAndEmptyPageCompactionKeepCellPositions() {
        val menu = MenuLayout.defaults().addPage()!!
        assertNull(menu.addPage()); assertEquals(2,menu.compact().pages.size)
        val empty = MenuLayout.normalize(emptyList(),listOf("settings",null,null,null))
        assertEquals(1,empty.compact().pages.size)
        assertEquals(8,empty.compact().pages[0].size)
    }
    @Test fun unknownAndDuplicateIdsBecomeStableEmptyCells() {
        val menu = MenuLayout.normalize(listOf(listOf("refresh","refresh","url:private","settings","captions")),listOf("settings","panic"))
        assertEquals(listOf("refresh",null,null,null,null,null,null,null),menu.pages[0])
        assertEquals(listOf("settings","panic",null,null),menu.fixed)
    }
    @Test fun missingSettingsUseTheSpecifiedFallbackOrder() {
        val a = MenuLayout.normalize(listOf(listOf("refresh")),listOf("panic"))
        assertEquals("settings",a.fixed[1])
        val b = MenuLayout.normalize(listOf(listOf("refresh")),listOf("panic","collapse","theme","autoclear"))
        assertEquals("settings",b.fixed[3]); assertTrue(b.available.any { it.id == "autoclear" })
        val first = listOf("refresh","copy_link","share","downloads","theme","adblock","desktop","sniff")
        val c = MenuLayout.normalize(listOf(first),listOf("panic","collapse","new_tab","autoclear"))
        assertEquals("settings",c.fixed[3]); assertTrue(c.available.any { it.id == "autoclear" })
    }
    @Test fun randomizedCorruptLayoutsAlwaysRemainRecoverable() {
        val random = Random(381)
        val choices = MenuCatalog.ids.toList() + listOf(null,"missing","vault")
        repeat(1000) {
            val raw = List(random.nextInt(7)) { List(random.nextInt(16)) { choices.random(random) } }
            val fixed = List(random.nextInt(9)) { choices.random(random) }
            val menu = MenuLayout.normalize(raw,fixed)
            assertTrue(menu.pages.size in 1..3); assertTrue(menu.pages.all { it.size == 8 }); assertEquals(4,menu.fixed.size)
            val ids = (menu.pages.flatten() + menu.fixed).filterNotNull()
            assertEquals(ids.toSet().size,ids.size); assertEquals(1,ids.count { it == "settings" })
            assertTrue(ids.all { it in MenuCatalog.ids })
            assertTrue("settings" in menu.fixed)
        }
    }
    @Test fun menuUpgradeRecognizesDefaultsAndPreservesOtherCustomizations() {
        val old = MenuLayout(listOf(
            listOf("refresh","copy_link","share","downloads","theme","adblock","desktop","sniff"),
            listOf("bookmark","scan","menu_edit","translate",null,null,null,null)),
            listOf("autoclear","settings","panic","collapse"))
        assertEquals(MenuLayout.defaults(),MenuLayout.upgrade(old))
        assertEquals(MenuLayout.defaults(),MenuLayout.upgrade(MenuLayout.defaults().remove(MenuSlot(-1,2))!!))
        val custom = old.swap(MenuSlot(0,0),MenuSlot(0,3))!!.remove(MenuSlot(-1,0))!!
        val upgraded = MenuLayout.upgrade(custom)
        assertEquals(custom.pages,upgraded.pages); assertEquals("exit",upgraded.fixed[0])
        assertEquals(MenuLayout.defaults(),MenuLayout.upgrade(MenuLayout.defaults()))
        assertEquals(old.swap(MenuSlot(0,0),MenuSlot(0,3)),MenuLayout.upgrade(old.swap(MenuSlot(0,0),MenuSlot(0,3))!!))
    }
}

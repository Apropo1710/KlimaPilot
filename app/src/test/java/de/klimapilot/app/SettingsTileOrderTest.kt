package de.klimapilot.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTileOrderTest {
    @Test
    fun emptyGivesDefault() = assertEquals(SettingsTileOrder.default, SettingsTileOrder.merge(emptyList()))

    @Test
    fun savedOrderIsKeptAndCleaned() {
        val saved = listOf("update", "font", "gibtsnicht", "font") + SettingsTileOrder.default
        val merged = SettingsTileOrder.merge(saved)
        assertEquals(listOf("update", "font"), merged.take(2))
        assertEquals(SettingsTileOrder.default.size, merged.size)
    }

    @Test
    fun newTileGoesBehindItsDefaultPredecessor() {
        val merged = SettingsTileOrder.merge(SettingsTileOrder.default - "filter")
        assertEquals(SettingsTileOrder.default, merged)
    }
}

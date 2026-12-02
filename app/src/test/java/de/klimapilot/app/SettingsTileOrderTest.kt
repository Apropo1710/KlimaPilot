package de.klimapilot.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTileOrderTest {
    @Test
    fun emptyGivesDefault() = assertEquals(SettingsTileOrder.DEFAULT, SettingsTileOrder.merge(emptyList()))

    @Test
    fun savedOrderIsKeptAndCleaned() {
        val saved = listOf("update", "font", "gibtsnicht", "font") + SettingsTileOrder.DEFAULT
        val merged = SettingsTileOrder.merge(saved)
        assertEquals(listOf("update", "font"), merged.take(2))
        assertEquals(SettingsTileOrder.DEFAULT.size, merged.size)
    }

    @Test
    fun newTileGoesBehindItsDefaultPredecessor() {
        val merged = SettingsTileOrder.merge(SettingsTileOrder.DEFAULT - "filter")
        assertEquals(SettingsTileOrder.DEFAULT, merged)
    }
}

package de.klimapilot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlexaObjectsTest {
    private val buero = UserDevice(id = "d1", name = "Klimaanlage Büro", room = "Büro", wfRacHost = "192.168.178.176", wfRacAirconId = "1cd1d717ebe8")
    private val demo = UserDevice(id = "d2", name = "Demo", room = "Test", wfRacHost = "1.2.3.4", wfRacAirconId = "aaaa", demoMode = true)
    private fun profile(id: String, name: String, deviceId: String = "d1") =
        ClimateProfile(id, deviceId, name, null, null, 21.0, null, null, null, null, 0L)

    @Test
    fun unitGetsAirconChannelFanScenesAndProfileScenes() {
        val items = AlexaObjects.desired(listOf(buero, demo), listOf(profile("p:1", "Tag"), profile("p2", "Nacht", "other")))
        val ids = items.map { it.id }
        val base = "0_userdata.0.KlimaPilot.alexa.1cd1d717ebe8"
        assertTrue(base in ids)
        assertEquals("Klima Büro", items.first { it.id == base }.name)
        assertTrue("$base.power" in ids && "$base.setpoint" in ids && "$base.mode" in ids)
        assertEquals("Büro Lüfter Leise", items.first { it.id == "0_userdata.0.KlimaPilot.alexa.scenes.1cd1d717ebe8_fan1" }.name)
        val profileScene = items.first { it.kind == AlexaObjects.Kind.SCENE && it.profile != null }
        assertEquals("0_userdata.0.KlimaPilot.alexa.scenes.1cd1d717ebe8_p_p_1", profileScene.id)
        assertEquals("Büro Tag", profileScene.name)
        // Demo-Anlage und Profile anderer Geräte fehlen.
        assertTrue(ids.none { it.contains("aaaa") || it.endsWith("_p_p2") })
        assertEquals(2 + 4 + 5 + 1, items.size)
    }

    @Test
    fun noUnitsMeansNoObjects() {
        assertTrue(AlexaObjects.desired(listOf(demo), emptyList()).isEmpty())
    }
}

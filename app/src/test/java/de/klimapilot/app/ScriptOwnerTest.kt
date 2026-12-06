package de.klimapilot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ort des laufenden Skripts aus script.owner (seit 0.5.122: Skript darf in einem Ordner liegen). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScriptOwnerTest {
    @Test
    fun readsScriptIdInFolder() {
        val raw = """{"id":"r1","script":"script.js.common.App.KlimaPilot (javascript.0)","startedAt":"2026-12-06T19:30:00Z"}"""
        assertEquals("script.js.common.App.KlimaPilot", EnergyScriptInstaller.ownerScriptId(raw))
        assertEquals("script.js.common.KlimaPilot", EnergyScriptInstaller.ownerScriptId("""{"script":"script.js.common.KlimaPilot (javascript.0)"}"""))
    }

    @Test
    fun rejectsUnknownOrBrokenValues() {
        assertNull(EnergyScriptInstaller.ownerScriptId(null))
        assertNull(EnergyScriptInstaller.ownerScriptId(""))
        assertNull(EnergyScriptInstaller.ownerScriptId("kein json"))
        assertNull(EnergyScriptInstaller.ownerScriptId("""{"script":"? (javascript.?)"}"""))
        assertNull(EnergyScriptInstaller.ownerScriptId("""{"script":"0_userdata.0.x (javascript.0)"}"""))
    }
}

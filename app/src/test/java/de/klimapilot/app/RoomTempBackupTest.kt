package de.klimapilot.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomTempBackupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun deletedReadingLeavesTheCopy() {
        val units = JSONObject().put("a", JSONArray().put(JSONObject().put("id", "1")).put(JSONObject().put("id", "2")))
        java.io.File(context.filesDir, "roomtemp_samples_backup.json").writeText(units.toString())
        assertEquals(2, RoomTempBackup.count(context))
        RoomTempBackup.forget(context, "a", "1")
        assertEquals(1, RoomTempBackup.count(context))
        RoomTempBackup.forget(context, "b", "x")
        assertEquals(1, RoomTempBackup.count(context))
    }

    @Test
    fun sensorPairsAreCopiedAndOfferedBackWhenIoBrokerLostThem() {
        val pairs = JSONArray().apply { repeat(4) { put(JSONObject().put("id", "s$it")) } }
        // ioBroker hat Werte: in die Kopie, nichts zurückzuschicken.
        assertEquals(emptyMap<String, JSONArray>(), RoomTempBackup.merge(context, JSONObject().put("a", pairs), "roomtemp_sensor_backup.json"))
        assertEquals(4, RoomTempBackup.sensorCount(context))
        // Die Kopie der Handwerte bleibt davon unberührt.
        assertEquals(0, RoomTempBackup.count(context))
        // ioBroker hat für "a" nichts mehr: die Kopie wird angeboten.
        val back = RoomTempBackup.merge(context, JSONObject(), "roomtemp_sensor_backup.json")
        assertEquals(setOf("a"), back.keys)
        assertEquals(4, back.getValue("a").length())
    }

    @Test
    fun shortMessagesForTheCards() {
        EventJournal.init(context)
        assertNull(IoBrokerMessages.authError(arrayOf(true)))
        assertEquals("ioBroker hat die Anmeldung abgelehnt.", IoBrokerMessages.authError(arrayOf(false)))
        assertEquals("ioBroker hat nicht geantwortet.", IoBrokerMessages.authError(arrayOf("timeout: ioBroker antwortet auf authenticate nicht innerhalb von 12 Sekunden")))
        assertEquals("ioBroker hat nicht geantwortet.", IoBrokerMessages.authError(emptyArray()))
        assertEquals("ioBroker nicht erreichbar", IoBrokerMessages.connectError(arrayOf("failed to connect to /192.168.178.54 (port 8084)")))
    }
}

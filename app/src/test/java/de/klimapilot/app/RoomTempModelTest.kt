package de.klimapilot.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomTempModelTest {
    private val json = """
        {"using":"model","samples":12,"offset":3.4,"scenario":"Heizen, Pause lang",
         "scenarios":["Aus","Heizen, Pause lang"],"coverage":{"Heizen, Pause lang":4},
         "errorModel":0.31,"errorMean":0.62,"minForModel":8,
         "last":{"id":"s1","at":"2026-11-24T06:44:00.000Z","thermo":18.2,"raw":21.5},
         "input":{"id":"x","ok":true,"message":"Messwert gespeichert."}}
    """.trimIndent()

    @Test
    fun parsesAndUsesFreshOffsetOnly() {
        val now = 1_800_000_000_000L
        val model = RoomTempModel.parse(JSONObject(json), now)
        assertEquals(12, model.samples)
        assertEquals(4, model.coverage["Heizen, Pause lang"])
        assertEquals(18.2, model.last!!.thermo, 1e-9)
        assertEquals(3.4, model.currentOffset(now + 60_000)!!, 1e-9)
        // Stale (script stopped or unit unreachable): fixed correction applies instead.
        assertNull(model.currentOffset(now + RoomTempModel.STALE_MS + 1))
    }

    @Test
    fun learnedTemperatureComesFromTheScriptNotFromLiveSensorMinusOlderOffset() {
        val now = 1_800_000_000_000L
        val old = RoomTempModel.parse(JSONObject(json), now)
        assertEquals(17.8, old.learnedTemp(21.2, now)!!, 1e-9)
        val model = RoomTempModel.parse(JSONObject(json).put("learned", 18.9), now)
        assertEquals(18.9, model.learnedTemp(21.2, now)!!, 1e-9)
        assertNull(model.learnedTemp(21.2, now + RoomTempModel.STALE_MS + 1))
        val stat = RoomAccuracy.parse(JSONObject("""{"d7":{"n":110,"mae":0.4,"bias":0.1,"max":1.8,"over1":4}}"""))!!.d7!!
        assertEquals(1.8, stat.max!!, 1e-9)
        assertEquals(4, stat.over1)
    }

    @Test
    fun nullOffsetAndTooFewReadingsGiveNoLearnedValue() {
        val now = 1_800_000_000_000L
        assertNull(RoomTempModel.parse(JSONObject("""{"using":"mean","samples":4,"offset":null}"""), now).currentOffset(now))
        assertNull(RoomTempModel.parse(JSONObject("""{"using":"none","samples":1,"offset":2.0}"""), now).currentOffset(now))
    }

    @Test
    fun thermometerDigitsGetTheCommaBeforeTheLastDigit() {
        assertEquals(17.5, thermometerValue("175")!!, 1e-9)
        assertEquals(17.0, thermometerValue("17")!!, 1e-9)
        assertNull(thermometerValue("1"))
        assertNull(thermometerValue("450"))
    }

    @Test
    fun humidityOnlyWhenFreshlyReported() {
        val at = "2026-12-06T18:00:00.000Z"
        val atMs = java.time.Instant.parse(at).toEpochMilli()
        val o = JSONObject(json).put("sensor", JSONObject()
            .put("id", "shelly.0.x.Temperature0.Celsius").put("temp", 18.4).put("at", at)
            .put("battery", 90).put("threshold", 0.5).put("humidity", 47.6).put("humidityAt", at))
        val sensor = RoomTempModel.parse(o, atMs).sensor!!
        assertEquals(47.6, sensor.currentHumidity(atMs + 60_000L)!!, 0.001)
        assertNull("nach gut 2 h nicht mehr", sensor.currentHumidity(atMs + 136 * 60_000L))
        assertEquals("48 %", RoomSensorReading.fmtHumidity(47.6))

        val without = JSONObject(json).put("sensor", JSONObject()
            .put("id", "shelly.0.x.Temperature0.Celsius").put("temp", 18.4).put("at", at)
            .put("humidity", JSONObject.NULL).put("humidityAt", JSONObject.NULL))
        assertNull(RoomTempModel.parse(without, atMs).sensor!!.currentHumidity(atMs))
    }

    @Test
    fun parsesExtrasForDescription() {
        val o = JSONObject(json).put("extras", org.json.JSONArray().put("fanRest"))
        val model = RoomTempModel.parse(o, 0L)
        assertEquals(listOf("fanRest"), model.extras)
        assert(model.describe().contains("Lüfter in der Pause"))
    }

    @Test
    fun seasonPrefixAndTotalsForDeletion() {
        val o = JSONObject(json).put("season", "cool").put("handSamples", 0).put("sensorSamples", 12)
            .put("handSamplesTotal", 30).put("sensorSamplesTotal", 400)
        val model = RoomTempModel.parse(o, 0L)
        assertEquals("cool", model.season)
        assertEquals(30, model.handSamplesTotal)
        assertEquals(400, model.sensorSamplesTotal)
        assert(model.describe().startsWith("Kühlen: gelernt aus 12 Messwerten"))
        // Ältere Skripte ohne Jahreszeit: kein Präfix, Gesamtzahlen = bisherige Zahlen.
        val old = RoomTempModel.parse(JSONObject(json).put("handSamples", 5), 0L)
        assertEquals("", old.season)
        assertEquals(5, old.handSamplesTotal)
        assert(old.describe().startsWith("gelernt aus"))
    }
}

package de.klimapilot.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Learned room temperature. The ioBroker script stores every thermometer value entered in the app
 * together with the state of the unit (mode, compressor and how long it has been running or resting,
 * sensor trend, fan, outdoor temperature) and learns per unit how far the sensor is off
 * (`roomTemp.model`). The app takes that from the live sensor value; without a learned value
 * (too few readings, ioBroker unreachable or stale) the fixed correction of the device applies.
 */
internal data class RoomTempLastSample(val id: String, val atMillis: Long, val thermo: Double, val raw: Double)
internal data class RoomTempInputResult(val id: String, val ok: Boolean, val message: String)

/** Treffsicherheit des Gelernten gegen frische Shelly-Werte (seit 0.5.116). mae = mittlerer Fehler, bias > 0 = zu warm. */
internal data class RoomAccuracyStat(val n: Int, val mae: Double, val bias: Double, val max: Double? = null, val over1: Int = 0)
internal data class RoomAccuracyDay(val day: String, val stat: RoomAccuracyStat)
/** Fehler einer Gruppe über 7 Tage (Lage oder Tageszeit, seit 0.5.126). */
internal data class RoomAccuracyGroup(val name: String, val stat: RoomAccuracyStat)
internal data class RoomAccuracy(
    val d1: RoomAccuracyStat?,
    val d7: RoomAccuracyStat?,
    val days: List<RoomAccuracyDay>,
    val scenarios: List<RoomAccuracyGroup> = emptyList(),
    val dayparts: List<RoomAccuracyGroup> = emptyList(),
) {
    companion object {
        private fun stat(o: JSONObject?) = o?.takeIf { it.has("n") }?.let { RoomAccuracyStat(it.optInt("n"), it.optDouble("mae", 0.0), it.optDouble("bias", 0.0), it.optDouble("max").takeIf { m -> !m.isNaN() }, it.optInt("over1", 0)) }
        private fun groups(list: org.json.JSONArray?) = (0 until (list?.length() ?: 0)).mapNotNull { i ->
            list?.optJSONObject(i)?.let { g -> stat(g)?.let { RoomAccuracyGroup(g.optString("name"), it) } }
        }
        fun parse(o: JSONObject?): RoomAccuracy? = o?.let { a ->
            val list = a.optJSONArray("days")
            val days = (0 until (list?.length() ?: 0)).mapNotNull { i -> list?.optJSONObject(i)?.let { d -> stat(d)?.let { RoomAccuracyDay(d.optString("day"), it) } } }
            RoomAccuracy(stat(a.optJSONObject("d1")), stat(a.optJSONObject("d7")), days, groups(a.optJSONArray("scenarios")), groups(a.optJSONArray("dayparts")))
        }
    }
}

/** Ein Shelly-Temperaturdatenpunkt zur Auswahl. */
internal data class RoomSensorOption(val id: String, val name: String, val temp: Double?)

/** Raumthermometer (Shelly) einer Anlage, wie es das Skript zuletzt gelesen hat (seit 0.5.108). */
internal data class RoomSensorReading(
    val id: String,
    val temp: Double,
    val atMillis: Long,
    val battery: Int?,
    val threshold: Double?,
    /** Relative Luftfeuchtigkeit in %, wenn der Shelly sie liefert (seit 0.5.120). */
    val humidity: Double? = null,
    val humidityAtMillis: Long = 0L,
) {
    /** Zuletzt innerhalb von 2 h 15 min gemeldet – der Shelly meldet spätestens alle 2 h. */
    fun fresh(now: Long = System.currentTimeMillis()) = now - atMillis <= FRESH_MS
    val batteryLow get() = battery != null && battery < 20

    /** Luftfeuchtigkeit nur, wenn sie selbst frisch gemeldet ist – sonst nichts anzeigen. */
    fun currentHumidity(now: Long = System.currentTimeMillis()): Double? =
        humidity?.takeIf { humidityAtMillis > 0 && now - humidityAtMillis <= FRESH_MS && it in 0.0..100.0 }

    companion object {
        const val FRESH_MS = 135 * 60_000L

        fun fmtHumidity(value: Double): String = "${kotlin.math.round(value).toInt()} %"
    }
}

internal data class RoomTempModel(
    val using: String,
    val samples: Int,
    val offset: Double?,
    val scenario: String,
    val scenarios: List<String>,
    val coverage: Map<String, Int>,
    val errorModel: Double?,
    val errorMean: Double?,
    val minForModel: Int,
    val last: RoomTempLastSample?,
    val input: RoomTempInputResult?,
    val updatedAtMillis: Long,
    val sensor: RoomSensorReading? = null,
    val handSamples: Int = 0,
    val sensorSamples: Int = 0,
    val accuracy: RoomAccuracy? = null,
    /** Zusatzmerkmale, die das Skript nach der Kreuzprüfung verwendet (seit 0.5.120). */
    val extras: List<String> = emptyList(),
    /**
     * Lernmodell, in dem die Anlage gerade ist: "heat" oder "cool" (seit 0.5.123, vorher immer ein gemeinsames
     * Modell → ""). Lernstand, Lagen und [handSamples]/[sensorSamples] gelten nur für dieses Modell.
     */
    val season: String = "",
    /** Alle eingetragenen bzw. Raumthermometer-Werte der Anlage, über Heizen und Kühlen. */
    val handSamplesTotal: Int = 0,
    val sensorSamplesTotal: Int = 0,
    /** Gelernte Raumtemperatur, vom Skript fertig gerechnet und geglättet (seit 0.5.137). */
    val learned: Double? = null,
) {
    private val seasonPrefix: String get() = when (season) { "heat" -> "Heizen: "; "cool" -> "Kühlen: "; else -> "" }

    /** Shelly-Wert, wenn das Skript aktuell ist und der Shelly sich zuletzt gemeldet hat. */
    fun currentSensor(now: Long = System.currentTimeMillis()): RoomSensorReading? =
        sensor?.takeIf { now - updatedAtMillis <= STALE_MS && it.fresh(now) }

    /** Learned offset if it is current (the script publishes every 1–5 minutes). */
    fun currentOffset(now: Long = System.currentTimeMillis()): Double? =
        offset?.takeIf { using != "none" && now - updatedAtMillis <= STALE_MS }

    /**
     * Learned room temperature. The script's own value, because sensor and offset belong to the same moment there;
     * live sensor minus published offset mixes two moments and was off by 1 °C and more. Older script: as before.
     */
    fun learnedTemp(raw: Double?, now: Long = System.currentTimeMillis()): Double? =
        currentOffset(now)?.let { offset -> learned ?: raw?.let { it - offset } }

    fun describe(): String = seasonPrefix + when (using) {
        "model" -> "gelernt aus $samples Messwerten" + (if (sensorSamples > 0) " ($handSamples eingetragen, $sensorSamples vom Raumthermometer)" else "") + " – trifft im Mittel ±${fmt(errorModel ?: 0.0)} °C" +
            (if (extras.isNotEmpty()) "; berücksichtigt zusätzlich: " + extras.joinToString(", ") { EXTRA_LABELS[it] ?: it } else "")
        "mean" -> "Mittelwert aus $samples Messwerten" + (errorMean?.let { " (±${fmt(it)} °C)" } ?: "") +
            if (samples < minForModel) " – ab $minForModel Werten lernt das Skript die Lagen" else " – die Lagen bringen noch keine Verbesserung"
        else -> "noch zu wenige Messwerte ($samples von 3) – es gilt die feste Korrektur"
    }

    companion object {
        const val STALE_MS = 12 * 60_000L

        val EXTRA_LABELS = mapOf(
            "fanRest" to "Lüfter in der Pause",
            "trendRun" to "Fühlertrend beim Heizen/Kühlen",
            "trendRest" to "Fühlertrend in der Pause",
            "outdoorOn" to "Außentemperatur im Betrieb",
        )

        fun parse(o: JSONObject, updatedAtMillis: Long): RoomTempModel {
            val coverage = o.optJSONObject("coverage")?.let { c -> c.keys().asSequence().associateWith { c.optInt(it, 0) } }.orEmpty()
            val scenarios = o.optJSONArray("scenarios")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val last = o.optJSONObject("last")?.let {
                RoomTempLastSample(it.optString("id"), parseIso(it.optString("at")), it.optDouble("thermo"), it.optDouble("raw"))
            }
            val input = o.optJSONObject("input")?.let { RoomTempInputResult(it.optString("id"), it.optBoolean("ok"), it.optString("message")) }
            val sensor = o.optJSONObject("sensor")?.let {
                val temp = it.optDouble("temp")
                if (temp.isNaN()) null else RoomSensorReading(
                    it.optString("id"), temp, parseIso(it.optString("at")),
                    it.optDouble("battery").takeIf { b -> !b.isNaN() && !it.isNull("battery") }?.toInt(),
                    it.optDouble("threshold").takeIf { t -> !t.isNaN() && !it.isNull("threshold") },
                    it.optDouble("humidity").takeIf { h -> !h.isNaN() && !it.isNull("humidity") },
                    if (it.isNull("humidityAt")) 0L else parseIso(it.optString("humidityAt")),
                )
            }
            return RoomTempModel(
                using = o.optString("using", "none"),
                samples = o.optInt("samples", 0),
                offset = o.optDouble("offset").takeIf { !it.isNaN() && !o.isNull("offset") },
                scenario = o.optString("scenario", ""),
                scenarios = scenarios,
                coverage = coverage,
                errorModel = o.optDouble("errorModel").takeIf { !it.isNaN() && !o.isNull("errorModel") },
                errorMean = o.optDouble("errorMean").takeIf { !it.isNaN() && !o.isNull("errorMean") },
                minForModel = o.optInt("minForModel", 8),
                last = last,
                input = input,
                updatedAtMillis = updatedAtMillis,
                sensor = sensor,
                handSamples = o.optInt("handSamples", o.optInt("samples", 0)),
                sensorSamples = o.optInt("sensorSamples", 0),
                accuracy = RoomAccuracy.parse(o.optJSONObject("accuracy")),
                extras = o.optJSONArray("extras")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
                season = o.optString("season", ""),
                handSamplesTotal = o.optInt("handSamplesTotal", o.optInt("handSamples", o.optInt("samples", 0))),
                sensorSamplesTotal = o.optInt("sensorSamplesTotal", o.optInt("sensorSamples", 0)),
                learned = o.optDouble("learned").takeIf { !it.isNaN() && !o.isNull("learned") },
            )
        }

        fun parseIso(text: String): Long = runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrDefault(0L)
        fun fmt(v: Double): String = String.format(Locale.GERMANY, "%.1f", v)
    }
}

internal class RoomTempIoBroker {
    private val main = Handler(Looper.getMainLooper())

    private fun <T> session(address: String, callback: (T?, String?) -> Unit, block: (IoBrokerLease, (T?, String?) -> Unit) -> Unit) =
        IoBrokerRetry.wrap(callback) { cb -> sessionOnce(address, cb, block) }

    private fun <T> sessionOnce(address: String, callback: (T?, String?) -> Unit, block: (IoBrokerLease, (T?, String?) -> Unit) -> Unit) {
        val url = address.trim().trimEnd('/')
        if (!url.startsWith("ws://") && !url.startsWith("wss://")) { callback(null, "Keine ioBroker-Adresse hinterlegt."); return }
        val socket = IoBrokerLease(url)
        val done = AtomicBoolean(false)
        val finish: (T?, String?) -> Unit = { data, error ->
            if (done.compareAndSet(false, true)) {
                runCatching { socket.off() }
                runCatching { socket.disconnect() }
                main.post { callback(data, error) }
            }
        }
        main.postDelayed({ finish(null, "ioBroker antwortet nicht.") }, 15_000)
        socket.on("connect") {
            socket.emit("authenticate", IoBrokerAck { args ->
                val authError = IoBrokerMessages.authError(args)
                if (authError != null) finish(null, authError)
                else block(socket, finish)
            })
        }
        socket.on("connect_error") { args -> finish(null, IoBrokerMessages.connectError(args)) }
        socket.connect()
    }

    /** Learned state per airconId. */
    fun load(address: String, callback: (Map<String, RoomTempModel>?, String?) -> Unit) =
        session<Map<String, RoomTempModel>>(address, callback) { socket, finish ->
            socket.emit("getState", MODEL_ID, IoBrokerAck { args ->
                val raw = (args.getOrNull(1) as? JSONObject)?.opt("val") as? String
                val root = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (root == null) { finish(emptyMap(), null); return@IoBrokerAck }
                val updated = RoomTempModel.parseIso(root.optString("updatedAt"))
                val units = root.optJSONObject("units")
                finish(units?.keys()?.asSequence()?.mapNotNull { id ->
                    units.optJSONObject(id)?.let { id to RoomTempModel.parse(it, updated) }
                }?.toMap().orEmpty(), null)
            })
        }

    /** All stored thermometer readings per airconId (raw JSON, for the backup on the phone). */
    fun loadSamples(address: String, callback: (JSONObject?, String?) -> Unit) = loadUnits(SAMPLES_ID, address, callback)

    /** Gespeicherte Raumthermometer-Paare je airconId (seit 0.5.123 ebenfalls auf dem Handy gesichert). */
    fun loadSensorSamples(address: String, callback: (JSONObject?, String?) -> Unit) = loadUnits(SENSOR_SAMPLES_ID, address, callback)

    private fun loadUnits(stateId: String, address: String, callback: (JSONObject?, String?) -> Unit) =
        session<JSONObject>(address, callback) { socket, finish ->
            socket.emit("getState", stateId, IoBrokerAck { args ->
                val raw = (args.getOrNull(1) as? JSONObject)?.opt("val") as? String
                finish(raw?.let { runCatching { JSONObject(it) }.getOrNull() }?.optJSONObject("units") ?: JSONObject(), null)
            })
        }

    /**
     * Liest mehrere JSON-Datenpunkte am Stück (seit 0.5.127, für „Lerndaten teilen“): Datenpunkt → Inhalt,
     * fehlende oder ungültige als JSON-null.
     */
    fun loadJsonStates(address: String, ids: List<String>, callback: (JSONObject?, String?) -> Unit) =
        session<JSONObject>(address, callback) { socket, finish ->
            val out = JSONObject()
            fun next(i: Int) {
                if (i >= ids.size) { finish(out, null); return }
                socket.emit("getState", ids[i], IoBrokerAck { args ->
                    val raw = (args.getOrNull(1) as? JSONObject)?.opt("val") as? String
                    out.put(ids[i], raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
                    next(i + 1)
                })
            }
            next(0)
        }

    /** Sends a thermometer reading (or the deletion of a reading) to the script. */
    fun send(address: String, input: JSONObject, callback: (Boolean?, String?) -> Unit) =
        session<Boolean>(address, callback) { socket, finish ->
            val definition = JSONObject().put("type", "state")
                .put("common", JSONObject().put("name", "KlimaPilot – Raumtemperatur: Thermometerwert aus der App (wird von KlimaPilot geschrieben)")
                    .put("type", "string").put("role", "json").put("read", true).put("write", true))
                .put("native", JSONObject())
            socket.emit("setObject", INPUT_ID, definition, IoBrokerAck { objectArgs ->
                if (objectArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) { finish(null, "Messwert konnte nicht gesendet werden."); return@IoBrokerAck }
                socket.emit("setState", INPUT_ID, JSONObject().put("val", input.toString()).put("ack", false), IoBrokerAck { stateArgs ->
                    if (stateArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) finish(null, "Messwert konnte nicht gesendet werden.")
                    else finish(true, null)
                })
            })
        }

    /** Starts the one-off operation-data check of the script (roomTemp.probe). */
    fun startProbe(address: String, callback: (Boolean?, String?) -> Unit) =
        session<Boolean>(address, callback) { socket, finish ->
            val definition = JSONObject().put("type", "state")
                .put("common", JSONObject().put("name", "KlimaPilot – Betriebsdaten einmal prüfen: beliebigen Wert setzen")
                    .put("type", "string").put("role", "text").put("read", true).put("write", true))
                .put("native", JSONObject())
            socket.emit("setObject", PROBE_ID, definition, IoBrokerAck { objectArgs ->
                if (objectArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) { finish(null, "Prüfung konnte nicht gestartet werden."); return@IoBrokerAck }
                socket.emit("setState", PROBE_ID, JSONObject().put("val", "start ${System.currentTimeMillis()}").put("ack", false), IoBrokerAck { stateArgs ->
                    if (stateArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) finish(null, "Prüfung konnte nicht gestartet werden.")
                    else finish(true, null)
                })
            })
        }

    /** Result of the operation-data check, or null while none exists. */
    fun loadProbeResult(address: String, callback: (JSONObject?, String?) -> Unit) =
        session<JSONObject>(address, callback) { socket, finish ->
            socket.emit("getState", PROBE_RESULT_ID, IoBrokerAck { args ->
                val raw = (args.getOrNull(1) as? JSONObject)?.opt("val") as? String
                finish(raw?.let { runCatching { JSONObject(it) }.getOrNull() }, null)
            })
        }

    /**
     * Raumthermometer zum Zuordnen: alle Shelly-Temperaturen (Datenpunkt, Gerätename, Wert) und die
     * gespeicherte Zuordnung airconId → Datenpunkt ("" bzw. fehlend = automatisch, "-" = keines).
     */
    fun loadSensors(address: String, callback: (Pair<List<RoomSensorOption>, Map<String, String>>?, String?) -> Unit) =
        session<Pair<List<RoomSensorOption>, Map<String, String>>>(address, callback) { socket, finish ->
            socket.emit("getStates", "shelly.*.Temperature0.Celsius", IoBrokerAck { statesArgs ->
                val states = statesArgs.getOrNull(1) as? JSONObject ?: JSONObject()
                socket.emit("getForeignObjects", "shelly.*", "device", IoBrokerAck { objectArgs ->
                    val objects = objectArgs.getOrNull(1) as? JSONObject ?: JSONObject()
                    val options = states.keys().asSequence().map { id ->
                        val device = id.split('.').take(3).joinToString(".")
                        val common = objects.optJSONObject(device)?.optJSONObject("common")
                        val name = common?.optJSONObject("name")?.let { it.optString("de").ifBlank { it.optString("en") } }
                            ?: common?.optString("name").orEmpty()
                        val temp = states.optJSONObject(id)?.optDouble("val")?.takeIf { !it.isNaN() }
                        RoomSensorOption(id, name.ifBlank { device.substringAfterLast('.') }, temp)
                    }.sortedBy { it.name.lowercase() }.toList()
                    socket.emit("getState", SENSORS_ID, IoBrokerAck { mapArgs ->
                        val raw = (mapArgs.getOrNull(1) as? JSONObject)?.opt("val") as? String
                        val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                        finish(options to json.keys().asSequence().associateWith { json.optString(it) }, null)
                    })
                })
            })
        }

    /** Speichert die Zuordnung; das Skript liest sie bei jeder 5-min-Abfrage. */
    fun saveSensors(address: String, map: Map<String, String>, callback: (Boolean?, String?) -> Unit) =
        session<Boolean>(address, callback) { socket, finish ->
            val definition = JSONObject().put("type", "state")
                .put("common", JSONObject().put("name", "KlimaPilot – Raumthermometer je Anlage (airconId → Datenpunkt; leer = automatisch nach Raumname)")
                    .put("type", "string").put("role", "json").put("read", true).put("write", true))
                .put("native", JSONObject())
            socket.emit("setObject", SENSORS_ID, definition, IoBrokerAck { objectArgs ->
                if (objectArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) { finish(null, "Zuordnung konnte nicht gespeichert werden."); return@IoBrokerAck }
                val json = JSONObject().apply { map.filterValues { it.isNotBlank() }.forEach { (k, v) -> put(k, v) } }
                socket.emit("setState", SENSORS_ID, JSONObject().put("val", json.toString()).put("ack", true), IoBrokerAck { stateArgs ->
                    if (stateArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) finish(null, "Zuordnung konnte nicht gespeichert werden.")
                    else finish(true, null)
                })
            })
        }

    companion object {
        const val SENSORS_ID = "0_userdata.0.KlimaPilot.roomTemp.sensors"
        const val PROBE_ID = "0_userdata.0.KlimaPilot.roomTemp.probe"
        const val PROBE_RESULT_ID = "0_userdata.0.KlimaPilot.roomTemp.probeResult"
        const val INPUT_ID = "0_userdata.0.KlimaPilot.roomTemp.input"
        const val SAMPLES_ID = "0_userdata.0.KlimaPilot.roomTemp.samples"
        const val SENSOR_SAMPLES_ID = "0_userdata.0.KlimaPilot.roomTemp.sensorSamples"
        const val MODEL_ID = "0_userdata.0.KlimaPilot.roomTemp.model"
        const val ACCURACY_ID = "0_userdata.0.KlimaPilot.roomTemp.accuracy"
    }
}

private val DialogText = Color(0xFF172334)
private val DialogMuted = Color(0xFF63748A)
private val DialogBlue = Color(0xFF1769AA)

/**
 * Dialog behind a tap on "Innen": sensor value, where the shown value comes from, entry of the
 * thermometer reading and which situations already have readings.
 */
@Composable
internal fun RoomTempDialog(
    raw: Double?,
    shown: Double?,
    model: RoomTempModel?,
    ioBrokerReachable: Boolean,
    checking: Boolean,
    status: String?,
    statusOk: Boolean?,
    onSubmit: (Double) -> Unit,
    onDeleteLast: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    /** Admin: alle eingetragenen Werte löschen (nur angeboten, wenn ein Raumthermometer mitlernt). */
    onDeleteAllHand: (() -> Unit)? = null,
    /** Admin: Lerndaten als Datei teilen (seit 0.5.127). */
    onShareData: (() -> Unit)? = null,
) {
    var confirmAll by remember { mutableStateOf(false) }
    // Asks ioBroker right away instead of waiting for the next minute's query.
    LaunchedEffect(Unit) { onOpen() }
    // Digits only (number pad without searching for the comma): "175" = 17,5 °C, "17" = 17 °C.
    var text by remember { mutableStateOf("") }
    val value = thermometerValue(text)
    KlimaPilotAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Raumtemperatur", color = DialogText) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Fühler der Anlage: ${raw?.let { RoomTempModel.fmt(it) + " °C" } ?: "—"}", color = DialogText)
                model?.sensor?.let { sensor ->
                    val minutes = ((System.currentTimeMillis() - sensor.atMillis) / 60_000L).coerceAtLeast(0)
                    val ago = if (minutes < 60) "vor $minutes min" else "vor ${minutes / 60} h ${minutes % 60} min"
                    Text(
                        "Raumthermometer: ${RoomTempModel.fmt(sensor.temp)} °C ($ago)" +
                            (sensor.currentHumidity()?.let { " · Luftfeuchtigkeit ${RoomSensorReading.fmtHumidity(it)}" } ?: "") +
                            (sensor.battery?.let { " · Batterie $it %" } ?: ""),
                        color = DialogText
                    )
                    if (!sensor.fresh()) Text("Das Raumthermometer hat sich länger als 2 Stunden nicht gemeldet – angezeigt wird der gelernte Wert.", color = Color(0xFFB3261E), fontSize = 13.sp)
                    if (sensor.batteryLow) Text("Batterie des Raumthermometers bald leer – bitte wechseln (Alkali-AA).", color = Color(0xFFB3261E), fontSize = 13.sp)
                    RoomAccuracySection(model?.accuracy)
                }
                Text("Angezeigt: ${shown?.let { RoomTempModel.fmt(it) + " °C" } ?: "—"}", color = DialogText, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        !ioBrokerReachable && checking -> "Verbindung zu ioBroker wird geprüft …"
                        !ioBrokerReachable -> "ioBroker nicht erreichbar – es gilt die feste Korrektur."
                        model == null -> "Noch keine Messwerte – es gilt die feste Korrektur."
                        model.using != "none" && model.currentOffset() == null -> "Keine aktuellen Daten vom Skript – es gilt die feste Korrektur."
                        else -> model.describe().replaceFirstChar { it.uppercase() } + "."
                    },
                    color = DialogMuted, fontSize = 13.sp
                )
                // After saving, the keyboard goes away so the result and the counts are visible.
                val keyboard = LocalSoftwareKeyboardController.current
                val focusManager = LocalFocusManager.current
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it.filter { c -> c.isDigit() }.take(3) },
                        label = { Text("Thermometer (°C)") },
                        placeholder = { Text("z. B. 175 = 17,5") },
                        supportingText = { Text("Nur Ziffern – das Komma setzt die App", fontSize = 11.sp) },
                        singleLine = true,
                        visualTransformation = ThermometerComma,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = DialogBlue, focusedLabelColor = DialogBlue, cursorColor = DialogBlue),
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { value?.let { onSubmit(it); text = ""; keyboard?.hide(); focusManager.clearFocus() } }, enabled = value != null && raw != null && ioBrokerReachable) {
                        Text("Speichern", color = if (value != null && raw != null && ioBrokerReachable) DialogBlue else DialogMuted)
                    }
                }
                status?.let {
                    Text(
                        it,
                        color = when (statusOk) { true -> Color(0xFF16845B); false -> Color(0xFFB3261E); null -> DialogMuted },
                        fontSize = 14.sp,
                        fontWeight = if (statusOk != null) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
                if (model != null && model.scenarios.isNotEmpty()) {
                    Text("Messwerte je Lage – möglichst alle füllen:", color = DialogText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    val names = (model.scenarios + model.coverage.keys).distinct()
                    names.forEach { name ->
                        val current = name == model.scenario
                        Row(Modifier.fillMaxWidth()) {
                            // Markierung in eigener Spalte, damit umbrechende Namen bündig bleiben (seit 0.5.124).
                            Text(if (current) "▶" else "", color = DialogBlue, fontSize = 13.sp, modifier = Modifier.width(18.dp))
                            Text(name, color = if (current) DialogBlue else DialogText, fontSize = 13.sp,
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
                            Text("${model.coverage[name] ?: 0}", color = if (current) DialogBlue else DialogMuted, fontSize = 13.sp)
                        }
                    }
                }
                model?.last?.let { last ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val time = java.text.SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(java.util.Date(last.atMillis))
                        Text("Zuletzt: ${RoomTempModel.fmt(last.thermo)} °C ($time)", color = DialogMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onDeleteLast(last.id) }, enabled = ioBrokerReachable) { Text("Löschen", color = DialogMuted, fontSize = 12.sp) }
                    }
                }
                if (onShareData != null) {
                    TextButton(onClick = onShareData, enabled = ioBrokerReachable) { Text("Lerndaten teilen", color = DialogBlue, fontSize = 12.sp) }
                }
                if (onDeleteAllHand != null && model != null && model.handSamplesTotal > 0 && model.sensorSamplesTotal > 0) {
                    TextButton(onClick = { confirmAll = true }, enabled = ioBrokerReachable) {
                        Text("Alle ${model.handSamplesTotal} eingetragenen Werte löschen", color = DialogMuted, fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen", color = DialogBlue) } }
    )
    if (confirmAll && onDeleteAllHand != null) KlimaPilotAlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Eingetragene Werte löschen?", color = DialogText) },
        text = {
            Text(
                "Alle ${model?.handSamplesTotal ?: 0} von Hand eingetragenen Messwerte dieser Klimaanlage werden gelöscht – in ioBroker und in den Sicherungen auf den Handys. " +
                    "Danach lernt KlimaPilot nur noch aus dem Raumthermometer. Die Werte vom Raumthermometer bleiben erhalten.",
                color = DialogText
            )
        },
        confirmButton = { TextButton(onClick = { confirmAll = false; onDeleteAllHand() }) { Text("Löschen", color = Color(0xFFB3261E)) } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Abbrechen", color = DialogBlue) } }
    )
}

/** What the main page needs for the learned room temperature. */
internal class RoomTempUi(
    val models: Map<String, RoomTempModel>,
    val reachable: Boolean,
    /** The immediate query after opening the dialog is still running. */
    val checking: Boolean,
    /** Asks ioBroker right away (on opening the dialog). */
    val refresh: () -> Unit,
    val status: String?,
    /** null = waiting, true = confirmed by the script, false = failed. */
    val statusOk: Boolean?,
    val clearStatus: () -> Unit,
    val submit: (airconId: String, thermometer: Double, raw: Double) -> Unit,
    val delete: (airconId: String, sampleId: String) -> Unit,
    /** Alle Handwerte einer Anlage löschen; null = nicht erlaubt (kein Admin). */
    val deleteAllHand: ((airconId: String) -> Unit)? = null,
    /** Admin hat „Gelernten Wert zum Vergleich zeigen“ eingeschaltet. */
    val compare: Boolean = false,
    /** Antippen von „Innen“ öffnet den Raumtemperatur-Dialog mit den gelernten Werten – nur Admin (seit 0.5.138). */
    val dialogAllowed: Boolean = false,
    /** Admin: alle Lerndaten als JSON-Datei teilen (seit 0.5.127); null = nicht angeboten. */
    val shareData: (() -> Unit)? = null,
)

/**
 * „Lerndaten teilen“ (seit 0.5.127, Nutzerwunsch 13.12.2026): eingetragene Werte, Raumthermometer-Paare,
 * Treffsicherheit und Lernstand aus ioBroker in eine JSON-Datei schreiben und über das Android-Teilen-Menü
 * weitergeben – zum Auswerten von Verbesserungen am Lernen. Eigener FileProvider ([ExportFileProvider]),
 * der FileProvider des Updaters bleibt unberührt.
 */
internal object RoomTempExport {
    private val IDS = listOf(RoomTempIoBroker.SAMPLES_ID, RoomTempIoBroker.SENSOR_SAMPLES_ID, RoomTempIoBroker.ACCURACY_ID, RoomTempIoBroker.MODEL_ID)

    fun share(context: Context, address: String, onResult: (ok: Boolean, message: String) -> Unit) {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        RoomTempIoBroker().loadJsonStates(address, IDS) { states, error ->
            main.post {
                if (states == null) { onResult(false, error ?: "Lerndaten konnten nicht geladen werden."); return@post }
                val result = runCatching {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.GERMANY).format(java.util.Date())
                    val dir = java.io.File(app.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                    val file = java.io.File(dir, "KlimaPilot-Lerndaten-$stamp.json")
                    val doc = JSONObject().put("exportedAt", java.time.OffsetDateTime.now().toString())
                        .put("appVersion", runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "")
                        .put("states", states)
                    file.writeText(doc.toString())
                    val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".exportprovider", file)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        putExtra(android.content.Intent.EXTRA_SUBJECT, file.name)
                        clipData = android.content.ClipData.newRawUri(file.name, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(android.content.Intent.createChooser(send, "Lerndaten teilen").apply {
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (context !is android.app.Activity) addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    "${file.length() / 1024} KB"
                }
                result.onSuccess { onResult(true, "✓ Lerndaten bereit zum Teilen ($it).") }
                    .onFailure { onResult(false, "✗ Teilen fehlgeschlagen: ${it.message}") }
            }
        }
    }
}

/** Eigener FileProvider nur für „Lerndaten teilen“ (Pfade in `res/xml/export_paths.xml`). */
class ExportFileProvider : androidx.core.content.FileProvider()

/** "175" → 17.5, "17" → 17.0; anything outside 5–40 °C → null. */
internal fun thermometerValue(digits: String): Double? {
    if (digits.length !in 2..3 || !digits.all { it.isDigit() }) return null
    val value = if (digits.length == 3) digits.toInt() / 10.0 else digits.toDouble()
    return value.takeIf { it in 5.0..40.0 }
}

/** Shows the comma before the last of three digits: 175 → 17,5. */
private val ThermometerComma = androidx.compose.ui.text.input.VisualTransformation { text ->
    val raw = text.text
    val shown = if (raw.length == 3) raw.substring(0, 2) + "," + raw.substring(2) else raw
    androidx.compose.ui.text.input.TransformedText(
        androidx.compose.ui.text.AnnotatedString(shown),
        object : androidx.compose.ui.text.input.OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (raw.length == 3 && offset >= 3) offset + 1 else offset
            override fun transformedToOriginal(offset: Int) = if (raw.length == 3 && offset >= 3) (offset - 1).coerceAtMost(raw.length) else offset.coerceAtMost(raw.length)
        }
    )
}

/** Readable lines of a probe result (one block per unit). */
internal fun probeResultText(result: JSONObject): String {
    val units = result.optJSONObject("units") ?: return "Kein Ergebnis."
    fun num(o: JSONObject, key: String, unit: String) =
        if (o.has(key) && !o.isNull(key)) String.format(Locale.GERMANY, "%.1f %s", o.optDouble(key), unit) else "—"
    return units.keys().asSequence().joinToString("\n\n") { name ->
        val u = units.optJSONObject(name) ?: JSONObject()
        buildString {
            append(name).append(": ")
            append(if (u.optBoolean("ok")) "Antwort erhalten" else "keine Antwort (${u.optString("error")})")
            append("\nVerdichter: ").append(num(u, "compressorHz", "Hz")).append(" · Strom: ").append(num(u, "currentA", "A"))
            append("\nWärmetauscher: ").append(num(u, "coilC", "°C")).append(" / ").append(num(u, "coilGasC", "°C"))
            append("\nSollwert intern: ").append(num(u, "setpointC", "°C"))
            append("\nVerdichter laut Status: ").append(if (u.optBoolean("compressorRunning")) "läuft" else "steht")
            append("\nAnlage vorher/nachher: ").append(if (u.optBoolean("powerBefore")) "an" else "aus").append(" / ")
                .append(if (!u.has("powerAfter")) "?" else if (u.optBoolean("powerAfter")) "an" else "aus")
            if (u.optBoolean("switchedOff")) append("\n⚠ Hat sich ausgeschaltet – wieder eingeschaltet.")
            u.optJSONArray("raw")?.let { append("\nRohdaten: ").append((0 until it.length()).joinToString(" | ") { i -> it.optString(i) }) }
        }
    }
}

/**
 * Copy of the thermometer readings on the phone, so the work of entering them is not lost if the
 * ioBroker data goes missing (reinstall, broken state database). Refreshed at most every 6 hours;
 * if ioBroker has no readings at all for a unit while the copy has some, they are sent back
 * (the script only accepts this while its list for that unit is empty, so nothing is overwritten).
 * Readings deleted in the app are removed from the copy too. Since 0.5.123 the Shelly pairs
 * (roomTemp.sensorSamples) get their own copy the same way (script input `restoreSensor`).
 */
internal object RoomTempBackup {
    private const val FILE = "roomtemp_samples_backup.json"
    private const val SENSOR_FILE = "roomtemp_sensor_backup.json"
    private const val PREF_LAST = "roomtemp_backup_at"
    private const val INTERVAL_MS = 6 * 3600 * 1000L
    /** Below this a missing list is more likely deliberate than lost. */
    private const val MIN_TO_RESTORE = 3

    private fun file(context: Context, name: String = FILE) = java.io.File(context.applicationContext.filesDir, name)

    private fun read(context: Context, name: String = FILE): JSONObject =
        runCatching { JSONObject(file(context, name).readText()) }.getOrDefault(JSONObject())

    @Synchronized
    private fun write(context: Context, units: JSONObject, name: String = FILE) {
        runCatching { file(context, name).writeText(units.toString()) }
    }

    fun count(context: Context, name: String = FILE): Int = read(context, name).let { u -> u.keys().asSequence().sumOf { u.optJSONArray(it)?.length() ?: 0 } }

    /** Raumthermometer-Paare in der Kopie (für Tests). */
    fun sensorCount(context: Context): Int = count(context, SENSOR_FILE)

    /**
     * Übernimmt jede Anlage, für die ioBroker Werte hat, in die Kopie und gibt die Anlagen zurück, für die
     * ioBroker nichts mehr hat, die Kopie aber mindestens [MIN_TO_RESTORE] Werte (airconId → Werte).
     */
    internal fun merge(context: Context, remote: JSONObject, name: String): Map<String, org.json.JSONArray> {
        val backup = read(context, name)
        remote.keys().asSequence().toList().forEach { id ->
            val list = remote.optJSONArray(id)
            if (list != null && list.length() > 0) backup.put(id, list)
        }
        write(context, backup, name)
        return backup.keys().asSequence().toList().mapNotNull { id ->
            val saved = backup.optJSONArray(id) ?: return@mapNotNull null
            val there = remote.optJSONArray(id)?.length() ?: 0
            if (there == 0 && saved.length() >= MIN_TO_RESTORE) id to saved else null
        }.toMap()
    }

    fun maybeRun(context: Context, address: String, io: RoomTempIoBroker = RoomTempIoBroker()) {
        val prefs = context.getSharedPreferences("klimapilot_settings", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(PREF_LAST, 0L) < INTERVAL_MS) return
        io.loadSamples(address) { remote, _ ->
            if (remote == null) return@loadSamples
            prefs.edit().putLong(PREF_LAST, now).apply()
            // Send back what ioBroker lost entirely.
            merge(context, remote, FILE).forEach { (id, saved) ->
                val input = JSONObject().put("id", "restore-$now").put("airconId", id).put("restore", saved)
                io.send(address, input) { ok, _ ->
                    EventJournal.log("Sicherung", "", if (ok == true) "${saved.length()} Messwerte an ioBroker zurückgeschickt ($id)" else "Zurückschicken der Messwerte fehlgeschlagen ($id)")
                }
            }
            // Raumthermometer-Paare ebenso (seit 0.5.123).
            io.loadSensorSamples(address) { sensors, _ ->
                if (sensors == null) return@loadSensorSamples
                merge(context, sensors, SENSOR_FILE).forEach { (id, saved) ->
                    val input = JSONObject().put("id", "restore-sensor-$now").put("airconId", id).put("restoreSensor", saved)
                    io.send(address, input) { ok, _ ->
                        EventJournal.log("Sicherung", "", if (ok == true) "${saved.length()} Raumthermometer-Werte an ioBroker zurückgeschickt ($id)" else "Zurückschicken der Raumthermometer-Werte fehlgeschlagen ($id)")
                    }
                }
            }
        }
    }

    /** All hand readings of a unit deleted: the copy forgets them too. */
    fun forgetAll(context: Context, airconId: String) {
        val backup = read(context)
        backup.remove(airconId)
        write(context, backup)
    }

    /** A reading deleted in the app must not come back from the copy. */
    fun forget(context: Context, airconId: String, sampleId: String) {
        val backup = read(context)
        val list = backup.optJSONArray(airconId) ?: return
        val kept = org.json.JSONArray()
        for (i in 0 until list.length()) list.optJSONObject(i)?.takeIf { it.optString("id") != sampleId }?.let { kept.put(it) }
        backup.put(airconId, kept)
        write(context, backup)
    }
}


/**
 * „Treffsicherheit“ im Raumtemperatur-Dialog (seit 0.5.116, zugeklappt): Wie weit hätte das Gelernte ohne
 * Shelly danebengelegen? Verglichen wird nur mit frischen Shelly-Meldungen (≤ 10 min alt), jeweils mit dem
 * Lernstand vor dieser Meldung.
 */
@Composable
private fun RoomAccuracySection(accuracy: RoomAccuracy?) {
    var open by remember { mutableStateOf(false) }
    val fmt = { v: Double -> String.format(Locale.GERMANY, "%.1f", v) }
    val line = { s: RoomAccuracyStat -> "±${fmt(s.mae)} °C (${s.n} Vergleiche" + when {
        s.bias >= 0.15 -> ", eher ${fmt(s.bias)} °C zu warm)"
        s.bias <= -0.15 -> ", eher ${fmt(-s.bias)} °C zu kalt)"
        else -> ")"
    } }
    Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
        Text("Treffsicherheit des gelernten Werts", color = DialogText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(if (open) "⌃" else "⌄", color = DialogMuted, fontSize = 18.sp)
    }
    if (!open) return
    if (accuracy == null || accuracy.d7 == null) {
        Text("Noch keine Vergleiche. Gezählt wird jede frische Meldung des Raumthermometers – die ersten erscheinen nach der nächsten Meldung.", color = DialogMuted, fontSize = 12.sp)
        return
    }
    Text("So weit hätte der gelernte Wert danebengelegen, verglichen mit frischen Werten des Raumthermometers:", color = DialogMuted, fontSize = 12.sp)
    accuracy.d1?.let { Text("Letzte 24 h: ${line(it)}", color = DialogText, fontSize = 13.sp) }
    Text("Letzte 7 Tage: ${line(accuracy.d7)}", color = DialogText, fontSize = 13.sp)
    accuracy.d7.max?.let {
        Text("Größte Abweichung ${fmt(it)} °C, 1 °C oder mehr: ${accuracy.d7.over1} von ${accuracy.d7.n}", color = DialogText, fontSize = 13.sp)
    }
    if (accuracy.days.size > 1) accuracy.days.reversed().forEach { d ->
        val label = d.day.split("-").let { if (it.size == 3) "${it[2]}.${it[1]}." else d.day }
        Text("$label  ±${fmt(d.stat.mae)} °C (${d.stat.n})", color = DialogMuted, fontSize = 12.sp)
    }
    // Seit 0.5.126: Häuft sich der Fehler in einer Lage oder Tageszeit? (7 Tage, größter Fehler zuerst)
    if (accuracy.scenarios.size > 1) {
        Text("Je Lage (7 Tage):", color = DialogText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        accuracy.scenarios.forEach { g -> Text("${g.name}: ${line(g.stat)}", color = DialogMuted, fontSize = 12.sp) }
    }
    if (accuracy.dayparts.size > 1) {
        Text("Je Tageszeit (7 Tage):", color = DialogText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        accuracy.dayparts.forEach { g -> Text("${g.name}: ${line(g.stat)}", color = DialogMuted, fontSize = 12.sp) }
    }
}

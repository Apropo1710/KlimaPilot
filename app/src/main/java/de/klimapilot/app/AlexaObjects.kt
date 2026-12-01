package de.klimapilot.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Alexa über den ioBroker-iot-Adapter (seit 0.5.98).
 *
 * KlimaPilot legt unter [ROOT] die Objekte an, die der iot-Adapter als Geräte für Alexa erkennt, und löscht
 * sie wieder, wenn eine Anlage oder ein Profil wegfällt:
 * - je Anlage ein Kanal `alexa.<airconId>` (Klimagerät „Klima <Raum>“) mit `power`, `setpoint`, `mode`,
 * - je Anlage und Lüfterstufe eine Szene `alexa.scenes.<airconId>_fan<0–4>` („<Raum> Lüfter Leise“),
 * - je Profil eine Szene `alexa.scenes.<airconId>_p_<Profil>` („<Raum> <Profilname>“).
 * Die Liste steht in [CONFIG_ID]. Ausgeführt werden die Befehle vom ioBroker-Skript (Abschnitt 6), das auch
 * den Zustand zurückmeldet und Objekte löscht, die nicht mehr in der Liste stehen.
 * Ein Objekt wird nur neu geschrieben, wenn es fehlt oder sich sein Name geändert hat – ein im iot-Adapter
 * von Hand geänderter Alexa-Name bleibt sonst erhalten.
 */
internal object AlexaObjects {
    const val ROOT = "0_userdata.0.KlimaPilot.alexa"
    const val SCENES = "$ROOT.scenes"
    const val CONFIG_ID = "$ROOT.config"

    /** Lüfterstufen wie in der ioBroker-Schnittstelle (0 Auto, 1 Leise, 2 Niedrig, 3 Mittel, 4 Hoch). */
    val FAN_NAMES = listOf("Auto", "Leise", "Niedrig", "Mittel", "Hoch")

    /** Modus-Werte für den iot-Adapter (Namen erkennt er als AUTO/COOL/HEAT); dieselben Zahlen im Skript. */
    val MODE_STATES = linkedMapOf(0 to "AUTO", 3 to "COOL", 4 to "DRY", 6 to "FAN_ONLY", 7 to "HEAT")

    enum class Kind { FOLDER, CHANNEL, POWER, SETPOINT, MODE, SCENE }

    data class Item(val id: String, val kind: Kind, val name: String, val profile: ClimateProfile? = null)

    /** Profilkennung als Teil eines Datenpunktnamens – dieselbe Regel wie `alexaKey` im Skript. */
    fun key(profileId: String): String = profileId.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun units(devices: List<UserDevice>) = devices
        .filter { !it.demoMode && it.wfRacAirconId.isNotBlank() && it.wfRacHost.isNotBlank() }
        .distinctBy { it.wfRacAirconId }
        .sortedBy { it.wfRacAirconId }

    private fun roomOf(device: UserDevice) = device.room.trim().ifBlank { device.name.trim() }

    /** Alle Objekte, die es geben soll. */
    fun desired(devices: List<UserDevice>, profiles: List<ClimateProfile>): List<Item> {
        val list = units(devices)
        if (list.isEmpty()) return emptyList()
        val items = mutableListOf(Item(ROOT, Kind.FOLDER, "KlimaPilot – Alexa"), Item(SCENES, Kind.FOLDER, "KlimaPilot – Alexa-Szenen"))
        for (device in list) {
            val room = roomOf(device)
            val base = "$ROOT.${device.wfRacAirconId}"
            items += Item(base, Kind.CHANNEL, "Klima $room")
            items += Item("$base.power", Kind.POWER, "Klima $room Ein/Aus")
            items += Item("$base.setpoint", Kind.SETPOINT, "Klima $room Solltemperatur")
            items += Item("$base.mode", Kind.MODE, "Klima $room Modus")
            FAN_NAMES.forEachIndexed { level, label ->
                items += Item("$SCENES.${device.wfRacAirconId}_fan$level", Kind.SCENE, "$room Lüfter $label")
            }
            profiles.filter { it.deviceId == device.id }.sortedBy { it.name.lowercase() }.forEach { profile ->
                items += Item("$SCENES.${device.wfRacAirconId}_p_${key(profile.id)}", Kind.SCENE, "$room ${profile.name.trim()}", profile)
            }
        }
        return items.distinctBy { it.id }
    }

    fun objectJson(item: Item): JSONObject {
        val common = JSONObject().put("name", item.name)
        val smart = { type: String -> JSONObject().put("de", item.name).put("smartType", type) }
        val type = when (item.kind) {
            Kind.FOLDER -> "folder"
            Kind.CHANNEL -> { common.put("smartName", smart("airCondition")); "channel" }
            Kind.POWER -> { common.put("type", "boolean").put("role", "switch.power").put("read", true).put("write", true); "state" }
            Kind.SETPOINT -> {
                common.put("type", "number").put("role", "level.temperature").put("unit", "°C")
                    .put("min", 16).put("max", 30).put("step", 0.5).put("read", true).put("write", true); "state"
            }
            Kind.MODE -> {
                val states = JSONObject().apply { MODE_STATES.forEach { (k, v) -> put(k.toString(), v) } }
                common.put("type", "number").put("role", "level.mode.airconditioner").put("states", states).put("read", true).put("write", true); "state"
            }
            Kind.SCENE -> {
                common.put("type", "boolean").put("role", "button").put("read", false).put("write", true).put("smartName", smart("button")); "state"
            }
        }
        return JSONObject().put("type", type).put("common", common)
            .put("native", JSONObject().put("klimapilot", item.name))
    }

    /** Inhalt von [CONFIG_ID]: alle Objekte mit Namen, bei Profilszenen auch die Profilwerte fürs Skript. */
    fun configJson(wanted: List<Item>): JSONObject = JSONObject().put("items", JSONArray().apply {
        wanted.forEach { item ->
            val o = JSONObject().put("id", item.id).put("kind", item.kind.name.lowercase()).put("name", item.name)
            item.profile?.let { p ->
                o.put("profile", JSONObject().put("id", p.id).put("name", p.name.trim())
                    .put("power", p.power ?: JSONObject.NULL).put("mode", p.mode ?: JSONObject.NULL)
                    .put("targetTemp", p.targetTemp ?: JSONObject.NULL).put("fanSpeed", p.fanSpeed ?: JSONObject.NULL)
                    .put("verticalSwing", p.verticalSwing ?: JSONObject.NULL).put("horizontalSwing", p.horizontalSwing ?: JSONObject.NULL)
                    .put("threeDAuto", p.threeDAuto ?: JSONObject.NULL))
            }
            put(o)
        }
    })

    /** IDs, deren Objekt neu geschrieben werden muss: neu, umbenannt oder anderer Typ als in der bisherigen Liste. */
    fun toWrite(wanted: List<Item>, remote: JSONObject?): List<Item> {
        val known = mutableMapOf<String, Pair<String, String>>()
        remote?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { known[it.optString("id")] = it.optString("kind") to it.optString("name") }
        }
        return wanted.filter { known[it.id] != (it.kind.name.lowercase() to it.name) }
    }

    /**
     * Legt fehlende oder umbenannte Objekte an und schreibt [CONFIG_ID], wenn sich etwas geändert hat. Löschen
     * übernimmt das Skript (über die Websocket-Schnittstelle dürfen Objekte nicht gelöscht werden): es entfernt
     * alles unter [ROOT], was nicht in [CONFIG_ID] steht. [done] bekommt eine Fehlermeldung oder null.
     */
    fun sync(socket: IoBrokerLease, wanted: List<Item>, done: (String?) -> Unit) {
        fun err(args: Array<Any?>) = args.firstOrNull()?.takeUnless { it == JSONObject.NULL }
        socket.emit("getState", CONFIG_ID, IoBrokerAck readCallback@{ args ->
            if (err(args) != null) { done("Alexa-Liste konnte nicht gelesen werden: ${err(args)}"); return@readCallback }
            val remote = ((args.getOrNull(1) as? JSONObject)?.opt("val") as? String)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val config = configJson(wanted)
            if (remote != null && remote.toString() == config.toString()) { done(null); return@readCallback }
            if (remote == null && wanted.isEmpty()) { done(null); return@readCallback }
            val queue = ArrayDeque<() -> Unit>()
            var failure: String? = null
            fun next() {
                val step = queue.removeFirstOrNull()
                if (step == null) { done(failure); return }
                step()
            }
            toWrite(wanted, remote).forEach { item ->
                queue.addLast {
                    socket.emit("setObject", item.id, objectJson(item), IoBrokerAck { a ->
                        err(a)?.let { failure = "Alexa-Objekt ${item.id}: $it" }
                        next()
                    })
                }
            }
            val definition = JSONObject().put("type", "state")
                .put("common", JSONObject().put("name", "KlimaPilot – Alexa-Objekte (wird von KlimaPilot geschrieben)").put("type", "string").put("role", "json").put("read", true).put("write", true))
                .put("native", JSONObject())
            queue.addLast {
                socket.emit("setObject", CONFIG_ID, definition, IoBrokerAck configCallback@{ a ->
                    err(a)?.let { failure = "Alexa-Liste: $it" }
                    // Erst wenn alle Objekte stehen; sonst beim nächsten Abgleich erneut.
                    if (failure != null) { next(); return@configCallback }
                    socket.emit("setState", CONFIG_ID, JSONObject().put("val", config.toString()).put("ack", false), IoBrokerAck { b ->
                        err(b)?.let { failure = "Alexa-Liste: $it" }
                        next()
                    })
                })
            }
            next()
        })
    }
}

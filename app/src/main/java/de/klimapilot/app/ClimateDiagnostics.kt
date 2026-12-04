package de.klimapilot.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/** One line of the diagnostics log, from the ioBroker script or from this phone. */
internal data class DiagEntry(val at: Long, val source: String, val subject: String, val event: String, val detail: String) {
    fun line(): String {
        val time = DateTimeFormatter.ofPattern("dd.MM. HH:mm").format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
        return "$time  $source · $subject: $event" + if (detail.isNotBlank()) " ($detail)" else ""
    }

    companion object {
        fun fromJson(item: JSONObject): DiagEntry? {
            val at = item.optString("at").let { raw -> runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() }
                ?: item.optLong("atMs", 0L).takeIf { it > 0L } ?: return null
            return DiagEntry(at, item.optString("source"), item.optString("subject"), item.optString("event"), item.optString("detail"))
        }
    }
}

/**
 * Diagnostics on this phone. While switched on, the app notes when a unit becomes unreachable or
 * reachable again and when ioBroker cannot be reached. The switch itself lives in ioBroker
 * (so the script logs too); this keeps a local copy so logging works without a connection.
 */
internal object AppDiagnostics {
    private const val PREFS = "klimapilot_diagnostics"
    private const val MAX_ENTRIES = 300
    private const val KEEP_MS = 14L * 24 * 3600 * 1000
    private var context: Context? = null
    private val lastReach = mutableMapOf<String, Pair<Boolean, Long>>()

    fun init(context: Context) {
        this.context = context.applicationContext
        de.klimapilot.app.wfrac.RawLog.enabled = prefs()?.getBoolean("raw", false) == true
    }

    /** „Befehle im Detail mitschreiben“ – nur dieses Smartphone. */
    var rawEnabled: Boolean
        get() = prefs()?.getBoolean("raw", false) == true
        set(value) {
            prefs()?.edit()?.putBoolean("raw", value)?.apply()
            de.klimapilot.app.wfrac.RawLog.enabled = value
        }

    private fun onWlan(): Boolean {
        val manager = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return true
        val caps = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull() ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun prefs() = context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val enabled: Boolean get() = prefs()?.getBoolean("enabled", false) == true

    fun setEnabledLocal(value: Boolean) {
        val prefs = prefs() ?: return
        if (prefs.getBoolean("enabled", false) == value) return
        prefs.edit().putBoolean("enabled", value).apply()
        lastReach.clear()
        lastSeen.clear()
        loggedDown.clear()
        log("Handy", if (value) "Diagnose eingeschaltet" else "Diagnose ausgeschaltet", "", force = true)
    }

    @Synchronized
    fun log(subject: String, event: String, detail: String, force: Boolean = false) {
        val prefs = prefs() ?: return
        if (!force && !enabled) return
        val now = System.currentTimeMillis()
        val list = entries().filter { it.at >= now - KEEP_MS } + DiagEntry(now, "Handy", subject, event, detail)
        val array = JSONArray()
        list.takeLast(MAX_ENTRIES).forEach {
            array.put(JSONObject().put("atMs", it.at).put("source", it.source).put("subject", it.subject).put("event", it.event).put("detail", it.detail))
        }
        prefs.edit().putString("entries", array.toString()).apply()
    }

    fun entries(): List<DiagEntry> {
        val raw = prefs()?.getString("entries", null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(DiagEntry::fromJson) }
    }

    @Synchronized
    fun clearLocal() { prefs()?.edit()?.remove("entries")?.commit() }

    private val lastSeen = mutableMapOf<String, Long>()

    /**
     * Called by every check of a unit or of ioBroker; only changes are logged. If the phone has
     * not looked for a while (app closed, other room), the earlier state is forgotten, so no
     * outage is reported for time in which the phone simply did not check. Short gaps (under
     * [MIN_OUTAGE_MS], typically the phone's own WLAN dozing) are not logged at all: an outage is
     * written once it has lasted that long, and only then is its end written too.
     */
    @Synchronized
    fun reach(subject: String, ok: Boolean, error: String? = null, gapMs: Long = 3 * 60_000L) {
        if (!enabled) return
        // Off the home WLAN (mobile data) the units and ioBroker are out of reach anyway: nothing to log.
        if (!onWlan()) return
        val now = System.currentTimeMillis()
        val seenBefore = lastSeen[subject]
        lastSeen[subject] = now
        if (seenBefore == null || now - seenBefore > gapMs) { lastReach.remove(subject); loggedDown.remove(subject) }
        val previous = lastReach[subject]
        if (ok) {
            lastReach[subject] = true to now
            if (previous != null && !previous.first && loggedDown.remove(subject)) {
                log(subject, "wieder erreichbar", "nach ${((now - previous.second) / 60_000).coerceAtLeast(1)} min")
            }
            return
        }
        val downSince = if (previous != null && !previous.first) previous.second else now
        lastReach[subject] = false to downSince
        if (subject !in loggedDown && now - downSince >= MIN_OUTAGE_MS) {
            loggedDown.add(subject)
            val since = java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(java.util.Date(downSince))
            log(subject, "nicht erreichbar", "seit $since – " + error.orEmpty())
        }
    }

    private val loggedDown = mutableSetOf<String>()
    private const val MIN_OUTAGE_MS = 2 * 60_000L
}

/** Switch and log of the ioBroker side (states under 0_userdata.0.KlimaPilot.diagnostics). */
internal class DiagnosticsIoBroker {
    private val main = Handler(Looper.getMainLooper())

    data class Result(val enabled: Boolean, val entries: List<DiagEntry>, val events: List<EventJournal.Entry> = emptyList(), val eventsEnabled: Boolean = true)

    private fun session(address: String, callback: (Result?, String?) -> Unit, block: (IoBrokerLease, (Result?, String?) -> Unit) -> Unit) =
        IoBrokerRetry.wrap(callback) { cb -> sessionOnce(address, cb, block) }

    private fun sessionOnce(address: String, callback: (Result?, String?) -> Unit, block: (IoBrokerLease, (Result?, String?) -> Unit) -> Unit) {
        val url = address.trim().trimEnd('/')
        if (!url.startsWith("ws://") && !url.startsWith("wss://")) { callback(null, "Keine ioBroker-Adresse hinterlegt."); return }
        val socket = IoBrokerLease(url)
        val done = AtomicBoolean(false)
        val finish: (Result?, String?) -> Unit = { data, error ->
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

    private fun readJson(socket: IoBrokerLease, id: String, next: (JSONObject?) -> Unit) {
        socket.emit("getState", id, IoBrokerAck { args ->
            val raw = (args.getOrNull(1) as? JSONObject)?.opt("val") as? String
            next(raw?.let { runCatching { JSONObject(it) }.getOrNull() })
        })
    }

    private fun read(socket: IoBrokerLease, next: (Result) -> Unit) {
        readJson(socket, CONFIG_ID) { config ->
            readJson(socket, LOG_ID) { log ->
                val array = log?.optJSONArray("entries") ?: JSONArray()
                val entries = (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(DiagEntry::fromJson) }
                // Event journal of the script (always on, 48 h); shown together with the phone's own.
                readJson(socket, EVENTS_ID) { journal ->
                    val list = journal?.optJSONArray("entries") ?: JSONArray()
                    val events = (0 until list.length()).mapNotNull { i ->
                        list.optJSONObject(i)?.let { o ->
                            runCatching { java.time.Instant.parse(o.optString("at")).toEpochMilli() }.getOrNull()
                                ?.let { at -> EventJournal.Entry(at, "ioBroker", o.optString("subject"), o.optString("text")) }
                        }
                    }
                    next(Result(config?.optBoolean("enabled", false) == true, entries, events, config?.optBoolean("events", true) != false))
                }
            }
        }
    }

    private fun write(socket: IoBrokerLease, id: String, name: String, value: JSONObject, done: (Boolean) -> Unit) {
        val definition = JSONObject().put("type", "state")
            .put("common", JSONObject().put("name", name).put("type", "string").put("role", "json").put("read", true).put("write", true))
            .put("native", JSONObject())
        socket.emit("setObject", id, definition, IoBrokerAck { objectArgs ->
            if (objectArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } != null) { done(false); return@IoBrokerAck }
            socket.emit("setState", id, JSONObject().put("val", value.toString()).put("ack", false), IoBrokerAck { stateArgs ->
                done(stateArgs.firstOrNull()?.takeUnless { it == JSONObject.NULL } == null)
            })
        })
    }

    fun load(address: String, callback: (Result?, String?) -> Unit) = session(address, callback) { socket, finish ->
        read(socket) { finish(it, null) }
    }

    /** Verbindungsprotokoll und Ereignisprotokoll an/aus – gemeinsam in der Diagnose-Konfiguration. */
    fun setConfig(address: String, enabled: Boolean, events: Boolean, raw: Boolean, callback: (Result?, String?) -> Unit) = session(address, callback) { socket, finish ->
        // raw (seit 0.5.113): auch das Skript schreibt Schreibbefehle der Zeitpläne im Detail mit.
        val value = JSONObject().put("enabled", enabled).put("events", events).put("raw", raw).put("updatedAt", System.currentTimeMillis())
        write(socket, CONFIG_ID, "KlimaPilot – Diagnose an/aus (wird von KlimaPilot geschrieben)", value) { ok ->
            if (!ok) finish(null, "Diagnose konnte in ioBroker nicht gespeichert werden.") else read(socket) { finish(it, null) }
        }
    }

    fun clear(address: String, callback: (Result?, String?) -> Unit) = session(address, callback) { socket, finish ->
        write(socket, LOG_ID, "KlimaPilot – Diagnoseprotokoll", JSONObject().put("entries", JSONArray())) { ok ->
            if (!ok) finish(null, "Protokoll konnte nicht geleert werden.") else read(socket) { finish(it, null) }
        }
    }

    /** Ereignisprotokoll des Skripts in ioBroker leeren (seit 0.5.114; vorher löschte „Leeren“ nur die Einträge des Handys). */
    fun clearEvents(address: String, callback: (Result?, String?) -> Unit) = session(address, callback) { socket, finish ->
        write(socket, EVENTS_ID, "KlimaPilot – Ereignisprotokoll des Skripts (48 h)", JSONObject().put("entries", JSONArray())) { ok ->
            if (!ok) finish(null, "Ereignisprotokoll in ioBroker konnte nicht geleert werden.") else read(socket) { finish(it, null) }
        }
    }

    companion object {
        const val CONFIG_ID = "0_userdata.0.KlimaPilot.diagnostics.config"
        const val LOG_ID = "0_userdata.0.KlimaPilot.diagnostics.log"
        const val EVENTS_ID = "0_userdata.0.KlimaPilot.events.log"
    }
}

@Composable
internal fun DiagnosticsSettingsCard(expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("klimapilot_settings", Context.MODE_PRIVATE) }
    val address = prefs.getString("iobroker_server", null).orEmpty()
    val io = remember { DiagnosticsIoBroker() }
    var on by remember { mutableStateOf(AppDiagnostics.enabled) }
    var remote by remember { mutableStateOf<List<DiagEntry>>(emptyList()) }
    var scriptEvents by remember { mutableStateOf<List<EventJournal.Entry>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var showInfo by remember { mutableStateOf(false) }
    var journalOpen by remember { mutableStateOf(false) }
    var connectionsOpen by remember { mutableStateOf(false) }
    var rawOn by remember { mutableStateOf(AppDiagnostics.rawEnabled) }
    var showRawInfo by remember { mutableStateOf(false) }
    var eventsOn by remember { mutableStateOf(EventJournal.enabled) }
    // Beide Schalter liegen in derselben Konfiguration in ioBroker.
    fun saveConfig() {
        status = "Wird gespeichert …"
        io.setConfig(address, on, eventsOn, rawOn) { result, error ->
            if (result != null) { remote = result.entries; status = "" } else status = error.orEmpty()
        }
    }
    var showJournalInfo by remember { mutableStateOf(false) }
    // The phone's own entries are not Compose state; this counter makes the list re-read them.
    var localVersion by remember { mutableIntStateOf(0) }
    var journalVersion by remember { mutableIntStateOf(0) }
    // One-off check whether the modules deliver operation data (compressor frequency, coil temperature).
    var showProbeConfirm by remember { mutableStateOf(false) }
    var probeRunning by remember { mutableStateOf(false) }
    var probeText by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Seit 0.5.114 auch beim Aufklappen der beiden Protokolle neu laden (seit den Unterkacheln in 0.5.10x lud
    // die Liste nur beim Aufklappen der ganzen Diagnose – neue Einträge kamen erst mit „Aktualisieren“).
    LaunchedEffect(expanded, refresh, connectionsOpen, journalOpen) {
        if (!expanded) return@LaunchedEffect
        io.load(address) { result, error ->
            if (result != null) {
                on = result.enabled
                AppDiagnostics.setEnabledLocal(result.enabled)
                eventsOn = result.eventsEnabled
                EventJournal.setEnabledLocal(result.eventsEnabled)
                remote = result.entries
                scriptEvents = result.events
                status = ""
            } else status = error.orEmpty()
        }
    }
    val entries = remember(remote, localVersion, refresh) { dedupeEntries(remote + AppDiagnostics.entries()) }

    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE3EEF7))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().clickable { onExpandedChange(!expanded) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Diagnose", color = SText, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        listOf(if (on) "Verbindungen" else null, if (eventsOn) "Ereignisse" else null).filterNotNull()
                            .let { if (it.isEmpty()) "Protokolle aus" else it.joinToString(" und ") + " werden protokolliert" },
                        color = SMuted, fontSize = 11.sp
                    )
                }
                Text(if (expanded) "⌃" else "⌄", color = SMuted, fontSize = 20.sp)
            }
            if (expanded) {
                if (status.isNotBlank()) Text(status, color = SMuted, fontSize = 11.sp)
                // Unterkacheln per langem Drücken und Ziehen verschiebbar; neue Bereiche zugeklappt.
                val (diagOrder, diagReorder) = rememberTileGroup(DiagnosticsTileOrder)
                diagOrder.toList().forEach { tile ->
                    key(tile) {
                        ReorderableTile(
                            tile = tile, state = diagReorder, visible = diagOrder.toList(), gap = 6.dp,
                            onMove = { from, to -> swapTiles(diagOrder, from, to) },
                            onDone = { DiagnosticsTileOrder.save(context, diagOrder.toList()) },
                        ) {
                            when (tile) {
                                "firmware" -> Column {
                                    // Firmware der WLAN-Module, wie sie die normale Statusabfrage liefert (keine Zusatzabfrage).
                                    val firmware = remember(refresh) { ModuleFirmware.all(context) }
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFFE3EEF7)).border(1.dp, Color(0xFFC3D6E8), RoundedCornerShape(12.dp)).padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        var firmwareExpanded by remember { mutableStateOf(false) }
                                        Row(Modifier.fillMaxWidth().clickable { firmwareExpanded = !firmwareExpanded }, verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text("Firmware der WLAN-Module", color = SText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                                if (!firmwareExpanded) {
                                                    // Kurzform „WLAN/Gerät“ wie in der Original-App, z. B. „Büro 033/222“.
                                                    val short = firmware.joinToString(" · ") { "${it.name} ${listOfNotNull(it.wireless, it.mcu).joinToString("/")}".trim() }
                                                    Text(short.ifBlank { "Noch nicht ausgelesen" }, color = SMuted, fontSize = 11.sp)
                                                }
                                            }
                                            Text(if (firmwareExpanded) "⌃" else "⌄", color = SMuted, fontSize = 18.sp)
                                        }
                                        if (firmwareExpanded && firmware.isEmpty()) Text("Noch nicht ausgelesen – erscheint nach der ersten Abfrage der Anlagen.", color = SMuted, fontSize = 12.sp)
                                        val fmt = DateTimeFormatter.ofPattern("dd.MM. HH:mm").withZone(ZoneId.systemDefault())
                                        if (firmwareExpanded) firmware.forEach { info ->
                                            Text("${info.name}: ${info.versionText().ifBlank { "keine Angabe" }} · ${info.scheme}", color = SText, fontSize = 12.sp)
                                            Text("Stand ${fmt.format(Instant.ofEpochMilli(info.seenAt))}", color = SMuted, fontSize = 11.sp)
                                        }
                                    }
                                }
                                "connections" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFFE3EEF7)).border(1.dp, Color(0xFFC3D6E8), RoundedCornerShape(12.dp)).padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(Modifier.fillMaxWidth().clickable { connectionsOpen = !connectionsOpen }, verticalAlignment = Alignment.CenterVertically) {
                                            Text("Verbindungsprotokoll", color = SText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            Text("${entries.size} Einträge", color = SMuted, fontSize = 11.sp, modifier = Modifier.weight(1f).padding(start = 6.dp))
                                            Text(if (connectionsOpen) "⌃" else "⌄", color = SMuted, fontSize = 18.sp)
                                        }
                                        if (connectionsOpen) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Verbindungen protokollieren", color = SText, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                                Box(Modifier.padding(end = 6.dp).size(26.dp).clip(CircleShape).clickable { showInfo = true }, contentAlignment = Alignment.Center) {
                                                    Text("ⓘ", color = SMuted, fontSize = 15.sp)
                                                }
                                                Switch(on, { value ->
                                                    on = value
                                                    AppDiagnostics.setEnabledLocal(value)
                                                    saveConfig()
                                                }, colors = blueSwitchColors())
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Befehle im Detail mitschreiben", color = SText, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                                Box(Modifier.padding(end = 6.dp).size(26.dp).clip(CircleShape).clickable { showRawInfo = true }, contentAlignment = Alignment.Center) {
                                                    Text("ⓘ", color = SMuted, fontSize = 15.sp)
                                                }
                                                Switch(rawOn, { value ->
                                                    rawOn = value
                                                    AppDiagnostics.rawEnabled = value
                                                    saveConfig()
                                                    refresh++
                                                }, colors = blueSwitchColors())
                                            }
                                            // Seit 0.5.117 wie das Ereignisprotokoll: höchstens halbe Bildschirmhöhe, darin scrollbar.
                                            val connectionsMaxHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.5f).dp
                                            Column(
                                                Modifier.fillMaxWidth().heightIn(max = connectionsMaxHeight).verticalScroll(rememberScrollState()),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                if (entries.isEmpty()) Text("Noch keine Einträge.", color = SMuted, fontSize = 12.sp)
                                                entries.forEach { entry ->
                                                    Text(entry.line(), color = if (entry.event == "nicht erreichbar") Color(0xFFB3261E) else SText, fontSize = 11.sp, lineHeight = 14.sp)
                                                }
                                            }
                                        }
                                    }
                                    if (connectionsOpen) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = { refresh++ }, modifier = Modifier.weight(1f).height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                                            ) { Text("Aktualisieren", fontSize = 12.sp) }
                                            OutlinedButton(
                                                onClick = {
                                                    val text = entries.joinToString("\n") { it.line() }.ifBlank { "Keine Einträge." }
                                                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                                        .setPrimaryClip(ClipData.newPlainText("KlimaPilot Diagnose", text))
                                                    status = "Protokoll kopiert – du kannst es jetzt einfügen und mir schicken."
                                                },
                                                modifier = Modifier.weight(1f).height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                                            ) { Text("Kopieren", fontSize = 12.sp) }
                                            OutlinedButton(
                                                onClick = {
                                                    AppDiagnostics.clearLocal()
                                                    remote = emptyList()
                                                    localVersion++
                                                    status = "Protokoll geleert."
                                                    io.clear(address) { result, error ->
                                                        remote = result?.entries ?: remote
                                                        localVersion++
                                                        status = error ?: "Protokoll geleert."
                                                    }
                                                },
                                                modifier = Modifier.weight(1f).height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                                            ) { Text("Leeren", fontSize = 12.sp) }
                                        }
                                    }
                                }
                                "journal" -> Column {
                                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFFE3EEF7)).border(1.dp, Color(0xFFC3D6E8), RoundedCornerShape(12.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        // Event journal of this phone (always on, 48 h): commands with trigger, outside changes, sync.
                                        val journal = remember(journalVersion, expanded, scriptEvents) { (EventJournal.entries() + scriptEvents).sortedByDescending { it.at } }
                                        // Collapsed by default; open, the list is limited to about half the screen and scrolls inside.
                                        Row(Modifier.fillMaxWidth().clickable { journalOpen = !journalOpen }, verticalAlignment = Alignment.CenterVertically) {
                                            Text("Ereignisprotokoll", color = SText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            Box(Modifier.padding(start = 4.dp).size(26.dp).clip(CircleShape).clickable { showJournalInfo = true }, contentAlignment = Alignment.Center) {
                                                Text("ⓘ", color = SMuted, fontSize = 15.sp)
                                            }
                                            Text("${journal.size} Einträge", color = SMuted, fontSize = 11.sp, modifier = Modifier.weight(1f).padding(start = 4.dp))
                                            Text(if (journalOpen) "⌃" else "⌄", color = SMuted, fontSize = 20.sp)
                                        }
                                        if (journalOpen) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Ereignisse protokollieren", color = SText, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                                Switch(eventsOn, { value ->
                                                    eventsOn = value
                                                    EventJournal.setEnabledLocal(value)
                                                    saveConfig()
                                                }, colors = blueSwitchColors())
                                            }
                                            val maxListHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.5f).dp
                                            Column(
                                                Modifier.fillMaxWidth().heightIn(max = maxListHeight)
                                                    .verticalScroll(rememberScrollState()).padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                if (journal.isEmpty()) Text("Noch keine Einträge.", color = SMuted, fontSize = 12.sp)
                                                journal.forEach { entry ->
                                                    Text(entry.line(), color = if (entry.text.contains("fehlgeschlagen")) Color(0xFFB3261E) else SText, fontSize = 11.sp, lineHeight = 14.sp)
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedButton(
                                                    onClick = { journalVersion++; refresh++ }, modifier = Modifier.weight(1f).height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                                                ) { Text("Aktualisieren", fontSize = 12.sp) }
                                                OutlinedButton(
                                                    onClick = {
                                                        val text = journal.joinToString("\n") { it.line() }.ifBlank { "Keine Einträge." }
                                                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                                            .setPrimaryClip(ClipData.newPlainText("KlimaPilot Ereignisprotokoll", text))
                                                        status = "Ereignisprotokoll kopiert – du kannst es jetzt einfügen und mir schicken."
                                                    },
                                                    modifier = Modifier.weight(1f).height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                                                ) { Text("Kopieren", fontSize = 12.sp) }
                                                OutlinedButton(
                                                    onClick = {
                                                        EventJournal.clear()
                                                        scriptEvents = emptyList()
                                                        journalVersion++
                                                        status = "Wird geleert …"
                                                        io.clearEvents(address) { result, error ->
                                                            if (result != null) { scriptEvents = result.events; remote = result.entries; status = "Ereignisprotokoll geleert." }
                                                            else status = error.orEmpty()
                                                        }
                                                    },
                                                    modifier = Modifier.weight(1f).height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                                                ) { Text("Leeren", fontSize = 12.sp) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = { showProbeConfirm = true }, enabled = !probeRunning,
                    modifier = Modifier.fillMaxWidth().height(38.dp), contentPadding = PaddingValues(horizontal = 4.dp)
                ) { Text(if (probeRunning) "Betriebsdaten werden geprüft …" else "Betriebsdaten der Anlagen prüfen", fontSize = 12.sp) }

            }
        }
    }

    if (showProbeConfirm) {
        KlimaPilotAlertDialog(
            onDismissRequest = { showProbeConfirm = false },
            title = { Text("Betriebsdaten prüfen") },
            text = {
                Text(
                    "Das ioBroker-Skript fragt jede Anlage einmal nach Verdichterfrequenz, Strom und Wärmetauscher-Temperatur. " +
                        "Damit klären wir, ob diese Werte für die Raumtemperatur nutzbar sind.\n\n" +
                        "Danach kann für etwa 1 Minute kein Handy die Anlagen steuern. Sollte sich eine Anlage dabei ausschalten, " +
                        "schaltet das Skript sie sofort wieder ein. Am besten zu Hause in der Nähe der Anlagen starten."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showProbeConfirm = false
                    probeRunning = true
                    val started = System.currentTimeMillis()
                    val io2 = RoomTempIoBroker()
                    io2.startProbe(address) { ok, error ->
                        if (ok != true) { probeRunning = false; probeText = error ?: "Prüfung konnte nicht gestartet werden."; return@startProbe }
                        scope.launch {
                            repeat(30) {
                                kotlinx.coroutines.delay(3_000L)
                                var done = false
                                io2.loadProbeResult(address) { result, _ ->
                                    if (result != null && RoomTempModel.parseIso(result.optString("at")) >= started - 5_000L && probeRunning) {
                                        probeRunning = false; probeText = probeResultText(result); done = true
                                    }
                                }
                                if (done || !probeRunning) return@launch
                            }
                            if (probeRunning) { probeRunning = false; probeText = "Keine Antwort vom ioBroker-Skript. Läuft es in der aktuellen Fassung (App einmal neu öffnen)?" }
                        }
                    }
                }) { Text("Prüfen") }
            },
            dismissButton = { TextButton(onClick = { showProbeConfirm = false }) { Text("Abbrechen") } }
        )
    }
    probeText?.let { text ->
        KlimaPilotAlertDialog(
            onDismissRequest = { probeText = null },
            title = { Text("Ergebnis Betriebsdaten") },
            text = { Text(text, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { probeText = null }) { Text("OK") } },
            dismissButton = {
                TextButton(onClick = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("KlimaPilot Betriebsdaten", text))
                }) { Text("Kopieren") }
            }
        )
    }

    if (showRawInfo) {
        KlimaPilotAlertDialog(
            onDismissRequest = { showRawInfo = false },
            confirmButton = { TextButton(onClick = { showRawInfo = false }) { Text("OK") } },
            title = { Text("Befehle im Detail") },
            text = {
                Text(
                    "Schreibt bei jedem Befehl an eine Anlage und bei jeder fehlgeschlagenen Anfrage mit, was die App gesendet " +
                        "und was die Anlage geantwortet hat – auch unlesbare Antworten als Hex. Das ioBroker-Skript schreibt dann ebenso seine " +
                        "Schreibbefehle (Zeitpläne) mit, mit Dauer bis zur Antwort oder zum Abbruch. Keine zusätzlichen Anfragen an die Anlagen. " +
                        "Erscheint im Verbindungsprotokoll. Zum Auswerten „Kopieren“ und mir schicken; danach wieder abschalten."
                )
            }
        )
    }

    if (showJournalInfo) {
        KlimaPilotAlertDialog(
            onDismissRequest = { showJournalInfo = false },
            confirmButton = { TextButton(onClick = { showJournalInfo = false }) { Text("OK") } },
            title = { Text("Ereignisprotokoll") },
            text = {
                Text(
                    "Hält die letzten 48 Stunden fest, abschaltbar mit „Ereignisse protokollieren“ (gilt für alle Smartphones und das ioBroker-Skript). Handy: App geöffnet/geschlossen, jeder Befehl mit Auslöser und Ergebnis, " +
                        "Änderungen an der Anlage, die nicht von diesem Handy kamen (solange die App offen ist), übernommene Synchronisierung. " +
                        "ioBroker: rund um die Uhr jede Änderung an den Anlagen (alle 5 min geprüft), Zeitpläne und Prüfungen des Skripts. " +
                        "Zum Auswerten „Kopieren“ und mir schicken."
                )
            }
        )
    }

    if (showInfo) {
        KlimaPilotAlertDialog(
            onDismissRequest = { showInfo = false },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text("OK") } },
            title = { Text("Diagnose") },
            text = {
                Text(
                    "Eingeschaltet wertet das ioBroker-Skript bei seiner Abfrage alle 5 Minuten aus, ob die Klimaanlagen im Heimnetz erreichbar sind " +
                        "(keine zusätzlichen Abfragen), " +
                        "und schreibt jeden Ausfall mit Beginn, Dauer und Fehler ins Protokoll. Die App notiert zusätzlich, " +
                        "was dieses Handy sieht. Einträge werden 14 Tage aufbewahrt. Zum Auswerten „Kopieren“ und mir schicken."
                )
            }
        )
    }
}

/** Newest first; the same message from the same source within 3 min is shown only once. */
internal fun dedupeEntries(all: List<DiagEntry>): List<DiagEntry> {
    val kept = mutableListOf<DiagEntry>()
    for (entry in all.sortedBy { it.at }) {
        val twin = kept.lastOrNull {
            it.source == entry.source && it.subject == entry.subject && it.event == entry.event && it.detail == entry.detail
        }
        if (twin != null && entry.at - twin.at < 3 * 60_000L) continue
        kept += entry
    }
    return kept.sortedByDescending { it.at }
}

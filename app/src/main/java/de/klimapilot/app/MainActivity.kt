package de.klimapilot.app

import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableFloatStateOf
import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeviceThermostat
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.border
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.Canvas
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.klimapilot.app.wfrac.AirconState
import de.klimapilot.app.wfrac.Mode
import de.klimapilot.app.wfrac.Codec
import de.klimapilot.app.sync.ClimateProfilePeerDiscovery
import de.klimapilot.app.sync.UnverifiedClimatePeer

private val AppBg = Color(0xFFF3F6FA)
private val Panel = Color(0xFFFFFFFF)
private val PanelRaised = Color(0xFFE3EEF7)
private val Blue = Color(0xFF1769AA)
private val Green = Color(0xFF16845B)
private val Muted = Color(0xFF63748A)
private val TextMain = Color(0xFF172334)

class MainActivity : ComponentActivity() {
    private var stoppedAt = 0L

    override fun onStart() {
        super.onStart()
        EventJournal.log("App", "", "geöffnet")
        // Back after more than 30 s: drop ioBroker connections kept open meanwhile, they may be dead.
        val longAway = stoppedAt > 0L && System.currentTimeMillis() - stoppedAt > 30_000L
        if (longAway) IoBrokerPool.resetIdle()
        // Retries ioBroker requests that failed in the background, and once more right after returning.
        IoBrokerRetry.onStart(longAway)
        AppForeground.onStart()
    }

    override fun onStop() {
        stoppedAt = System.currentTimeMillis()
        IoBrokerRetry.onStop()
        AppForeground.onStop()
        EventJournal.log("App", "", "im Hintergrund oder geschlossen")
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppDiagnostics.init(this)
        EventJournal.init(this)
        IoBrokerLogin.init(this)
        IoBrokerLogin.appStarted()
        // Occasional background check for filter, schedule and reachability hints.
        runCatching { KlimaNotifications.schedule(this) }
        val installedAppVersion = packageManager.getPackageInfo(packageName, 0).versionName ?: "Unbekannt"
        setContent {
            val scheme = lightColorScheme(
                primary = Blue,
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE3EEF7),
                onPrimaryContainer = Color(0xFF123B60),
                secondary = Green,
                onSecondary = Color.White,
                background = AppBg,
                onBackground = TextMain,
                surface = Panel,
                onSurface = TextMain,
                surfaceVariant = PanelRaised,
                onSurfaceVariant = Muted,
                outline = Color(0xFFCBD5E1)
            )
            MaterialTheme(colorScheme = scheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = AppBg) {
                    KlimaPilotApp(appVersion = installedAppVersion)
                }
            }
        }
    }
}

@Composable
private fun KlimaPilotApp(appVersion: String) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("klimapilot_settings", android.content.Context.MODE_PRIVATE) }
    var showSettings by remember { mutableStateOf(false) }
    var showManager by remember { mutableStateOf(false) }
    var showProfileManager by remember { mutableStateOf(false) }
    var showAccountSettings by remember { mutableStateOf(false) }
    var currentAccount by remember { mutableStateOf<KlimaPilotAccount?>(null) }
    var accountAuthenticated by remember { mutableStateOf(false) }
    var accountRegistry by remember { mutableStateOf<KlimaPilotAccountRegistry?>(null) }
    var accountLoading by remember { mutableStateOf(true) }
    var accountStatus by remember { mutableStateOf("") }
    var accountUsername by remember { mutableStateOf("") }
    var accountPassword by remember { mutableStateOf("") }
    var accountPasswordConfirmation by remember { mutableStateOf("") }
    var accountDisplayName by remember { mutableStateOf("") }
    var accountIoBrokerAddress by remember {
        mutableStateOf(IoBrokerAddress.saved(prefs).orEmpty())
    }
    val rooms = remember {
        mutableStateListOf<String>().apply {
            addAll(prefs.getStringSet("rooms", null)?.toList() ?: listOf("Wohnzimmer", "Schlafzimmer"))
            if (isEmpty()) addAll(listOf("Wohnzimmer", "Schlafzimmer"))
        }
    }
    fun readSavedDevices(): List<UserDevice> = mutableListOf<UserDevice>().apply {
            val saved = prefs.getString("devices", null)
            if (saved.isNullOrBlank()) {
                add(UserDevice("1", "Klimaanlage", "Wohnzimmer"))
                add(UserDevice("2", "Klimaanlage", "Schlafzimmer"))
            } else runCatching {
                val array = org.json.JSONArray(saved)
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val mappingJson = item.optJSONObject("mappings") ?: org.json.JSONObject()
                    val mappings = mutableMapOf<String, String>()
                    mappingJson.keys().forEach { key -> mappings[key] = mappingJson.optString(key) }
                    add(UserDevice(
                        item.getString("id"), item.getString("name"), item.getString("room"),
                        item.optString("adapterKey", "generic"), item.optString("adapterInstance", ""),
                        item.optString("rootObjectId", ""), mappings, item.optString("model", ""), item.optString("syncDeviceKey", ""),
                        item.optString("wfRacHost", ""), item.optString("wfRacAirconId", ""), item.optBoolean("demoMode", false),
                        item.optDouble("heatOffset", 0.0).takeIf { !it.isNaN() } ?: 0.0
                    ))
                }
            }
    }
    val devices = remember {
        mutableStateListOf<UserDevice>().apply { addAll(readSavedDevices()) }
    }
    fun saveData() {
        prefs.edit()
            .putLong(ClimatePeerDataSync.KEY_CONFIG_UPDATED_AT, System.currentTimeMillis())
            .putStringSet("rooms", rooms.toSet())
            .putString("devices", org.json.JSONArray().apply {
                devices.forEach { device ->
                    put(org.json.JSONObject()
                        .put("id", device.id).put("name", device.name).put("room", device.room)
                        .put("adapterKey", device.adapterKey).put("adapterInstance", device.adapterInstance)
                        .put("rootObjectId", device.rootObjectId).put("mappings", org.json.JSONObject(device.mappings))
                        .put("model", device.model).put("syncDeviceKey", device.syncDeviceKey)
                        .put("wfRacHost", device.wfRacHost).put("wfRacAirconId", device.wfRacAirconId)
                        .put("demoMode", device.demoMode).put("heatOffset", device.heatOffset))
                }
            }.toString())
            .apply()
    }

    // Order of the room buttons: per phone, set by holding and dragging a room; the first one opens on start.
    var roomOrder by remember {
        mutableStateOf(prefs.getString("room_order", null)?.let { raw ->
            runCatching { org.json.JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull()
        }.orEmpty())
    }
    // One-time tip under the room buttons; gone after closing it or after the first sort.
    var showRoomOrderTip by remember { mutableStateOf(!prefs.getBoolean("tip_room_order_done", false)) }
    val orderedRooms = rooms.sortedBy { room -> roomOrder.indexOf(room).let { if (it < 0) Int.MAX_VALUE else it } }
    var selectedRoom by remember { mutableStateOf(orderedRooms.firstOrNull() ?: "Wohnzimmer") }
    var selectedDeviceId by remember {
        mutableStateOf(devices.firstOrNull { it.room == selectedRoom }?.id ?: devices.firstOrNull()?.id ?: "")
    }
    val devicesInSelectedRoom = devices.filter { it.room == selectedRoom }
    val selectedDevice = devicesInSelectedRoom.firstOrNull { it.id == selectedDeviceId }
        ?: devicesInSelectedRoom.firstOrNull()
    var showEnergy by remember { mutableStateOf(false) }
    var energyUnits by remember { mutableStateOf<List<EnergyUnitData>>(emptyList()) }
    var filterConfig by remember { mutableStateOf<FilterConfig?>(null) }
    // Learned room temperature from the ioBroker script (see RoomTemperature.kt).
    var roomTempModels by remember { mutableStateOf<Map<String, RoomTempModel>>(emptyMap()) }
    var roomTempReachable by remember { mutableStateOf(false) }
    var roomTempStatus by remember { mutableStateOf<String?>(null) }
    var roomTempStatusOk by remember { mutableStateOf<Boolean?>(null) }
    var roomTempSentId by remember { mutableStateOf<String?>(null) }
    var roomTempRefresh by remember { mutableIntStateOf(0) }
    // True from opening the room temperature dialog until the immediate ioBroker query has answered.
    var roomTempChecking by remember { mutableStateOf(false) }
    // Back on the main page asks before the app is closed.
    var showExitConfirm by remember { mutableStateOf(false) }
    // Set by the update popup: the settings open scrolled down to the update card.
    var settingsFocusUpdate by remember { mutableStateOf(false) }
    var energyPrice by remember { mutableStateOf(EnergyIoBroker.cachedPrice(context)) }
    val controller = remember(context) { ClimateDeviceController(context) }
    var currentAirconState by remember(selectedDevice?.id) { mutableStateOf<AirconState?>(null) }
    var airconConnected by remember(selectedDevice?.id) { mutableStateOf(false) }
    var controlBusy by remember(selectedDevice?.id) { mutableStateOf(false) }
    var controlStatus by remember(selectedDevice?.id) { mutableStateOf("") }
    // Feedback on the running and the last failed command (CommandFeedback.kt).
    var commandAttempt by remember(selectedDevice?.id) { mutableIntStateOf(1) }
    var switchingTo by remember(selectedDevice?.id) { mutableStateOf<Boolean?>(null) }
    val commandFailures = remember { mutableStateMapOf<String, CommandFailure>() }
    // Bumped by every command: a poll that started before a command must not show older values.
    var commandSeq by remember(selectedDevice?.id) { mutableIntStateOf(0) }
    val controlScope = rememberCoroutineScope()
    val accountRepository = remember(context) { KlimaPilotAccountRepository(context) }
    LaunchedEffect(selectedDevice?.id, selectedDevice?.wfRacAirconId, selectedDevice?.demoMode, showSettings, showManager, showProfileManager, showAccountSettings) {
        currentAirconState = null
        airconConnected = false
        controlStatus = ""
        if (showSettings || showManager || showProfileManager || showAccountSettings) return@LaunchedEffect
        val device = selectedDevice ?: return@LaunchedEffect
        if (!device.demoMode && device.wfRacAirconId.isBlank()) return@LaunchedEffect
        while (true) {
            val seqAtStart = commandSeq
            runCatching { withContext(Dispatchers.IO) { controller.read(device) } }
                .onSuccess { state ->
                    if (seqAtStart == commandSeq && !controlBusy) {
                        // A change this phone did not send: remote control, the other phone or a schedule.
                        val before = currentAirconState
                        if (before != null) EventJournal.diff(before, state).takeIf { it.isNotBlank() }?.let {
                            EventJournal.log("Anlage", device.name, "geändert, nicht von diesem Handy: $it")
                        }
                        currentAirconState = state; controlStatus = ""
                        if (commandFailures[device.id]?.settledBy(state) == true) commandFailures.remove(device.id)
                    }
                    airconConnected = true
                    AppDiagnostics.reach(device.name, true)
                }
                .onFailure { error ->
                    // Leaving the page or switching rooms cancels the poll; that is not a lost connection.
                    if (error is kotlinx.coroutines.CancellationException) return@onFailure
                    airconConnected = false
                    controlStatus = error.message ?: "Gerätestatus konnte nicht gelesen werden."
                    AppDiagnostics.reach(device.name, false, error.message)
                }
            AppForeground.sleep(if (device.demoMode) 3_000L else 10_000L)
        }
    }

    fun applyDeviceChange(
        onComplete: ((Boolean, String?) -> Unit)? = null,
        change: (AirconState) -> AirconState
    ) {
        // Taken first so a refused command does not leave its source for the next one.
        val source = CommandSource.take()
        val device = selectedDevice
        if (device == null) {
            onComplete?.invoke(false, "Kein Gerät ausgewählt.")
            return
        }
        if (controlBusy) {
            onComplete?.invoke(false, "Es läuft bereits ein Steuerbefehl.")
            return
        }
        if (!device.demoMode && device.wfRacAirconId.isBlank()) {
            val message = "Bitte zuerst in den Geräteeinstellungen das WLAN-Modul koppeln."
            controlStatus = message
            onComplete?.invoke(false, message)
            return
        }
        val before = currentAirconState
        val powerTarget = CommandFailure.powerTarget(before, change)
        controlScope.launch {
            controlBusy = true
            commandSeq++
            commandAttempt = 1
            switchingTo = powerTarget
            commandFailures.remove(device.id)
            controlStatus = ""
            var attempts = 1
            var previousError = ""
            try {
                val updated = withContext(Dispatchers.IO) {
                    controller.apply(device, onRetry = { attempt, error ->
                        attempts = attempt
                        commandAttempt = attempt
                        previousError = error.message ?: error.javaClass.simpleName
                    }, change = change)
                }
                val retried = if (attempts > 1) " im $attempts. Versuch (davor: $previousError)" else ""
                EventJournal.log("Befehl", device.name, "$source: ${EventJournal.diff(before, updated).ifBlank { "keine Änderung" }} – übernommen$retried")
                currentAirconState = updated
                airconConnected = true
                onComplete?.invoke(true, null)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                val message = error.message ?: "Steuerbefehl fehlgeschlagen."
                val lockedS = (error as? de.klimapilot.app.wfrac.WfRacException)?.retryAfterS
                val lock = lockedS?.let { " Sperre noch $it s." }.orEmpty()
                val wanted = before?.let { runCatching { EventJournal.diff(it, change(it)) }.getOrNull() }.orEmpty().ifBlank { "?" }
                EventJournal.log("Befehl", device.name, "$source: $wanted – fehlgeschlagen${if (attempts > 1) " nach $attempts Versuchen" else ""}: $message$lock")
                AppDiagnostics.log(device.name, "Befehl fehlgeschlagen", "$message Auslöser: $source.$lock")
                commandFailures[device.id] = CommandFailure(
                    CommandFailure.title(powerTarget), CommandFailure.reason(error), source, change, onComplete
                )
                // The hint says what went wrong; no second message in the profile section.
                onComplete?.invoke(false, "")
            } finally {
                commandSeq++
                switchingTo = null
                controlBusy = false
            }
        }
    }

    /** Übernimmt die Kontenliste aus dem bereits verbundenen ioBroker. */
    fun importAccountsFromConnectedIoBroker(url: String) {
        IoBrokerClient.getJsonState(KlimaPilotAccountRepository.LEGACY_STATE_ID) { json, error ->
            IoBrokerClient.disconnect()
            val legacy = json?.let { KlimaPilotAccountRegistry.fromJson(it) }
            if (legacy != null) {
                if (accountRepository.saveInitial(legacy) || accountRepository.replaceEmptyWithImported(legacy)) {
                    accountRegistry = legacy
                    IoBrokerAddress.store(prefs, url)
                    accountIoBrokerAddress = url
                    val remembered = prefs.getString("klimapilotRememberedUsername", null)
                    val savedAccount = remembered?.let { legacy.find(it) }
                    if (savedAccount != null) {
                        currentAccount = savedAccount
                        accountAuthenticated = true
                        accountUsername = savedAccount.username
                    } else {
                        currentAccount = null
                        accountAuthenticated = false
                    }
                    accountStatus = ""
                } else {
                    accountStatus = "Die Konten wurden gelesen, konnten aber nicht lokal gespeichert werden. Vorhandene Daten bleiben erhalten."
                }
            } else if (error?.contains("existiert noch nicht", ignoreCase = true) == true) {
                IoBrokerAddress.store(prefs, url)
                accountIoBrokerAddress = url
                val empty = KlimaPilotAccountRegistry()
                if (accountRepository.saveInitial(empty)) {
                    accountRegistry = empty
                    accountStatus = ""
                } else {
                    accountStatus = "Lokale Konten konnten nicht initialisiert werden. Bitte erneut versuchen."
                }
            } else {
                accountStatus = "ioBroker wurde gefunden, aber die Kontenliste ist nicht lesbar: ${error ?: "ungültige Daten"}. Es wurde nichts verändert."
            }
            accountLoading = false
        }
    }

    /**
     * Automatische Einrichtung ohne Nutzereingabe: gespeicherte Adresse, sonst Suche im WLAN.
     * Erst wenn das scheitert, zeigt der Login die Adresseingabe und den QR-Fallback.
     */
    fun startAutomaticAccountSetup(manualUrl: String?) {
        val saved = IoBrokerAddress.saved(prefs)
        accountLoading = true
        accountStatus = ""
        val candidates = if (manualUrl != null) listOf(manualUrl)
            else listOfNotNull(saved, IoBrokerAddress.DEFAULT_URL).distinct()
        IoBrokerAutoSetup.connect(context, candidates, scanNetwork = manualUrl == null) { url, error ->
            if (url == null) {
                accountLoading = false
                accountIoBrokerAddress = manualUrl ?: saved ?: accountIoBrokerAddress.ifBlank { IoBrokerAddress.DEFAULT_URL }
                accountStatus = if (manualUrl != null) "Keine Verbindung zu $manualUrl: $error" else ""
                return@connect
            }
            importAccountsFromConnectedIoBroker(url)
        }
    }

    fun connectManualIoBrokerAddress() {
        val url = IoBrokerAddress.normalize(accountIoBrokerAddress)
        if (url == null) {
            accountStatus = "Bitte eine gültige Adresse eingeben, z. B. 192.168.178.54 oder 192.168.178.54:8084."
            return
        }
        startAutomaticAccountSetup(manualUrl = url)
    }

    fun scanSetupQrCode() {
        val activity = context as? android.app.Activity
        if (activity == null) {
            accountStatus = "Der QR-Scanner kann hier nicht geöffnet werden."
            return
        }
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
            .enableAutoZoom().build()
        runCatching { com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(activity, options).startScan() }
            .onSuccess { task ->
                task.addOnSuccessListener { barcode ->
                    val payload = KlimaPilotSetupTransfer.parse(barcode.rawValue)
                    when {
                        payload == null ->
                            accountStatus = "Dieser QR-Code ist kein gültiger KlimaPilot-Einrichtungscode oder bereits abgelaufen. Bitte auf dem anderen Smartphone neu erzeugen."
                        !accountRepository.replaceEmptyWithImported(payload.registry) ->
                            accountStatus = "Auf diesem Smartphone sind bereits Konten vorhanden. Sie wurden nicht überschrieben."
                        else -> {
                            payload.ioBrokerUrl?.let { IoBrokerAddress.store(prefs, it); accountIoBrokerAddress = it }
                            accountRegistry = payload.registry
                            currentAccount = null
                            accountAuthenticated = false
                            accountUsername = ""
                            accountPassword = ""
                            accountStatus = ""
                        }
                    }
                }.addOnCanceledListener {
                    accountStatus = ""
                }.addOnFailureListener { error ->
                    accountStatus = "QR-Scanner konnte nicht gestartet werden: ${error.message ?: "unbekannter Fehler"}"
                }
            }
            .onFailure { error -> accountStatus = "QR-Scanner konnte nicht gestartet werden: ${error.message ?: "unbekannter Fehler"}" }
    }

    fun loadAccounts() {
        when (val local = accountRepository.load()) {
            is KlimaPilotAccountLoadResult.Loaded -> {
                val registry = local.registry
                accountRegistry = registry
                accountLoading = false
                accountStatus = ""
                val remembered = prefs.getString("klimapilotRememberedUsername", null)
                val savedAccount = remembered?.let { registry.find(it) }
                if (savedAccount != null) {
                    currentAccount = savedAccount
                    accountAuthenticated = true
                    accountUsername = savedAccount.username
                } else {
                    if (!remembered.isNullOrBlank()) prefs.edit().remove("klimapilotRememberedUsername").apply()
                    currentAccount = null
                    accountAuthenticated = false
                }
                return
            }
            is KlimaPilotAccountLoadResult.Invalid -> {
                accountRegistry = null
                accountLoading = false
                currentAccount = null
                accountAuthenticated = false
                accountStatus = if (local.backupSaved) {
                    "Die lokal gespeicherten Kontendaten sind beschädigt oder nicht lesbar. Die unveränderten Rohdaten wurden intern gesichert. Es wurden keine Konten überschrieben. Bitte sichere das Gerät, bevor du weitere Schritte unternimmst."
                } else {
                    "Die lokal gespeicherten Kontendaten sind beschädigt oder nicht lesbar. Eine zusätzliche Sicherung war nicht möglich. Die vorhandenen Daten wurden nicht verändert."
                }
                return
            }
            KlimaPilotAccountLoadResult.Missing -> Unit
        }
        startAutomaticAccountSetup(manualUrl = null)
    }

    fun saveRegistry(expectedRevision: Long, next: KlimaPilotAccountRegistry, onSaved: (Boolean, String?) -> Unit) {
        accountRepository.save(expectedRevision, next) { saved, error ->
            if (saved) accountRegistry = next
            onSaved(saved, error)
        }
    }

    fun loadExistingAccountsFromIoBroker() {
        val address = IoBrokerAddress.normalize(accountIoBrokerAddress)
        if (address == null) {
            accountStatus = "Bitte eine gültige Adresse eingeben, z. B. 192.168.178.54 oder 192.168.178.54:8084."
            return
        }
        accountLoading = true
        accountStatus = "Verbindung zu ioBroker wird hergestellt …"
        IoBrokerClient.connect(address, subscribeAll = false) { connected, message ->
            if (!connected) {
                IoBrokerClient.disconnect()
                accountLoading = false
                accountStatus = "Verbindung zu ioBroker fehlgeschlagen: $message"
                return@connect
            }
            accountStatus = "Vorhandene Konten werden geladen …"
            IoBrokerClient.getJsonState(KlimaPilotAccountRepository.LEGACY_STATE_ID) { json, error ->
                IoBrokerClient.disconnect()
                val existing = json?.let { KlimaPilotAccountRegistry.fromJson(it) }
                when {
                    existing == null -> {
                        accountLoading = false
                        accountStatus = "Die vorhandene Kontenliste konnte nicht aus ioBroker gelesen werden: ${error ?: "Die Daten sind ungültig."} Die lokale Einrichtung wurde nicht verändert."
                    }
                    existing.accounts.isEmpty() -> {
                        accountLoading = false
                        accountStatus = "Im ioBroker wurde eine gültige, aber leere Kontenliste gefunden. Es sind dort keine vorhandenen Benutzerkonten vorhanden."
                    }
                    !accountRepository.replaceEmptyWithImported(existing) -> {
                        accountLoading = false
                        accountStatus = "Die lokale Kontenliste ist nicht mehr leer oder nicht lesbar. Sie wurde vorsichtshalber nicht überschrieben."
                    }
                    else -> {
                        accountRegistry = existing
                        IoBrokerAddress.store(prefs, address)
                        accountUsername = ""
                        accountPassword = ""
                        accountPasswordConfirmation = ""
                        accountLoading = false
                        accountStatus = "Vorhandene Konten geladen. Du kannst dich jetzt mit deinem bisherigen Benutzerkonto anmelden."
                    }
                }
            }
        }
    }

    fun submitAccountLogin() {
        val registry = accountRegistry
        if (registry == null) {
            accountStatus = "Die Kontenliste ist noch nicht verfügbar. Bitte erneut laden."
            return
        }
        val password = accountPassword.toCharArray()
        try {
            if (registry.accounts.isEmpty()) {
                val next = registry.createInitialAdmin(accountUsername, accountDisplayName, password)
                accountLoading = true
                saveRegistry(registry.revision, next) { saved, error ->
                    accountLoading = false
                    if (saved) {
                        val admin = next.accounts.first()
                        currentAccount = admin
                        accountAuthenticated = true
                        prefs.edit().putString("klimapilotRememberedUsername", admin.username).apply()
                        accountPassword = ""
                        accountPasswordConfirmation = ""
                        accountStatus = ""
                    } else accountStatus = "Administrator konnte nicht angelegt werden: ${error ?: "Speichern fehlgeschlagen"}"
                }
            } else {
                val account = registry.authenticate(accountUsername, password)
                if (account == null) accountStatus = "Benutzername oder Passwort ist falsch."
                else {
                    currentAccount = account
                    accountAuthenticated = true
                    prefs.edit().putString("klimapilotRememberedUsername", account.username).apply()
                    accountPassword = ""
                    accountPasswordConfirmation = ""
                    accountStatus = ""
                }
            }
        } catch (error: Exception) {
            accountStatus = error.message ?: "Anmeldung fehlgeschlagen."
        } finally {
            password.fill('\u0000')
        }
    }

    fun addAccount(username: String, displayName: String, passwordText: String, role: String) {
        val registry = accountRegistry ?: return
        val actor = currentAccount ?: return
        val password = passwordText.toCharArray()
        try {
            val next = registry.addAccount(actor, username, displayName, password, role)
            accountLoading = true
            saveRegistry(registry.revision, next) { saved, error ->
                accountLoading = false
                accountStatus = if (saved) "" else "Benutzer konnte nicht angelegt werden: ${error ?: "Speichern fehlgeschlagen"}"
            }
        } catch (error: Exception) {
            accountStatus = error.message ?: "Benutzer konnte nicht angelegt werden."
        } finally {
            password.fill('\u0000')
        }
    }

    fun resetAccountPassword(username: String, passwordText: String) {
        val registry = accountRegistry ?: return
        val actor = currentAccount ?: return
        val password = passwordText.toCharArray()
        try {
            val next = registry.resetPassword(actor, username, password)
            accountLoading = true
            saveRegistry(registry.revision, next) { saved, error ->
                accountLoading = false
                if (saved) {
                    currentAccount = next.find(actor.username)
                    accountStatus = ""
                } else accountStatus = "Passwort konnte nicht gespeichert werden: ${error ?: "Speichern fehlgeschlagen"}"
            }
        } catch (error: Exception) {
            accountStatus = error.message ?: "Passwort konnte nicht geändert werden."
        } finally {
            password.fill('\u0000')
        }
    }

    fun deleteAccount(username: String) {
        val registry = accountRegistry ?: return
        val actor = currentAccount ?: return
        try {
            val next = registry.deleteAccount(actor, username)
            accountLoading = true
            saveRegistry(registry.revision, next) { saved, error ->
                accountLoading = false
                accountStatus = if (saved) "" else "Benutzer konnte nicht gelöscht werden: ${error ?: "Speichern fehlgeschlagen"}"
            }
        } catch (error: Exception) {
            accountStatus = error.message ?: "Benutzer konnte nicht gelöscht werden."
        }
    }

    fun updateAccountFontScale(scale: Float) {
        val registry = accountRegistry ?: return
        val actor = currentAccount ?: return
        if (kotlin.math.abs(actor.fontScale - scale) < 0.001f) return
        try {
            val next = registry.updateFontScale(actor, scale)
            accountLoading = true
            saveRegistry(registry.revision, next) { saved, error ->
                accountLoading = false
                if (saved) {
                    currentAccount = next.find(actor.username)
                    accountStatus = ""
                } else {
                    accountStatus = "Schriftgröße konnte nicht gespeichert werden: ${error ?: "Speichern fehlgeschlagen"}"
                }
            }
        } catch (error: Exception) {
            accountStatus = error.message ?: "Schriftgröße konnte nicht gespeichert werden."
        }
    }

    LaunchedEffect(Unit) { loadAccounts() }
    ClimatePeerAutoSync(enabled = accountAuthenticated && currentAccount != null)
    LaunchedEffect(PeerSyncSignals.dataRevision) {
        if (PeerSyncSignals.dataRevision == 0) return@LaunchedEffect
        val savedRooms = prefs.getStringSet("rooms", null)?.toList().orEmpty()
        if (savedRooms.isNotEmpty() && savedRooms.toSet() != rooms.toSet()) { rooms.clear(); rooms.addAll(savedRooms) }
        val savedDevices = readSavedDevices()
        if (savedDevices != devices.toList()) { devices.clear(); devices.addAll(savedDevices) }
        IoBrokerAddress.saved(prefs)?.let { if (accountIoBrokerAddress.isBlank()) accountIoBrokerAddress = it }
        val loaded = accountRepository.load() as? KlimaPilotAccountLoadResult.Loaded ?: return@LaunchedEffect
        accountRegistry = loaded.registry
        currentAccount?.let { account ->
            val updated = loaded.registry.find(account.username)
            if (updated != null) currentAccount = updated
            else { currentAccount = null; accountAuthenticated = false }
        }
    }

    BackHandler(enabled = !accountAuthenticated) { }
    BackHandler(enabled = accountAuthenticated && (showSettings || showManager || showProfileManager || showAccountSettings)) {
        when {
            showManager -> { showManager = false; showSettings = true }
            showProfileManager -> { showProfileManager = false; showSettings = true }
            showAccountSettings -> { showAccountSettings = false; showSettings = true }
            else -> showSettings = false
        }
    }
    BackHandler(enabled = accountAuthenticated && !(showSettings || showManager || showProfileManager || showAccountSettings)) {
        showExitConfirm = true
    }

    CompositionLocalProvider(
        LocalDensity provides Density(
            LocalDensity.current.density,
            LocalDensity.current.fontScale * (currentAccount?.fontScale ?: 1.0f)
        )
    ) {
    // Ohne Kontenliste (neues Handy) die Einrichtung nach der Eingabe gleich fortsetzen.
    IoBrokerLoginDialog(onSaved = { if (accountRegistry == null) loadAccounts() })
    if (!accountAuthenticated || currentAccount == null) {
        KlimaPilotAccountLoginScreen(
            registry = accountRegistry,
            username = accountUsername, onUsername = { accountUsername = it },
            password = accountPassword, onPassword = { accountPassword = it },
            passwordConfirmation = accountPasswordConfirmation, onPasswordConfirmation = { accountPasswordConfirmation = it },
            displayName = accountDisplayName, onDisplayName = { accountDisplayName = it },
            loading = accountLoading,
            status = accountStatus,
            ioBrokerAddress = accountIoBrokerAddress,
            onIoBrokerAddress = { accountIoBrokerAddress = it },
            onLoadExistingAccounts = { IoBrokerLogin.retryNow(); loadExistingAccountsFromIoBroker() },
            onConnectManualAddress = { IoBrokerLogin.retryNow(); connectManualIoBrokerAddress() },
            onScanSetupQr = { scanSetupQrCode() },
            onReload = { IoBrokerLogin.retryNow(); loadAccounts() },
            onSubmit = { submitAccountLogin() }
        )
    } else if (showManager && currentAccount?.role == KlimaPilotAccount.ADMIN) {
        RoomDeviceManagerScreen(
            rooms = rooms,
            devices = devices,
            save = ::saveData,
            rename = { old, new ->
                if (selectedRoom == old) selectedRoom = new
            },
            onRemoveRoom = { removed ->
                if (selectedRoom == removed) selectedRoom = rooms.firstOrNull() ?: "Wohnzimmer"
            },
            onDeleteDevice = { device ->
                if (device.wfRacAirconId.isBlank()) null
                else try {
                    if (controller.forget(device.wfRacAirconId)) null
                    else "Die gespeicherte Kopplung konnte nicht entfernt werden. Das Gerät wurde nicht gelöscht."
                } catch (error: Exception) {
                    error.message ?: "Die Kopplung konnte nicht sicher zurückgesetzt werden. Das Gerät wurde nicht gelöscht."
                }
            },
            onResetPairing = { airconId ->
                try {
                    if (controller.forget(airconId)) null
                    else "Die gespeicherte Kopplung konnte nicht entfernt werden."
                } catch (error: Exception) {
                    error.message ?: "Die Kopplung konnte nicht sicher zurückgesetzt werden."
                }
            },
            back = { showManager = false; showSettings = true }
        )
    } else if (showProfileManager && currentAccount?.role == KlimaPilotAccount.ADMIN) {
        ClimateProfileManagerScreen(devices = devices) { showProfileManager = false; showSettings = true }
    } else if (showAccountSettings) {
        KlimaPilotAccountSettingsScreen(
            account = currentAccount!!,
            accounts = accountRegistry?.accounts.orEmpty(),
            status = accountStatus,
            onBack = { showAccountSettings = false; showSettings = true },
            onSwitchAccount = {
                prefs.edit().remove("klimapilotRememberedUsername").apply()
                currentAccount = null
                accountAuthenticated = false
                accountPassword = ""
                accountPasswordConfirmation = ""
                accountStatus = ""
                showAccountSettings = false
                showSettings = false
            },
            onAddAccount = { username, displayName, password, role -> addAccount(username, displayName, password, role) },
            onResetPassword = { username, password -> resetAccountPassword(username, password) },
            onDeleteAccount = { username -> deleteAccount(username) },
            setupQrPayload = {
                accountRegistry?.let { KlimaPilotSetupTransfer.create(it, IoBrokerAddress.saved(prefs)) }
            },
        )
    } else if (showSettings) {
        SettingsScreen(
            appVersion = appVersion,
            isAdmin = currentAccount!!.role == KlimaPilotAccount.ADMIN,
            account = currentAccount!!,
            onAirconConnectionChanged = { airconConnected = it },
            onAccountSettings = { showAccountSettings = true; showSettings = false },
            onManageRoomsDevices = { showManager = true; showSettings = false },
            onManageProfiles = { showProfileManager = true; showSettings = false },
            fontScale = currentAccount!!.fontScale,
            onFontScale = { updateAccountFontScale(it) },
            energyUnits = energyUnits,
            onFilterChanged = { filterConfig = it },
            focusUpdate = settingsFocusUpdate,
            onFocusUpdateDone = { settingsFocusUpdate = false },
            onBack = { showSettings = false; settingsFocusUpdate = false }
        )
    } else {
        MainScreen(
            selectedRoom = selectedRoom,
            rooms = orderedRooms,
            onRoomOrder = { order ->
                roomOrder = order
                prefs.edit().putString("room_order", org.json.JSONArray(order).toString()).putBoolean("tip_room_order_done", true).apply()
                showRoomOrderTip = false
            },
            showRoomOrderTip = showRoomOrderTip,
            onRoomOrderTipDone = {
                showRoomOrderTip = false
                prefs.edit().putBoolean("tip_room_order_done", true).apply()
            },
            onRoomSelect = { roomName ->
                selectedRoom = roomName
                selectedDeviceId = devices.firstOrNull { it.room == roomName }?.id ?: ""
            },
            devicesInRoom = devicesInSelectedRoom,
            allDevices = devices,
            selectedDeviceId = selectedDevice?.id ?: "",
            onDeviceSelect = { deviceId -> selectedDeviceId = deviceId },
            onRoomSwipe = { direction ->
                if (orderedRooms.size > 1) {
                    val current = orderedRooms.indexOf(selectedRoom).coerceAtLeast(0)
                    val nextRoom = orderedRooms[(current + direction + orderedRooms.size) % orderedRooms.size]
                    selectedRoom = nextRoom
                    selectedDeviceId = devices.firstOrNull { it.room == nextRoom }?.id ?: ""
                }
            },
            deviceManufacturer = if (selectedDevice != null) "Mitsubishi Heavy" else "Kein Gerät zugeordnet",
            deviceModel = selectedDevice?.model?.takeIf { it.isNotBlank() } ?: "Modell nicht hinterlegt",
            selectedDeviceName = selectedDevice?.name.orEmpty(),
            selectedDeviceSyncKey = selectedDevice?.syncDeviceKey.orEmpty(),
            airconState = currentAirconState,
            controlBusy = controlBusy,
            controlStatus = controlStatus,
            switchingTo = switchingTo,
            commandAttempt = commandAttempt,
            commandFailure = selectedDevice?.let { commandFailures[it.id] },
            onRetryCommand = {
                selectedDevice?.let { commandFailures[it.id] }?.let { failed ->
                    CommandSource.set(failed.source)
                    applyDeviceChange(failed.onComplete, failed.change)
                }
            },
            onDismissFailure = { selectedDevice?.let { commandFailures.remove(it.id) } },
            onPower = { enabled -> applyDeviceChange { it.copy(power = enabled) } },
            onTargetTemp = { value -> applyDeviceChange { it.copy(presetTemp = value.toDouble()) } },
            onMode = { selected ->
                val mapped = when (selected) {
                    "Auto" -> Mode.AUTO; "Kühlen" -> Mode.COOL; "Heizen" -> Mode.HEAT
                    "Entfeuchten" -> Mode.DRY; else -> Mode.FAN
                }
                applyDeviceChange { it.copy(power = true, mode = mapped) }
            },
            onFan = { selected ->
                val mapped = when (selected) { "Auto" -> 0; "Leise" -> 1; "Niedrig" -> 2; "Mittel" -> 3; else -> 4 }
                applyDeviceChange { it.copy(airFlow = mapped) }
            },
            onVerticalSwing = { value -> applyDeviceChange { it.copy(windUD = value) } },
            onHorizontalSwing = { value -> applyDeviceChange { it.copy(windLR = value) } },
            onThreeDAuto = { enabled -> applyDeviceChange { it.copy(entrust = enabled) } },
            onApplyProfile = { profile, onComplete ->
                applyDeviceChange(
                    change = { current ->
                        val supportsVaneLR = Codec.modelHasVaneLR(current.modelNrRaw) == true
                        current.copy(
                            power = profile.power ?: current.power,
                            mode = profile.mode?.let { Mode.valueOf(it) } ?: current.mode,
                            presetTemp = profile.targetTemp ?: current.presetTemp,
                            airFlow = profile.fanSpeed ?: current.airFlow,
                            windUD = profile.verticalSwing ?: current.windUD,
                            windLR = if (supportsVaneLR) profile.horizontalSwing ?: current.windLR else current.windLR,
                            entrust = if (supportsVaneLR) profile.threeDAuto ?: current.entrust else current.entrust
                        )
                    },
                    onComplete = onComplete
                )
            },
            airconConnected = airconConnected,
            onSettings = { showSettings = true },
            onShowEnergy = { showEnergy = true },
            todayEnergyKwh = energyUnits.firstOrNull { it.airconId == selectedDevice?.wfRacAirconId }
                ?.let { EnergyMath.todayKwh(it, currentAirconState?.runEnergyKwh, java.time.LocalDateTime.now()) },
            energyPrice = energyPrice,
            filterDueDeviceIds = filterConfig?.let { config ->
                devices.filter { device ->
                    energyUnits.firstOrNull { it.airconId == device.wfRacAirconId && device.wfRacAirconId.isNotBlank() }
                        ?.let { unit -> config.dueFilters(unit).isNotEmpty() } == true
                }.map { it.id }.toSet()
            }.orEmpty(),
            roomTemp = RoomTempUi(
                models = roomTempModels,
                reachable = roomTempReachable,
                checking = roomTempChecking,
                refresh = { if (prefs.getString("iobroker_server", null).orEmpty().isNotBlank()) roomTempChecking = true; roomTempRefresh++ },
                status = roomTempStatus,
                statusOk = roomTempStatusOk,
                clearStatus = { roomTempStatus = null; roomTempStatusOk = null; roomTempSentId = null },
                submit = { airconId, thermometer, raw ->
                    val id = "${System.currentTimeMillis()}-${(1000..9999).random()}"
                    roomTempSentId = id
                    roomTempStatusOk = null
                    roomTempStatus = "Wird übertragen …"
                    val input = org.json.JSONObject().put("id", id).put("airconId", airconId).put("thermometer", thermometer).put("raw", raw)
                    RoomTempIoBroker().send(prefs.getString("iobroker_server", null).orEmpty(), input) { ok, error ->
                        if (ok == true) roomTempStatus = "Warte auf Bestätigung vom ioBroker-Skript …"
                        else { roomTempStatus = "✗ " + (error ?: "Senden fehlgeschlagen."); roomTempStatusOk = false; roomTempSentId = null }
                        roomTempRefresh++
                    }
                },
                compare = currentAccount?.role == KlimaPilotAccount.ADMIN && RoomThermometerSettings.compare(context),
                dialogAllowed = currentAccount?.role == KlimaPilotAccount.ADMIN,
                shareData = if (currentAccount?.role == KlimaPilotAccount.ADMIN) { {
                    roomTempSentId = null
                    roomTempStatusOk = null
                    roomTempStatus = "Lerndaten werden aus ioBroker geladen …"
                    RoomTempExport.share(context, prefs.getString("iobroker_server", null).orEmpty()) { ok, message ->
                        roomTempStatus = message
                        roomTempStatusOk = ok
                    }
                } } else null,
                deleteAllHand = if (currentAccount?.role == KlimaPilotAccount.ADMIN) { airconId ->
                    val id = "${System.currentTimeMillis()}-${(1000..9999).random()}"
                    roomTempSentId = id
                    roomTempStatusOk = null
                    roomTempStatus = "Wird gelöscht …"
                    val input = org.json.JSONObject().put("id", id).put("airconId", airconId).put("deleteAllHand", true)
                    RoomTempBackup.forgetAll(context, airconId)
                    RoomTempIoBroker().send(prefs.getString("iobroker_server", null).orEmpty(), input) { ok, error ->
                        if (ok == true) roomTempStatus = "Warte auf Bestätigung vom ioBroker-Skript …"
                        else { roomTempStatus = "✗ " + (error ?: "Senden fehlgeschlagen."); roomTempStatusOk = false; roomTempSentId = null }
                        roomTempRefresh++
                    }
                } else null,
                delete = { airconId, sampleId ->
                    val id = "${System.currentTimeMillis()}-${(1000..9999).random()}"
                    roomTempSentId = id
                    roomTempStatusOk = null
                    roomTempStatus = "Wird gelöscht …"
                    val input = org.json.JSONObject().put("id", id).put("airconId", airconId).put("delete", sampleId)
                    RoomTempBackup.forget(context, airconId, sampleId)
                    RoomTempIoBroker().send(prefs.getString("iobroker_server", null).orEmpty(), input) { ok, error ->
                        if (ok == true) roomTempStatus = "Warte auf Bestätigung vom ioBroker-Skript …"
                        else { roomTempStatus = "✗ " + (error ?: "Senden fehlgeschlagen."); roomTempStatusOk = false; roomTempSentId = null }
                        roomTempRefresh++
                    }
                },
            )
        )
        if (showEnergy) EnergyDialog(devices.toList(), selectedDevice) { showEnergy = false }
        if (showExitConfirm) KlimaPilotAlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text("KlimaPilot beenden?", color = TextMain) },
            text = { Text("Die App wird geschlossen. Zeitpläne laufen weiter über ioBroker.", color = Muted) },
            confirmButton = { TextButton(onClick = { showExitConfirm = false; (context as? android.app.Activity)?.finish() }) { Text("Beenden", color = Blue) } },
            dismissButton = { TextButton(onClick = { showExitConfirm = false }) { Text("Abbrechen", color = Muted) } }
        )
    }

    // Keeps the unit list of the ioBroker energy script current (writes only on changes) and
    // fetches the recorded values for today's consumption on the main page every 5 minutes.
    val energyConfigSignature = devices.joinToString("|") { "${it.wfRacAirconId}@${it.wfRacHost}/${it.name}/${it.room}/${it.demoMode}" }
    LaunchedEffect(accountAuthenticated, energyConfigSignature, showEnergy) {
        if (!accountAuthenticated || showEnergy) return@LaunchedEffect
        val address = prefs.getString("iobroker_server", null).orEmpty()
        if (address.isBlank() || devices.none { it.wfRacAirconId.isNotBlank() }) return@LaunchedEffect
        var first = true
        var scriptChecked = false
        while (true) {
            EnergyIoBroker().exchange(address, devices.toList(), null) { result, _ ->
                result?.let {
                    EnergyIoBroker.cachePrice(context, it.priceEurPerKwh)
                    energyPrice = it.priceEurPerKwh
                    energyUnits = it.units
                }
            }
            FilterIoBroker().load(address) { result, _ -> result?.let { filterConfig = it } }
            // Brings an energy script installed by KlimaPilot up to the version shipped with the app.
            // Retried every 5 minutes until ioBroker answered: right after an app update the first try
            // often went unanswered and the new script stayed out (seen 28./29.11.2026).
            if (!scriptChecked) {
                EnergyScriptInstaller(context).install(address, updateOnly = true) { ok, message ->
                    if (ok) scriptChecked = true
                    if (!ok || !message.contains("aktuell")) EventJournal.log("ioBroker", "Skript", "beim App-Start: $message")
                }
            }
            if (first) {
                // Takes over the diagnostics switch set on the other phone.
                DiagnosticsIoBroker().load(address) { result, _ -> result?.let { AppDiagnostics.setEnabledLocal(it.enabled) } }
            }
            first = false
            AppForeground.sleep(300_000L)
        }
    }

    // Learned room temperature: every minute, and a few seconds after a reading was sent.
    LaunchedEffect(accountAuthenticated, roomTempRefresh) {
        if (!accountAuthenticated) return@LaunchedEffect
        val address = prefs.getString("iobroker_server", null).orEmpty()
        if (address.isBlank()) return@LaunchedEffect
        var waits = 0
        while (true) {
            // After sending: ask every 3 s for the script's confirmation, up to 45 s.
            if (roomTempSentId != null) delay(3_000L)
            // Copy of the readings on this phone (at most every 6 h), restores them if ioBroker lost them.
            RoomTempBackup.maybeRun(context, address)
            RoomTempIoBroker().load(address) { result, _ ->
                roomTempReachable = result != null
                roomTempChecking = false
                result?.let { models ->
                    roomTempModels = models
                    roomTempSentId?.let { sent ->
                        models.values.firstOrNull { it.input?.id == sent }?.input?.let {
                            roomTempStatusOk = it.ok
                            roomTempStatus = (if (it.ok) "✓ " else "✗ ") + it.message
                            roomTempSentId = null
                        }
                    }
                }
            }
            if (roomTempSentId != null && ++waits <= 15) continue
            if (roomTempSentId != null) {
                roomTempStatusOk = false
                roomTempStatus = "✗ Keine Bestätigung vom ioBroker-Skript. Läuft es in der aktuellen Fassung (App einmal neu starten)?"
                roomTempSentId = null
            }
            waits = 0
            AppForeground.sleep(60_000L)
        }
    }

    if (accountAuthenticated) {
        StartupUpdateCheck(
            appVersion = appVersion,
            onOpenSettings = {
                showManager = false
                showAccountSettings = false
                settingsFocusUpdate = true
                showSettings = true
            }
        )
    }
    }
}

@Composable
private fun StartupUpdateCheck(appVersion: String, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    var availableVersion by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        // Seit 0.5.125: in der Update-Kachel abschaltbar (je Handy).
        if (!StartupUpdateSetting.enabled(context)) return@LaunchedEffect
        try {
            val release = GithubUpdates.latestRelease(context)
            val installed = appVersion.split(".").map { it.toIntOrNull() ?: 0 }
            val latest = release.version.split(".").map { it.toIntOrNull() ?: 0 }
            var comparison = 0
            for (i in 0 until maxOf(installed.size, latest.size)) {
                val delta = latest.getOrElse(i) { 0 }.compareTo(installed.getOrElse(i) { 0 })
                if (delta != 0) { comparison = delta; break }
            }
            if (comparison > 0) availableVersion = release.version
        } catch (_: Exception) {
            // Bei fehlender Verbindung oder nicht erreichbarem GitHub kein Popup anzeigen.
        }
    }

    availableVersion?.let { version ->
        KlimaPilotAlertDialog(
            onDismissRequest = { availableVersion = null },
            title = { Text("KlimaPilot-Update verfügbar") },
            text = {
                Text("Version $version ist verfügbar. Du kannst das Update in den Einstellungen herunterladen.")
            },
            confirmButton = {
                TextButton(onClick = {
                    availableVersion = null
                    onOpenSettings()
                }) { Text("Zu Einstellungen") }
            },
            dismissButton = {
                TextButton(onClick = { availableVersion = null }) { Text("Später") }
            }
        )
    }
}

@Composable
private fun MainScreen(
    selectedRoom: String,
    rooms: List<String>,
    onRoomOrder: (List<String>) -> Unit = {},
    showRoomOrderTip: Boolean = false,
    onRoomOrderTipDone: () -> Unit = {},
    onRoomSelect: (String) -> Unit,
    devicesInRoom: List<UserDevice>,
    allDevices: List<UserDevice>,
    selectedDeviceId: String,
    onDeviceSelect: (String) -> Unit,
    onRoomSwipe: (Int) -> Unit,
    deviceManufacturer: String,
    deviceModel: String,
    selectedDeviceName: String,
    selectedDeviceSyncKey: String,
    airconState: AirconState?,
    controlBusy: Boolean,
    controlStatus: String,
    switchingTo: Boolean?,
    commandAttempt: Int,
    commandFailure: CommandFailure?,
    onRetryCommand: () -> Unit,
    onDismissFailure: () -> Unit,
    onPower: (Boolean) -> Unit,
    onTargetTemp: (Float) -> Unit,
    onMode: (String) -> Unit,
    onFan: (String) -> Unit,
    onVerticalSwing: (Int) -> Unit,
    onHorizontalSwing: (Int) -> Unit,
    onThreeDAuto: (Boolean) -> Unit,
    onApplyProfile: (ClimateProfile, (Boolean, String?) -> Unit) -> Unit,
    airconConnected: Boolean,
    onSettings: () -> Unit,
    onShowEnergy: () -> Unit,
    todayEnergyKwh: Double?,
    energyPrice: Double,
    filterDueDeviceIds: Set<String> = emptySet(),
    roomTemp: RoomTempUi? = null
) {
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("KLIMAPILOT", color = Blue, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
                Text(deviceManufacturer, color = TextMain, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(deviceModel, color = Muted, fontSize = 12.sp, maxLines = 1)
            }
            Icon(
                Icons.Default.Cloud,
                contentDescription = if (airconConnected) "Verbunden" else "Offline",
                tint = if (airconConnected) Green else Muted,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            IconButton(onClick = onSettings, modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Panel)) {
                Icon(Icons.Default.Settings, contentDescription = "Einstellungen", tint = TextMain)
            }
        }

        // Rooms (and units, if a room has several) stay fixed under the header.
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Hold a room and drag it sideways to change the order.
            var dragOrder by remember { mutableStateOf<List<String>?>(null) }
            var dragRoom by remember { mutableStateOf<String?>(null) }
            var dragOffset by remember { mutableFloatStateOf(0f) }
            val chipWidths = remember { mutableStateMapOf<String, Int>() }
            val roomGap = with(LocalDensity.current) { 7.dp.toPx() }
            val roomContext = LocalContext.current
            val currentRooms by rememberUpdatedState(rooms)
            val currentOnRoomOrder by rememberUpdatedState(onRoomOrder)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                (dragOrder ?: rooms).forEach { room ->
                    val dragging = dragRoom == room
                    FilterChip(
                        modifier = Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationX = if (dragging) dragOffset else 0f
                                if (dragging) { scaleX = 1.06f; scaleY = 1.06f; shadowElevation = 8f }
                            }
                            .onGloballyPositioned { chipWidths[room] = it.size.width }
                            .holdToDrag(
                                key = room,
                                onStart = {
                                    pickUpVibration(roomContext)
                                    dragOrder = currentRooms
                                    dragRoom = room
                                    dragOffset = 0f
                                },
                                onDrag = { amount ->
                                    dragOffset += amount.x
                                    val order = dragOrder?.toMutableList() ?: return@holdToDrag
                                    val index = order.indexOf(room)
                                    if (dragOffset > 0 && index < order.lastIndex) {
                                        val step = (chipWidths[order[index + 1]] ?: 0) + roomGap
                                        if (dragOffset > step / 2f) { order.add(index + 1, order.removeAt(index)); dragOffset -= step }
                                    } else if (dragOffset < 0 && index > 0) {
                                        val step = (chipWidths[order[index - 1]] ?: 0) + roomGap
                                        if (-dragOffset > step / 2f) { order.add(index - 1, order.removeAt(index)); dragOffset += step }
                                    }
                                    dragOrder = order
                                },
                                onEnd = {
                                    dragOrder?.let { if (it != currentRooms) currentOnRoomOrder(it) }
                                    dragOrder = null; dragRoom = null; dragOffset = 0f
                                }
                            ),
                        selected = selectedRoom == room,
                        onClick = { onRoomSelect(room) },
                        label = { Text(room, maxLines = 1) },
                        // Small mark while a filter of a unit in this room is due; disappears after "Gereinigt" in the settings.
                        trailingIcon = if (allDevices.any { it.room == room && it.id in filterDueDeviceIds }) {
                            { FilterDueMark(selectedRoom == room) }
                        } else null,
                        // Selected: solid blue with white text, so the shown unit is obvious at a glance.
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF1769AA),
                            selectedLabelColor = Color.White,
                            containerColor = Color(0xFFE3EEF7),
                            labelColor = Color(0xFF123B60)
                        ),
                        border = null
                    )
                }
            }
            if (showRoomOrderTip && rooms.size > 1) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0xFFE3EEF7)).padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tipp: Raum gedrückt halten und ziehen, um zu sortieren", color = Color(0xFF123B60), fontSize = 12.sp)
                    Box(Modifier.size(30.dp).clip(CircleShape).clickable(onClick = onRoomOrderTipDone), contentAlignment = Alignment.Center) {
                        Text("✕", color = Color(0xFF123B60), fontSize = 12.sp)
                    }
                }
            }
            if (devicesInRoom.size > 1) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    devicesInRoom.forEach { device ->
                        FilterChip(
                            selected = selectedDeviceId == device.id,
                            onClick = { onDeviceSelect(device.id) },
                            label = { Text(device.name, maxLines = 1, softWrap = false) },
                            trailingIcon = if (device.id in filterDueDeviceIds) {
                                { FilterDueMark(selectedDeviceId == device.id) }
                            } else null,
                            // Selected: solid blue with white text, so the shown unit is obvious at a glance.
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF1769AA),
                                selectedLabelColor = Color.White,
                                containerColor = Color(0xFFE3EEF7),
                                labelColor = Color(0xFF123B60)
                            ),
                            border = null
                        )
                    }
                }
            }
        }

        // Switching room or unit always starts at the top of the page.
        val pageScroll = rememberScrollState()
        LaunchedEffect(selectedRoom, selectedDeviceId) { pageScroll.scrollTo(0) }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .pointerInput(rooms, selectedRoom) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalDrag = 0f
                        val horizontalStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                            totalDrag += overSlop
                            change.consume()
                        }
                        if (horizontalStart != null) {
                            horizontalDrag(horizontalStart.id) { change ->
                                totalDrag += change.positionChange().x
                                change.consume()
                            }
                            if (rooms.size > 1 && totalDrag < -65f) onRoomSwipe(1)
                            else if (rooms.size > 1 && totalDrag > 65f) onRoomSwipe(-1)
                        }
                    }
                }
                .verticalScroll(pageScroll).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(8.dp))

        ClimateProfilesSection(
            deviceId = selectedDeviceId,
            syncDeviceKey = selectedDeviceSyncKey,
            devices = allDevices,
            currentState = airconState,
            onApply = onApplyProfile
        )

        AnimatedContent(
            targetState = selectedDeviceId,
            transitionSpec = {
                val forward = devicesInRoom.indexOfFirst { it.id == targetState } >= devicesInRoom.indexOfFirst { it.id == initialState }
                if (forward) (slideInHorizontally { it } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut())
                else (slideInHorizontally { -it } + fadeIn()) togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
            },
            modifier = Modifier.fillMaxWidth(),
            label = "devicePage"
        ) { deviceId ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val state = airconState
                val ready = state != null && !controlBusy
                val modeLabel = when (state?.mode) {
                    Mode.AUTO -> "Auto"
                    Mode.COOL -> "Kühlen"
                    Mode.HEAT -> "Heizen"
                    Mode.DRY -> "Entfeuchten"
                    Mode.FAN -> "Lüfter"
                    null -> "Unbekannt"
                }

                val shownDevice = devicesInRoom.firstOrNull { it.id == deviceId } ?: devicesInRoom.firstOrNull()
                TemperatureCard(
                    deviceName = shownDevice?.name ?: selectedRoom,
                    heatOffset = shownDevice?.heatOffset ?: 0.0,
                    airconId = shownDevice?.wfRacAirconId.orEmpty(),
                    roomTemp = roomTemp,
                    state = state,
                    connected = airconConnected,
                    busy = controlBusy,
                    switchingTo = switchingTo,
                    onPower = onPower,
                    onTargetTemp = onTargetTemp
                )

                Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionTitle("BETRIEBSMODUS")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val modes = listOf(
                                Triple("Auto", "✦", "Auto"),
                                Triple("Kühlen", "❄", "Kühlen"),
                                Triple("Heizen", "☼", "Heizen"),
                                Triple("Lüfter", "≋", "Lüfter"),
                                Triple("Entfeuchten", "♢", "Trocknen")
                            )
                            modes.forEach { (value, symbol, label) ->
                                ModeTile(Modifier.weight(1f), label, symbol, modeLabel == value, ready) { onMode(value) }
                            }
                        }
                    }
                }

                val fanOptions = AirflowLabels.FAN
                val vertical = AirflowLabels.VERTICAL
                val horizontal = AirflowLabels.HORIZONTAL
                val supportsHorizontal = state != null && Codec.modelHasVaneLR(state.modelNrRaw) == true
                // Lüfter und Lamellen als Bildchen mit ‹ › (seit 0.5.103).
                Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StepperControl(
                                title = "LÜFTER", labels = fanOptions, selected = state?.airFlow?.takeIf { it in fanOptions.indices },
                                enabled = ready, modifier = Modifier.weight(1f), icon = { FanLevelIcon(it) },
                                onSelect = { onFan(fanOptions[it]) },
                            )
                            StepperControl(
                                title = "VERTIKAL", labels = vertical, selected = state?.windUD?.takeIf { it in vertical.indices },
                                enabled = ready, modifier = Modifier.weight(1f), icon = { VerticalVaneIcon(it) },
                                onSelect = { onVerticalSwing(it) },
                            )
                        }
                        if (supportsHorizontal) {
                            StepperControl(
                                title = "HORIZONTAL", labels = horizontal, selected = state?.windLR?.takeIf { it in horizontal.indices },
                                enabled = ready, modifier = Modifier.fillMaxWidth(0.5f), icon = { HorizontalVaneIcon(it) },
                                onSelect = { onHorizontalSwing(it) },
                            )
                        }
                    }
                }

                if (supportsHorizontal && state != null) {
                    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("3D-Auto-Luftstrom", color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text("Verteilt die Luft im Raum", color = Muted, fontSize = 11.sp)
                            }
                            Switch(checked = state.entrust, onCheckedChange = onThreeDAuto, enabled = ready, colors = blueSwitchColors())
                        }
                    }
                }

                ScheduleSection(allDevices.firstOrNull { it.id == deviceId }, airconState)

                // The recorded consumption comes from ioBroker, so it stays visible while the unit is unreachable.
                if (state != null || todayEnergyKwh != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (todayEnergyKwh != null) {
                            CompactMetricCard(
                                Modifier.weight(1f).clickable(onClick = onShowEnergy), "Verbrauch heute",
                                "%.2f kWh".format(java.util.Locale.GERMANY, todayEnergyKwh),
                                "≈ %.2f € · antippen für Verlauf".format(java.util.Locale.GERMANY, todayEnergyKwh * energyPrice)
                            )
                        } else if (state != null) {
                            // No recording in ioBroker yet: the unit's own counter is all there is.
                            CompactMetricCard(
                                Modifier.weight(1f).clickable(onClick = onShowEnergy), "Verbrauch",
                                state.runEnergyKwh?.let { "%.2f kWh".format(java.util.Locale.GERMANY, it) } ?: "Nicht gemeldet",
                                "Seit dem Einschalten · antippen für Verlauf"
                            )
                        }
                    }
                }
                if (state != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // The compressor bit belongs to this indoor unit (room asks for heat/cold); on the shared outdoor unit the compressor may run for the other room.
                        CompactMetricCard(Modifier.weight(1f), "Raum", roomActivityLabel(state), state.errorCode?.let { "Statuscode: $it" } ?: if (state.defrosting) "Heizen pausiert kurz" else "Kein Code gemeldet")
                        CompactMetricCard(Modifier.weight(1f), "Verbindung", if (airconConnected) "Lokal" else "Getrennt", if (controlBusy) "Befehl läuft …" else "WF-RAC")
                    }
                } else {
                    Text(
                        devicesInRoom.firstOrNull { it.id == deviceId }.let { device ->
                            when {
                                device?.demoMode == true -> "Demo-Gerät wird initialisiert …"
                                device?.wfRacAirconId.isNullOrBlank() -> "Kopple das WLAN-Modul in den Geräteeinstellungen oder aktiviere dort den Testmodus."
                                controlStatus.isBlank() -> "Verbindung zur Klimaanlage wird aufgebaut …"
                                else -> "Klimaanlage im Moment nicht erreichbar. Die App versucht es alle 10 Sekunden erneut."
                            }
                        },
                        color = Muted, fontSize = 12.sp
                    )
                }
                if (controlStatus.isNotBlank()) {
                    Text(controlStatus, color = if (controlStatus.contains("fehlgeschlagen", true) || controlStatus.contains("Sicherheitsprüfung", true)) MaterialTheme.colorScheme.error else Muted, fontSize = 11.sp)
                }
            }
        }
            Spacer(Modifier.height(12.dp))
        }
    }
    CommandHint(
        busy = controlBusy, attempt = commandAttempt, failure = commandFailure,
        onRetry = onRetryCommand, onDismiss = onDismissFailure,
        modifier = Modifier.align(Alignment.BottomCenter)
    )
    }
}

@Composable
private fun TemperatureCard(
    deviceName: String,
    heatOffset: Double,
    airconId: String,
    roomTemp: RoomTempUi?,
    state: AirconState?,
    connected: Boolean,
    busy: Boolean,
    switchingTo: Boolean?,
    onPower: (Boolean) -> Unit,
    onTargetTemp: (Float) -> Unit
) {
    // Clicks only change the shown value; it is sent once the user pauses, so several
    // 0.5° steps become one command and the buttons never lock in between.
    var draftTemp by remember { mutableFloatStateOf((state?.presetTemp ?: 21.0).toFloat().coerceIn(16f, 30f)) }
    var editSeq by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    val currentBusy by rememberUpdatedState(busy)
    val currentState by rememberUpdatedState(state)
    val currentOnTargetTemp by rememberUpdatedState(onTargetTemp)
    LaunchedEffect(state?.presetTemp) {
        if (!editing) draftTemp = (state?.presetTemp ?: 21.0).toFloat().coerceIn(16f, 30f)
    }
    LaunchedEffect(editSeq) {
        if (editSeq == 0) return@LaunchedEffect
        delay(1_200)
        snapshotFlow { currentBusy }.first { !it }
        val sent = draftTemp
        currentOnTargetTemp(sent)
        // Keep the shown value until the command is through; then follow the unit again.
        if (withTimeoutOrNull(3_000) { snapshotFlow { currentBusy }.first { it } } != null) {
            snapshotFlow { currentBusy }.first { !it }
        }
        editing = false
        currentState?.presetTemp?.let { draftTemp = it.toFloat().coerceIn(16f, 30f) }
    }
    fun changeTemp(value: Float) {
        draftTemp = value.coerceIn(16f, 30f)
        editing = true
        editSeq++
    }
    Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE3EEF7))) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(deviceName, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(if (state == null) "Nicht verbunden" else if (state.power && state.defrosting) "Eingeschaltet · taut ab" else if (state.power) "Eingeschaltet" else "Ausgeschaltet", color = if (connected && state?.power == true) Blue else Muted, fontSize = 11.sp)
                }
                Text(if (connected) "● Lokal verbunden" else "○ Offline", color = if (connected) Green else Muted, fontSize = 10.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                // Tap (admin only) opens the room temperature dialog: sensor value, origin of the shown value and
                // entry of a thermometer reading for the learning in the ioBroker script.
                var showRoomTemp by remember { mutableStateOf(false) }
                val model = roomTemp?.models?.get(airconId)
                val learned = model?.learnedTemp(state?.indoorTemp)
                // The sensor sits high up in the indoor unit and reads too warm; the learned offset applies
                // when current, otherwise the fixed correction of the device.
                // Raumthermometer (Shelly) zeigt die echte Raumtemperatur, solange es sich meldet; sonst Fühler minus Korrektur.
                val sensorNow = model?.currentSensor()
                val shownIndoor = sensorNow?.temp ?: state?.indoorTemp?.let { raw -> learned ?: (raw - heatOffset) }
                Column(
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = roomTemp?.dialogAllowed == true && state?.indoorTemp != null) { showRoomTemp = true }.padding(horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text("INNEN", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    Text(shownIndoor?.let { String.format(Locale.GERMANY, "%.1f°", it) } ?: "—", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    // Luftfeuchtigkeit vom Shelly (seit 0.5.120), nur wenn frisch gemeldet – ohne Shelly nichts.
                    model?.takeIf { System.currentTimeMillis() - it.updatedAtMillis <= RoomTempModel.STALE_MS }?.sensor?.currentHumidity()?.let { h ->
                        Text("💧 " + RoomSensorReading.fmtHumidity(h), color = Muted, fontSize = 10.sp)
                    }
                    // Vergleich (nur Admin, in den Einstellungen schaltbar): was ohne Shelly angezeigt würde.
                    if (roomTemp?.compare == true && sensorNow != null && learned != null) {
                        Text(String.format(Locale.GERMANY, "gelernt %.1f° (%+.1f)", learned, learned - sensorNow.temp), color = Muted, fontSize = 9.sp)
                    }
                }
                if (showRoomTemp && roomTemp?.dialogAllowed == true) RoomTempDialog(
                    raw = state?.indoorTemp,
                    shown = shownIndoor,
                    model = model,
                    ioBrokerReachable = roomTemp?.reachable == true && airconId.isNotBlank(),
                    checking = roomTemp?.checking == true,
                    onOpen = { roomTemp?.refresh?.invoke() },
                    status = roomTemp?.status,
                    statusOk = roomTemp?.statusOk,
                    onSubmit = { thermo -> state?.indoorTemp?.let { raw -> roomTemp?.submit?.invoke(airconId, thermo, raw) } },
                    onDeleteLast = { id -> roomTemp?.delete?.invoke(airconId, id) },
                    onDeleteAllHand = roomTemp?.deleteAllHand?.let { f -> { f(airconId) } },
                    onShareData = roomTemp?.shareData,
                    onDismiss = { showRoomTemp = false; roomTemp?.clearStatus?.invoke() }
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        modifier = Modifier.size(36.dp).clip(CircleShape).clickable(enabled = state != null && draftTemp > 16f) {
                            changeTemp(draftTemp - 0.5f)
                        }, color = Panel
                    ) { Box(contentAlignment = Alignment.Center) { Text("−", color = Blue, fontSize = 23.sp) } }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        Text(if (state == null) "—" else String.format(Locale.GERMANY, "%.1f", draftTemp), color = TextMain, fontSize = 38.sp, fontWeight = FontWeight.Light)
                        Text("SOLL °C", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    }
                    Surface(
                        modifier = Modifier.size(36.dp).clip(CircleShape).clickable(enabled = state != null && draftTemp < 30f) {
                            changeTemp(draftTemp + 0.5f)
                        }, color = Panel
                    ) { Box(contentAlignment = Alignment.Center) { Text("+", color = Blue, fontSize = 21.sp) } }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("AUSSEN", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    Text(state?.outdoorTemp?.let { String.format(Locale.GERMANY, "%.1f°", it) } ?: "—", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            TemperatureSlider(
                value = draftTemp,
                enabled = state != null,
                onValueChange = { value -> draftTemp = value; editing = true },
                onValueChangeFinished = { changeTemp(draftTemp) }
            )
            Button(
                onClick = { onPower(!(state?.power ?: false)) },
                enabled = state != null && !busy,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state?.power == true) Color(0xFFD1E2F0) else Blue,
                    contentColor = if (state?.power == true) Color(0xFF123B60) else Color.White
                ),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(when {
                    switchingTo == true -> "Wird eingeschaltet …"
                    switchingTo == false -> "Wird ausgeschaltet …"
                    state?.power == true -> "Ausschalten"
                    else -> "Einschalten"
                }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ModeTile(modifier: Modifier, label: String, symbol: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(
        modifier.height(88.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) Blue else Color(0xFFF2F5F8))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (label == "Kühlen") {
                Icon(Icons.Default.AcUnit, contentDescription = null, modifier = Modifier.size(18.dp), tint = if (selected) Color.White else Muted)
            } else {
                Text(symbol, color = if (selected) Color.White else Muted, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(label, color = if (selected) Color.White else TextMain, fontSize = 9.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun CompactMetricCard(modifier: Modifier, title: String, value: String, subtitle: String) {
    Card(modifier = modifier, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = Muted, fontSize = 10.sp)
            Text(value, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(subtitle, color = Muted, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
}

@OptIn(ExperimentalMaterial3Api::class)

@Composable
private fun EnergyScriptSettingsCard(expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("klimapilot_settings", android.content.Context.MODE_PRIVATE) }
    val installer = remember { EnergyScriptInstaller(context) }
    var installing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = PanelRaised)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().clickable { onExpandedChange(!expanded) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ioBroker-Skript", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Für Energieverlauf und Zeitpläne.", color = Muted, fontSize = 11.sp)
                }
                Text(if (expanded) "⌃" else "⌄", color = Muted, fontSize = 20.sp)
            }
            if (expanded) {
                Text(
                    "KlimaPilot legt im ioBroker-JavaScript-Adapter das Skript „KlimaPilot“ an und startet es. Es zeichnet alle 5 Minuten den Verbrauch auf und führt die Zeitpläne aus. Ältere Kopien werden angehalten bzw. ersetzt. Beim App-Start wird das Skript bei Bedarf automatisch aktualisiert.",
                    color = Muted, fontSize = 12.sp
                )
                OutlinedButton(
                    onClick = {
                        installing = true
                        status = "Wird eingerichtet …"
                        installer.install(prefs.getString("iobroker_server", null).orEmpty(), updateOnly = false) { _, message ->
                            installing = false
                            status = message
                        }
                    },
                    enabled = !installing,
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) { Text("Skript in ioBroker einrichten / prüfen", fontSize = 13.sp) }
                if (status.isNotBlank()) Text(status, color = TextMain, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun IoBrokerConnectionSettingsCard(expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("klimapilot_settings", android.content.Context.MODE_PRIVATE) }
    fun initialAddress(): String {
        val configured = prefs.getString("klimapilot_iobroker_address", null)
        if (!configured.isNullOrBlank() && configured.contains("://")) {
            return configured.substringAfter("://").substringBefore("/").substringBefore("?").substringBeforeLast(":")
        }
        if (!configured.isNullOrBlank()) return configured
        val legacy = prefs.getString("iobroker_server", null)?.trim().orEmpty()
        if (legacy.startsWith("ws://") || legacy.startsWith("wss://")) {
            return legacy.substringAfter("://").substringBefore("/").substringBefore("?").substringBefore(":")
        }
        return "192.168.178.54"
    }
    fun initialPort(): String {
        val configured = prefs.getString("klimapilot_iobroker_port", null)
        if (!configured.isNullOrBlank()) return configured
        val legacy = prefs.getString("iobroker_server", null)?.trim().orEmpty()
        val authority = legacy.substringAfter("://", "")
        val explicit = authority.substringBefore("/").substringAfterLast(":", "")
        return explicit.takeIf { it.isNotBlank() } ?: "8084"
    }
    fun initialSecure(): Boolean {
        val saved = prefs.getString("klimapilot_iobroker_protocol", null)
        if (saved != null) return saved == "wss"
        return prefs.getString("iobroker_server", null)?.trim()?.startsWith("wss://") == true
    }
    var address by remember { mutableStateOf(initialAddress()) }
    var port by remember { mutableStateOf(initialPort()) }
    var secure by remember { mutableStateOf(initialSecure()) }
    var status by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val valid = address.trim().isNotBlank() && !address.contains("://") && !address.contains("/") &&
        port.toIntOrNull()?.let { it in 1..65535 } == true
    val url = (if (secure) "wss://" else "ws://") + address.trim() + ":" + (port.toIntOrNull() ?: 8084)
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = PanelRaised)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth().clickable { onExpandedChange(!expanded) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ioBroker-Verbindung", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Für die Synchronisierung deiner Klimaprofile.", color = Muted, fontSize = 11.sp)
                }
                Text(if (expanded) "⌃" else "⌄", color = Muted, fontSize = 20.sp)
            }
            if (expanded) {
            OutlinedTextField(value = address, onValueChange = { address = it.trim() }, label = { Text("IP-Adresse oder Hostname") }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), modifier = Modifier.fillMaxWidth().height(56.dp))
            OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), modifier = Modifier.fillMaxWidth().height(56.dp), isError = port.toIntOrNull()?.let { it !in 1..65535 } ?: true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !secure, onClick = { secure = false }, label = { Text("ws://") })
                FilterChip(selected = secure, onClick = { secure = true }, label = { Text("wss://") })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    if (!valid) { status = "Bitte IP-Adresse und einen gültigen Port eingeben."; return@OutlinedButton }
                    prefs.edit().putString("klimapilot_iobroker_address", address.trim())
                        .putString("klimapilot_iobroker_port", port)
                        .putString("klimapilot_iobroker_protocol", if (secure) "wss" else "ws")
                        .putString("iobroker_server", url).apply()
                    status = "Verbindungseinstellungen gespeichert."
                }, enabled = valid, modifier = Modifier.weight(1f).height(40.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("Speichern", fontSize = 13.sp) }
                Button(onClick = {
                    if (!valid) { status = "Bitte IP-Adresse und einen gültigen Port eingeben."; return@Button }
                    prefs.edit().putString("klimapilot_iobroker_address", address.trim())
                        .putString("klimapilot_iobroker_port", port)
                        .putString("klimapilot_iobroker_protocol", if (secure) "wss" else "ws")
                        .putString("iobroker_server", url).apply()
                    testing = true; status = "Verbindung wird geprüft …"
                    IoBrokerLogin.retryNow()
                    IoBrokerClient.connect(url, subscribeAll = false) { connected, message ->
                        IoBrokerClient.disconnect()
                        testing = false
                        status = if (connected) "Verbindung erfolgreich: $message" else "Verbindung fehlgeschlagen: $message"
                    }
                }, enabled = valid && !testing, modifier = Modifier.weight(1f).height(40.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text(if (testing) "Prüfe …" else "Testen", fontSize = 13.sp) }
            }
            Text(
                if (IoBrokerLogin.username.isBlank()) "ioBroker-Anmeldung: nicht hinterlegt" else "ioBroker-Anmeldung: ${IoBrokerLogin.username}",
                color = Muted, fontSize = 11.sp
            )
            OutlinedButton(onClick = { IoBrokerLogin.open() }, modifier = Modifier.fillMaxWidth()) {
                Text(if (IoBrokerLogin.username.isBlank()) "Benutzer und Passwort hinterlegen" else "Benutzer und Passwort ändern", fontSize = 13.sp)
            }
            if (status.isNotBlank()) Text(status, color = if (status.contains("fehlgeschlagen") || status.contains("Bitte")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    appVersion: String,
    isAdmin: Boolean,
    onAirconConnectionChanged: (Boolean) -> Unit,
    account: KlimaPilotAccount,
    onAccountSettings: () -> Unit,
    onManageRoomsDevices: () -> Unit,
    onManageProfiles: () -> Unit,
    fontScale: Float,
    onFontScale: (Float) -> Unit,
    energyUnits: List<EnergyUnitData> = emptyList(),
    onFilterChanged: (FilterConfig) -> Unit = {},
    focusUpdate: Boolean = false,
    onFocusUpdateDone: () -> Unit = {},
    onBack: () -> Unit
) {
    val settingsScroll = rememberScrollState()
    // Lage der Update-Kachel im Scrollbereich – sie steht nach dem Umsortieren nicht mehr zwingend unten.
    var updateTileY by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(focusUpdate) {
        if (!focusUpdate) return@LaunchedEffect
        // The update card sits at the end of the settings; wait for the layout, then scroll down.
        delay(250)
        settingsScroll.animateScrollTo(updateTileY?.coerceAtMost(settingsScroll.maxValue) ?: settingsScroll.maxValue)
        onFocusUpdateDone()
    }
    var accountExpanded by remember { mutableStateOf(false) }
    var fontSizeExpanded by remember { mutableStateOf(false) }
    var thermometersExpanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
            .background(AppBg)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().background(AppBg)
                .padding(horizontal = 20.dp).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Zurück", tint = TextMain) }
            Column {
                Text("Einstellungen", color = TextMain, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                Text("Konto und App", color = Muted, fontSize = 12.sp)
            }
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .verticalScroll(settingsScroll)
                .padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        // Kacheln per langem Drücken und Ziehen anordnen; Reihenfolge je Smartphone gespeichert.
        val (tileOrder, reorder) = rememberTileGroup(SettingsTileOrder)
        var filterExpanded by remember { mutableStateOf(false) }
        var notificationsExpanded by remember { mutableStateOf(false) }
        val adminOnly = setOf("rooms", "profiles", "schedules", "thermometers")
        val visibleTiles = tileOrder.filter { isAdmin || it !in adminOnly }
        visibleTiles.forEach { tile ->
            key(tile) {
                ReorderableTile(
                    tile = tile, state = reorder, visible = visibleTiles,
                    onMove = { from, to -> swapTiles(tileOrder, from, to) },
                    onDone = { SettingsTileOrder.save(context, tileOrder.toList()) },
                    onPlaced = { y -> if (tile == "update") updateTileY = y },
                ) {
                    when (tile) {
                        "account" -> {
                            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = PanelRaised)) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(Modifier.fillMaxWidth().clickable { accountExpanded = !accountExpanded }, verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Benutzerkonto", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            Text("${account.displayName} · ${if (isAdmin) "Administrator" else "Benutzer"}", color = Muted, fontSize = 11.sp)
                                        }
                                        Text(if (accountExpanded) "⌃" else "⌄", color = Muted, fontSize = 20.sp)
                                    }
                                    if (accountExpanded) {
                                        OutlinedButton(onClick = onAccountSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                            Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(7.dp))
                                            Text("Benutzerkonto und Benutzerwechsel", fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }
                        "rooms" -> {
                        Button(
                            onClick = onManageRoomsDevices,
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null)
                            Spacer(Modifier.width(9.dp))
                            Text("Räume & Geräte verwalten", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        }
                        "profiles" -> {
                        Button(onClick = onManageProfiles, modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                            Icon(Icons.Default.Tune, contentDescription = null)
                            Spacer(Modifier.width(9.dp))
                            Text("Klimaprofile verwalten", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        }
                        "font" -> {
                            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = PanelRaised)) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(Modifier.fillMaxWidth().clickable { fontSizeExpanded = !fontSizeExpanded }, verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Schriftgröße", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            Text("Aktuell: ${(fontScale * 100).toInt()}%", color = Muted, fontSize = 11.sp)
                                        }
                                        Text(if (fontSizeExpanded) "⌃" else "⌄", color = Muted, fontSize = 20.sp)
                                    }
                                    if (fontSizeExpanded) {
                                        Text("Wird lokal in deinem Benutzerkonto auf diesem Gerät gespeichert.", color = Muted, fontSize = 12.sp)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            listOf(0.85f to "Klein", 1.0f to "Normal", 1.15f to "Groß", 1.30f to "Sehr groß", 1.50f to "Max.").forEach { (scale, label) ->
                                                val selected = kotlin.math.abs(fontScale - scale) < 0.01f
                                                Column(
                                                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                                                        .clickable { onFontScale(scale) }
                                                        .padding(vertical = 8.dp, horizontal = 2.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally
                                                ) {
                                                    Text(label, fontSize = 10.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else TextMain, textAlign = TextAlign.Center)
                                                    Text("${(scale * 100).toInt()}%", fontSize = 11.sp,
                                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else TextMain)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        "schedules" -> {
                        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = PanelRaised)) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ScheduleSettingsContent()
                            }
                        }
                        }
                        // For every account: each phone decides on its own notifications; filter state is shared.
                        "filter" -> FilterSettingsCard(energyUnits, expanded = filterExpanded, onExpandedChange = { filterExpanded = it }, onChanged = onFilterChanged)
                        "notifications" -> NotificationSettingsCard(expanded = notificationsExpanded, onExpandedChange = { notificationsExpanded = it })
                        "thermometers" -> RoomThermometerSettingsCard(energyUnits, expanded = thermometersExpanded, onExpandedChange = { thermometersExpanded = it })
                        "system" -> SystemSettingsCard(isAdmin)
                        "update" -> GithubUpdateCard(appVersion)
                        "changelog" -> ChangelogCard()
                    }
                }
            }
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().height(44.dp), shape = RoundedCornerShape(16.dp)) {
            Text("Zurück zur Klimaübersicht", fontSize = 13.sp)
        }
        }
    }
}


/**
 * Groups the rarely used technical settings (ioBroker connection, script, diagnostics, pairing)
 * in one collapsible card. The inner cards keep their own expand state while the group is open.
 */
@Composable
private fun SystemSettingsCard(isAdmin: Boolean) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var ioBrokerExpanded by rememberSaveable { mutableStateOf(false) }
    var energyExpanded by rememberSaveable { mutableStateOf(false) }
    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
    // Gleiche Farbe wie die übrigen Einstellungskacheln; die inneren Kacheln bekommen einen feinen Rand.
    val innerFrame = Modifier.border(1.dp, Color(0xFFC3D6E8), RoundedCornerShape(18.dp))
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = PanelRaised)
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Systemeinstellungen", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        if (isAdmin) "ioBroker, Skript, Diagnose, Geräte koppeln" else "Geräte koppeln",
                        color = Muted, fontSize = 11.sp
                    )
                }
                Text(if (expanded) "⌃" else "⌄", color = Muted, fontSize = 20.sp)
            }
            if (expanded) {
                // Innere Kacheln ebenfalls per langem Drücken und Ziehen verschiebbar.
                val (systemOrder, systemReorder) = rememberTileGroup(SystemTileOrder)
                val adminTiles = setOf("iobroker", "script", "diagnostics")
                val visibleSystem = systemOrder.filter { isAdmin || it !in adminTiles }
                visibleSystem.forEach { tile ->
                    key(tile) {
                        ReorderableTile(
                            tile = tile, state = systemReorder, visible = visibleSystem, gap = 10.dp,
                            onMove = { from, to -> swapTiles(systemOrder, from, to) },
                            onDone = { SystemTileOrder.save(context, systemOrder.toList()) },
                        ) {
                            Box(innerFrame) {
                                when (tile) {
                                    "iobroker" -> IoBrokerConnectionSettingsCard(expanded = ioBrokerExpanded, onExpandedChange = { ioBrokerExpanded = it })
                                    "script" -> EnergyScriptSettingsCard(expanded = energyExpanded, onExpandedChange = { energyExpanded = it })
                                    "diagnostics" -> DiagnosticsSettingsCard(expanded = diagnosticsExpanded, onExpandedChange = { diagnosticsExpanded = it })
                                    "pairing" -> ClimatePairingSettingsCard()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


/**
 * Temperature slider that only moves when the round knob itself is grabbed. A swipe that starts
 * elsewhere on the bar is left to the room swipe, and a tap on the bar changes nothing.
 */
@Composable
private fun TemperatureSlider(value: Float, enabled: Boolean, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit) {
    val min = 16f
    val max = 30f
    val currentValue by rememberUpdatedState(value)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    var dragging by remember { mutableStateOf(false) }
    val knobRadius = if (dragging) 13.dp else 11.dp
    Canvas(
        Modifier.fillMaxWidth().height(32.dp).pointerInput(Unit) {
            val pad = 14.dp.toPx()
            val grab = 26.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!currentEnabled) return@awaitEachGesture
                val width = size.width - 2 * pad
                val knobX = pad + (currentValue - min) / (max - min) * width
                if (kotlin.math.abs(down.position.x - knobX) > grab) return@awaitEachGesture
                // Grabbed the knob: from now on this gesture belongs to the slider.
                down.consume()
                dragging = true
                var last = currentValue
                drag(down.id) { change ->
                    change.consume()
                    val raw = min + ((change.position.x - pad) / width).coerceIn(0f, 1f) * (max - min)
                    val stepped = (raw * 2f).roundToInt() / 2f
                    if (stepped != last) { last = stepped; currentOnChange(stepped) }
                }
                dragging = false
                currentOnFinished()
            }
        }
    ) {
        val pad = 14.dp.toPx()
        val width = size.width - 2 * pad
        val y = size.height / 2
        val fraction = ((value - min) / (max - min)).coerceIn(0f, 1f)
        val knobX = pad + fraction * width
        val track = 6.dp.toPx()
        val active = if (enabled) Blue else Muted
        drawLine(Color(0xFFC8D8E6), androidx.compose.ui.geometry.Offset(pad, y), androidx.compose.ui.geometry.Offset(pad + width, y), strokeWidth = track, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(active, androidx.compose.ui.geometry.Offset(pad, y), androidx.compose.ui.geometry.Offset(knobX, y), strokeWidth = track, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        // One dot per whole degree.
        for (degree in 17 until 30) {
            val x = pad + (degree - min) / (max - min) * width
            drawCircle(if (x <= knobX) Color.White.copy(alpha = 0.7f) else active.copy(alpha = 0.45f), radius = 1.5.dp.toPx(), center = androidx.compose.ui.geometry.Offset(x, y))
        }
        drawCircle(Color.White, radius = knobRadius.toPx() + 2.dp.toPx(), center = androidx.compose.ui.geometry.Offset(knobX, y))
        drawCircle(active, radius = knobRadius.toPx(), center = androidx.compose.ui.geometry.Offset(knobX, y))
    }
}

/** What this room's indoor unit is doing: asking for heat/cold, pausing, defrosting or off. */
internal fun roomActivityLabel(state: AirconState): String = when {
    !state.power -> "Aus"
    state.defrosting -> "Taut ab"
    !state.compressorRunning -> "Pause"
    state.mode == Mode.HEAT -> "Heizt gerade"
    state.mode == Mode.COOL -> "Kühlt gerade"
    state.mode == Mode.DRY -> "Entfeuchtet"
    else -> "Aktiv"
}

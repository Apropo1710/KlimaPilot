package de.klimapilot.app

import android.app.Activity
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.zxing.common.BitMatrix
import de.klimapilot.app.sync.ClimatePairingAcknowledgement
import de.klimapilot.app.sync.ClimatePairingInvitation
import de.klimapilot.app.sync.ClimatePairingQrCode
import de.klimapilot.app.sync.ClimatePairingResponse
import de.klimapilot.app.sync.ClimatePairingSessionController
import de.klimapilot.app.sync.ClimatePairingTcpChannel
import de.klimapilot.app.sync.ClimatePeerIdentityStore
import de.klimapilot.app.sync.ClimateTrustedPeerStore
import de.klimapilot.app.sync.ClimateWifiListenerAddressSelector
import java.net.Inet4Address

@Composable
internal fun ClimatePairingSettingsCard() {
    val context = LocalContext.current
    val identityStore = remember { ClimatePeerIdentityStore() }
    val trustedStore = remember(context) { ClimateTrustedPeerStore(context) }
    val invitationFactory = remember(identityStore) { ClimatePairingInvitation(identityStore) }
    val responseFactory = remember(identityStore) { ClimatePairingResponse(identityStore) }
    var controller by remember { mutableStateOf<ClimatePairingSessionController?>(null) }
    var localFingerprint by remember { mutableStateOf<String?>(null) }
    var displayName by remember { mutableStateOf(LocalDeviceName.get(context)) }
    var qrPayload by remember { mutableStateOf<String?>(null) }
    var scannedInvitationPayload by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<ClimatePairingSessionController.PendingConfirmation?>(null) }
    var listener by remember { mutableStateOf<ClimatePairingTcpChannel.Listener?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ein Gerät zeigt den QR-Code, das andere scannt ihn.") }
    var expanded by remember { mutableStateOf(false) }

    fun getController(): ClimatePairingSessionController {
        controller?.let { return it }
        val identity = identityStore.getOrCreateIdentity()
        localFingerprint = identity.fingerprint
        return ClimatePairingSessionController(
            localPeerId = identity.peerId,
            trustedPeerStore = trustedStore,
            createInvitation = { throw IllegalStateException("Der WLAN-Rückkanal muss vor der Einladung gestartet werden.") },
            createResponse = { invitation, now -> responseFactory.create(invitation, now) }
        ).also { controller = it }
    }

    fun closeListener() {
        listener?.close()
        listener = null
    }

    fun cancelSession(message: String) {
        closeListener()
        controller?.cancel()
        qrPayload = null
        scannedInvitationPayload = null
        pending = null
        busy = false
        status = message
    }

    fun findWifi(): Pair<Network, Inet4Address> {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
            ?: throw IllegalStateException("Android-Netzwerkverwaltung ist nicht verfügbar.")
        val candidates = connectivity.allNetworks.toList().sortedBy { if (it == connectivity.activeNetwork) 0 else 1 }
        for (network in candidates) {
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) continue
            val props = connectivity.getLinkProperties(network) ?: continue
            val iface = props.interfaceName ?: continue
            val address = ClimateWifiListenerAddressSelector.select(iface, props.linkAddresses.map { it.address })
            if (address is Inet4Address && !address.isLinkLocalAddress && address.isSiteLocalAddress) return network to address
        }
        throw IllegalStateException("Kein privates IPv4-WLAN gefunden. Bitte beide Smartphones mit demselben WLAN verbinden.")
    }

    fun startInvitation() {
        runCatching {
            closeListener()
            val (network, address) = findWifi()
            val channel = ClimatePairingTcpChannel.openListener(address)
            listener = channel
            val active = getController()
            val invitation = invitationFactory.create(channel.host, channel.port)
            qrPayload = active.startOutgoingInvitation(invitation)
            pending = null
            busy = true
            status = "Warte auf das andere Gerät …"
            Thread({
                @Suppress("UNUSED_VARIABLE") val selectedWifiNetwork = network
                try {
                    channel.acceptOnce { responsePayload ->
                        val confirmation = active.prepareOutgoingResponse(responsePayload)
                            ?: throw IllegalArgumentException("Die signierte Antwort ist ungültig oder gehört nicht zu dieser Einladung.")
                        active.confirmOutgoingResponseAndCreateAcknowledgement(
                            confirmation = confirmation,
                            displayName = LocalDeviceName.PAIRING_PLACEHOLDER,
                            createAcknowledgement = { response, now ->
                                ClimatePairingAcknowledgement.create(identityStore, response, now).toPayload()
                            }
                        )
                    }
                    busy = false
                    qrPayload = null
                    status = "Gerät erfolgreich gekoppelt."
                PeerSyncSignals.pairingRevision++
                    closeListener()
                } catch (error: Exception) {
                    busy = false
                    qrPayload = null
                    status = error.message ?: "Pairing-Rückkanal fehlgeschlagen."
                    closeListener()
                    active.cancel()
                }
            }, "KlimaPilot-Pairing-Listener").apply { isDaemon = true; start() }
        }.onFailure { error ->
            closeListener()
            busy = false
            status = error.message ?: "Einladung konnte nicht gestartet werden."
        }
    }

    fun startScan() {
        val activity = context as? Activity
        if (activity == null) {
            status = "Der QR-Scanner kann in diesem Kontext nicht geöffnet werden."
            return
        }
        busy = true
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        runCatching { GmsBarcodeScanning.getClient(activity, options).startScan() }
            .onSuccess { task ->
                task.addOnSuccessListener { barcode ->
                    busy = false
                    val raw = barcode.rawValue
                    if (raw.isNullOrBlank()) {
                        status = "Der QR-Code enthält keine lesbaren Daten."
                        return@addOnSuccessListener
                    }
                    scannedInvitationPayload = raw
                    val confirmation = getController().prepareIncomingInvitation(raw)
                    if (confirmation == null) {
                        status = "Der QR-Code ist ungültig, abgelaufen oder gehört zu einer aktiven Sitzung."
                    } else {
                        pending = confirmation
                        qrPayload = null
                        status = "Tippe auf „Koppeln“, um die Geräte zu verbinden."
                    }
                }.addOnCanceledListener {
                    busy = false
                    status = "QR-Scan abgebrochen."
                }.addOnFailureListener { error ->
                    busy = false
                    status = error.message ?: "QR-Scanner konnte nicht gestartet werden."
                }
            }
            .onFailure { error ->
                busy = false
                status = error.message ?: "QR-Scanner ist nicht verfügbar."
            }
    }

    fun confirmPairing() {
        val confirmation = pending ?: return
        busy = true
        status = "Geräte werden gekoppelt …"
        Thread({
            try {
                val (network, _) = findWifi()
                val active = getController()
                val response = active.confirmIncomingInvitation(confirmation, LocalDeviceName.PAIRING_PLACEHOLDER)
                val invitation = ClimatePairingInvitation.parseAndVerify(
                    scannedInvitationPayload ?: throw IllegalStateException("Die Einladungssitzung ist nicht verfügbar.")
                ) ?: throw IllegalStateException("Die Einladungssitzung ist abgelaufen.")
                val acknowledgement = ClimatePairingTcpChannel.exchange(
                    network.socketFactory, invitation.pairingHost, invitation.pairingPort, response
                )
                active.acknowledgeIncomingInvitation(acknowledgement)
                pending = null
                busy = false
                status = "Gerät erfolgreich gekoppelt."
                PeerSyncSignals.pairingRevision++
            } catch (error: Exception) {
                getController().cancel()
                pending = null
                busy = false
                status = error.message ?: "Kopplung fehlgeschlagen. Es wurde kein Erfolg gespeichert."
            }
        }, "KlimaPilot-Pairing-Client").apply { isDaemon = true; start() }
    }

    DisposableEffect(Unit) {
        onDispose { closeListener(); controller?.cancel() }
    }

    val qrBitmap = remember(qrPayload) {
        qrPayload?.let { payload -> runCatching { ClimatePairingQrCode.encode(payload, 640).toBitmap() }.getOrNull() }
    }
    val colors = MaterialTheme.colorScheme
    val panel = androidx.compose.ui.graphics.Color(0xFFE3EEF7)
    val muted = androidx.compose.ui.graphics.Color(0xFF63748A)
    val textMain = androidx.compose.ui.graphics.Color(0xFF172334)
    // Liste neu lesen nach Koppeln/Entfernen und wenn ein Partner seinen Namen geschickt hat.
    val pairedPeers = remember(PeerSyncSignals.pairingRevision, PeerSyncSignals.peerNamesRevision, trustedStore) { trustedStore.trustedPeers() }
    val pairedCount = pairedPeers.size
    var removeCandidate by remember { mutableStateOf<ClimateTrustedPeerStore.TrustedPeer?>(null) }
    // Keep the card open while a pairing session is running.
    val open = expanded || pending != null || qrBitmap != null || busy
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = panel)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable { expanded = !open }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Geräte koppeln", color = textMain, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Text("Gekoppelte Geräte: $pairedCount", color = muted, fontSize = 11.sp)
                }
                Text(if (open) "⌃" else "⌄", color = muted, fontSize = 20.sp)
            }
            if (open) {
            OutlinedTextField(value = displayName, onValueChange = { displayName = it.take(LocalDeviceName.MAX_LENGTH); LocalDeviceName.set(context, displayName) }, label = { Text("Name dieses Geräts") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (pending != null) {
                Text("Mit diesem Gerät koppeln?", color = textMain, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { confirmPairing() }, enabled = !busy && displayName.isNotBlank(), modifier = Modifier.weight(1f)) { Text(if (busy) "Kopple …" else "Koppeln") }
                    OutlinedButton(onClick = { cancelSession("Pairing abgebrochen. Es wurde kein Gerät gespeichert.") }) { Text("Abbrechen") }
                }
            } else if (qrBitmap != null) {
                Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "KlimaPilot-Pairing-QR-Code", modifier = Modifier.size(240.dp).align(Alignment.CenterHorizontally), contentScale = ContentScale.Fit)
                Text("Mit dem anderen Gerät scannen. Gültig 2 Minuten.", color = muted, fontSize = 11.sp)
                OutlinedButton(onClick = { cancelSession("Pairing abgebrochen.") }, modifier = Modifier.fillMaxWidth()) { Text("Pairing abbrechen") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startInvitation() }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("QR-Code anzeigen", textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
                    OutlinedButton(onClick = { startScan() }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("QR-Code scannen") }
                }
            }
            Text(status, color = if (status.contains("ungültig") || status.contains("fehlgeschlagen") || status.contains("abgebrochen")) MaterialTheme.colorScheme.error else muted, fontSize = 11.sp)
            // Gekoppelte Geräte (seit 0.5.120): einzeln entfernbar, nach Rückfrage.
            if (pairedPeers.isNotEmpty()) {
                Text("Gekoppelt", color = textMain, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                pairedPeers.forEach { peer ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(peer.displayName, color = textMain, fontSize = 13.sp)
                            Text(peer.fingerprint.take(19) + " …", color = muted, fontSize = 10.sp)
                        }
                        OutlinedButton(onClick = { removeCandidate = peer }, enabled = !busy) { Text("Entfernen") }
                    }
                }
            }
            }
        }
    }
    removeCandidate?.let { peer ->
        KlimaPilotAlertDialog(
            onDismissRequest = { removeCandidate = null },
            title = { Text("Gerät entfernen?") },
            text = {
                Text(
                    "„${peer.displayName}“ wird nicht mehr mit diesem Handy synchronisiert. " +
                        "Auf dem anderen Handy bitte dieses Gerät ebenfalls entfernen. Neu koppeln geht jederzeit per QR-Code.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(onClick = {
                    val removed = trustedStore.revokePeer(peer.peerId)
                    status = if (removed) "„${peer.displayName}“ entfernt." else "Entfernen hat nicht geklappt."
                    removeCandidate = null
                    PeerSyncSignals.pairingRevision++
                }) { Text("Entfernen") }
            },
            dismissButton = { OutlinedButton(onClick = { removeCandidate = null }) { Text("Abbrechen") } }
        )
    }
}

private fun BitMatrix.toBitmap(): Bitmap {
    val pixels = IntArray(width * height) { index ->
        val x = index % width
        val y = index / width
        if (this[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

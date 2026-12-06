package de.klimapilot.app.sync

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Negativfälle der Kopplung (seit 0.5.120): Abbruch, Zeitüberschreitung, Verbindungsverlust,
 * ungültige und wiederholte Nachrichten sowie das Entfernen gekoppelter Geräte.
 * Grundregel in allen Fällen: Es wird kein Gerät gespeichert, das nicht vollständig gekoppelt ist.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClimatePairingNegativeCasesTest {
    private lateinit var storeA: ClimateTrustedPeerStore
    private lateinit var storeB: ClimateTrustedPeerStore
    private lateinit var pairA: KeyPair
    private lateinit var pairB: KeyPair
    private lateinit var controllerA: ClimatePairingSessionController
    private lateinit var controllerB: ClimatePairingSessionController
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        listOf("klimapilot_neg_peers_a", "klimapilot_neg_peers_b").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        storeA = ClimateTrustedPeerStore(context, "klimapilot_neg_peers_a")
        storeB = ClimateTrustedPeerStore(context, "klimapilot_neg_peers_b")
        pairA = newPair()
        pairB = newPair()
        controllerA = controller(pairA, "A", storeA)
        controllerB = controller(pairB, "B", storeB)
    }

    // ---- Ungültige Nachrichten -------------------------------------------------------------

    @Test
    fun garbageInvitationsAreRejected() {
        val bad = listOf("", "   ", "kein json", "{}", "[1,2,3]", "{\"v\":1}", "x".repeat(10_000))
        bad.forEach { assertNull("Einladung „${it.take(20)}“ angenommen", controllerB.prepareIncomingInvitation(it, now)) }
        assertTrue(storeB.trustedPeers().isEmpty())
    }

    @Test
    fun tamperedInvitationIsRejected() {
        val payload = controllerA.createOutgoingInvitation(now)
        val json = JSONObject(payload)
        // Fremder Schlüssel in der Einladung, Signatur bleibt die alte.
        json.put("publicKey", publicKey(pairB))
        assertNull(controllerB.prepareIncomingInvitation(json.toString(), now))
        assertTrue(storeB.trustedPeers().isEmpty())
    }

    @Test
    fun ownInvitationCannotBeAccepted() {
        val payload = controllerA.createOutgoingInvitation(now)
        val selfController = controller(pairA, "A", storeA)
        assertNull(selfController.prepareIncomingInvitation(payload, now))
        assertTrue(storeA.trustedPeers().isEmpty())
    }

    @Test
    fun garbageAndTamperedResponsesAreRejected() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        val response = controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)

        listOf("", "kein json", "{}", "x".repeat(10_000)).forEach {
            assertNull(controllerA.prepareOutgoingResponse(it, now + 2))
        }
        val tampered = JSONObject(response).apply { put("created", getLong("created") + 1) }.toString()
        assertNull(controllerA.prepareOutgoingResponse(tampered, now + 2))
        assertTrue(storeA.trustedPeers().isEmpty())

        // Die echte Antwort geht danach noch durch – die Sitzung wurde nicht zerstört.
        assertTrue(controllerA.prepareOutgoingResponse(response, now + 3) != null)
    }

    @Test
    fun responseForAnotherInvitationIsRejected() {
        val first = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(first, now)!!
        val oldResponse = controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        controllerA.cancel()
        controllerB.cancel()

        controllerA.createOutgoingInvitation(now + 10)
        assertNull(controllerA.prepareOutgoingResponse(oldResponse, now + 11))
        assertTrue(storeA.trustedPeers().isEmpty())
    }

    @Test
    fun garbageAcknowledgementLeavesResponderUntrusted() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        listOf("", "kein json", "{}", "x".repeat(10_000)).forEach { ack ->
            assertFalse(runCatching { controllerB.acknowledgeIncomingInvitation(ack, now + 2) }.isSuccess)
        }
        assertTrue(storeB.trustedPeers().isEmpty())
    }

    // ---- Wiederholte Nachrichten -----------------------------------------------------------

    @Test
    fun repeatedAcknowledgementAfterSuccessChangesNothing() {
        val ack = completePairing()
        assertEquals(1, storeB.trustedPeers().size)
        assertFalse(runCatching { controllerB.acknowledgeIncomingInvitation(ack, now + 5) }.isSuccess)
        assertEquals(1, storeB.trustedPeers().size)
        assertEquals(1, storeA.trustedPeers().size)
    }

    @Test
    fun repeatedPairingOfSameDeviceDoesNotDuplicate() {
        completePairing()
        controllerA.cancel(); controllerB.cancel()
        completePairing(start = now + 1_000)
        assertEquals(1, storeA.trustedPeers().size)
        assertEquals(1, storeB.trustedPeers().size)
    }

    // ---- Zeitüberschreitung ----------------------------------------------------------------

    @Test
    fun inviterRejectsResponseAfterInvitationExpired() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        val response = controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        val review = controllerA.prepareOutgoingResponse(response, now + 2)!!
        assertFalse(runCatching {
            controllerA.confirmOutgoingResponseAndCreateAcknowledgement(
                review, "Telefon B", { r, ts -> ack(r, ts) }, nowMillis = now + 120_001
            )
        }.isSuccess)
        assertTrue(storeA.trustedPeers().isEmpty())
    }

    @Test
    fun responderRejectsAcknowledgementAfterInvitationExpired() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        val response = controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        val review = controllerA.prepareOutgoingResponse(response, now + 2)!!
        val ackPayload = controllerA.confirmOutgoingResponseAndCreateAcknowledgement(
            review, "Telefon B", { r, ts -> ack(r, ts) }, nowMillis = now + 3
        )
        assertFalse(runCatching { controllerB.acknowledgeIncomingInvitation(ackPayload, now + 120_001) }.isSuccess)
        assertTrue(storeB.trustedPeers().isEmpty())
    }

    @Test
    fun responderCannotConfirmExpiredInvitation() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        assertFalse(runCatching { controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 120_001) }.isSuccess)
        assertTrue(storeB.trustedPeers().isEmpty())
    }

    // ---- Abbruch ---------------------------------------------------------------------------

    @Test
    fun inviterCancelBeforeConfirmStoresNothing() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        val response = controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        val review = controllerA.prepareOutgoingResponse(response, now + 2)!!
        controllerA.cancel()
        assertFalse(runCatching {
            controllerA.confirmOutgoingResponseAndCreateAcknowledgement(review, "Telefon B", { r, ts -> ack(r, ts) }, nowMillis = now + 3)
        }.isSuccess)
        assertTrue(storeA.trustedPeers().isEmpty())
        // Nach dem Abbruch ist eine neue Sitzung möglich.
        controllerA.createOutgoingInvitation(now + 10)
    }

    @Test
    fun failingAcknowledgementSigningStoresNothing() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        val response = controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        val review = controllerA.prepareOutgoingResponse(response, now + 2)!!
        assertFalse(runCatching {
            controllerA.confirmOutgoingResponseAndCreateAcknowledgement(review, "Telefon B", { _, _ -> throw IllegalStateException("Keystore") }, nowMillis = now + 3)
        }.isSuccess)
        assertTrue(storeA.trustedPeers().isEmpty())
    }

    // ---- Verbindungsverlust (Rahmen auf Loopback) ------------------------------------------

    @Test
    fun inviterCreatesNoAcknowledgementWhenConnectionDropsBeforeResponse() {
        var called = false
        val error = serveOnLoopback({ called = true; "ack" }) { socket -> socket.close() }
        assertTrue(error is IOException)
        assertFalse("ACK darf ohne Antwort nicht erzeugt werden", called)
    }

    @Test
    fun inviterRejectsOversizedAndEmptyFrames() {
        listOf(0, 5_000, -1).forEach { length ->
            var called = false
            val error = serveOnLoopback({ called = true; "ack" }) { socket ->
                DataOutputStream(socket.getOutputStream()).apply { writeInt(length); flush() }
                socket.close()
            }
            assertTrue("Länge $length", error is IOException)
            assertFalse(called)
        }
    }

    @Test
    fun inviterRejectsTruncatedFrame() {
        var called = false
        val error = serveOnLoopback({ called = true; "ack" }) { socket ->
            DataOutputStream(socket.getOutputStream()).apply { writeInt(100); write(ByteArray(10) { 'a'.code.toByte() }); flush() }
            socket.close()
        }
        assertTrue(error is IOException)
        assertFalse(called)
    }

    @Test
    fun responderGetsErrorWhenInviterDropsWithoutAcknowledgement() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { server.accept().use { s -> s.getInputStream().read(ByteArray(64)) } }
            val result = Socket(InetAddress.getLoopbackAddress(), server.localPort).use {
                runCatching { ClimatePairingTcpChannel.exchangeConnected(it, "antwort") }
            }
            assertTrue(result.exceptionOrNull() is IOException)
        } finally {
            server.close(); executor.shutdownNow()
        }
    }

    @Test
    fun responderStaysUntrustedWhenAcknowledgementNeverArrives() {
        val invitation = controllerA.createOutgoingInvitation(now)
        val pending = controllerB.prepareIncomingInvitation(invitation, now)!!
        controllerB.confirmIncomingInvitation(pending, "Telefon A", now + 1)
        // Verbindung bricht ab → App ruft cancel(); die Einladung ist danach verbraucht.
        controllerB.cancel()
        assertTrue(storeB.trustedPeers().isEmpty())
        assertNull(controllerB.prepareIncomingInvitation(invitation, now + 2))
    }

    // ---- Entfernen -------------------------------------------------------------------------

    @Test
    fun revokeRemovesTrustAndAllowsNewPairing() {
        completePairing()
        val peer = storeA.trustedPeers().single()
        assertTrue(storeA.revokePeer(peer.peerId))
        assertTrue(storeA.trustedPeers().isEmpty())
        assertFalse(storeA.isTrusted(peer.peerId, peer.publicKeyBase64))
        assertFalse("zweites Entfernen", storeA.revokePeer(peer.peerId))
        assertFalse("ungültige Kennung", storeA.revokePeer("kein-hex"))
        assertEquals("anderes Handy unverändert", 1, storeB.trustedPeers().size)

        controllerA.cancel(); controllerB.cancel()
        completePairing(start = now + 1_000)
        assertEquals(1, storeA.trustedPeers().size)
    }

    // ---- Hilfen ----------------------------------------------------------------------------

    /** Kompletter Ablauf; gibt das ACK zurück. */
    private fun completePairing(start: Long = now): String {
        val invitation = controllerA.createOutgoingInvitation(start)
        val pending = controllerB.prepareIncomingInvitation(invitation, start)!!
        val response = controllerB.confirmIncomingInvitation(pending, "Telefon A", start + 1)
        val review = controllerA.prepareOutgoingResponse(response, start + 2)!!
        val ackPayload = controllerA.confirmOutgoingResponseAndCreateAcknowledgement(
            review, "Telefon B", { r, ts -> ack(r, ts) }, nowMillis = start + 3
        )
        controllerB.acknowledgeIncomingInvitation(ackPayload, start + 4)
        return ackPayload
    }

    private fun serveOnLoopback(createAck: (String) -> String, client: (Socket) -> Unit): Throwable? {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Throwable?> {
                server.accept().use { s -> runCatching { ClimatePairingTcpChannel.serveAccepted(s, createAck) }.exceptionOrNull() }
            }
            Socket(InetAddress.getLoopbackAddress(), server.localPort).use(client)
            return served.get(15, TimeUnit.SECONDS)
        } finally {
            server.close(); executor.shutdownNow()
        }
    }

    private fun ack(response: ClimatePairingResponse.Response, ts: Long): String {
        val unsigned = ClimatePairingAcknowledgement.Acknowledgement(
            sessionId = response.sessionId,
            inviterPeerId = peerId(pairA),
            responderPeerId = response.responderPeerId,
            responderNonceBase64 = response.responderNonceBase64,
            createdAtMillis = ts,
            signatureBase64 = ""
        )
        return unsigned.copy(signatureBase64 = sign(pairA, unsigned.signingBytes())).toPayload()
    }

    private fun controller(pair: KeyPair, label: String, store: ClimateTrustedPeerStore) =
        ClimatePairingSessionController(
            localPeerId = peerId(pair),
            trustedPeerStore = store,
            createInvitation = { ts -> signedInvitation(pair, ts, label) },
            createResponse = { invitation, ts -> signedResponse(pair, invitation, ts) }
        )

    private fun signedInvitation(pair: KeyPair, ts: Long, label: String): ClimatePairingInvitation.Invitation {
        val id = peerId(pair)
        val unsigned = ClimatePairingInvitation.Invitation(
            sessionId = ts.toString().padStart(32, '0'),
            createdAtMillis = ts,
            expiresAtMillis = ts + 120_000L,
            peerId = id,
            publicKeyBase64 = publicKey(pair),
            fingerprint = id.chunked(4).joinToString(":"),
            nonceBase64 = Base64.encodeToString(ByteArray(32) { (it + label.length).toByte() }, Base64.NO_WRAP),
            signatureBase64 = ""
        )
        return unsigned.copy(signatureBase64 = sign(pair, unsigned.signingBytes()))
    }

    private fun signedResponse(pair: KeyPair, invitation: ClimatePairingInvitation.Invitation, ts: Long): ClimatePairingResponse.Response {
        val id = peerId(pair)
        val unsigned = ClimatePairingResponse.Response(
            sessionId = invitation.sessionId,
            invitationPeerId = invitation.peerId,
            invitationNonceBase64 = invitation.nonceBase64,
            responderPeerId = id,
            responderPublicKeyBase64 = publicKey(pair),
            responderFingerprint = id.chunked(4).joinToString(":"),
            responderNonceBase64 = Base64.encodeToString(ByteArray(32) { (it + 7).toByte() }, Base64.NO_WRAP),
            createdAtMillis = ts,
            signatureBase64 = ""
        )
        return unsigned.copy(signatureBase64 = sign(pair, unsigned.signingBytes()))
    }

    private fun sign(pair: KeyPair, bytes: ByteArray): String =
        Base64.encodeToString(Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private); update(bytes); sign()
        }, Base64.NO_WRAP)

    private fun newPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1")); generateKeyPair()
    }

    private fun publicKey(pair: KeyPair): String = Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)

    private fun peerId(pair: KeyPair): String =
        MessageDigest.getInstance("SHA-256").digest(pair.public.encoded)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

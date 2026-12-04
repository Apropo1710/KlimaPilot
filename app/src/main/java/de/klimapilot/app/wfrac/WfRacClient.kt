package de.klimapilot.app.wfrac

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

const val WFRAC_PORT = 51443

/**
 * Talks to one module. The module handles one connection at a time and wants about a
 * second between requests, so requests are serialised and spaced out.
 *
 * The scheme is discovered on first contact and exposed as [scheme] (and the HTTPS
 * certificate pin as [certificatePin]) so the caller can persist them. A known scheme is
 * only given up when the unit answers in the other protocol ([WrongProtocolException]); a
 * unit that is out of reach, slow or busy keeps it. Trying the other scheme then would send
 * a TLS handshake to a plain-HTTP module (or the reverse), which occupies the module's one
 * connection for nothing and doubles the time each failed request takes.
 */
class WfRacClient(
    val host: String,
    private val deviceId: String,
    override var scheme: Scheme? = null,
    override var certificatePin: String? = null,
    private val port: Int = WFRAC_PORT,
    private val minIntervalMs: Long = 1100,
    private val connectTimeoutMs: Int = 6000,
    /** Generous: a unit with a weak Wi-Fi signal can take several seconds to answer. */
    private val readTimeoutMs: Int = 10_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val operatorId: String = AIRLAN_OPERATOR_ID,
    /** Where requests are recorded for a diagnostics report; shared across clients of one unit. */
    val trace: RequestTrace = RequestTrace(),
) : AirconClient {
    private val mutex = Mutex()
    private var lastRequestAt = 0L

    /**
     * Units on firmware with "account management V2" (from November 2026: WF-RAC 010/142,
     * WF-RAC-HTTPS 033/222, WCBN4612L 054) refuse writes in the old form. Decided per unit from the
     * firmware every status read reports, as the official app does (reference:
     * blues-sechseck/Mitsubishi-WF-RAC-Integration, docs/wf-rac-module-reference.md §2.5).
     */
    private val accountV2 = ConcurrentHashMap<String, Boolean>()
    /** Units that refused registration in the old form although the rule said V1: the unit wins. */
    private val forcedV2 = ConcurrentHashMap.newKeySet<String>()
    /** Units this client has registered in the V2 form since start; the reference says register once per format. */
    private val registeredV2 = ConcurrentHashMap.newKeySet<String>()

    /** Whether writes to [airconId] go out in the V2 form; false until a status read said otherwise. */
    fun usesAccountV2(airconId: String) = accountV2[airconId] == true

    /** The `expires` our own last write set, per unit: a lock we hold does not keep us out. */
    private val ownLockUntil = ConcurrentHashMap<String, Long>()

    private fun nowS() = now() / 1000

    private fun send(scheme: Scheme, command: String, payload: String): JSONObject {
        val response = try {
            post(scheme, host, port, "/beaver/command/$command", payload, connectTimeoutMs, readTimeoutMs, certificatePin)
        } catch (e: Exception) {
            RawLog.record(host, scheme, command, payload, null, null, e)
            throw e
        }
        response.certificatePin?.let { certificatePin = it }
        return try {
            JSONObject(response.body).also { RawLog.record(host, scheme, command, payload, response.status, response.raw, null) }
        } catch (e: Exception) {
            RawLog.record(host, scheme, command, payload, response.status, response.raw, e)
            throw WfRacException(WfRacException.BAD_RESPONSE, "unexpected reply (HTTP ${response.status}, ${response.raw.size} bytes): ${response.body.take(80)}")
        }
    }

    private fun sendDiscovering(command: String, payload: String): JSONObject {
        val known = scheme
        if (known != null) {
            try {
                return send(known, command, payload)
            } catch (e: WrongProtocolException) {
                // The unit speaks the other protocol now (a firmware update): find out which.
                scheme = null
                trace.note("answered in another protocol than ${known.name.lowercase()}: detecting it again")
            }
        }
        var lastError: Exception? = null
        val candidates = if (known == null) Scheme.entries else Scheme.entries.sortedBy { it == known }
        for (candidate in candidates) {
            try {
                return send(candidate, command, payload).also { scheme = candidate }
            } catch (e: UnitUnreachableException) {
                throw e // Nothing listens: the other protocol would not be heard either.
            } catch (e: NoAnswerException) {
                throw e // Connected, but slow or busy: says nothing about the protocol.
            } catch (e: IOException) {
                lastError = e
            } catch (e: WfRacException) {
                lastError = e
            }
        }
        throw lastError!!
    }

    /**
     * [v2AirconId]: send this write in the V2 form – `apiVer` 2.0 and the unit's MAC (the same
     * string as its airconId) as `operatorId`; `setAirconStat` also carries `opemode` 0 (local).
     * Reads always stay in the old form with our own operator id.
     */
    suspend fun request(command: String, contents: Map<String, Any>?, asOperator: String = operatorId, v2AirconId: String? = null): JSONObject {
        val queued = System.currentTimeMillis()
        return mutex.withLock { requestLocked(command, contents, asOperator, v2AirconId, queued) }
    }

    private suspend fun requestLocked(command: String, contents: Map<String, Any>?, asOperator: String, v2AirconId: String?, queued: Long): JSONObject {
        val wait = lastRequestAt + minIntervalMs - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        val started = System.currentTimeMillis()
        var result: Int? = null
        var error: String? = null
        return try {
            val payload = buildMap {
                put("apiVer", if (v2AirconId != null) "2.0" else "1.0")
                put("command", command)
                put("deviceId", deviceId)
                put("operatorId", v2AirconId ?: asOperator)
                // The module has no clock of its own and takes this as the time.
                put("timestamp", nowS())
                if (v2AirconId != null && command == "setAirconStat") put("opemode", 0)
                if (contents != null) put("contents", contents)
            }
            val body = withContext(Dispatchers.IO) { sendDiscovering(command, JsonWriter.write(payload)) }
            val code = body.optInt("result", -1)
            result = code
            if (code != 0) throw WfRacException(WfRacException.UNIT_REFUSED, "unit refused $command (result $code)", code)
            body.optJSONObject("contents") ?: JSONObject()
        } catch (e: Exception) {
            if (result == null) error = describe(e)
            throw e
        } finally {
            lastRequestAt = System.currentTimeMillis()
            trace.add(RequestTrace.Entry(started, if (v2AirconId != null) "$command (V2)" else command, lastRequestAt - started, result, error, waitedMs = started - queued))
        }
    }

    /** What went wrong, in a few words for the diagnostics report. */
    private fun describe(e: Exception): String = when (e) {
        is UnitUnreachableException -> "unreachable (${e.reason})"
        is NoAnswerException -> "connected, no answer within ${e.afterMs / 1000} s"
        is WrongProtocolException -> "other protocol: ${e.message}"
        is WfRacException -> "${e.code}: ${e.message?.take(80)}"
        else -> e.javaClass.simpleName + (e.message?.let { ": " + it.take(80) } ?: "")
    }

    suspend fun getDeviceInfo(): String = request("getDeviceInfo", emptyMap()).getString("airconId")

    override suspend fun getStatus(airconId: String): UnitStatus {
        val contents = request("getAirconStat", mapOf("airconId" to airconId))
        trace.module = RequestTrace.Module(
            firmType = contents.optString("firmType").ifEmpty { null },
            wireless = contents.optJSONObject("wireless")?.optString("firmVer")?.ifEmpty { null },
            mcu = contents.optJSONObject("mcu")?.optString("firmVer")?.ifEmpty { null },
            accounts = if (contents.has("numOfAccount")) contents.optInt("numOfAccount") else null,
        )
        val state = Codec.decode(contents.getString("airconStat"))
        val v2 = airconId in forcedV2 || AccountFormat.isV2(state.modelNrRaw, trace.module?.wireless, trace.module?.mcu)
        if (accountV2.put(airconId, v2) != v2 && v2) trace.note("firmware uses account management V2: writes go out as V2")
        return UnitStatus(
            state,
            lockedForS = lockedForS(airconId, contents),
            accounts = if (contents.has("numOfAccount")) contents.optInt("numOfAccount") else null,
        )
    }

    /**
     * `expires` is when the last writer's lock lapses, on the module's clock, which every
     * request sets from its timestamp; so it compares with ours directly. A lock our own last
     * write set does not count: the unit lets its holder through.
     */
    private fun lockedForS(airconId: String, contents: JSONObject): Int {
        if (!contents.has("expires")) return 0
        val expires = contents.optLong("expires")
        val own = ownLockUntil[airconId]
        if (own != null && abs(expires - own) <= 2) return 0
        return (expires - nowS()).coerceAtLeast(0).toInt()
    }

    override suspend fun setStat(airconId: String, state: AirconState, previous: AirconState?): AirconState {
        val keepFan = previous != null && previous.airFlow == state.airFlow
        // A unit that switched to V2 (firmware update) gets registered in that form before the first write,
        // instead of waiting for a refusal – 033/222 was seen dropping such writes without an answer.
        if (usesAccountV2(airconId) && airconId !in registeredV2) {
            runCatching { registerAccount(airconId, java.util.TimeZone.getDefault().id) }
                .onFailure { trace.note("V2 registration before write failed: ${it.message}") }
        }
        val contents = try {
            request(
                "setAirconStat", mapOf("airconId" to airconId, "airconStat" to Codec.encode(state, keepFan)),
                v2AirconId = airconId.takeIf { usesAccountV2(it) },
            )
        } catch (e: Exception) {
            // 033/222 (Schlafzimmer, 02.12.2026) applies the write but breaks the answer: empty or
            // unreadable body, or the connection drops. Read back and accept what the unit now reports.
            // Also result 12: seen together with a write that went through.
            val broken = (e is WfRacException && (e.code == WfRacException.BAD_RESPONSE || e.code == WfRacException.UNIT_REFUSED)) ||
                (e is java.io.IOException && e !is UnitUnreachableException)
            if (!broken) throw e
            val now = runCatching { getStatus(airconId).state }.getOrNull()
            if (now != null && sameSettings(now, state, keepFan)) {
                trace.note("setAirconStat answered ${e.message?.take(60)}, status confirms the write")
                ownLockUntil[airconId] = nowS() + WRITE_LOCK_S
                return now
            }
            throw e
        }
        ownLockUntil[airconId] = nowS() + WRITE_LOCK_S
        return Codec.decode(contents.getString("airconStat"))
    }

    /** Whether [now] shows every setting [wanted] asks for (the fan only when it was sent). */
    private fun sameSettings(now: AirconState, wanted: AirconState, keepFan: Boolean) =
        now.power == wanted.power && now.mode == wanted.mode && now.presetTemp == wanted.presetTemp &&
            now.windUD == wanted.windUD && now.windLR == wanted.windLR && now.entrust == wanted.entrust &&
            (keepFan || now.airFlow == wanted.airFlow)

    /** A full account table is told apart from other refusals by the unit's account count. */
    override suspend fun registerAccount(airconId: String, timezone: String) {
        try {
            // Under V2 every client registers the unit's own MAC (= airconId) as the account.
            if (usesAccountV2(airconId)) {
                request("updateAccountInfo", mapOf("accountId" to airconId, "airconId" to airconId, "remote" to 0, "timezone" to timezone), v2AirconId = airconId)
                registeredV2 += airconId
            } else {
                request("updateAccountInfo", mapOf("accountId" to operatorId, "airconId" to airconId, "remote" to 0, "timezone" to timezone))
            }
        } catch (e: WfRacException) {
            if (e.code != WfRacException.UNIT_REFUSED) throw e
            // Result 20 is how V2 firmware refuses the old form; the version rule missed this unit.
            if (e.result == 20 && !usesAccountV2(airconId)) {
                forcedV2 += airconId
                accountV2[airconId] = true
                trace.note("registration refused with result 20: switching to account management V2")
                request("updateAccountInfo", mapOf("accountId" to airconId, "airconId" to airconId, "remote" to 0, "timezone" to timezone), v2AirconId = airconId)
                registeredV2 += airconId
                return
            }
            val accounts = runCatching { getStatus(airconId).accounts }.getOrNull()
            if (accounts == null || accounts >= ACCOUNT_SLOTS) {
                throw WfRacException(
                    WfRacException.NO_ACCOUNT_SLOT,
                    "unit $airconId has no free account slot (${accounts ?: "?"} of $ACCOUNT_SLOTS taken)",
                    e.result,
                )
            }
            throw e
        }
    }

    /**
     * Frees the old account first, sending that request as the old account, which makes room on
     * a full unit; then registers the shared one. The unit answers result 1 for an account it
     * does not hold: that slot is free already.
     */
    override suspend fun migrateAccount(airconId: String, legacyOperatorId: String, timezone: String) {
        // Under V2 all clients share one account; deleting would lock out the official app and the
        // other phones as well, and the old per-client slots no longer matter.
        if (legacyOperatorId != operatorId && !usesAccountV2(airconId)) {
            try {
                request("deleteAccountInfo", mapOf("accountId" to legacyOperatorId, "airconId" to airconId), asOperator = legacyOperatorId)
            } catch (e: WfRacException) {
                if (!(e.code == WfRacException.UNIT_REFUSED && e.result == 1)) throw e
            }
        }
        registerAccount(airconId, timezone)
    }
}

/** Which account format a unit's firmware calls for – the official app's rule. */
internal object AccountFormat {
    private const val ZT_MODEL_NR_RAW = 3
    private const val ZT_WIRELESS_V2_MIN = 40
    private val MCU_V2_RANGES = listOf(140..199, 220..299)

    /** Anything that is not a readable number stays V1: no reason to switch on a guess. */
    fun isV2(modelNrRaw: Int?, wireless: String?, mcu: String?): Boolean {
        if (modelNrRaw == ZT_MODEL_NR_RAW) {
            val w = wireless?.trim()?.toIntOrNull() ?: return false
            return w >= ZT_WIRELESS_V2_MIN
        }
        val m = mcu?.trim()?.toIntOrNull() ?: return false
        return MCU_V2_RANGES.any { m in it }
    }
}

/**
 * Detail log of the module conversation (seit 0.5.107), switchable in Diagnose → Verbindungsprotokoll.
 * Records write commands and every failed request: what was sent and what came back, the body as
 * text and as hex when it is not readable. Goes into the connection log; off by default.
 */
internal object RawLog {
    @Volatile var enabled: Boolean = false
    private val WRITES = setOf("setAirconStat", "updateAccountInfo", "deleteAccountInfo")

    private val lastFrame = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun record(host: String, scheme: Scheme, command: String, payload: String, status: Int?, body: ByteArray?, error: Throwable?) {
        if (enabled && command == "getAirconStat" && error == null && body != null) recordFrame(host, body)
        if (!enabled || (command !in WRITES && error == null)) return
        val text = body?.toString(Charsets.UTF_8)
        val readable = text != null && text.none { it == '\uFFFD' }
        val hex = body?.take(160)?.joinToString(" ") { "%02x".format(it) }
        val detail = buildString {
            append("${scheme.name} $host · $command · gesendet: ${payload.take(600)}")
            append(" · Antwort: ")
            when {
                status == null -> append("keine (${error?.javaClass?.simpleName}: ${error?.message?.take(120)})")
                else -> {
                    append("HTTP $status, ${body?.size ?: 0} Bytes")
                    if (readable) append(": ${text!!.take(600)}") else append(", hex: $hex")
                    if (error != null) append(" · Fehler: ${error.message?.take(120)}")
                }
            }
        }
        de.klimapilot.app.AppDiagnostics.log(host, "Rohdaten", detail, force = true)
    }

    /**
     * Seit 0.5.118 (Eco-Versuch): Bei eingeschaltetem Mitschreiben wird jeder Zustand aus der normalen Abfrage
     * mitgeschrieben, sobald er sich vom vorigen unterscheidet – als Bytes in Hex. So lässt sich vergleichen, ob
     * ein Bit kippt, wenn an der Fernbedienung ECONOMY ein- oder ausgeschaltet wird. Keine zusätzliche Anfrage.
     */
    private fun recordFrame(host: String, body: ByteArray) {
        val stat = runCatching { JSONObject(body.toString(Charsets.UTF_8)).optJSONObject("contents")?.optString("airconStat") }.getOrNull()
        if (stat.isNullOrBlank() || lastFrame.put(host, stat) == stat) return
        val bytes = runCatching { java.util.Base64.getDecoder().decode(stat) }.getOrNull() ?: return
        val hex = bytes.joinToString(" ") { "%02x".format(it) }
        de.klimapilot.app.AppDiagnostics.log(host, "Zustand", "getAirconStat · ${bytes.size} Bytes: $hex", force = true)
    }
}

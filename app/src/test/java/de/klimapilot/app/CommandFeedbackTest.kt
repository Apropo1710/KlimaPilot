package de.klimapilot.app

import de.klimapilot.app.wfrac.AirconState
import de.klimapilot.app.wfrac.Mode
import de.klimapilot.app.wfrac.UnitUnreachableException
import de.klimapilot.app.wfrac.WfRacException
import java.io.IOException
import java.net.SocketException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CommandFeedbackTest {
    private val off = AirconState(
        power = false, mode = Mode.HEAT, presetTemp = 19.0, airFlow = 0, windUD = 0, windLR = 0, entrust = false,
        coolHotJudge = false, modelNr = 0, modelNrRaw = 0, vacant = false, selfClean = false,
    )
    private val abort = SocketException("Software caused connection abort")

    @Test
    fun brokenConnectionIsRepeatedUntilItWorks() = runBlocking {
        val retries = mutableListOf<Int>()
        var calls = 0
        val result = CommandRetry.run(onRetry = { n, _ -> retries += n }, pauseMs = 0) {
            if (++calls < 3) throw abort
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(listOf(2, 3), retries)
    }

    @Test
    fun givesUpAfterThreeAttempts() {
        assertEquals(3, callsUntilFailure(abort))
        assertEquals(3, callsUntilFailure(UnitUnreachableException("connection refused", IOException())))
    }

    @Test
    fun lockRefusalAndSecurityAreNotRepeated() {
        assertEquals(1, callsUntilFailure(WfRacException(WfRacException.UNIT_BUSY, "x", retryAfterS = 40)))
        assertEquals(1, callsUntilFailure(WfRacException(WfRacException.UNIT_REFUSED, "x", 2)))
        assertEquals(1, callsUntilFailure(SecurityException("x")))
        assertEquals(1, callsUntilFailure(SSLHandshakeException("x").apply { initCause(CertificateException("changed")) }))
    }

    @Test
    fun noFurtherAttemptOnceTooMuchTimeHasPassed() {
        var time = 0L
        assertEquals(1, callsUntilFailure(abort, now = { time.also { time += 26_000 } }))
    }

    private fun callsUntilFailure(error: Exception, now: () -> Long = { 0L }): Int = runBlocking {
        var calls = 0
        try {
            CommandRetry.run<Unit>(pauseMs = 0, now = now) { calls++; throw error }
            fail("must fail")
        } catch (e: Exception) {
            assertEquals(error, e)
        }
        calls
    }

    @Test
    fun hintNamesSwitchingAndSettlesWhenTheUnitFollows() {
        val change = { s: AirconState -> s.copy(power = true) }
        assertEquals(true, CommandFailure.powerTarget(off, change))
        assertNull(CommandFailure.powerTarget(off, { it.copy(presetTemp = 21.0) }))
        assertNull(CommandFailure.powerTarget(null, change))
        val failure = CommandFailure("t", "r", "Bedienung", change, null, at = 0L)
        assertFalse(failure.settledBy(off, now = 1_000))
        assertTrue(failure.settledBy(off.copy(power = true), now = 1_000))
        assertTrue(failure.settledBy(off, now = 11 * 60_000L))
        assertEquals("Verbindung unterbrochen", CommandFailure.reason(abort))
    }
}

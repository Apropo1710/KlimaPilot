package de.klimapilot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HintRulesTest {
    private val now = Instant.parse("2026-11-21T20:00:00Z").toEpochMilli()

    private fun unit(runDays: Int = 0, lastPollAt: String? = "2026-11-21T19:55:00Z", lastError: String? = null, runMinutes: Long = runDays * 1440L) = EnergyUnitData(
        airconId = "a1", name = "Klimaanlage Büro", room = "Büro", hourly = emptyMap(), daily = emptyMap(),
        lastPollAt = lastPollAt, lastError = lastError, runDays = runDays, runMinutes = runMinutes
    )

    private fun snapshot(units: List<EnergyUnitData>, schedules: List<ClimateSchedule> = emptyList(), status: Map<String, ScheduleRun> = emptyMap()) =
        HintSnapshot(units, FilterConfig(), schedules, status)

    @Test
    fun filterDueOnceWithKeyBoundToTheLastCleaning() {
        val findings = HintRules.findings(snapshot(listOf(unit(runDays = 14))), now)
        assertEquals(listOf("filter:a1:AIR:0"), findings.map { it.key })
    }

    @Test
    fun offlineOnlyAfterAnHourWithError() {
        assertTrue(HintRules.findings(snapshot(listOf(unit(lastError = "x"))), now).none { it.kind == HintKind.OFFLINE })
        val old = unit(lastPollAt = "2026-11-21T18:30:00Z", lastError = "connect ECONNREFUSED")
        assertEquals(listOf(HintKind.OFFLINE), HintRules.findings(snapshot(listOf(old)), now).map { it.kind })
    }

    @Test
    fun scheduleFailureOnlyAfterRetryWindow() {
        val item = ClimateSchedule("s1", "a1", kind = "weekly", days = listOf(6), time = "20:30", action = "off")
        val fresh = mapOf("s1" to ScheduleRun("2026-11-21T20:30", "2026-11-21T19:55:00Z", false, "timeout"))
        assertTrue(HintRules.findings(snapshot(listOf(unit()), listOf(item), fresh), now).none { it.kind == HintKind.SCHEDULE })
        val final = mapOf("s1" to ScheduleRun("2026-11-21T20:30", "2026-11-21T19:40:00Z", false, "timeout"))
        assertEquals(listOf("schedule:s1:2026-11-21T20:30"), HintRules.findings(snapshot(listOf(unit()), listOf(item), final), now).filter { it.kind == HintKind.SCHEDULE }.map { it.key })
    }

    @Test
    fun thermometerBatteryAndSilence() {
        val ok = RoomSensorReading("shelly.0.x.Temperature0.Celsius", 19.0, now - 30 * 60_000L, 80, 0.5)
        val low = ok.copy(battery = 15)
        val silent = ok.copy(atMillis = now - 4 * 3600_000L)
        fun kinds(r: RoomSensorReading) = HintRules.findings(HintSnapshot(listOf(unit()), FilterConfig(), emptyList(), emptyMap(), mapOf("a1" to r)), now).map { it.key }
        assertTrue(kinds(ok).isEmpty())
        assertEquals(listOf("thermo-battery:a1"), kinds(low))
        assertEquals(listOf("thermo-silent:a1:${silent.atMillis}"), kinds(silent))
    }

    @Test
    fun filterCountsOperatingHoursAsDaysOf24h() {
        // 28 Kalendertage mit je 12 h Laufzeit = 14 Betriebstage → fällig; 20 solche Tage = 10 → nicht fällig.
        val half = unit(runDays = 28, runMinutes = 28 * 720L)
        assertEquals(14, FilterConfig().daysSinceCleaning(half))
        assertTrue(FilterConfig().due(half))
        assertTrue(!FilterConfig().due(unit(runDays = 20, runMinutes = 20 * 720L)))
    }

    @Test
    fun legacyCleaningInDaysIsConvertedProportionally() {
        // Gereinigt bei Betriebstag 10 von 20, insgesamt 200 h → damals etwa 100 h, seither 100 h = 4 Betriebstage.
        val cfg = FilterConfig(airCleanedRunDays = mapOf("a1" to 10))
        val u = unit(runDays = 20, runMinutes = 200 * 60L)
        assertEquals(100 * 60L, cfg.cleanedMinutes(u, FilterKind.AIR))
        assertEquals(4, cfg.daysSinceCleaning(u))
        val again = cfg.cleaned(FilterKind.AIR, u)
        assertEquals(0, again.daysSinceCleaning(u))
        assertEquals(again, FilterConfig.fromJson(again.toJson()).copy())
    }
}

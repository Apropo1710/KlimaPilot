package de.klimapilot.app

import de.klimapilot.app.wfrac.AccountFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountFormatTest {
    @Test
    fun currentFirmwareStaysV1() {
        assertFalse(AccountFormat.isV2(0, "025", "200")) // WF-RAC-HTTPS, as on our units (01.12.2026)
        assertFalse(AccountFormat.isV2(0, "010", "131")) // WF-RAC
    }

    @Test
    fun november2026FirmwareIsV2() {
        assertTrue(AccountFormat.isV2(0, "033", "222")) // WF-RAC-HTTPS
        assertTrue(AccountFormat.isV2(1, "010", "142")) // WF-RAC
    }

    @Test
    fun ztSeriesGoesByWireless() {
        assertTrue(AccountFormat.isV2(3, "054", "999"))
        assertFalse(AccountFormat.isV2(3, "029", "222"))
    }

    @Test
    fun unreadableIsV1() {
        assertFalse(AccountFormat.isV2(0, null, null))
        assertFalse(AccountFormat.isV2(0, "x", "unknown"))
    }
}

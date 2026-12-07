package org.ncssar.rid2caltopo.btrx

/**
 * Active Bluetooth scanning (RC-28). The Drone Pod's other scan settings are not known
 * here, so a change replaces the whole scan config with the firmware defaults and
 * scan_mode 1 (active) or 2 (passive). User-facing strings match the shared fixture.
 */
enum class BtrxScanMode { ACTIVE, PASSIVE, NOT_SCANNING, UNKNOWN }

object BtrxScan {
    /** Android SharedPreferences key. Nothing stored means on. */
    const val PREF_KEY = "btrx_active_scan"
    /** Default on. GATTQ_CFG on=1 while paired to build 0x0111 or later. */
    const val PREF_READ_DEVICE_INFO = "btrx_read_device_info"
    /** Default off. Sets GATTQ_CFG INCLUDE_RPA. ALLOW_TARGET is never set. */
    const val PREF_INCLUDE_RPA = "btrx_include_private_addresses"

    const val TITLE = "Active Bluetooth scanning"
    const val EXPLANATION = "Makes the Drone Pod send scan requests to nearby devices to get their names and extra info."
    const val MODE_ACTIVE = "Drone Pod scanning: active"
    const val MODE_PASSIVE = "Drone Pod scanning: passive"
    const val MODE_NOT_SCANNING = "Drone Pod scanning: not scanning"
    const val MODE_UNKNOWN = "Drone Pod scanning: unknown (no status yet)"
    const val MODE_MISMATCH_ACTIVE_ASKED = "Drone Pod scanning: passive (active requested)"
    const val MODE_MISMATCH_PASSIVE_ASKED = "Drone Pod scanning: active (passive requested)"
    const val WAITING_FOR_LINK = "Scanning change waits for the Drone Pod link"
    const val WARN_NO_ACK = "The Drone Pod did not confirm the scanning change; it may still scan the other way."
    const val WARN_REFUSED = "The Drone Pod refused the scanning change."
    const val WARN_MISMATCH_PASSIVE = "The Drone Pod reports passive scanning, not the active scanning you chose."
    const val WARN_MISMATCH_ACTIVE = "The Drone Pod reports active scanning, not the passive scanning you chose."

    /** HEALTH key_state bit 2: the pod is actively scanning. */
    const val KEY_STATE_ACTIVE = 0x04

    const val SCAN_MODE_ACTIVE = 1
    const val SCAN_MODE_PASSIVE = 2

    fun storedOrDefault(stored: Boolean?): Boolean = stored ?: true

    /** 13-byte SCAN_CFG payload. Firmware defaults, scan_mode 1 or 2. Little-endian. */
    fun cfgPayload(active: Boolean): ByteArray {
        val out = ByteArray(13)
        fun u16(at: Int, v: Int) {
            out[at] = (v and 0xFF).toByte()
            out[at + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        u16(0, 160)
        u16(2, 160)
        out[4] = 0
        out[5] = (-127).toByte()
        u16(6, 2000)
        u16(8, 2000)
        out[10] = 7
        out[11] = 0
        out[12] = (if (active) SCAN_MODE_ACTIVE else SCAN_MODE_PASSIVE).toByte()
        return out
    }

    /**
     * scanning == 1 and bit 2 set -> active; scanning == 1 and bit 2 clear -> passive;
     * scanning == 0 -> not scanning; either field missing -> unknown.
     */
    fun modeFromHealth(scanning: Int?, keyState: Int?): BtrxScanMode {
        if (scanning == null || keyState == null) return BtrxScanMode.UNKNOWN
        if (scanning == 0) return BtrxScanMode.NOT_SCANNING
        if (scanning == 1 && keyState and KEY_STATE_ACTIVE != 0) return BtrxScanMode.ACTIVE
        if (scanning == 1) return BtrxScanMode.PASSIVE
        return BtrxScanMode.UNKNOWN
    }

    fun modeWord(active: Boolean): String = if (active) "active" else "passive"

    /** Link-health line. A pending send waits for the Drone Pod link. */
    fun statusText(activeRequested: Boolean, mode: BtrxScanMode, waitingForLink: Boolean): String {
        if (waitingForLink) return WAITING_FOR_LINK
        val want = if (activeRequested) BtrxScanMode.ACTIVE else BtrxScanMode.PASSIVE
        if (mode == BtrxScanMode.PASSIVE && want == BtrxScanMode.ACTIVE) return MODE_MISMATCH_ACTIVE_ASKED
        if (mode == BtrxScanMode.ACTIVE && want == BtrxScanMode.PASSIVE) return MODE_MISMATCH_PASSIVE_ASKED
        return when (mode) {
            BtrxScanMode.ACTIVE -> MODE_ACTIVE
            BtrxScanMode.PASSIVE -> MODE_PASSIVE
            BtrxScanMode.NOT_SCANNING -> MODE_NOT_SCANNING
            BtrxScanMode.UNKNOWN -> MODE_UNKNOWN
        }
    }
}

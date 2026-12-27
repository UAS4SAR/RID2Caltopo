package org.ncssar.rid2caltopo.btrx

/**
 * Targeted per-source Device Information query (Drone Pod build 0x011E, fw-v0.1.9).
 * GATTQ_CFG 0x7A with byte 0 = 2 and src_id in bytes 4..5. The pod answers with one
 * NEW_SIGNAL carrying TLV 0x10 (status 0..8) and then turns gattq off by itself.
 * Pure logic, no clock and no radio: every call takes [nowMs].
 */
object BtrxQueryDetails {
    /** First Drone Pod build that accepts GATTQ_CFG on = 2. */
    const val BUILD_TARGETED = 0x011E

    /** No TLV 0x10 for the queried src id within this time ends the query. */
    const val TIMEOUT_MS = 30_000L

    const val BUTTON = "Query Details"
    const val IN_FLIGHT = "Querying details from the Drone Pod…"
    const val NOT_CONNECTED = "Drone Pod is not connected. Details were not queried."
    const val BUILD_UNKNOWN = "Drone Pod firmware version is not known yet. Try again in a moment."
    const val ALREADY = "A details query is already in progress."
    const val INVALID_SRC = "This source has no Drone Pod id yet, so its details cannot be queried."
    const val TIMED_OUT = "No details answer from the Drone Pod. Try again."
    const val SEND_FAILED = "Could not send the details query to the Drone Pod."

    fun tooOld(build: Int): String =
        "Drone Pod firmware (build 0x%04X) is older than 0x011E. Update the Drone Pod to query details.".format(java.util.Locale.US, build)

    fun validSrc(srcId: Int): Boolean = srcId in 1..0xFFFE

    /**
     * Why a query cannot start, or null when it can.
     * [droneConnected]: Desk Pod link READY and a Drone Pod paired. [droneBuild]: latest Drone Pod build, null if unknown.
     */
    fun gate(droneConnected: Boolean, droneBuild: Int?, srcId: Int, busy: Boolean): String? = when {
        !droneConnected -> NOT_CONNECTED
        droneBuild == null -> BUILD_UNKNOWN
        droneBuild < BUILD_TARGETED -> tooOld(droneBuild)
        !validSrc(srcId) -> INVALID_SRC
        busy -> ALREADY
        else -> null
    }

    /** Plain-English result for TLV 0x10 [status]. [details] is the identity text the answer carried, if any. */
    fun resultText(status: Int, details: String?): String {
        val tail = details?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
        return when (status) {
            0 -> if (tail.isEmpty()) "Details received." else "Details received$tail"
            1 -> if (tail.isEmpty()) "Partial details received." else "Partial details received$tail"
            2 -> "The device has no Device Information service."
            3 -> "The Drone Pod could not connect to the device."
            4 -> "The device refused the details request."
            5 -> "The connection to the device was lost or timed out."
            6 -> "The device is not connectable."
            7 -> "The Drone Pod does not query this device (denylist)."
            8 -> "The Drone Pod does not know this source."
            else -> "Details query finished with status $status."
        }
    }

    /** "Maker Model, serial S, firmware F" from the DIS strings in the answer, or null. */
    fun detailsText(manufacturer: String?, model: String?, serial: String?, firmware: String?, hardware: String?): String? {
        val head = listOfNotNull(manufacturer?.trim()?.ifEmpty { null }, model?.trim()?.ifEmpty { null }).joinToString(" ")
        val parts = ArrayList<String>()
        if (head.isNotEmpty()) parts += head
        serial?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "serial $it" }
        firmware?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "firmware $it" }
        hardware?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "hardware $it" }
        return parts.joinToString(", ").ifEmpty { null }
    }

    /** One query in flight. */
    class Pending {
        var srcId: Int? = null
            private set
        private var sentAtMs = 0L

        val busy: Boolean get() = srcId != null

        fun start(srcId: Int, nowMs: Long) {
            this.srcId = srcId
            sentAtMs = nowMs
        }

        fun clear() {
            srcId = null
        }

        /** True when [entrySrcId] is the queried source and it carried TLV 0x10. */
        fun matches(entrySrcId: Int, hasStatus: Boolean): Boolean = srcId != null && srcId == entrySrcId && hasStatus

        /** Timeout text once, when the answer is overdue. */
        fun expire(nowMs: Long): String? {
            if (srcId == null) return null
            if (nowMs - sentAtMs < TIMEOUT_MS) return null
            srcId = null
            return TIMED_OUT
        }
    }
}

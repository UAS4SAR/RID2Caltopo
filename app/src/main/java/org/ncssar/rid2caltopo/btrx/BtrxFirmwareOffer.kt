package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Desk Pod firmware newer in the bundled manifest than on the pod (offer only: no download).
 * Hex builds compare as integers. Unknown or unreadable builds offer nothing.
 */
object BtrxFirmwareOffer {
    private val FW_BUILD = Regex(""""fwBuild"\s*:\s*"([^"]+)"""")

    /** `fwBuild` from manifest JSON, or null when the field or the file is missing or not hex. */
    fun bundledBuild(manifestJson: String?): Int? {
        if (manifestJson == null) return null
        val raw = FW_BUILD.find(manifestJson)?.groupValues?.getOrNull(1) ?: return null
        return parseBuild(raw)
    }

    /** A hex build (`0x0119` or `0119`). Null when blank or not hex. */
    fun parseBuild(raw: String?): Int? {
        if (raw == null) return null
        var s = raw.trim()
        if (s.length >= 2 && s.regionMatches(0, "0x", 0, 2, ignoreCase = true)) s = s.substring(2)
        if (s.isEmpty() || s.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return s.toIntOrNull(16)
    }

    /**
     * The notice while the link is READY, the Desk Pod was detected, and its build is older
     * than the bundled build. Equal, newer, unknown, or not ready: null.
     */
    fun notice(ready: Boolean, detected: Boolean, deskBuild: Int?, bundledBuild: Int?): String? {
        if (!ready || !detected) return null
        val desk = deskBuild ?: return null
        val bundled = bundledBuild ?: return null
        if (desk >= bundled) return null
        return text(desk, bundled)
    }

    fun text(desk: Int, bundled: Int): String =
        "Desk Pod firmware ${hex4(desk)} → ${hex4(bundled)} update available"

    /**
     * Drone Pod build older than the bundled build, once the link is ready and a pod is paired.
     * Equal, newer, unknown, not ready, or unpaired: null. Desk Pod HEALTH is not a build source.
     */
    fun droneNotice(ready: Boolean, paired: Boolean, droneBuild: Int?, bundledBuild: Int?): String? {
        if (!ready || !paired) return null
        val drone = droneBuild ?: return null
        val bundled = bundledBuild ?: return null
        if (drone >= bundled) return null
        return "Drone Pod firmware ${hex4(drone)} \u2013 update to ${hex4(bundled)} available"
    }

    /** One line when the comparison changes. No coordinates. Kept for callers of the desk-only line. */
    fun logLine(desk: Int?, bundled: Int?, offer: Boolean): String =
        "BBOTA desk=${desk?.let { hex4(it) } ?: "none"} bundled=${bundled?.let { hex4(it) } ?: "none"} offer=${if (offer) 1 else 0}"

    /** Change-only line including the Drone Pod offer. No coordinates. */
    fun logLine(drone: Int?, desk: Int?, bundled: Int?, offer: Boolean, droneOffer: Boolean): String =
        "BBOTA drone=${drone?.let { hex4(it) } ?: "none"} desk=${desk?.let { hex4(it) } ?: "none"} " +
            "bundled=${bundled?.let { hex4(it) } ?: "none"} offer=${if (offer) 1 else 0} drone_offer=${if (droneOffer) 1 else 0}"

    /** First build that accepts DFU_REQ. Older boards are updated over USB. */
    const val OTA_MIN_BUILD = 0x0119

    enum class Node(val wire: Int, val logName: String, val title: String) {
        PORT(1, "port", "Port"),
        STARBOARD(2, "starboard", "Starboard"),
        DESK(3, "desk", "Desk Pod"),
    }

    /** One offered node. [canUpdate] is the "Update" button; USB rows are listed and skipped. */
    data class Row(val node: Node, val build: Int, val bundled: Int, val text: String, val canUpdate: Boolean)

    data class Manifest(val fwBuild: Int, val file: String, val sha256: String, val size: Long?)

    private val SHA256 = Regex(""""sha256"\s*:\s*"([0-9a-fA-F]+)"""")
    private val SIZE = Regex(""""size"\s*:\s*(\d+)""")
    private val FILE = Regex(""""file"\s*:\s*"([^"]+)"""")

    /** Bundled manifest fields used to check the zip. Null when the build or sha256 is missing. */
    fun manifest(json: String?): Manifest? {
        if (json == null) return null
        val build = bundledBuild(json) ?: return null
        val sha = SHA256.find(json)?.groupValues?.getOrNull(1) ?: return null
        val file = FILE.find(json)?.groupValues?.getOrNull(1) ?: "btrx-rak4631-dfu.zip"
        val size = SIZE.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
        return Manifest(build, file, sha, size)
    }

    /** True when [bytes] match [sha256] and, when [size] is present, that length. */
    fun checksumMatches(bytes: ByteArray, sha256: String, size: Long?): Boolean {
        if (size != null && bytes.size.toLong() != size) return false
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = digest.joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
        return hex.equals(sha256, ignoreCase = true)
    }

    /**
     * Per-node rows while the Desk Pod link is READY and pairing has been accepted.
     * Readiness failures do not hide these rows; callers must not gate them on the strip.
     * Port build 0 or missing is unknown and has no row. A build at or above [bundledBuild]
     * has no row. Below [OTA_MIN_BUILD] the row is USB-only (no button).
     */
    fun rows(
        linkReady: Boolean,
        pairingAccepted: Boolean,
        portBuild: Int?,
        starboardBuild: Int?,
        deskBuild: Int?,
        bundledBuild: Int?,
    ): List<Row> {
        if (!linkReady || !pairingAccepted) return emptyList()
        val bundled = bundledBuild ?: return emptyList()
        return listOf(
            row(Node.PORT, portBuild, bundled, unknownAtZero = true),
            row(Node.STARBOARD, starboardBuild, bundled, unknownAtZero = true),
            row(Node.DESK, deskBuild, bundled, unknownAtZero = true),
        ).filterNotNull()
    }

    /**
     * The strip is shown from these rows alone. A readiness failure does not hide it:
     * [readinessFailing] is not a gate.
     */
    fun stripShows(linkReady: Boolean, pairingAccepted: Boolean, rows: List<Row>, readinessFailing: Boolean): Boolean {
        val hiddenByReadiness = false && readinessFailing
        return linkReady && pairingAccepted && rows.isNotEmpty() && !hiddenByReadiness
    }

    fun updateText(node: Node, build: Int, bundled: Int): String =
        "${node.title} firmware ${hex4(build)} -> ${hex4(bundled)}"

    fun usbText(node: Node, build: Int): String =
        "${node.title} firmware ${hex4(build)}: update over USB required (build >= 0x0119 needed for over-the-air)"

    private fun row(node: Node, build: Int?, bundled: Int, unknownAtZero: Boolean): Row? {
        if (build == null) return null
        if (unknownAtZero && build == 0) return null
        if (build >= bundled) return null
        val ota = build >= OTA_MIN_BUILD
        val text = if (ota) updateText(node, build, bundled) else usbText(node, build)
        return Row(node, build, bundled, text, canUpdate = ota)
    }

    fun hex4(v: Int): String = "0x%04x".format(Locale.US, v)
}

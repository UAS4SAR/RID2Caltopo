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

    private fun hex4(v: Int): String = "0x%04x".format(Locale.US, v)
}

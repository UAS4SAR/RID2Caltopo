package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Why a Scan/Ignore tap may show nothing (RC-38). The gate never disables the chip.
 * Tapping still toggles the mode. The hint only explains an empty list.
 */
object BtrxScanGate {
    enum class State {
        DESK_NOT_CONNECTED,
        NO_POD,
        POD_TOO_OLD,
        WAITING,
        READY,
    }

    const val HINT_DESK = "Desk Pod not connected"
    const val HINT_NO_POD = "No Drone Pod paired"
    const val NEW_SIGNALS = "New signals: Mute / Scan"
    const val MODE_IGNORE = "Muted"
    const val MODE_SCAN = "Scan"
    const val ACTION_MUTE = "Mute"

    data class Decision(val state: State, val hint: String?)

    data class SheetRow(
        val title: String,
        val mode: String,
        val button: String,
        val hint: String?,
    )

    fun evaluate(
        deskReady: Boolean,
        paired: Boolean,
        status: BtrxPodBuild.Status,
        podReporting: Boolean,
    ): Decision = when {
        !deskReady -> Decision(State.DESK_NOT_CONNECTED, HINT_DESK)
        !paired -> Decision(State.NO_POD, HINT_NO_POD)
        status is BtrxPodBuild.Status.Old -> Decision(State.POD_TOO_OLD, BtrxPodBuild.oldText(status.build))
        status is BtrxPodBuild.Status.Unknown || !podReporting -> Decision(State.WAITING, BtrxPodBuild.WAITING_FOR_POD)
        else -> Decision(State.READY, null)
    }

    fun fromSnapshot(s: BtrxDeskPodModel.Snapshot): Decision = evaluate(
        deskReady = s.link.phase == BtrxDeskPodModel.LinkPhase.READY && !s.bluetoothPausedForUsb,
        paired = s.pairedPod != null,
        status = s.podBuild,
        podReporting = s.podReporting,
    )

    /** The Scan/Ignore control stays enabled in every state. */
    fun allowsToggle(state: State): Boolean = true

    fun sheetRow(mode: BtrxRc35.ListenMode, decision: Decision): SheetRow {
        val current = if (mode == BtrxRc35.ListenMode.IGNORE) MODE_IGNORE else MODE_SCAN
        val next = if (mode == BtrxRc35.ListenMode.IGNORE) MODE_SCAN else ACTION_MUTE
        return SheetRow(NEW_SIGNALS, current, next, decision.hint)
    }

    /** `BBUI scan_gate state=<STATE> build=<0x%04x|none> reason=<hint|->` */
    fun logLine(status: BtrxPodBuild.Status, decision: Decision): String {
        val build = when (status) {
            is BtrxPodBuild.Status.Ok -> status.build
            is BtrxPodBuild.Status.Old -> status.build
            is BtrxPodBuild.Status.Unknown -> null
        }
        val hex = if (build == null) "none" else "0x%04x".format(Locale.US, build)
        val reason = decision.hint ?: "-"
        return "BBUI scan_gate state=${decision.state.name} build=$hex reason=$reason"
    }
}

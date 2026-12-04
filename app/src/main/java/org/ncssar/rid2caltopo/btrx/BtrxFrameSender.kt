package org.ncssar.rid2caltopo.btrx

/** What [BtrxDeskPodModel] needs from the current link's [BtrxClient] to send frames. */
interface BtrxFrameSender {
    /**
     * Must not take a lock: [BtrxDeskPodModel] reads it under its own lock while the
     * transport may be inside a listener call into the model (lock-order deadlock).
     */
    val isReady: Boolean
    fun nextSeq(): Int
    /**
     * One btrx frame on port 256 to [to], hop_limit 0, on Meshtastic [channel].
     * Never blocks. [channel] 0 is omitted on the wire (the same bytes as before).
     */
    fun sendFrame(to: Long, frame: ByteArray, channel: Int)
}

/** Callers that do not name a channel stay on channel 0. */
fun BtrxFrameSender.sendFrame(to: Long, frame: ByteArray) = sendFrame(to, frame, 0)

import Foundation

/// One debug-log line per btrx frame, matching Android's BtrxFrameLog.kt and close to
/// r2c_sim's output. Bluetooth addresses are cut to their last 4 characters.
public enum BtrxFrameLog {
    public static func format(_ frame: BtrxProtocol.Frame) -> String {
        let head = String(format: "%@ seq=%d pod=%08x flags=%@", frame.typeName, frame.seq, frame.podId, BtrxProtocol.frameFlagNames(frame.flags))
        let body: String
        do { body = try describe(frame.type, frame.payload) } catch let e as BtrxProtocol.PayloadError {
            body = "decode-error=\(e.message) raw=\(BtrxProtocol.hex(frame.payload))"
        } catch { body = "decode-error" }
        return body.isEmpty ? head : "\(head)  \(body)"
    }

    public static func describe(_ type: Int, _ p: [UInt8]) throws -> String {
        typealias P = BtrxProtocol
        switch type {
        case P.DESK_PAIR:
            // The app's own request to the Desk Pod (deskPairOpenFrame) has no payload: valid, not "too short".
            if p.isEmpty { return "request (opens the Desk Pod pairing window)" }
            let d = try P.parseDeskPair(p)
            let src = P.deskPairSourceName(d.source)
            return "open=\(d.open) source=\(src) seconds=\(d.secondsLeft)"
        case P.CONFIRM_REQ:
            let c = try P.parseConfirmReq(p)
            return "version=\(c.version) action=\(P.confirmActionName(c.action)) token=\(c.token) timeout_s=\(c.timeoutS) state=\(P.confirmStateName(c.state))"
        case P.CONFIRM_RSP:
            let c = try P.parseConfirmRsp(p)
            return "version=\(c.version) token=\(c.token) answer=\(P.confirmAnswerName(c.answer))"
        case P.PAIR_OPEN:
            return p.isEmpty ? "seconds=default" : "seconds=\(p[0])"
        case P.PAIR_REQ:
            let r = try P.parsePairReq(p)
            return String(format: "pod_id=%08x dev_a=%08x dev_b=%08x build_a=0x%04x build_b=0x%04x imu_ok=%d role_a=%@ role_b=%@ nonce=%@",
                          r.podId, r.devA, r.devB, r.buildA, r.buildB, r.imuOk, P.roleName(r.roleA), P.roleName(r.roleB), P.hex(r.nonce))
        case P.PAIR_ACK:
            let a = try P.parsePairAck(p)
            return "a_ok=\(a.aOk) b_ok=\(a.bOk) flags=\(P.statusFlagNames(a.flags))"
        case P.KEY_ACK:
            let k = try P.parseKeyAck(p)
            return String(format: "status=%@ key_id=%08x channel=%d", P.keyAckStatusName(k.status), k.keyId, k.channel)
        // ver, index and key_id only. Never print the key bytes.
        case P.KEY_SET:
            let s = try P.parseKeySet(p)
            return String(format: "ver=%d index=%d key_id=%08x", s.ver, s.index, s.keyId)
        case P.KEY_RESET:
            return p.isEmpty ? "request, default 60 s" : "seconds=\(p[0])"
        case P.POD_KEYS:
            if p.isEmpty { return "request" }
            let t = try P.parsePodKeys(p)
            let entries = t.pods.map { e in
                String(format: "%@ ch%d st%d key=%08x pend%d", BtrxClient.nodeName(e.node), e.ch, e.state, e.keyId, e.pendCh)
            }.joined(separator: " ")
            let head = String(format: "ver=%d flags=0x%02x max=%d legacy=%08x n=%d", Int(p[0]), t.flags, t.max, t.legacyKeyId, t.pods.count)
            return entries.isEmpty ? head : "\(head) \(entries)"
        case P.POD_FORGET:
            if p.isEmpty { return "request" }
            if p.count < 4 { throw P.PayloadError(message: "POD_FORGET payload too short (\(p.count) < 4)") }
            let node = P.u32(p, 0)
            return node == 0xFFFF_FFFF ? "legacy" : BtrxClient.nodeName(node)
        case P.ROLE_REPORT:
            let r = try P.parseRoleReport(p)
            return String(format: "role=%d(%@) source=%@ confirmed=%d flags=%@ build_hash=0x%04x dev_id=%08x peer_id=%08x pod_id=%08x imu_whoami=0x%02x tx=%@",
                          r.role, P.roleName(r.role), P.roleSourceName(r.source), r.confirmed, P.statusFlagNames(r.flags), r.buildHash, r.devId, r.peerId, r.podId,
                          r.imuWhoami, P.txName(r.txPolicy)) + faultSuffix(r.role, r.flags)
        case P.TIME_PING, P.TIME_PONG:
            let t = try P.parseTime(p)
            return "ping_seq=\(t.pingSeq) t1=\(t.t1) t2=\(t.t2) t3=\(t.t3) pps_ok=\(t.ppsOk ? 1 : 0) pps_x10=\(t.ppsX10)"
        case P.HEALTH:
            let h = try P.parseHealth(p)
            return "uptime_s=\(h.uptimeS) build_hash=\(String(format: "0x%04x", h.buildHash)) role=\(P.roleName(h.role)) source=\(P.roleSourceName(h.source)) confirmed=\(h.confirmed) flags=\(P.statusFlagNames(h.flags)) b_link_age_s=\(BtrxRc477.linkAgeText(h.bLinkAgeS)) imu_ok=\(h.imuOk) die_temp_c=\(h.dieTempC) adv_port=\(h.advPerSPort) adv_stbd=\(h.advPerSStbd) lora_rssi=\(h.loraRssi) lora_snr=\(h.loraSnr) clock_offset_ms=\(h.clockOffsetMs) cfg_v=\(h.cfgVersion) filter_v=\(h.filterVersion) tx=\(P.txName(h.txPolicy)) error_flags=\(String(format: "0x%02x", h.errorFlags)) scanning=\(h.scanning)"
                + (h.phoneLost.map { " phone_lost=\($0)" } ?? "")
                + (h.ext.map { e in
                    // The Desk Pod's bytes 38-43 are always 0 (PROTOCOL.md 0x0107): only reset_reason means anything there.
                    h.role == P.roleDeskPod
                        ? String(format: " reset_reason=0x%x(%@)", e.resetReason, P.resetReasonNames(e.resetReason))
                        : String(format: " reset_reason=0x%x(%@) pair_source=%@ nods_ignored=%d excluded_per_s=%d exclude_flags=%@",
                           e.resetReason, P.resetReasonNames(e.resetReason), P.pairSourceName(e.pairSource), e.nodsIgnored,
                           e.excludedPerS, P.excludeFlagNames(e.excludeFlags))
                } ?? "")
                + (h.scanLostPerS.map { " scan_lost_per_s=\($0)" } ?? "")
                + (h.power.map { powerFields($0) } ?? "")
                + (h.keyState.map { " key_state=\(P.keyStateNames($0))" } ?? "")
                + (h.imuCal.map { c in
                    " imu_cal=\(P.calQuad(c.cal)) imu_cal_flags=\(P.imuCalFlagNames(c.flags)) hdg_q=\(P.hdgQName(c.hdgQ))"
                } ?? "")
                + (h.gattqState.map { " gattq=\(gattqLog($0, h.gattqAttempts ?? 0))" } ?? "")
                + ((h.portUartLostPerS != nil || h.uartState != nil)
                    ? " \(cableLog(h.portScanLostPerS, h.portUartLostPerS ?? 0, h.uartState))" : "")
                + (h.portBuild.map { String(format: " port_build=0x%04x", $0) } ?? "")
                + faultSuffix(h.role, h.flags)
        case P.SRC_REPORT:
            return srcReportBody(try P.parseSrcReport(p))
        case P.SESSION_IGNORE:
            if p.count < 5 { return "short" }
            return "ver=\(p[0]) op=\(p[1]) seq=\(p[2]) ttl=\(p[3]) n=\(p[4])"
        case P.SESSION_IGNORE_ACK:
            let a = try P.parseSessionIgnoreAck(p)
            return String(format: "ver=%d op=%d seq=%d ok=%d applied=%d skipped=%d total=%d crc=0x%04x gen=%d",
                          a.version, a.op, a.batchSeq, a.ok, a.applied, a.skipped, a.total, a.crc16, a.sessGen)
        case P.NEW_SIGNAL:
            return String(BtrxSignalBook().onNewSignal(try BtrxRc37Wire.parseNewSignal(p), nowMs: 0).log.dropFirst("NEW_SIGNAL ".count))
        case P.SIGNAL_ACK:
            return signalAckBody(p)
        case P.MUTE_ACK:
            let a = try P.parseMuteAck(p)
            return String(format: "op=%@ id=0x%04x result=%d evicted=0x%04x mute=%d", BtrxMuteAckTrack.opName(a.op), a.srcId, a.result, a.evicted, a.muteCount)
        case P.GATTQ_CFG:
            if p.count == BtrxRc37Wire.gattqAckLen || p.count >= BtrxRc37Wire.gattqAckWithId {
                let a = try P.parseGattqCfgAck(p)
                return String(format: "on=%d min_rssi=%d per_min=%d flags=0x%02x ok=%d %@", a.on, a.minRssi, a.perMin, a.flags, a.ok ?? -1, BtrxRc37Wire.protectLog(a.protectId))
            }
            return "on=\(p.first.map { Int($0) } ?? -1)"
        case P.DETECT, P.STEER, P.DETECT2, P.GATTQ_GET, P.GATTQ_RES:
            return "retired"
        case P.FILTER_ACK:
            let f = try P.parseFilterAck(p)
            return String(format: "version=%d op=%d ok=%d list_crc=0x%04x stored=%d", f.version, f.op, f.ok, f.listCrc, f.stored)
                + (f.srcId.map { String(format: " src_id=0x%04x", $0) } ?? "")
        case P.STEER_MUTE:
            let m = try P.parseSteerMute(p)
            return "op=\(P.muteOpName(m.op)) src=\(m.srcId)"
        case P.IMU_CAL:
            let c = try P.parseImuCal(p)
            return "op=\(P.imuCalOpName(c.op)) tag=\(c.tag)" + (c.airframe.map { " airframe=\($0)" } ?? "")
        case P.IMU_CAL_ACK:
            let k = try P.parseImuCalAck(p)
            let ext = (k.cal != nil && k.hdgQ != nil && k.airframe != nil && k.refUt != nil)
                ? " cal=\(P.calQuad(k.cal!)) hdg_q=\(P.hdgQName(k.hdgQ!)) airframe=\(k.airframe!) ref_ut=\(k.refUt!)" : ""
            return "op=\(P.imuCalOpName(k.op)) tag=\(k.tag) status=\(P.imuCalStatusName(k.status)) cal_flags=\(P.imuCalFlagNames(k.flags)) " +
                "roll_x2=\(k.rollX2) pitch_x2=\(k.pitchX2) tilt_x2=\(k.tiltX2) face=\(P.imuFaceName(k.face)) y=\(P.imuYName(k.yPoints)) " +
                "gyro_bias_x10=\(k.gyroBiasX10.map(String.init).joined(separator: ","))" + ext
        case P.START, P.STOP:
            guard p.count >= 9 else { return p.isEmpty ? "" : "raw=\(P.hex(p))" }
            return "session_id=\(P.u32(p, 0)) time_ms=\(P.u32(p, 4)) profile=\(Int(p[8]))"
        case P.DFU_REQ:
            guard p.count >= P.dfuReqLen else { return "raw=\(P.hex(p))" }
            return "target=\(Int(p[0])) op=\(Int(p[1])) token=\(P.u32(p, 2))"
        case P.DFU_ACK:
            let a = try P.parseDfuAck(p)
            return "status=\(P.dfuStatusName(a.status)) target=\(a.target) op=\(a.op) token=\(a.token) addr=\(a.addressText)"
        case P.ORIENT:
            let o = try P.parseOrient(p)
            let heading = o.headingDeg.map { String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), $0) } ?? "none"
            return "t_ms=\(o.tMs) flags=\(P.orientFlagNames(o.flags)) cal=\(P.calQuad(o.cal)) mag_ut=\(o.magUt) heading=\(heading) q=\(o.q.map(String.init).joined(separator: ","))"
        default:
            return p.isEmpty ? "" : "raw=\(P.hex(p))"
        }
    }

    /// Role 4 only: which IMU fault the flags name.
    private static func faultSuffix(_ role: Int, _ flags: Int) -> String {
        role == BtrxProtocol.roleDroneImuFault ? " fault=\(BtrxProtocol.droneFaultKind(flags) ?? "unknown")" : ""
    }

    /// HEALTH supply fields (build 0x010B), same text as Android.
    public static func srcReportBody(_ st: BtrxRc37Wire.SrcReport) -> String {
        let yaw = st.yawX10.map { String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), Double($0) / 10.0) } ?? "-"
        let attAge = st.attAge == 255 ? ">5100" : "\(st.attAge * 20)ms"
        let recs = st.records.map { r -> String in
            let port = r.rssiPort.map { "\($0)x\(r.nPort)" } ?? "-"
            let stbd = r.rssiStbd.map { "\($0)x\(r.nStbd)" } ?? "-"
            let age = r.age == 255 ? ">5100" : "\(r.age * 20)"
            return String(format: "%04x:%@/%@@%@", r.srcId, port, stbd, age)
        }.joined(separator: ",")
        let roll = String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), Double(st.rollX2) / 2.0)
        let pitch = String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), Double(st.pitchX2) / 2.0)
        return "SRC_REPORT rseq=\(st.rseq) t=\(st.tMs) n=\(st.n) unsent=\(st.unsent) lost=\(st.lost) mute=\(st.muteCount) " +
            "att=\(BtrxProtocol.srcFlagNames(st.flags)) roll=\(roll) pitch=\(pitch) yaw=\(yaw) att_age=\(attAge) epoch=\(st.yawEpoch) recs=[\(recs)]"
    }

    private static func signalAckBody(_ p: [UInt8]) -> String {
        if p.isEmpty || (p.count - 1) % 4 != 0 { return "decode-error=length" }
        let n = (p.count - 1) / 4
        let op = Int(p[0]) == BtrxProtocol.sackHave ? "have" : "need-full"
        return "op=\(op) n=\(n)"
    }

    public static func gattqLog(_ state: Int, _ attempts: Int) -> String {
        let on = state & BtrxProtocol.gattqOn != 0 ? "on" : "off"
        let running = state & BtrxProtocol.gattqRunning != 0 ? "running" : "idle"
        return "\(on),\(running) attempts=\(attempts)"
    }

    public static func cableLog(_ scanLost: Int?, _ uartLost: Int, _ uart: Int?) -> String {
        let scan = scanLost.map { "\($0)/s" } ?? "stale"
        let head = "portScanLost=\(scan) cableLost=\(uartLost)/s"
        guard let uart else { return head }
        let fb = (uart & BtrxProtocol.uartFallbackMask) >> 1
        let fresh = uart & BtrxProtocol.uartPortStatFresh == 0 ? "no-data,stale" : "fresh"
        return "\(head) fallbacks=\(fb),\(fresh)"
    }

    public static func powerFields(_ w: BtrxProtocol.HealthPower) -> String {
        String(format: " vdd_mv=%d vdd_min_mv=%d vddh_mv=%d vddh_min_mv=%d vbat_mv=%d power_flags=0x%02x(%@) boot_cause=%d(%@) vbus_drops=%d",
               w.vddMv, w.vddMinMv, w.vddhMv, w.vddhMinMv, w.vbatMv, w.powerFlags, BtrxProtocol.powerFlagNames(w.powerFlags),
               w.bootCause, BtrxProtocol.bootCauseName(w.bootCause), w.vbusDrops)
    }
}

import Foundation

/// RC-34 pure helpers. Same numbers, sentences, and log lines as Android's BtrxRc34.kt.
/// Live cues are shorter than the engine heatmap fade (25 s / 60 s), which this file does not change.
///
/// Device-type wording, what is verified from the RC-34 / RC-30 logs versus what is only a pattern:
/// - Verified: company 0x0075 + mfg subtype 0x42 + public address + no advertised name + STEER kind
///   unknown is `"Samsung device"`. That is src 60811 (Note 9 in the test, not on the radio), and
///   the same fingerprint on 48121 / 16663 / 48653, which are different public tails and are not linked.
/// - Verified: company 0x02E1, or an advertised or UI name containing victron, connie, or rngssl
///   (ConnieCharger, RNGSSL121BAT, ConnieBatteries), is the charger sentence. Apple mfg types already
///   classified in `bb_ident.c` (phone 0x10 / 0x0C / 0x05 / 0x0F, computer 0x09, Find My phone only
///   when the status nibble is present) keep "likely phone" / "likely computer".
/// - Guess, same sentence pattern, not claimed from a SIG table in this repo: any other known maker
///   (makeName or the company catalog) with no further evidence is `"<maker> device"`; clock / display /
///   remote-control GAP categories (`>> 6` in {4, 5, 6}) count as an appliance; company 0x03B1, or a
///   name containing otodata, is `"Otodata, likely appliance"`. Another appliance keyword is
///   `"<maker>, likely appliance"` or `"<advertised name>, likely appliance"`. Service UUIDs
///   0xFE2C / 0xFEF3 / 0xFCF1 with company 0, no advertised name, and no makeName are
///   "device with an Android service id". A generated UI label does not count as a name.
public enum BtrxRc34 {
    public static let liveMs: Int64 = 5_000
    public static let dropMs: Int64 = 8_000
    public static let liveUs: Int64 = 5_000_000
    public static let dropUs: Int64 = 8_000_000
    public static let linkQuietMinMs: Int64 = 2_000
    public static let linkQuietMaxMs: Int64 = 30_000
    public static let linkOverlapMs: Int64 = 1_000
    public static let linkRssiDb = 10
    public static let linkConfirmReports = 3
    public static let linkConfirmMs: Int64 = 3_000
    public static let linkConfirmUs: Int64 = 3_000_000
    public static let samsungCompany = 0x0075
    public static let samsungMfg = 0x42
    public static let applePhoneMfg: Set<Int> = [0x10, 0x0C, 0x05, 0x0F]
    public static let appleComputerMfg = 0x09
    public static let appleFindMy = 0x12
    /// GAP appearance category (`value >> 6`) for a phone. 0x0040.
    public static let appearancePhone = 1
    /// Guess: clock, display, remote control. Not phone, computer, watch, tag, or a sensor.
    public static let appearanceAppliance: Set<Int> = [4, 5, 6]

    public static let heardNoDirection = "Heard, no direction yet"
    public static let kindUnknown = "unknown device"
    public static let kindAndroidService = "device with an Android service id"
    public static let kindSamsung = "Samsung device"
    public static let kindApple = "Apple device"
    public static let kindVictron = "Victron Energy device"
    public static let kindSamsungPhone = "Samsung, likely phone"
    public static let kindApplePhone = "Apple, likely phone"
    public static let kindAppleComputer = "Apple, likely computer"
    public static let kindSamsungAppliance = "Samsung, likely appliance"
    public static let kindVictronCharger = "Victron Energy, likely charger or battery"
    public static let kindOtodataAppliance = "Otodata, likely appliance"

    public static func keepLog(srcId: Int) -> String { "BBMUTE keep src=\(srcId) bit5=1 asked=0" }

    public static func linkLog(logicalId: Int, oldShort: String, newShort: String, conf: Int) -> String {
        "BBLINK app L=\(logicalId) Samsung/0x42 old=\(oldShort) new=\(newShort) conf=\(conf) reason=short_burst"
    }

    /// The app asked to hide this source (user-confirmed own, user mute, row Ignore, or category rule).
    /// `launch` is unused: a launch-point tag is not a mute.
    public static func appAsked(own: Bool, row: Bool, user: Bool, rule: Bool, launch: Bool) -> Bool {
        _ = launch
        return own || row || user || rule
    }

    /// Hide only when the app asked. STEER bit 5 means some source is muted on the pod, not this one.
    /// A full mute table does not hide a source the app did not ask to mute. A requested mute that
    /// overflowed the 8 pod slots stays hidden in the app.
    public static func treatSteerMutedBit(appAsked: Bool, steerBit5: Bool, muteTableFull: Bool) -> Bool {
        _ = steerBit5
        _ = muteTableFull
        return appAsked
    }

    /// Bit 5 is never written onto the target's SRC_MUTED. The pod-wide bit stays with the mute planner.
    public static func copySteerMutedBit(steerBit5: Bool) -> Bool {
        _ = steerBit5
        return false
    }

    public static func ageMs(nowUs: Int64, thenUs: Int64) -> Int64 {
        max(Int64(0), (nowUs - thenUs) / 1_000)
    }

    public static func dropped(ageMs: Int64) -> Bool { ageMs > dropMs }
    public static func grey(ageMs: Int64) -> Bool { ageMs > liveMs && ageMs <= dropMs }
    /// Heard in the last LIVE_MS, including a report exactly LIVE_MS old.
    public static func current(ageMs: Int64) -> Bool { ageMs >= 0 && ageMs <= liveMs }

    public static func rayVisible(ageUs: Int64) -> Bool { ageUs >= 0 && ageUs <= dropUs }

    /// 1 while the ray is current, the existing dim fraction once it is only grey.
    public static func rayAlpha(ageUs: Int64) -> CGFloat {
        ageUs > liveUs ? 0.35 : 1
    }

    public static func directionLine(rayCentreDeg: Double?, rayAgeMs: Int64?, headingDeg: Double?, ambiguous: Bool,
                                     effectiveReports: Float, hasEstimate: Bool, heardAgeMs: Int64) -> String? {
        if hasEstimate { return nil }
        if let centre = rayCentreDeg, let rayAge = rayAgeMs, rayAge >= 0, rayAge <= dropMs,
           let heading = headingDeg, heading.isFinite {
            let seconds = Int(rayAge / 1_000)
            let rel = BtrxDirectionCue.wrap180(centre - heading)
            let rough = !(effectiveReports.isFinite && effectiveReports >= 8)
            if ambiguous { return ambiguousLine(rel, seconds, rough) }
            let sector = BtrxDirectionCue.sector(rel)
            if rough { return "Direction: \(sector) (rough, \(seconds) s ago)" }
            return "Direction: \(sector) (\(seconds) s ago)"
        }
        let heard = min(heardAgeMs, rayAgeMs ?? heardAgeMs)
        if heard >= 0 && heard <= dropMs { return heardNoDirection }
        return nil
    }

    private static func ambiguousLine(_ rel: Double, _ ageS: Int, _ rough: Bool) -> String {
        let mark = rough ? "rough, " : ""
        let a = abs(rel)
        if a <= 22.5 || a >= 157.5 { return "Direction: ahead or behind (\(mark)\(ageS) s ago)" }
        let side = rel < 0 ? "LEFT" : "RIGHT"
        return "Direction: \(side) side, front or back unsure (\(mark)\(ageS) s ago)"
    }

    public static func directionLine(_ source: BtrxBearingSource, yawDeg: Double?, nowUs: Int64) -> String? {
        let ray = source.latestRay
        let rayAge = ray.map { ageMs(nowUs: nowUs, thenUs: $0.tUs) }
        return directionLine(rayCentreDeg: ray.map { Double($0.centreTrueDeg) }, rayAgeMs: rayAge, headingDeg: yawDeg,
                             ambiguous: ray?.ambiguous == true, effectiveReports: source.effectiveReports,
                             hasEstimate: source.estimate != nil, heardAgeMs: ageMs(nowUs: nowUs, thenUs: source.lastHeardUs))
    }

    /// Focused "Where next" line, or the went-quiet / radio sentence that replaces it.
    /// Radio-link and "others are ignored" from ``BtrxQuietReason`` win when `podKnown` is set and they apply.
    /// After DROP_MS the short quiet sentence replaces a stale direction and a stale estimate.
    public static func focusLine(_ source: BtrxBearingSource, sources: [BtrxBearingSource], yawDeg: Double?, nowUs: Int64,
                                 droneLat: Double?, droneLon: Double?, nowMs: Int64 = 0, lastPodFrameMs: Int64? = nil,
                                 othersIgnored: Bool = false, healthAdvSum: Int? = nil, healthAgeMs: Int64? = nil,
                                 podKnown: Bool = false, deskConnected: Bool = false, droneConnected: Bool = false,
                                 reportsIgnored: Bool = false) -> String {
        let heard = ageMs(nowUs: nowUs, thenUs: source.lastHeardUs)
        if dropped(ageMs: heard) {
            if podKnown, let reason = BtrxQuietReason.reason(
                nowMs: nowMs, watchedLastMs: nowMs - heard, lastPodFrameMs: lastPodFrameMs,
                lastOtherHeardMs: otherLastMs(source, sources: sources, nowMs: nowMs, nowUs: nowUs),
                othersIgnored: othersIgnored, healthAdvSum: healthAdvSum, healthAgeMs: healthAgeMs,
                newSince: 0, deskConnected: deskConnected, droneConnected: droneConnected, reportsIgnored: reportsIgnored),
               quietReasonWins(reason) {
                return reason
            }
            return quietLine(source, sources: sources, nowUs: nowUs, ageMs: heard)
        }
        if let estimate = source.estimate {
            let lat = droneLat ?? source.latestRay?.apexLat
            let lon = droneLon ?? source.latestRay?.apexLon
            if let lat, let lon {
                let fix = BtrxWhereNext.geodesic(fromLat: lat, fromLon: lon, toLat: estimate.lat, toLon: estimate.lon)
                return BtrxRc33.whereNext(BtrxRc33.fromDrone(bearing: fix.bearing, meters: fix.meters))
            }
        }
        let cue = directionLine(source, yawDeg: yawDeg, nowUs: nowUs) ?? heardNoDirection
        return BtrxRc33.whereNext(cue)
    }

    /// Radio-link, "the others are ignored", and the ignored-but-the-pod-still-hears case.
    /// The longer "others still heard" sentence stays on the list; the focus line uses ``quietLine``.
    /// Radio-link sentence is omitted in the RC-39 ignoring state. Other winning sentences stay.
    public static func priorityQuiet(_ reason: String?, deskConnected: Bool = false, droneConnected: Bool = false,
                                     reportsIgnored: Bool = false) -> String? {
        guard let reason else { return nil }
        if reason.hasPrefix("No reports from the Drone Pod") {
            return BtrxRc39Display.omitQuietBanner(reason, deskConnected: deskConnected, droneConnected: droneConnected,
                                                   reportsIgnored: reportsIgnored)
        }
        if reason.hasPrefix("Quiet for ") { return reason }
        if reason.hasPrefix("Only this one is quiet") && reason.contains("the Drone Pod still hears") { return reason }
        return nil
    }

    static func quietReasonWins(_ reason: String) -> Bool {
        if reason.hasPrefix("No reports from the Drone Pod") { return true }
        if reason.hasPrefix("Quiet for ") { return true }
        if reason.contains("the Drone Pod still hears others") { return true }
        return false
    }

    public static func quietLine(_ source: BtrxBearingSource, sources: [BtrxBearingSource], nowUs: Int64, ageMs heard: Int64) -> String {
        let q = BtrxQuietReason.clockMs(heard)
        let label = source.uiName
        let others = sources.contains { other in
            other.key != source.key && !other.superseded && !other.ignored && ageMs(nowUs: nowUs, thenUs: other.lastHeardUs) <= liveMs
        }
        if !others { return "\(label) went quiet (\(q)). Nothing else is being heard." }
        var text = "\(label) went quiet (\(q)). Others are still heard — it may have changed address."
        let since = newSinceLabels(source, sources: sources, nowUs: nowUs)
        if !since.isEmpty { text += " New since: " + since.joined(separator: ", ") }
        return text
    }

    private static func otherLastMs(_ source: BtrxBearingSource, sources: [BtrxBearingSource], nowMs: Int64, nowUs: Int64) -> Int64? {
        let ages = sources.filter { $0.key != source.key }.map { ageMs(nowUs: nowUs, thenUs: $0.lastHeardUs) }
        guard let youngest = ages.min() else { return nil }
        return nowMs - youngest
    }

    /// Confirmed app or engine successor, or a new Samsung/0x42 (or the same make) since this source went quiet. Max 3.
    public static func newSinceLabels(_ source: BtrxBearingSource, sources: [BtrxBearingSource], nowUs: Int64) -> [String] {
        var out: [String] = []
        func add(_ label: String) {
            let text = label.isEmpty ? "" : label
            guard !text.isEmpty, !out.contains(text), out.count < 3 else { return }
            out.append(text)
        }
        for link in rotationLinks(sources, nowUs: nowUs) where link.confirmed && link.oldKey == source.key {
            if let neu = sources.first(where: { $0.key == link.newKey }) { add(neu.uiName) }
        }
        if source.logicalId != 0 {
            for s in sources where s.key != source.key && s.logicalId == source.logicalId && s.firstHeardUs > source.lastHeardUs {
                add(s.uiName)
            }
        }
        let make = source.companyId != 0 ? source.companyId : source.make
        for s in sources where s.key != source.key && s.firstHeardUs > source.lastHeardUs {
            let sm = s.companyId != 0 ? s.companyId : s.make
            if samsung42(s) || (make != 0 && sm == make) { add(s.uiName) }
        }
        return out
    }

    public static func strongestKey(_ sources: [BtrxBearingSource], nowUs: Int64) -> UInt64? {
        sources.filter { s in
            !s.ignored && !s.superseded && !s.ownSuspect
                && !treatSteerMutedBit(appAsked: s.muted, steerBit5: false, muteTableFull: false)
                && s.lastRssiDbm != nil && current(ageMs: ageMs(nowUs: nowUs, thenUs: s.lastHeardUs))
        }.max { a, b in
            let ra = a.lastRssiDbm ?? Int.min
            let rb = b.lastRssiDbm ?? Int.min
            if ra != rb { return ra < rb }
            if a.lastHeardUs != b.lastHeardUs { return a.lastHeardUs < b.lastHeardUs }
            return a.key > b.key
        }?.key
    }

    public struct Peer: Equatable, Sendable {
        public var key: UInt64
        public var srcId: Int
        public var shortId: String
        public var label: String
        public var company: Int
        public var makeName: String?
        public var uiName: String
        public var modelKind: Int
        public var model: Int
        public var mfg0: Int?
        public var addrType: Int
        public var services: Set<Int>
        public var appearance: Int?
        public var firstHeardUs: Int64
        public var lastHeardUs: Int64
        public var meanRssi: Int
        public var lastRssi: Int
        public var reports: Int
        public var logicalId: Int
        public var muted: Bool
        public var ignored: Bool
        public init(key: UInt64, srcId: Int, shortId: String, label: String, company: Int, makeName: String? = nil,
                    uiName: String = "", modelKind: Int = 0, model: Int = 0, mfg0: Int? = nil, addrType: Int = 0xFF,
                    services: Set<Int> = [], appearance: Int? = nil, firstHeardUs: Int64 = 0, lastHeardUs: Int64 = 0,
                    meanRssi: Int = -128, lastRssi: Int = -128, reports: Int = 0, logicalId: Int = 0,
                    muted: Bool = false, ignored: Bool = false) {
            self.key = key; self.srcId = srcId; self.shortId = shortId; self.label = label; self.company = company
            self.makeName = makeName; self.uiName = uiName.isEmpty ? label : uiName; self.modelKind = modelKind
            self.model = model; self.mfg0 = mfg0; self.addrType = addrType; self.services = services
            self.appearance = appearance; self.firstHeardUs = firstHeardUs; self.lastHeardUs = lastHeardUs
            self.meanRssi = meanRssi; self.lastRssi = lastRssi; self.reports = reports; self.logicalId = logicalId
            self.muted = muted; self.ignored = ignored
        }
    }

    public struct Link: Equatable, Sendable {
        public var oldKey: UInt64
        public var newKey: UInt64
        public var oldSrc: Int
        public var newSrc: Int
        public var confirmed: Bool
        public var log: String
        public var followMute: Bool
        public var followIgnore: Bool
        public init(oldKey: UInt64, newKey: UInt64, oldSrc: Int, newSrc: Int, confirmed: Bool, log: String,
                    followMute: Bool, followIgnore: Bool) {
            self.oldKey = oldKey; self.newKey = newKey; self.oldSrc = oldSrc; self.newSrc = newSrc
            self.confirmed = confirmed; self.log = log; self.followMute = followMute; self.followIgnore = followIgnore
        }
    }

    /// App-side Samsung/0x42 rotation. Nil when the pair must not be linked (two public addresses,
    /// overlapping hears, quiet gap outside 2...30 s, RSSI, or neither address random).
    /// Does not merge engine estimates. `confirmed` is 3 reports or 3 s on the new source.
    public static func rotationLink(old: Peer, new: Peer, nowUs: Int64) -> Link? {
        guard old.srcId != 0, new.srcId != 0, old.srcId != new.srcId else { return nil }
        guard candidate(old, new) else { return nil }
        // Two public addresses are different devices (60811, 48121, 16663). At least one must be random.
        if old.addrType == 0 && new.addrType == 0 { return nil }
        let gapMs = (new.firstHeardUs - old.lastHeardUs) / 1_000
        let overlap = old.firstHeardUs <= new.lastHeardUs && new.firstHeardUs <= old.lastHeardUs
        if overlap || gapMs < linkOverlapMs { return nil }
        if gapMs < linkQuietMinMs || gapMs > linkQuietMaxMs { return nil }
        if abs(new.lastRssi - old.meanRssi) > linkRssiDb { return nil }
        let ageMs = ageMs(nowUs: nowUs, thenUs: new.firstHeardUs)
        let confirmed = new.reports >= linkConfirmReports || ageMs >= linkConfirmMs
        let logical = old.logicalId != 0 ? old.logicalId : (new.logicalId != 0 ? new.logicalId : old.srcId)
        let conf = max(new.reports, confirmed ? linkConfirmReports : 0)
        let log = linkLog(logicalId: logical, oldShort: short(old), newShort: short(new), conf: conf)
        return Link(oldKey: old.key, newKey: new.key, oldSrc: old.srcId, newSrc: new.srcId, confirmed: confirmed, log: log,
                    followMute: confirmed && old.muted, followIgnore: confirmed && old.ignored)
    }

    public static func rotationLinks(_ sources: [BtrxBearingSource], nowUs: Int64,
                                     info: (BtrxBearingSource) -> BtrxDeviceInfo? = { _ in nil }) -> [Link] {
        let peers = sources.map { peer($0, info: info($0)) }
        var out: [Link] = []
        for old in peers {
            for neu in peers where neu.srcId != old.srcId {
                guard neu.firstHeardUs > old.lastHeardUs, let link = rotationLink(old: old, new: neu, nowUs: nowUs) else { continue }
                out.append(link)
            }
        }
        return out
    }

    public static func peer(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> Peer {
        let company = source.companyId != 0 ? source.companyId : source.make
        let mfg: Int? = source.modelKind == BtrxIdentText.modelMfgType ? (source.model & 0xFF) : nil
        return Peer(key: source.key, srcId: source.srcId, shortId: source.shortID, label: source.uiName, company: company,
                    makeName: source.makeName ?? BtrxMakers.maker(company), uiName: source.uiName,
                    modelKind: source.modelKind, model: source.model, mfg0: mfg, addrType: source.addrType,
                    services: Set(info?.serviceData.map(\.uuid16) ?? []), appearance: info?.appearance,
                    firstHeardUs: source.firstHeardUs, lastHeardUs: source.lastHeardUs,
                    meanRssi: source.lastRssiDbm ?? -128, lastRssi: source.lastRssiDbm ?? -128,
                    reports: source.reportsIn, logicalId: source.logicalId, muted: source.muted, ignored: source.ignored)
    }

    private static func short(_ peer: Peer) -> String {
        if !peer.shortId.isEmpty { return peer.shortId }
        if !peer.label.isEmpty { return peer.label }
        return String(peer.srcId)
    }

    private static func candidate(_ a: Peer, _ b: Peer) -> Bool {
        guard samsung(a) && samsung(b) else { return false }
        if is42(a) && is42(b) { return true }
        // 0x42 missing on at least one record: the service/appearance fingerprint has to agree.
        guard !is42(a) || !is42(b), let fa = fingerprint(a), fa == fingerprint(b) else { return false }
        return true
    }

    private static func samsung(_ p: Peer) -> Bool {
        if p.company == samsungCompany { return true }
        if p.makeName?.caseInsensitiveCompare("Samsung") == .orderedSame { return true }
        return p.uiName.lowercased().contains("samsung")
    }

    private static func is42(_ p: Peer) -> Bool {
        if p.mfg0 == samsungMfg { return true }
        return p.modelKind == BtrxIdentText.modelMfgType && (p.model & 0xFF) == samsungMfg
    }

    private static func samsung42(_ s: BtrxBearingSource) -> Bool {
        let company = s.companyId != 0 ? s.companyId : s.make
        guard company == samsungCompany || s.makeName?.caseInsensitiveCompare("Samsung") == .orderedSame
                || s.uiName.lowercased().contains("samsung") else { return false }
        return s.modelKind == BtrxIdentText.modelMfgType && (s.model & 0xFF) == samsungMfg
    }

    private static func fingerprint(_ p: Peer) -> String? {
        if p.services.isEmpty && p.appearance == nil { return nil }
        let svcs = p.services.sorted().map(String.init).joined(separator: ",")
        return "\(svcs)|\(p.appearance.map(String.init) ?? "-")"
    }

    public static func deviceKind(company: Int, makeName: String?, uiName: String, advertised: String?, modelKind: Int,
                                  model: Int, devClass: Int, services: Set<Int>, appearance: Int?,
                                  findMyPhone: Bool = false) -> String {
        let maker = makerName(company: company, makeName: makeName, uiName: uiName, advertised: advertised)
        let nameHay = ((advertised ?? "") + "\n" + uiName).lowercased()
        if company == BtrxRc33.companyVictron || nameHay.contains("victron") || nameHay.contains("connie")
            || nameHay.contains("rngssl") {
            return kindVictronCharger
        }
        if appliance(nameHay: nameHay, company: company, appearance: appearance) {
            if maker == "Samsung" || company == samsungCompany { return kindSamsungAppliance }
            if company == BtrxRc33.companyOtodata || nameHay.contains("otodata") { return kindOtodataAppliance }
            if let maker, maker != "Samsung", maker != "Victron Energy" { return "\(maker), likely appliance" }
            if let advertised, !advertised.isEmpty { return "\(advertised), likely appliance" }
        }
        let phone = devClass == 1 || appearanceCategory(appearance) == appearancePhone || findMyPhone
            || (company == BtrxRc33.companyApple && applePhoneMfg.contains(model & 0xFF) && modelKind == BtrxIdentText.modelMfgType)
        let computer = devClass == 6 || (company == BtrxRc33.companyApple && (model & 0xFF) == appleComputerMfg
            && modelKind == BtrxIdentText.modelMfgType)
        if computer && (maker == "Apple" || company == BtrxRc33.companyApple) { return kindAppleComputer }
        if phone && (maker == "Samsung" || company == samsungCompany) { return kindSamsungPhone }
        if phone && (maker == "Apple" || company == BtrxRc33.companyApple) { return kindApplePhone }
        if let maker {
            if maker == "Samsung" { return kindSamsung }
            if maker == "Apple" { return kindApple }
            if maker == "Victron Energy" { return kindVictron }
            return "\(maker) device"
        }
        let advertisedBlank = advertised?.isEmpty != false
        let makeBlank = makeName?.isEmpty != false
        // uiName alone must not block this: a generated label or the test placeholder "x" is not a name.
        if company == 0 && advertisedBlank && makeBlank && !services.isEmpty
            && !services.isDisjoint(with: BtrxRc33.googleServiceIds) {
            return kindAndroidService
        }
        return kindUnknown
    }

    public static func deviceKind(_ source: BtrxBearingSource, info: BtrxDeviceInfo? = nil) -> String {
        let company = source.companyId != 0 ? source.companyId : source.make
        return deviceKind(company: company, makeName: source.makeName ?? BtrxMakers.maker(company), uiName: source.uiName,
                          advertised: info?.name, modelKind: source.modelKind, model: source.model, devClass: source.devClass,
                          services: Set(info?.serviceData.map(\.uuid16) ?? []), appearance: info?.appearance)
    }

    private static func appearanceCategory(_ appearance: Int?) -> Int? {
        guard let appearance else { return nil }
        return appearance >> 6
    }

    private static func appliance(nameHay: String, company: Int, appearance: Int?) -> Bool {
        if company == BtrxRc33.companyOtodata { return true }
        if BtrxRc33.applianceNeedles.contains(where: { nameHay.contains($0) }) { return true }
        if let cat = appearanceCategory(appearance), appearanceAppliance.contains(cat) { return true }
        return false
    }

    private static func makerName(company: Int, makeName: String?, uiName: String, advertised: String?) -> String? {
        if company == samsungCompany || makeName?.caseInsensitiveCompare("Samsung") == .orderedSame
            || uiName.lowercased().hasPrefix("samsung") || (advertised?.lowercased().hasPrefix("samsung") == true) {
            return "Samsung"
        }
        if company == BtrxRc33.companyApple || makeName?.caseInsensitiveCompare("Apple") == .orderedSame
            || uiName.lowercased().hasPrefix("apple") || (advertised?.lowercased().hasPrefix("apple") == true) {
            return "Apple"
        }
        if company == BtrxRc33.companyVictron { return "Victron Energy" }
        if let makeName, !makeName.isEmpty { return makeName }
        if company != 0 { return BtrxMakers.maker(company) }
        return nil
    }

    public struct Sample: Equatable, Sendable {
        public var tMs: Int64
        public var srcId: Int
        public var label: String
        public var shortId: String
        public var company: Int
        public var mfg0: Int
        public var addrType: Int
        public var rssi: Int
        public var rayDeg: Double?
        public var halfWidthDeg: Double?
        public var lastHeardAgeMs: Int64
        public var appAskedMute: Bool
        public var steerBit5: Bool
        public var muteTableFull: Bool
        public var headingDeg: Double?
        public var effectiveReports: Float
        public var devClass: Int
        public var name: String?
        public var serviceUuid: Int
        public var appearance: Int?
        public var firstHeardAgeMs: Int64
        public var reports: Int
        public var logicalId: Int
        public init(tMs: Int64, srcId: Int, label: String, shortId: String = "", company: Int, mfg0: Int, addrType: Int,
                    rssi: Int, rayDeg: Double? = nil, halfWidthDeg: Double? = nil, lastHeardAgeMs: Int64,
                    appAskedMute: Bool, steerBit5: Bool, muteTableFull: Bool, headingDeg: Double? = nil,
                    effectiveReports: Float = 1, devClass: Int = 0, name: String? = nil, serviceUuid: Int = 0,
                    appearance: Int? = nil, firstHeardAgeMs: Int64? = nil, reports: Int = 1, logicalId: Int = 0) {
            self.tMs = tMs; self.srcId = srcId; self.label = label; self.shortId = shortId.isEmpty ? label : shortId
            self.company = company; self.mfg0 = mfg0; self.addrType = addrType; self.rssi = rssi; self.rayDeg = rayDeg
            self.halfWidthDeg = halfWidthDeg; self.lastHeardAgeMs = lastHeardAgeMs; self.appAskedMute = appAskedMute
            self.steerBit5 = steerBit5; self.muteTableFull = muteTableFull; self.headingDeg = headingDeg
            self.effectiveReports = effectiveReports; self.devClass = devClass; self.name = name
            self.serviceUuid = serviceUuid; self.appearance = appearance
            self.firstHeardAgeMs = firstHeardAgeMs ?? lastHeardAgeMs; self.reports = reports; self.logicalId = logicalId
        }
    }

    public struct Shown: Equatable, Sendable {
        public var srcId: Int
        public var hidden: Bool
        public var cue: String?
        public var strongest: Bool
        public var kind: String
        public var toastEligible: Bool
        public var appLinkSrc: Int?
        public var keepLog: String?
        public init(srcId: Int, hidden: Bool, cue: String?, strongest: Bool, kind: String, toastEligible: Bool,
                    appLinkSrc: Int?, keepLog: String?) {
            self.srcId = srcId; self.hidden = hidden; self.cue = cue; self.strongest = strongest; self.kind = kind
            self.toastEligible = toastEligible; self.appLinkSrc = appLinkSrc; self.keepLog = keepLog
        }
    }

    /// One instant. `tMs` is the shared clock; ages are already relative to it.
    public static func replay(_ rows: [Sample]) -> [Shown] {
        let peers = rows.map { samplePeer($0) }
        var links: [Link] = []
        for old in peers {
            for neu in peers where neu.srcId != old.srcId {
                let oldUs = -oldAge(rows, old.srcId)
                let newUs = -oldAge(rows, neu.srcId)
                var o = old
                var n = neu
                o.firstHeardUs = -firstAge(rows, old.srcId)
                o.lastHeardUs = oldUs
                n.firstHeardUs = -firstAge(rows, neu.srcId)
                n.lastHeardUs = newUs
                if let link = rotationLink(old: o, new: n, nowUs: 0) { links.append(link) }
            }
        }
        let loudest = rows.filter { row in
            !treatSteerMutedBit(appAsked: row.appAskedMute, steerBit5: row.steerBit5, muteTableFull: row.muteTableFull)
                && current(ageMs: row.lastHeardAgeMs)
        }.max { a, b in
            if a.rssi != b.rssi { return a.rssi < b.rssi }
            if a.lastHeardAgeMs != b.lastHeardAgeMs { return a.lastHeardAgeMs > b.lastHeardAgeMs }
            return a.srcId > b.srcId
        }?.srcId
        return rows.map { row in
            let hidden = treatSteerMutedBit(appAsked: row.appAskedMute, steerBit5: row.steerBit5, muteTableFull: row.muteTableFull)
            let cue = directionLine(rayCentreDeg: row.rayDeg, rayAgeMs: row.rayDeg == nil ? nil : row.lastHeardAgeMs,
                                    headingDeg: row.headingDeg, ambiguous: false, effectiveReports: row.effectiveReports,
                                    hasEstimate: false, heardAgeMs: row.lastHeardAgeMs)
            let kind = deviceKind(company: row.company, makeName: nil, uiName: row.label, advertised: row.name,
                                  modelKind: BtrxIdentText.modelMfgType, model: row.mfg0, devClass: row.devClass,
                                  services: row.serviceUuid == 0 ? [] : [row.serviceUuid], appearance: row.appearance)
            let linked = links.first { $0.confirmed && ($0.oldSrc == row.srcId || $0.newSrc == row.srcId) }
            let other = linked.map { $0.oldSrc == row.srcId ? $0.newSrc : $0.oldSrc }
            let keep = (!hidden && row.steerBit5 && !row.appAskedMute) ? keepLog(srcId: row.srcId) : nil
            let toast = !hidden && row.lastHeardAgeMs <= liveMs
            return Shown(srcId: row.srcId, hidden: hidden, cue: cue, strongest: row.srcId == loudest, kind: kind,
                         toastEligible: toast, appLinkSrc: other, keepLog: keep)
        }
    }

    private static func samplePeer(_ row: Sample) -> Peer {
        Peer(key: UInt64(row.srcId), srcId: row.srcId, shortId: row.shortId, label: row.label, company: row.company,
             uiName: row.label, modelKind: BtrxIdentText.modelMfgType, model: row.mfg0, mfg0: row.mfg0,
             addrType: row.addrType, services: row.serviceUuid == 0 ? [] : [row.serviceUuid], appearance: row.appearance,
             firstHeardUs: -row.firstHeardAgeMs * 1_000, lastHeardUs: -row.lastHeardAgeMs * 1_000,
             meanRssi: row.rssi, lastRssi: row.rssi, reports: row.reports, logicalId: row.logicalId,
             muted: row.appAskedMute, ignored: false)
    }

    private static func oldAge(_ rows: [Sample], _ src: Int) -> Int64 {
        (rows.first { $0.srcId == src }?.lastHeardAgeMs ?? 0) * 1_000
    }

    private static func firstAge(_ rows: [Sample], _ src: Int) -> Int64 {
        (rows.first { $0.srcId == src }?.firstHeardAgeMs ?? 0) * 1_000
    }
}

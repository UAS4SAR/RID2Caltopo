import Foundation

/// Primary telemetry window. The stream steering overlay follows it. The map layer does not.
public enum BtrxTelemetryWindow: String, Sendable, Equatable {
    case map, stream
}

/// Where BTRX telemetry is drawn. The map (bearing layer, Nearby Signals, Pinpoint) is shown
/// while BTRX is on and the Desk Pod link is READY. It does not have to be the primary telemetry
/// window (Ken, Dec 10). Callers already skip the small inset / picture-in-picture map.
///
/// The stream steering overlay follows the primary window only: full-screen map or stream (with or
/// without the other as a picture-in-picture inset) is primary; in a split (side by side or top
/// and bottom) the pane with the larger on-screen area is. The compact stream PiP never shows
/// the steering overlay.
///
/// Near 50/50 the choice holds (`hysteresis`): the other pane has to reach 55 % of the two
/// panes' area to take over, so dragging the divider about the middle does not flicker. An exact
/// tie with nothing to hold (`tie`) goes to the map. Same as Android's BtrxTelemetryRoute;
/// cases in test-fixtures/btrx/telemetry-route.tsv.
public enum BtrxTelemetryRoute {
    /// Share past 50 % the other pane needs before telemetry moves to it.
    public static let hysteresis = 0.05
    /// An exact tie with no current window: the map.
    public static let tie = BtrxTelemetryWindow.map

    /// Areas in any unit (0 = pane not shown); `previous` = the window telemetry is on now, if any.
    public static func primary(mapArea: Double, streamArea: Double, previous: BtrxTelemetryWindow?) -> BtrxTelemetryWindow {
        let m = max(mapArea, 0), s = max(streamArea, 0)
        if s <= 0 { return .map }
        if m <= 0 { return .stream }
        let share = s / (m + s)
        if share >= 0.5 + hysteresis - 1e-9 { return .stream }
        if share <= 0.5 - hysteresis + 1e-9 { return .map }
        if let previous { return previous }
        if share > 0.5 { return .stream }
        if share < 0.5 { return .map }
        return tie
    }

    /// One-dimensional split: `streamFraction` of the width (side by side) or height (top and bottom) is the video pane.
    public static func forStreamFraction(_ streamFraction: Double, previous: BtrxTelemetryWindow?) -> BtrxTelemetryWindow {
        let f = min(max(streamFraction, 0), 1)
        return primary(mapArea: 1 - f, streamArea: f, previous: previous)
    }

    /// On-screen areas (shares of the live view) of the map and video panes in the iPad's
    /// layouts: full map (with or without a video inset) and full video (with or without a map
    /// inset) are the whole view (an inset never counts toward the primary window); `.split`
    /// goes by `videoFraction` (the video pane's share of the width side by side, or of the
    /// height top and bottom). Same as Android's btrxPaneAreas.
    public static func paneAreas(_ layout: OperationalMapVideoLayout, videoFraction: Double) -> (map: Double, stream: Double) {
        switch layout {
        case .map, .mapPrimary: return (1, 0)
        case .video, .videoPrimary: return (0, 1)
        case .split:
            let f = min(max(videoFraction, 0), 1)
            return (1 - f, f)
        }
    }

    public static func forLayout(_ layout: OperationalMapVideoLayout, videoFraction: Double,
                                 previous: BtrxTelemetryWindow?) -> BtrxTelemetryWindow {
        let a = paneAreas(layout, videoFraction: videoFraction)
        return primary(mapArea: a.map, streamArea: a.stream, previous: previous)
    }

    /// The map draws the bearing layer, Nearby Signals, Pinpoint, and its other chips: BTRX is on
    /// and the Desk Pod link is READY. `window` is not a condition. The inset / picture-in-picture
    /// map is excluded by the caller (`!inset`). The argument stays so that call site can keep
    /// passing the primary window. With no Desk Pod connected, nothing is drawn and no
    /// "no reports" status appears (Ken, Nov 25 2026 field test on the A5). Same as Android.
    public static func mapShows(bearingOn: Bool, window _: BtrxTelemetryWindow, deskPodReady: Bool) -> Bool {
        bearingOn && deskPodReady
    }

    /// The stream tile may show the steering card: the stream is primary and the Desk Pod is READY.
    public static func streamShows(_ window: BtrxTelemetryWindow, deskPodReady: Bool) -> Bool {
        deskPodReady && window == .stream
    }

    public static func windowName(_ w: BtrxTelemetryWindow) -> String { w == .map ? "Map" : "Stream" }

    /// Read-only line in the Desk Pod view (double tap on the map); there is no toggle.
    public static func shownOnLine(_ w: BtrxTelemetryWindow) -> String { "Telemetry shown on: \(windowName(w)) (primary view)" }

    public static let hint = "BTRX on the map (bearing layer, Nearby Signals, Pinpoint) is shown while BTRX is on and the Desk Pod is connected, including when the stream is the primary telemetry window. The small picture-in-picture map does not show it. The steering overlay is on the stream only when the stream is primary. In a split the larger pane is primary (the map on an even split). With no Desk Pod connected, nothing is drawn."
}

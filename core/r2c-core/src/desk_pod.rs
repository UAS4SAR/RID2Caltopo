//! Desk-pod frame acceptance and pairing timers. Android behavior.

pub const POD_REQUEST_STALE_MS: i64 = 7_000;
pub const POD_FOUND_MAX_MS: i64 = 120_000;
pub const PAIRED_QUIET_MS: i64 = 120_000;
pub const OTHER_POD_HEARD_MS: i64 = 120_000;
pub const MAX_CONFIRM_TRIES: u32 = 8;
pub const KEY_WAIT_MS: i64 = 60_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PairStep {
    Idle,
    OpenWindow,
    WaitNod,
    PodFound,
    Confirming,
    WaitKey,
    Paired,
    Failed,
    Cancelled,
}

impl PairStep {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Idle => "IDLE",
            Self::OpenWindow => "OPEN_WINDOW",
            Self::WaitNod => "WAIT_NOD",
            Self::PodFound => "POD_FOUND",
            Self::Confirming => "CONFIRMING",
            Self::WaitKey => "WAIT_KEY",
            Self::Paired => "PAIRED",
            Self::Failed => "FAILED",
            Self::Cancelled => "CANCELLED",
        }
    }

    pub fn parse(name: &str) -> Self {
        match name {
            "OPEN_WINDOW" => Self::OpenWindow,
            "WAIT_NOD" => Self::WaitNod,
            "POD_FOUND" => Self::PodFound,
            "CONFIRMING" => Self::Confirming,
            "WAIT_KEY" => Self::WaitKey,
            "PAIRED" => Self::Paired,
            "FAILED" => Self::Failed,
            "CANCELLED" => Self::Cancelled,
            _ => Self::Idle,
        }
    }

    pub fn active(self) -> bool {
        matches!(
            self,
            Self::OpenWindow | Self::WaitNod | Self::PodFound | Self::Confirming | Self::WaitKey
        )
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AcceptKind {
    Accept,
    Backlog,
    Unpaired,
    OtherNode,
    PodIdMismatch,
}

/// Android `acceptsPodTraffic`: live frames only; once paired, the LoRa sender
/// must be the paired node, and pod_id 0 or the paired pod's id.
pub fn accepts_pod_traffic(
    backlog: bool,
    paired_node: Option<u32>,
    paired_pod_id: u32,
    from_node: u32,
    frame_pod_id: u32,
) -> AcceptKind {
    if backlog {
        return AcceptKind::Backlog;
    }
    let Some(node) = paired_node else {
        return AcceptKind::Unpaired;
    };
    if from_node != node {
        return AcceptKind::OtherNode;
    }
    if frame_pod_id == 0 || frame_pod_id == paired_pod_id {
        AcceptKind::Accept
    } else {
        AcceptKind::PodIdMismatch
    }
}

/// Android `fromDesk`: a missing local node still treats the frame as Desk Pod traffic.
pub fn from_desk(local_node: Option<u32>, from_node: u32) -> bool {
    local_node.map(|n| n == from_node).unwrap_or(true)
}

pub fn paired_quiet(now_ms: i64, last_paired_heard_ms: i64, quiet_watch_since_ms: i64) -> bool {
    now_ms - last_paired_heard_ms.max(quiet_watch_since_ms) > PAIRED_QUIET_MS
}

pub fn pair_request_stale(now_ms: i64, last_request_ms: i64) -> bool {
    now_ms - last_request_ms > POD_REQUEST_STALE_MS
}

pub fn pair_found_expired(now_ms: i64, found_ms: i64, window_open: bool, pod_stale: bool) -> bool {
    pod_stale && (!window_open || now_ms - found_ms > POD_FOUND_MAX_MS)
}

pub fn other_pod_on_air(now_ms: i64, last_heard_ms: i64) -> bool {
    now_ms - last_heard_ms <= OTHER_POD_HEARD_MS
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accept_rules_match_android() {
        assert_eq!(
            accepts_pod_traffic(true, Some(1), 9, 1, 9),
            AcceptKind::Backlog
        );
        assert_eq!(
            accepts_pod_traffic(false, None, 0, 1, 0),
            AcceptKind::Unpaired
        );
        assert_eq!(
            accepts_pod_traffic(false, Some(1), 9, 2, 9),
            AcceptKind::OtherNode
        );
        assert_eq!(
            accepts_pod_traffic(false, Some(1), 9, 1, 0),
            AcceptKind::Accept
        );
        assert_eq!(
            accepts_pod_traffic(false, Some(1), 9, 1, 9),
            AcceptKind::Accept
        );
        assert_eq!(
            accepts_pod_traffic(false, Some(1), 9, 1, 8),
            AcceptKind::PodIdMismatch
        );
        assert!(from_desk(None, 7));
        assert!(!from_desk(Some(1), 7));
    }

    #[test]
    fn quiet_and_stale_windows() {
        assert!(!paired_quiet(120_000, 0, 0));
        assert!(paired_quiet(120_001, 0, 0));
        assert!(!pair_request_stale(7_000, 0));
        assert!(pair_request_stale(7_001, 0));
        assert!(pair_found_expired(1, 0, false, true));
        assert!(!pair_found_expired(1, 0, true, true));
        assert!(pair_found_expired(120_001, 0, true, true));
    }
}

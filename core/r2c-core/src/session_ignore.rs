//! Pod session-ignore batching (build 0x0120). Android `BtrxSessionIgnoreSync`.
//! Insertion order follows Android's LinkedHashMap.

use crate::protocol::{
    session_ignore_supported, session_table_crc, BUILD_SESSION_IGNORE, HEALTH_SESS_LEN, SESS_MAX_IDS,
    SESS_OP_ADD, SESS_OP_CLEAR, SESS_OP_REMOVE, SESS_OP_REPLACE, SESS_TABLE_MAX, SESS_TTL_MIN,
};

pub const TTL_MS: i64 = 15 * 60_000;
pub const BATCH_DELAY_MS: i64 = 1_000;
pub const RETRY_MS: i64 = 3_000;
pub const MAX_SENDS: u32 = 3;
pub const MAX_FRAMES_PER_SEC: usize = 4;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum PodSync {
    Supported,
    #[default]
    AppOnly,
    PortMismatch,
}

impl PodSync {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Supported => "SUPPORTED",
            Self::AppOnly => "APP_ONLY",
            Self::PortMismatch => "PORT_MISMATCH",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EntryState {
    PendingAdd,
    Held,
    PendingRemove,
    AwaitHeard,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Addr {
    pub addr_type: u8,
    pub mac: [u8; 6],
}

#[derive(Clone, Debug)]
struct Entry {
    src_id: u16,
    addr: Addr,
    expires_at_ms: i64,
    state: EntryState,
    ack_at_ms: i64,
}

#[derive(Clone, Debug)]
struct Batch {
    op: u8,
    batch_seq: u8,
    ids: Vec<u16>,
    ttl_min: u8,
    sent_at_ms: i64,
    attempts: u32,
    vo_remove: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OutFrame {
    pub op: u8,
    pub batch_seq: u8,
    pub ttl_min: u8,
    pub ids: Vec<u16>,
    pub vo_remove: bool,
}

#[derive(Clone, Debug)]
pub struct SessionIgnoreSync {
    desired: Vec<Entry>,
    held: Vec<Entry>,
    inflight: Option<Batch>,
    next_seq: u8,
    last_add_queued_ms: i64,
    backoff_until_ms: i64,
    sess_gen: u16,
    last_sess_count: u16,
    last_sess_crc: u16,
    saw_health: bool,
    first_health_cleared: bool,
    logs: Vec<String>,
    frame_times: Vec<i64>,
    last_sess_frame_ms: i64,
    pending_clear: bool,
    pending_vo_remove: bool,
    pending_resend: Option<Batch>,
    pub pod_sync: PodSync,
    pub mismatch_text: Option<String>,
}

impl Default for SessionIgnoreSync {
    fn default() -> Self {
        Self::new()
    }
}

impl SessionIgnoreSync {
    pub fn new() -> Self {
        Self {
            desired: Vec::new(),
            held: Vec::new(),
            inflight: None,
            next_seq: 1,
            last_add_queued_ms: 0,
            backoff_until_ms: 0,
            sess_gen: 0,
            last_sess_count: 0,
            last_sess_crc: 0xFFFF,
            saw_health: false,
            first_health_cleared: false,
            logs: Vec::new(),
            frame_times: Vec::new(),
            last_sess_frame_ms: 0,
            pending_clear: false,
            pending_vo_remove: false,
            pending_resend: None,
            pod_sync: PodSync::AppOnly,
            mismatch_text: None,
        }
    }

    pub fn reset(&mut self) {
        *self = Self::new();
    }

    pub fn note_build(&mut self, build_hash: Option<u16>, health_len: usize, port_build: Option<u16>) {
        let supported = session_ignore_supported(build_hash) && health_len >= HEALTH_SESS_LEN;
        let mismatch = supported
            && port_build
                .map(|b| b != 0 && b < BUILD_SESSION_IGNORE)
                .unwrap_or(false);
        self.pod_sync = if mismatch {
            PodSync::PortMismatch
        } else if supported {
            PodSync::Supported
        } else {
            PodSync::AppOnly
        };
        self.mismatch_text = if mismatch {
            Some("Update both Drone Pod boards to use searcher filtering on the pod".into())
        } else {
            None
        };
    }

    pub fn queue_add(&mut self, src_id: u16, addr: Addr, now_ms: i64, remaining_ms: i64) {
        if src_id == 0 {
            return;
        }
        if let Some(pos) = self.desired.iter().position(|e| e.src_id == src_id) {
            if self.desired[pos].state == EntryState::PendingRemove {
                self.desired.remove(pos);
            }
        }
        self.upsert_desired(Entry {
            src_id,
            addr,
            expires_at_ms: now_ms + remaining_ms,
            state: EntryState::PendingAdd,
            ack_at_ms: 0,
        });
        self.last_add_queued_ms = now_ms;
        self.trim_desired();
    }

    pub fn queue_remove(&mut self, src_id: u16, vo: bool) {
        if src_id == 0 {
            return;
        }
        let addr = self
            .desired
            .iter()
            .chain(self.held.iter())
            .find(|e| e.src_id == src_id)
            .map(|e| e.addr.clone())
            .unwrap_or(Addr {
                addr_type: 0,
                mac: [0; 6],
            });
        self.upsert_desired(Entry {
            src_id,
            addr,
            expires_at_ms: 0,
            state: EntryState::PendingRemove,
            ack_at_ms: 0,
        });
        if vo {
            self.pending_vo_remove = true;
        }
    }

    pub fn queue_clear(&mut self) {
        self.desired.clear();
        self.pending_clear = true;
    }

    pub fn note_heard(&mut self, src_id: u16, now_ms: i64) {
        if let Some(d) = self.desired.iter_mut().find(|e| e.src_id == src_id) {
            if d.state == EntryState::AwaitHeard {
                d.state = EntryState::PendingAdd;
                self.last_add_queued_ms = now_ms;
            }
        }
        if let Some(h) = self.held.iter().find(|e| e.src_id == src_id) {
            if h.ack_at_ms != 0 && now_ms - h.ack_at_ms > 3_000 {
                if let Some(d) = self.desired.iter_mut().find(|e| e.src_id == src_id) {
                    d.state = EntryState::PendingAdd;
                    self.last_add_queued_ms = now_ms;
                }
            }
        }
    }

    pub fn on_pod_restart(&mut self) {
        self.held.clear();
        self.inflight = None;
        for e in &mut self.desired {
            if e.state != EntryState::PendingRemove {
                e.state = EntryState::AwaitHeard;
            }
        }
        self.sess_gen = 0;
        self.last_sess_count = 0;
        self.last_sess_crc = 0xFFFF;
    }

    pub fn on_health(&mut self, gen: u16, count: u16, crc: u16, now_ms: i64) {
        if !self.saw_health {
            self.saw_health = true;
            if count > 0 && self.desired.is_empty() && !self.first_health_cleared {
                self.pending_clear = true;
                self.first_health_cleared = true;
            }
        }
        if gen == 0 && count == 0 && !self.held.is_empty() {
            self.on_pod_restart();
        }
        if self.inflight.is_none() && (count != self.expected_count() || crc != self.expected_crc()) {
            self.reconcile(count, now_ms);
        }
        self.sess_gen = gen;
        self.last_sess_count = count;
        self.last_sess_crc = crc;
    }

    #[allow(clippy::too_many_arguments)]
    pub fn on_ack(&mut self, op: u8, batch_seq: u8, ok: u8, total: u16, crc: u16, sess_gen: u16, now_ms: i64) {
        let Some(batch) = self.inflight.clone() else {
            return;
        };
        if batch.batch_seq != batch_seq || batch.op != op {
            return;
        }
        self.inflight = None;
        if ok == 0 {
            self.logs
                .push(format!("BBSESS refused op={op} seq={batch_seq}"));
            for id in &batch.ids {
                if let Some(e) = self.desired.iter_mut().find(|e| e.src_id == *id) {
                    e.state = EntryState::Held;
                }
            }
            return;
        }
        self.sess_gen = sess_gen;
        self.last_sess_count = total;
        self.last_sess_crc = crc;
        match batch.op {
            SESS_OP_CLEAR => {
                self.held.clear();
                self.pending_clear = false;
            }
            SESS_OP_REMOVE => {
                for id in &batch.ids {
                    self.held.retain(|e| e.src_id != *id);
                    self.desired.retain(|e| e.src_id != *id);
                }
            }
            SESS_OP_ADD | SESS_OP_REPLACE => {
                if batch.op == SESS_OP_REPLACE {
                    self.held.clear();
                }
                for id in &batch.ids {
                    if let Some(e) = self.desired.iter_mut().find(|e| e.src_id == *id) {
                        e.state = EntryState::Held;
                        e.ack_at_ms = now_ms;
                        e.expires_at_ms = now_ms + i64::from(batch.ttl_min) * 60_000;
                        let held = e.clone();
                        self.upsert_held(held);
                    }
                }
            }
            _ => {}
        }
    }

    pub fn tick(&mut self, now_ms: i64, mute_frames_in_window: usize, max_ids: usize) -> Option<OutFrame> {
        self.drop_expired(now_ms);
        self.retry_or_timeout(now_ms);
        if let Some(resend) = self.take_resend() {
            return Some(resend);
        }
        if self.inflight.is_some() {
            return None;
        }
        if now_ms < self.backoff_until_ms {
            return None;
        }
        if self.pod_sync != PodSync::Supported {
            return None;
        }
        self.trim_window(now_ms);
        if mute_frames_in_window + self.frame_times.len() >= MAX_FRAMES_PER_SEC {
            return None;
        }
        let vo = self.pending_vo_remove;
        if !vo && self.last_sess_frame_ms != 0 && now_ms - self.last_sess_frame_ms < 1_000 {
            return None;
        }
        let frame = self.next_frame(now_ms, max_ids)?;
        self.inflight = Some(Batch {
            op: frame.op,
            batch_seq: frame.batch_seq,
            ids: frame.ids.clone(),
            ttl_min: frame.ttl_min,
            sent_at_ms: now_ms,
            attempts: 1,
            vo_remove: frame.vo_remove,
        });
        self.frame_times.push(now_ms);
        self.last_sess_frame_ms = now_ms;
        self.pending_vo_remove = false;
        Some(frame)
    }

    pub fn take_logs(&mut self) -> Vec<String> {
        std::mem::take(&mut self.logs)
    }

    pub fn held_ids(&self) -> Vec<u16> {
        self.held.iter().map(|e| e.src_id).collect()
    }

    pub fn take_resend(&mut self) -> Option<OutFrame> {
        let b = self.pending_resend.take()?;
        Some(OutFrame {
            op: b.op,
            batch_seq: b.batch_seq,
            ttl_min: b.ttl_min,
            ids: b.ids,
            vo_remove: b.vo_remove,
        })
    }

    fn next_frame(&mut self, now_ms: i64, max_ids: usize) -> Option<OutFrame> {
        let cap = SESS_MAX_IDS.min(max_ids);
        if self.pending_clear {
            return Some(OutFrame {
                op: SESS_OP_CLEAR,
                batch_seq: self.next_seq(),
                ttl_min: 0,
                ids: Vec::new(),
                vo_remove: false,
            });
        }
        let removes: Vec<u16> = self
            .desired
            .iter()
            .filter(|e| e.state == EntryState::PendingRemove)
            .map(|e| e.src_id)
            .take(cap)
            .collect();
        if !removes.is_empty() {
            return Some(OutFrame {
                op: SESS_OP_REMOVE,
                batch_seq: self.next_seq(),
                ttl_min: 0,
                ids: removes,
                vo_remove: self.pending_vo_remove,
            });
        }
        let adds: Vec<Entry> = self
            .desired
            .iter()
            .filter(|e| e.state == EntryState::PendingAdd)
            .cloned()
            .collect();
        if adds.is_empty() {
            return None;
        }
        if now_ms - self.last_add_queued_ms < BATCH_DELAY_MS && adds.len() < cap {
            return None;
        }
        let ttl = ttl_min(&adds[0], now_ms);
        let group: Vec<u16> = adds
            .iter()
            .filter(|e| ttl_min(e, now_ms) == ttl)
            .map(|e| e.src_id)
            .take(cap)
            .collect();
        Some(OutFrame {
            op: SESS_OP_ADD,
            batch_seq: self.next_seq(),
            ttl_min: ttl,
            ids: group,
            vo_remove: false,
        })
    }

    fn retry_or_timeout(&mut self, now_ms: i64) {
        let Some(batch) = self.inflight.clone() else {
            return;
        };
        if now_ms - batch.sent_at_ms < RETRY_MS {
            return;
        }
        if batch.attempts < MAX_SENDS {
            let mut next = batch;
            next.sent_at_ms = now_ms;
            next.attempts += 1;
            self.pending_resend = Some(next.clone());
            self.inflight = Some(next);
            return;
        }
        self.logs.push("BBSESS timeout".into());
        self.inflight = None;
        self.backoff_until_ms = now_ms + 10_000;
        for id in batch.ids {
            if let Some(e) = self.desired.iter_mut().find(|e| e.src_id == id) {
                if e.state != EntryState::PendingRemove {
                    e.state = EntryState::PendingAdd;
                }
            }
        }
    }

    fn drop_expired(&mut self, now_ms: i64) {
        let gone: Vec<u16> = self
            .held
            .iter()
            .filter(|e| e.expires_at_ms != 0 && now_ms >= e.expires_at_ms)
            .map(|e| e.src_id)
            .collect();
        for id in gone {
            self.held.retain(|e| e.src_id != id);
            if let Some(pos) = self.desired.iter().position(|e| e.src_id == id) {
                if self.desired[pos].state == EntryState::Held {
                    self.desired.remove(pos);
                }
            }
        }
    }

    fn reconcile(&mut self, count: u16, now_ms: i64) {
        self.drop_expired(now_ms);
        let expected = self.expected_count();
        if count < expected {
            let near = self
                .held
                .iter()
                .filter(|e| e.expires_at_ms != 0 && e.expires_at_ms - now_ms <= 5_000)
                .count() as u16;
            if expected - count <= near {
                self.last_sess_count = count;
                return;
            }
        }
        let held_ids: Vec<u16> = self.held.iter().map(|e| e.src_id).collect();
        for id in held_ids {
            if let Some(e) = self.desired.iter_mut().find(|e| e.src_id == id) {
                e.state = EntryState::AwaitHeard;
            }
        }
    }

    fn expected_count(&self) -> u16 {
        self.held.len() as u16
    }

    fn expected_crc(&self) -> u16 {
        let entries: Vec<(u8, [u8; 6])> = self
            .held
            .iter()
            .map(|e| (e.addr.addr_type, e.addr.mac))
            .collect();
        session_table_crc(&entries)
    }

    fn trim_desired(&mut self) {
        while self.desired.len() > SESS_TABLE_MAX {
            let victim = self
                .desired
                .iter()
                .enumerate()
                .min_by_key(|(_, e)| {
                    if e.expires_at_ms == 0 {
                        i64::MAX
                    } else {
                        e.expires_at_ms
                    }
                })
                .map(|(i, _)| i);
            if let Some(i) = victim {
                self.desired.remove(i);
            } else {
                break;
            }
        }
    }

    fn trim_window(&mut self, now_ms: i64) {
        self.frame_times.retain(|t| now_ms - *t < 1_000);
    }

    fn next_seq(&mut self) -> u8 {
        let s = self.next_seq;
        self.next_seq = if self.next_seq == 255 { 1 } else { self.next_seq + 1 };
        s
    }

    fn upsert_desired(&mut self, entry: Entry) {
        if let Some(pos) = self.desired.iter().position(|e| e.src_id == entry.src_id) {
            self.desired[pos] = entry;
        } else {
            self.desired.push(entry);
        }
    }

    fn upsert_held(&mut self, entry: Entry) {
        if let Some(pos) = self.held.iter().position(|e| e.src_id == entry.src_id) {
            self.held[pos] = entry;
        } else {
            self.held.push(entry);
        }
    }
}

fn ttl_min(e: &Entry, now_ms: i64) -> u8 {
    let remain = e.expires_at_ms - now_ms;
    if remain >= TTL_MS - 1_000 {
        SESS_TTL_MIN
    } else {
        let mins = ((remain as f64) / 60_000.0).ceil() as i64;
        mins.max(1) as u8
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn addr(n: u8) -> Addr {
        Addr {
            addr_type: 1,
            mac: [n, 0, 0, 0, 0, 0],
        }
    }

    #[test]
    fn add_waits_for_batch_delay_then_sends() {
        let mut sync = SessionIgnoreSync::new();
        sync.note_build(Some(0x0120), 78, Some(0x0120));
        assert_eq!(sync.pod_sync, PodSync::Supported);
        sync.queue_add(7, addr(7), 1_000, TTL_MS);
        assert!(sync.tick(1_500, 0, 100).is_none());
        let frame = sync.tick(2_100, 0, 100).unwrap();
        assert_eq!(frame.op, SESS_OP_ADD);
        assert_eq!(frame.ids, vec![7]);
        assert_eq!(frame.ttl_min, 15);
        sync.on_ack(frame.op, frame.batch_seq, 1, 1, 0x1111, 1, 2_100);
        assert_eq!(sync.held_ids(), vec![7]);
    }

    #[test]
    fn ttl_is_fifteen_minutes() {
        assert_eq!(TTL_MS, 900_000);
    }
}

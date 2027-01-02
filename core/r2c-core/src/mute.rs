//! Pod mute planning. Android priority: own, row, rule, user, temp.
//! iPad ranks user ahead of rule; the standing rule takes Android.

pub const POD_MUTE_LIMIT_MAX: u32 = 32;
pub const POD_MUTE_LIMIT_LEGACY: u32 = 8;
pub const MUTE32_FIRST_BUILD: u16 = 0x0110;

pub const PRIO_OWN: &str = "own";
pub const PRIO_ROW: &str = "row";
pub const PRIO_RULE: &str = "rule";
pub const PRIO_USER: &str = "user";
pub const PRIO_TEMP: &str = "temp";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MuteSource {
    pub src_id: i32,
    pub first_heard_us: i64,
    pub prio: Option<String>,
    pub rssi_dbm: Option<i32>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MuteDesired {
    pub kept: Vec<i32>,
    pub overflow: u32,
}

pub fn limit_for_build(build_hash: Option<u16>) -> u32 {
    if build_hash.map(|b| b >= MUTE32_FIRST_BUILD).unwrap_or(false) {
        POD_MUTE_LIMIT_MAX
    } else {
        POD_MUTE_LIMIT_LEGACY
    }
}

pub fn shown_limit(build_hash: Option<u16>) -> Option<u32> {
    build_hash.map(|b| {
        if b >= MUTE32_FIRST_BUILD {
            POD_MUTE_LIMIT_MAX
        } else {
            POD_MUTE_LIMIT_LEGACY
        }
    })
}

fn prio_rank(prio: Option<&str>) -> i32 {
    match prio {
        Some(PRIO_OWN) => 0,
        Some(PRIO_ROW) => 1,
        Some(PRIO_RULE) => 2,
        Some(PRIO_USER) => 3,
        Some(PRIO_TEMP) => 4,
        _ => 5,
    }
}

pub fn desired(sources: &[MuteSource], limit: u32) -> MuteDesired {
    let mut ranked: Vec<&MuteSource> = sources
        .iter()
        .filter(|s| s.src_id != 0 && s.prio.is_some())
        .collect();
    ranked.sort_by(|a, b| {
        prio_rank(a.prio.as_deref())
            .cmp(&prio_rank(b.prio.as_deref()))
            .then_with(|| {
                let loud = |s: &MuteSource| {
                    matches!(
                        s.prio.as_deref(),
                        Some(PRIO_ROW) | Some(PRIO_RULE) | Some(PRIO_TEMP)
                    )
                };
                if loud(a) || loud(b) {
                    let ar = a.rssi_dbm.unwrap_or(i32::MIN);
                    let br = b.rssi_dbm.unwrap_or(i32::MIN);
                    br.cmp(&ar)
                } else {
                    std::cmp::Ordering::Equal
                }
            })
            .then_with(|| a.first_heard_us.cmp(&b.first_heard_us))
            .then_with(|| a.src_id.cmp(&b.src_id))
    });
    let mut seen = std::collections::HashSet::new();
    let mut unique = Vec::new();
    for s in ranked {
        if seen.insert(s.src_id) {
            unique.push(s.src_id);
        }
    }
    let cap = limit as usize;
    let overflow = unique.len().saturating_sub(cap) as u32;
    unique.truncate(cap);
    MuteDesired {
        kept: unique,
        overflow,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn src(id: i32, prio: &str, rssi: i32, heard: i64) -> MuteSource {
        MuteSource {
            src_id: id,
            first_heard_us: heard,
            prio: Some(prio.into()),
            rssi_dbm: Some(rssi),
        }
    }

    #[test]
    fn android_rule_beats_user() {
        let sources = vec![
            src(1, PRIO_USER, -40, 1),
            src(2, PRIO_RULE, -80, 2),
            src(3, PRIO_OWN, -90, 3),
            src(4, PRIO_ROW, -50, 4),
        ];
        let got = desired(&sources, 8);
        assert_eq!(got.kept, vec![3, 4, 2, 1]);
        assert_eq!(got.overflow, 0);
    }

    #[test]
    fn limit_unknown_build_is_legacy() {
        assert_eq!(limit_for_build(None), 8);
        assert_eq!(limit_for_build(Some(0x010F)), 8);
        assert_eq!(limit_for_build(Some(0x0110)), 32);
        assert_eq!(shown_limit(None), None);
    }
}

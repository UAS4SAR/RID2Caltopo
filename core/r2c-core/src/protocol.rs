//! BTRX pod frame codec. Byte-for-byte with Android `BtrxProtocol.kt` and the
//! firmware reference. Little-endian. CRC-16/CCITT-FALSE over version through payload.

pub const PREAMBLE_0: u8 = 0xB7;
pub const PREAMBLE_1: u8 = 0x52;
pub const PROTO_VERSION: u8 = 1;
pub const HEADER_LEN: usize = 11;
pub const FRAME_MIN: usize = 13;
pub const FRAME_MAX: usize = 233;
pub const PAYLOAD_MAX: usize = 220;

pub const HELLO: u8 = 0x01;
pub const ROLE_GET: u8 = 0x20;
pub const HEALTH: u8 = 0x80;
pub const STEER_MUTE: u8 = 0x74;
pub const SESSION_IGNORE: u8 = 0x81;
pub const SESSION_IGNORE_ACK: u8 = 0x82;

pub const HEALTH_LEN: usize = 30;
pub const HEALTH_LOST_LEN: usize = 34;
pub const HEALTH_EXT_LEN: usize = 44;
pub const HEALTH_SCAN_LOST_LEN: usize = 46;
pub const HEALTH_POWER_LEN: usize = 59;
pub const HEALTH_KEY_LEN: usize = 60;
pub const HEALTH_CAL_LEN: usize = 63;
pub const HEALTH_CABLE_LEN: usize = 69;
pub const HEALTH_UART_LEN: usize = 70;
pub const HEALTH_PORT_BUILD_LEN: usize = 72;
pub const HEALTH_SESS_LEN: usize = 78;

pub const BUILD_SESSION_IGNORE: u16 = 0x0120;
pub const MUTE32_FIRST_BUILD: u16 = 0x0110;

pub const SESS_VERSION: u8 = 1;
pub const SESS_OP_CLEAR: u8 = 0;
pub const SESS_OP_ADD: u8 = 1;
pub const SESS_OP_REMOVE: u8 = 2;
pub const SESS_OP_REPLACE: u8 = 3;
pub const SESS_MAX_IDS: usize = 100;
pub const SESS_ACK_LEN: usize = 12;
pub const SESS_TTL_MIN: u8 = 15;
pub const SESS_TABLE_MAX: usize = 512;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Rejection {
    TooShort,
    BadPreamble,
    UnsupportedVersion,
    LengthTooLarge,
    Truncated,
    CrcMismatch,
}

impl Rejection {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::TooShort => "TOO_SHORT",
            Self::BadPreamble => "BAD_PREAMBLE",
            Self::UnsupportedVersion => "UNSUPPORTED_VERSION",
            Self::LengthTooLarge => "LENGTH_TOO_LARGE",
            Self::Truncated => "TRUNCATED",
            Self::CrcMismatch => "CRC_MISMATCH",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Frame {
    pub version: u8,
    pub msg_type: u8,
    pub seq: u8,
    pub pod_id: u32,
    pub flags: u8,
    pub payload: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DecodeError {
    pub reason: Rejection,
    pub version: Option<u8>,
    pub message: String,
}

impl DecodeError {
    fn new(reason: Rejection, version: Option<u8>, message: String) -> Self {
        Self { reason, version, message }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Health {
    pub uptime_s: u32,
    pub build_hash: u16,
    pub role: u8,
    pub source: u8,
    pub confirmed: u8,
    pub flags: u16,
    pub mute_count: Option<u8>,
    pub phone_lost: Option<u32>,
    pub port_build: Option<u16>,
    pub sess_gen: Option<u16>,
    pub sess_count: Option<u16>,
    pub sess_crc: Option<u16>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeskPair {
    pub open: u8,
    pub source: u8,
    pub seconds_left: u16,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PairReq {
    pub pod_id: u32,
    pub dev_a: u32,
    pub dev_b: u32,
    pub build_a: u16,
    pub build_b: u16,
    pub imu_ok: u8,
    pub role_a: u8,
    pub role_b: u8,
    pub nonce: [u8; 8],
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RoleReport {
    pub role: u8,
    pub source: u8,
    pub confirmed: u8,
    pub flags: u16,
    pub build_hash: u16,
    pub dev_id: u32,
    pub peer_id: u32,
    pub pod_id: u32,
    pub imu_whoami: u8,
    pub tx_policy: u8,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SteerMute {
    pub op: u8,
    pub src_id: u16,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionIgnoreAck {
    pub version: u8,
    pub op: u8,
    pub batch_seq: u8,
    pub ok: u8,
    pub applied: u8,
    pub skipped: u8,
    pub total: u16,
    pub crc16: u16,
    pub sess_gen: u16,
}

pub fn crc16(data: &[u8]) -> u16 {
    let mut crc: u16 = 0xFFFF;
    for &b in data {
        crc ^= (b as u16) << 8;
        for _ in 0..8 {
            crc = if crc & 0x8000 != 0 {
                (crc << 1) ^ 0x1021
            } else {
                crc << 1
            };
        }
    }
    crc
}

pub fn type_name(msg_type: u8) -> &'static str {
    match msg_type {
        0x01 => "HELLO",
        0x02 => "HELLO_ACK",
        0x10 => "PAIR_REQ",
        0x11 => "PAIR_CONFIRM",
        0x12 => "PAIR_ACK",
        0x13 => "B_CFG (retired)",
        0x14 => "GESTURE",
        0x15 => "DESK_PAIR",
        0x16 => "PAIR_OPEN",
        0x17 => "CONFIRM_REQ",
        0x18 => "CONFIRM_RSP",
        0x19 => "KEY_SET",
        0x1A => "KEY_ACK",
        0x1B => "KEY_RESET (retired)",
        0x1C => "POD_KEYS",
        0x1D => "POD_FORGET",
        0x20 => "ROLE_GET",
        0x21 => "ROLE_REPORT",
        0x22 => "ROLE_SET",
        0x30 => "TIME_PING",
        0x31 => "TIME_PONG",
        0x40 => "START",
        0x41 => "STOP",
        0x42 => "CTRL_ACK",
        0x50 => "SCAN_CFG",
        0x51 => "SCAN_CFG_ACK",
        0x60 => "FILTER_LIST",
        0x61 => "FILTER_ACK",
        0x70 => "DETECT",
        0x71 => "IMU_SAMPLE",
        0x72 => "ADV_SAMPLE",
        0x73 => "STEER",
        0x74 => "STEER_MUTE",
        0x75 => "IMU_CAL",
        0x76 => "IMU_CAL_ACK",
        0x77 => "ORIENT",
        0x78 => "DETECT2",
        0x79 => "SIGNAL_ACK",
        0x7A => "GATTQ_CFG",
        0x7B => "GATTQ_GET",
        0x7C => "GATTQ_RES",
        0x7D => "SRC_REPORT",
        0x7E => "NEW_SIGNAL",
        0x7F => "MUTE_ACK",
        0x80 => "HEALTH",
        0x81 => "SESSION_IGNORE",
        0x82 => "SESSION_IGNORE_ACK",
        0x90 => "DFU_REQ",
        0x91 => "DFU_ACK",
        _ => "unknown",
    }
}

pub fn encode_frame(msg_type: u8, seq: u8, pod_id: u32, flags: u8, payload: &[u8]) -> Result<Vec<u8>, String> {
    if payload.len() > PAYLOAD_MAX {
        return Err(format!("payload too long: {}", payload.len()));
    }
    let mut out = vec![0u8; FRAME_MIN + payload.len()];
    out[0] = PREAMBLE_0;
    out[1] = PREAMBLE_1;
    out[2] = PROTO_VERSION;
    out[3] = msg_type;
    out[4] = seq;
    out[5..9].copy_from_slice(&pod_id.to_le_bytes());
    out[9] = flags;
    out[10] = payload.len() as u8;
    out[HEADER_LEN..HEADER_LEN + payload.len()].copy_from_slice(payload);
    let crc = crc16(&out[2..HEADER_LEN + payload.len()]);
    let crc_at = HEADER_LEN + payload.len();
    out[crc_at] = (crc & 0xFF) as u8;
    out[crc_at + 1] = (crc >> 8) as u8;
    Ok(out)
}

pub fn decode_frame(buf: &[u8]) -> Result<Frame, DecodeError> {
    if buf.len() < FRAME_MIN {
        return Err(DecodeError::new(
            Rejection::TooShort,
            None,
            format!("frame too short ({} bytes)", buf.len()),
        ));
    }
    if buf[0] != PREAMBLE_0 || buf[1] != PREAMBLE_1 {
        return Err(DecodeError::new(Rejection::BadPreamble, None, "bad preamble".to_string()));
    }
    let version = buf[2];
    if version != PROTO_VERSION {
        return Err(DecodeError::new(
            Rejection::UnsupportedVersion,
            Some(version),
            format!("unsupported version {version}"),
        ));
    }
    let len = buf[10] as usize;
    if len > PAYLOAD_MAX {
        return Err(DecodeError::new(
            Rejection::LengthTooLarge,
            None,
            format!("payload length {len} too large"),
        ));
    }
    if buf.len() < FRAME_MIN + len {
        return Err(DecodeError::new(Rejection::Truncated, None, "truncated frame".to_string()));
    }
    let expect = crc16(&buf[2..HEADER_LEN + len]);
    let got = u16_le(buf, HEADER_LEN + len);
    if expect != got {
        return Err(DecodeError::new(
            Rejection::CrcMismatch,
            None,
            format!("crc mismatch expect=0x{expect:04x} got=0x{got:04x}"),
        ));
    }
    Ok(Frame {
        version,
        msg_type: buf[3],
        seq: buf[4],
        pod_id: u32_le(buf, 5),
        flags: buf[9],
        payload: buf[HEADER_LEN..HEADER_LEN + len].to_vec(),
    })
}

pub fn parse_desk_pair(p: &[u8]) -> Option<DeskPair> {
    if p.len() < 4 {
        return None;
    }
    Some(DeskPair {
        open: p[0],
        source: p[1],
        seconds_left: u16_le(p, 2),
    })
}

pub fn parse_pair_req(p: &[u8]) -> Option<PairReq> {
    if p.len() < 27 {
        return None;
    }
    let mut nonce = [0u8; 8];
    nonce.copy_from_slice(&p[19..27]);
    Some(PairReq {
        pod_id: u32_le(p, 0),
        dev_a: u32_le(p, 4),
        dev_b: u32_le(p, 8),
        build_a: u16_le(p, 12),
        build_b: u16_le(p, 14),
        imu_ok: p[16],
        role_a: p[17],
        role_b: p[18],
        nonce,
    })
}

pub fn parse_role_report(p: &[u8]) -> Option<RoleReport> {
    if p.len() < 21 {
        return None;
    }
    Some(RoleReport {
        role: p[0],
        source: p[1],
        confirmed: p[2],
        flags: u16_le(p, 3),
        build_hash: u16_le(p, 5),
        dev_id: u32_le(p, 7),
        peer_id: u32_le(p, 11),
        pod_id: u32_le(p, 15),
        imu_whoami: p[19],
        tx_policy: p[20],
    })
}

pub fn parse_steer_mute(p: &[u8]) -> Option<SteerMute> {
    if p.len() < 3 {
        return None;
    }
    Some(SteerMute {
        op: p[0],
        src_id: u16_le(p, 1),
    })
}

pub fn parse_health(p: &[u8]) -> Option<Health> {
    if p.len() < HEALTH_LEN {
        return None;
    }
    Some(Health {
        uptime_s: u32_le(p, 0),
        build_hash: u16_le(p, 4),
        role: p[6],
        source: p[7],
        confirmed: p[8],
        flags: u16_le(p, 9),
        mute_count: None,
        phone_lost: if p.len() >= HEALTH_LOST_LEN {
            Some(u32_le(p, 30))
        } else {
            None
        },
        port_build: if p.len() >= HEALTH_PORT_BUILD_LEN {
            Some(u16_le(p, 70))
        } else {
            None
        },
        sess_gen: if p.len() >= HEALTH_SESS_LEN {
            Some(u16_le(p, 72))
        } else {
            None
        },
        sess_count: if p.len() >= HEALTH_SESS_LEN {
            Some(u16_le(p, 74))
        } else {
            None
        },
        sess_crc: if p.len() >= HEALTH_SESS_LEN {
            Some(u16_le(p, 76))
        } else {
            None
        },
    })
}

pub fn encode_session_ignore(op: u8, batch_seq: u8, ttl_min: u8, ids: &[u16]) -> Result<Vec<u8>, String> {
    if ids.len() > SESS_MAX_IDS {
        return Err(format!("SESSION_IGNORE count {} > {SESS_MAX_IDS}", ids.len()));
    }
    if op == SESS_OP_CLEAR && !ids.is_empty() {
        return Err("SESSION_IGNORE CLEAR requires count 0".into());
    }
    let mut p = vec![0u8; 5 + 2 * ids.len()];
    p[0] = SESS_VERSION;
    p[1] = op;
    p[2] = batch_seq;
    p[3] = ttl_min;
    p[4] = ids.len() as u8;
    for (i, id) in ids.iter().enumerate() {
        p[5 + 2 * i] = (*id & 0xFF) as u8;
        p[6 + 2 * i] = (*id >> 8) as u8;
    }
    Ok(p)
}

pub fn parse_session_ignore_ack(p: &[u8]) -> Option<SessionIgnoreAck> {
    if p.len() < SESS_ACK_LEN {
        return None;
    }
    Some(SessionIgnoreAck {
        version: p[0],
        op: p[1],
        batch_seq: p[2],
        ok: p[3],
        applied: p[4],
        skipped: p[5],
        total: u16_le(p, 6),
        crc16: u16_le(p, 8),
        sess_gen: u16_le(p, 10),
    })
}

pub fn session_table_crc(entries: &[(u8, [u8; 6])]) -> u16 {
    if entries.is_empty() {
        return 0xFFFF;
    }
    let mut rows: Vec<[u8; 7]> = entries
        .iter()
        .map(|(kind, mac)| {
            let mut row = [0u8; 7];
            row[0] = *kind;
            row[1..7].copy_from_slice(mac);
            row
        })
        .collect();
    rows.sort();
    let mut buf = Vec::with_capacity(rows.len() * 7);
    for row in rows {
        buf.extend_from_slice(&row);
    }
    crc16(&buf)
}

pub fn session_ignore_supported(build_hash: Option<u16>) -> bool {
    build_hash.map(|b| b >= BUILD_SESSION_IGNORE).unwrap_or(false)
}

pub fn from_hex(s: &str) -> Option<Vec<u8>> {
    let clean: String = s.chars().filter(|c| !c.is_whitespace()).collect();
    if clean.len() % 2 != 0 {
        return None;
    }
    let mut out = Vec::with_capacity(clean.len() / 2);
    let bytes = clean.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        let hi = hex_val(bytes[i])?;
        let lo = hex_val(bytes[i + 1])?;
        out.push((hi << 4) | lo);
        i += 2;
    }
    Some(out)
}

pub fn to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn u16_le(b: &[u8], o: usize) -> u16 {
    u16::from(b[o]) | (u16::from(b[o + 1]) << 8)
}

fn u32_le(b: &[u8], o: usize) -> u32 {
    u32::from(u16_le(b, o)) | (u32::from(u16_le(b, o + 2)) << 16)
}

#[cfg(test)]
mod tests {
    use super::*;

    const ROLE_GET: &str = "b7520120010000000000005830";
    const DESK_PAIR: &str = "b75201152500000000000401013c0090ff";
    const PAIR_REQ: &str = "b7520110ee00000000001b000000005b128c4c71291c3500010001010201570b73e9475dfe3fbd48";
    const HELLO: &str = "b752010101d4c3b2a1000c425452580102000144332211ccbb";
    const HEALTH: &str = "b7520180af00000000001e4c010000000102020140000000011805000600e20c000000000000020001d190";

    #[test]
    fn crc_check_value() {
        assert_eq!(crc16(b"123456789"), 0x29B1);
    }

    #[test]
    fn brief_examples_round_trip() {
        for hex in [ROLE_GET, DESK_PAIR, PAIR_REQ, HELLO, HEALTH] {
            let raw = from_hex(hex).unwrap();
            let frame = decode_frame(&raw).unwrap();
            let again = encode_frame(frame.msg_type, frame.seq, frame.pod_id, frame.flags, &frame.payload).unwrap();
            assert_eq!(to_hex(&again), hex);
        }
    }

    #[test]
    fn hello_pod_id_and_desk_pair() {
        let hello = decode_frame(&from_hex(HELLO).unwrap()).unwrap();
        assert_eq!(hello.pod_id, 0xA1B2C3D4);
        let desk = decode_frame(&from_hex(DESK_PAIR).unwrap()).unwrap();
        assert_eq!(
            parse_desk_pair(&desk.payload).unwrap(),
            DeskPair {
                open: 1,
                source: 1,
                seconds_left: 60
            }
        );
        let req = parse_pair_req(&decode_frame(&from_hex(PAIR_REQ).unwrap()).unwrap().payload).unwrap();
        assert_eq!(req.dev_a, 0x4C8C125B);
        assert_eq!(req.dev_b, 0x351C2971);
        assert_eq!(to_hex(&req.nonce), "570b73e9475dfe3f");
    }

    #[test]
    fn rejects_match_android() {
        assert_eq!(
            decode_frame(&from_hex("b75201200100000000").unwrap()).unwrap_err().reason,
            Rejection::TooShort
        );
        let mut bad = from_hex(HELLO).unwrap();
        bad[0] ^= 1;
        assert_eq!(decode_frame(&bad).unwrap_err().reason, Rejection::BadPreamble);
        let mut ver = from_hex(HELLO).unwrap();
        ver[2] = 2;
        assert_eq!(decode_frame(&ver).unwrap_err().reason, Rejection::UnsupportedVersion);
        let short = decode_frame(&from_hex("b75201200100000000").unwrap()).unwrap_err();
        assert_eq!(short.message, "frame too short (9 bytes)");
        let mut crc = from_hex(HELLO).unwrap();
        let last = crc.len() - 1;
        crc[last] ^= 1;
        let mismatch = decode_frame(&crc).unwrap_err();
        assert_eq!(mismatch.reason, Rejection::CrcMismatch);
        assert!(mismatch.message.starts_with("crc mismatch expect=0x"));
        assert!(mismatch.message.contains(" got=0x"));
    }

    #[test]
    fn health_and_session_ignore_codec() {
        let health = parse_health(&decode_frame(&from_hex(HEALTH).unwrap()).unwrap().payload).unwrap();
        assert_eq!(health.uptime_s, 0x014C);
        let payload = encode_session_ignore(SESS_OP_ADD, 1, SESS_TTL_MIN, &[1, 2]).unwrap();
        assert_eq!(payload[0], 1);
        assert_eq!(payload[4], 2);
        assert_eq!(session_table_crc(&[]), 0xFFFF);
    }
}

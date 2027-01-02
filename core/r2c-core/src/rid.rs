//! OpenDroneID message decode. Android field layout and conversions win.

use serde_json::{json, Value};

pub const MESSAGE_SIZE: usize = 25;
pub const MAX_MESSAGES_IN_PACK: usize = 9;

pub fn parse_message(bytes: &[u8]) -> Option<String> {
    parse_message_value(bytes).map(|value| value.to_string())
}

fn parse_message_value(bytes: &[u8]) -> Option<Value> {
    if bytes.len() < MESSAGE_SIZE {
        return None;
    }
    let header = bytes[0];
    let message_type = (header & 0xF0) >> 4;
    let version = header & 0x0F;
    let payload = match message_type {
        0 => parse_basic_id(bytes),
        1 => parse_location(bytes),
        2 => parse_auth(bytes),
        3 => parse_self_id(bytes),
        4 => parse_system(bytes),
        5 => parse_operator_id(bytes),
        0x0F => parse_pack(bytes).unwrap_or_else(|| json!({"kind": "messagePack", "valid": false})),
        _ => return None,
    };
    Some(json!({
        "type": message_type,
        "version": version,
        "payload": payload,
    }))
}

fn parse_basic_id(bytes: &[u8]) -> Value {
    let type_byte = bytes[1];
    json!({
        "kind": "basicId",
        "idType": type_byte >> 4,
        "uaType": type_byte & 0x0F,
        "uasId": ascii_trim(&bytes[2..22]),
        "uasIdBytes": bytes[2..22],
    })
}

fn parse_location(bytes: &[u8]) -> Value {
    let flags = bytes[1];
    let speed_mult = flags & 0x01;
    let ew = (flags & 0x02) >> 1;
    let raw_direction = bytes[2];
    let raw_speed = bytes[3];
    let speed_vert = bytes[4] as i8;
    let lat = i32::from_le_bytes(bytes[5..9].try_into().unwrap());
    let lon = i32::from_le_bytes(bytes[9..13].try_into().unwrap());
    json!({
        "kind": "location",
        "status": (flags & 0xF0) >> 4,
        "heightType": (flags & 0x04) >> 2,
        "ewDirection": ew,
        "speedMult": speed_mult,
        "direction": raw_direction,
        "speedHori": raw_speed,
        "speedVert": speed_vert,
        "droneLat": lat,
        "droneLon": lon,
        "altitudePressure": u16::from_le_bytes(bytes[13..15].try_into().unwrap()),
        "altitudeGeodetic": u16::from_le_bytes(bytes[15..17].try_into().unwrap()),
        "height": u16::from_le_bytes(bytes[17..19].try_into().unwrap()),
        "horizontalAccuracy": bytes[19] & 0x0F,
        "verticalAccuracy": (bytes[19] & 0xF0) >> 4,
        "baroAccuracy": (bytes[20] & 0xF0) >> 4,
        "speedAccuracy": bytes[20] & 0x0F,
        "timestamp": u16::from_le_bytes(bytes[21..23].try_into().unwrap()),
        "timeAccuracy": bytes[23] & 0x0F,
        "latitude": lat as f64 * 1e-7,
        "longitude": lon as f64 * 1e-7,
        "directionDeg": if ew == 0 { raw_direction as f64 } else { raw_direction as f64 + 180.0 },
        "speedHoriMps": if speed_mult == 0 { raw_speed as f64 * 0.25 } else { raw_speed as f64 * 0.75 + 63.75 },
        "speedVertMps": speed_vert as f64 * 0.5,
        "altitudePressureM": altitude(u16::from_le_bytes(bytes[13..15].try_into().unwrap())),
        "altitudeGeodeticM": altitude(u16::from_le_bytes(bytes[15..17].try_into().unwrap())),
        "heightM": altitude(u16::from_le_bytes(bytes[17..19].try_into().unwrap())),
    })
}

fn parse_auth(bytes: &[u8]) -> Value {
    let type_byte = bytes[1];
    let auth_type = (type_byte & 0xF0) >> 4;
    let page = type_byte & 0x0F;
    let mut last_page = 0u8;
    let mut length = 0u8;
    let mut timestamp = 0u32;
    let mut data = vec![0u8; 17 + 15 * 23];
    if page == 0 {
        last_page = bytes[2];
        length = bytes[3];
        timestamp = u32::from_le_bytes(bytes[4..8].try_into().unwrap());
        let len = last_page as usize * 23 + 17;
        if last_page >= 16 || length as usize > len {
            last_page = 0;
            length = 0;
            timestamp = 0;
        } else {
            length = len.min(255) as u8;
        }
        data[..17].copy_from_slice(&bytes[8..25]);
    } else if page < 16 {
        let offset = 17 + (page as usize - 1) * 23;
        data[offset..offset + 23].copy_from_slice(&bytes[2..25]);
    }
    json!({
        "kind": "auth",
        "authType": auth_type,
        "authDataPage": page,
        "authLastPageIndex": last_page,
        "authLength": length,
        "authTimestamp": timestamp,
        "authData": data,
    })
}

fn parse_self_id(bytes: &[u8]) -> Value {
    json!({
        "kind": "selfId",
        "descriptionType": bytes[1],
        "description": ascii_trim(&bytes[2..25]),
        "descriptionBytes": bytes[2..25],
    })
}

fn parse_system(bytes: &[u8]) -> Value {
    let flags = bytes[1];
    json!({
        "kind": "system",
        "operatorLocationType": flags & 0x03,
        "classificationType": (flags & 0x1C) >> 2,
        "operatorLatitude": i32::from_le_bytes(bytes[2..6].try_into().unwrap()),
        "operatorLongitude": i32::from_le_bytes(bytes[6..10].try_into().unwrap()),
        "areaCount": u16::from_le_bytes(bytes[10..12].try_into().unwrap()),
        "areaRadius": bytes[12],
        "areaCeiling": u16::from_le_bytes(bytes[13..15].try_into().unwrap()),
        "areaFloor": u16::from_le_bytes(bytes[15..17].try_into().unwrap()),
        "category": (bytes[17] & 0xF0) >> 4,
        "classValue": bytes[17] & 0x0F,
        "operatorAltitudeGeo": u16::from_le_bytes(bytes[18..20].try_into().unwrap()),
        "systemTimestamp": u32::from_le_bytes(bytes[20..24].try_into().unwrap()),
    })
}

fn parse_operator_id(bytes: &[u8]) -> Value {
    json!({
        "kind": "operatorId",
        "operatorIdType": bytes[1],
        "operatorId": ascii_trim(&bytes[2..22]),
        "operatorIdBytes": bytes[2..22],
    })
}

fn parse_pack(bytes: &[u8]) -> Option<Value> {
    let size = bytes[1] as usize;
    let count = bytes[2] as usize;
    if size != MESSAGE_SIZE || count == 0 || count > MAX_MESSAGES_IN_PACK || bytes.len() < 3 + size * count {
        return None;
    }
    let mut messages = Vec::new();
    for index in 0..count {
        let start = 3 + index * size;
        messages.push(parse_message_value(&bytes[start..start + size])?);
    }
    Some(json!({
        "kind": "messagePack",
        "valid": true,
        "messageSize": size,
        "messagesInPack": count,
        "messages": messages,
        "messagesBytes": &bytes[3..3 + size * count],
    }))
}

fn ascii_trim(bytes: &[u8]) -> String {
    let end = bytes.iter().position(|b| *b == 0).unwrap_or(bytes.len());
    String::from_utf8_lossy(&bytes[..end]).into_owned()
}

fn altitude(value: u16) -> f64 {
    value as f64 / 2.0 - 1000.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn basic_id_and_location_decode() {
        let mut basic = [0u8; 25];
        basic[0] = 0x02;
        basic[1] = 0x12;
        basic[2..8].copy_from_slice(b"ABC123");
        let parsed: Value = serde_json::from_str(&parse_message(&basic).unwrap()).unwrap();
        assert_eq!(parsed["payload"]["uasId"], "ABC123");
        assert_eq!(parsed["payload"]["idType"], 1);

        let mut location = [0u8; 25];
        location[0] = 0x12;
        location[1] = 0x20;
        location[5..9].copy_from_slice(&437_000_000i32.to_le_bytes());
        location[9..13].copy_from_slice(&(-1_220_000_000i32).to_le_bytes());
        let parsed: Value = serde_json::from_str(&parse_message(&location).unwrap()).unwrap();
        assert!((parsed["payload"]["latitude"].as_f64().unwrap() - 43.7).abs() < 1e-9);
        assert!(parse_message(&[0u8; 10]).is_none());
    }
}

//! Firmware update order: Port / Pod B, then Starboard / Pod A, then Desk Pod.

pub const NODE_PORT: u8 = 1;
pub const NODE_STARBOARD: u8 = 2;
pub const NODE_DESK: u8 = 3;

pub fn node_rank(node: u8) -> u8 {
    match node {
        NODE_PORT => 0,
        NODE_STARBOARD => 1,
        NODE_DESK => 2,
        _ => 3,
    }
}

pub fn ordered_nodes(nodes: &[u8]) -> Vec<u8> {
    let mut out = nodes.to_vec();
    out.sort_by_key(|n| node_rank(*n));
    out
}

/// Android: starboard is blocked unless port is in this run or port is already at the bundled build.
pub fn starboard_blocked_by_port(nodes: &[u8], port_build: Option<u16>, bundled: u16) -> bool {
    if !nodes.contains(&NODE_STARBOARD) {
        return false;
    }
    if nodes.contains(&NODE_PORT) {
        return false;
    }
    match port_build {
        Some(port) => port < bundled,
        None => true,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn port_before_starboard_before_desk() {
        assert_eq!(ordered_nodes(&[3, 2, 1]), vec![1, 2, 3]);
        assert!(starboard_blocked_by_port(&[2], Some(0x0110), 0x0120));
        assert!(!starboard_blocked_by_port(&[1, 2], Some(0x0110), 0x0120));
        assert!(!starboard_blocked_by_port(&[2], Some(0x0120), 0x0120));
        assert!(starboard_blocked_by_port(&[2], None, 0x0120));
    }
}

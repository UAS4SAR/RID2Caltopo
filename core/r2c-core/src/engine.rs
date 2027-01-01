//! Event-driven core. Platforms serialize calls onto one thread.

use crate::bearing::BearingEngine;
use crate::callbacks::PlatformServices;
use crate::display_gate::estimate_display_allows;
use crate::flags::ModuleFlags;
use crate::ping;

#[derive(Clone, Debug, PartialEq)]
pub enum CoreEvent {
    Ping { nonce: String },
    PacketArrived { channel: String, bytes: Vec<u8> },
    Position { t_us: i64, lat: f64, lon: f64, agl_m: f32, yaw_deg: f32 },
    TimerTick { now_us: i64 },
    DisplayGate { plus_minus_2s_m: f64, previously_shown: bool },
}

#[derive(Clone, Debug, PartialEq)]
pub struct CoreResult {
    pub kind: String,
    pub text: String,
    pub flag: bool,
    pub number: f64,
}

pub struct CoreEngine {
    services: PlatformServices,
    flags: ModuleFlags,
    bearing: Option<BearingEngine>,
}

impl CoreEngine {
    pub fn new(services: PlatformServices, flags: ModuleFlags) -> Self {
        Self {
            services,
            flags,
            bearing: None,
        }
    }

    pub fn flags(&self) -> &ModuleFlags {
        &self.flags
    }

    pub fn set_flags(&mut self, flags: ModuleFlags) {
        self.flags = flags;
    }

    pub fn handle(&mut self, event: CoreEvent) -> CoreResult {
        match event {
            CoreEvent::Ping { nonce } => CoreResult {
                kind: "ping".into(),
                text: ping(&nonce),
                flag: true,
                number: 0.0,
            },
            CoreEvent::PacketArrived { channel, bytes } => {
                self.services
                    .log
                    .log(1, &format!("packet channel={channel} bytes={}", bytes.len()));
                if self.flags.btrx_protocol {
                    match crate::protocol::decode_frame(&bytes) {
                        Ok(frame) => {
                            return CoreResult {
                                kind: "btrx_frame".into(),
                                text: crate::protocol::type_name(frame.msg_type).into(),
                                flag: true,
                                number: frame.payload.len() as f64,
                            };
                        }
                        Err(err) => {
                            return CoreResult {
                                kind: "btrx_reject".into(),
                                text: err.reason.as_str().into(),
                                flag: false,
                                number: bytes.len() as f64,
                            };
                        }
                    }
                }
                CoreResult {
                    kind: "packet".into(),
                    text: channel,
                    flag: true,
                    number: bytes.len() as f64,
                }
            }
            CoreEvent::Position {
                t_us,
                lat,
                lon,
                agl_m,
                yaw_deg,
            } => {
                if self.bearing.is_none() {
                    self.bearing = BearingEngine::create(*b"r2c-core-stage0!", 600.0, 1.0).ok();
                }
                if let Some(engine) = self.bearing.as_mut() {
                    engine.push_pose(t_us, 0b111, lat, lon, agl_m, yaw_deg, 0.0, 0.0);
                }
                CoreResult {
                    kind: "position".into(),
                    text: String::new(),
                    flag: true,
                    number: lat,
                }
            }
            CoreEvent::TimerTick { now_us } => {
                let published = self
                    .bearing
                    .as_mut()
                    .and_then(|e| e.tick(now_us).ok())
                    .unwrap_or(false);
                CoreResult {
                    kind: "tick".into(),
                    text: String::new(),
                    flag: published,
                    number: now_us as f64,
                }
            }
            CoreEvent::DisplayGate {
                plus_minus_2s_m,
                previously_shown,
            } => {
                let allowed = estimate_display_allows(plus_minus_2s_m, previously_shown);
                CoreResult {
                    kind: "display_gate".into(),
                    text: String::new(),
                    flag: allowed,
                    number: plus_minus_2s_m,
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::callbacks::PlatformServices;

    #[test]
    fn ping_event() {
        let mut core = CoreEngine::new(PlatformServices::null(), ModuleFlags::default());
        let result = core.handle(CoreEvent::Ping {
            nonce: "xyz".into(),
        });
        assert_eq!(result.text, "r2c-core:xyz");
    }
}

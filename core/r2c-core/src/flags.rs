//! Per-module flags. Defaults keep the shipping Kotlin/Swift path.

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ModuleFlags {
    pub ping: bool,
    pub btrx_display_gate: bool,
    pub btrx_fits: bool,
    pub btrx_searcher: bool,
    pub btrx_protocol: bool,
    pub map_coverage: bool,
    pub tile_cache: bool,
    pub tracker: bool,
    pub clues: bool,
}

impl ModuleFlags {
    pub fn shipping_defaults() -> Self {
        Self::default()
    }

    pub fn any_enabled(&self) -> bool {
        self.ping
            || self.btrx_display_gate
            || self.btrx_fits
            || self.btrx_searcher
            || self.btrx_protocol
            || self.map_coverage
            || self.tile_cache
            || self.tracker
            || self.clues
    }
}

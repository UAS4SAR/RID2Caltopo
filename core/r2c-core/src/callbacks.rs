//! Platform services. The core never opens BLE, USB, HTTPS, TLS, or files itself.

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct HttpRequest {
    pub method: String,
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct HttpResponse {
    pub status: i32,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

pub trait HostClock: Send + Sync {
    fn monotonic_us(&self) -> i64;
    fn wall_ms(&self) -> i64;
}

pub trait HostLog: Send + Sync {
    fn log(&self, level: i32, message: &str);
}

pub trait HostFilePaths: Send + Sync {
    fn path_for(&self, key: &str) -> String;
}

pub trait HostTransport: Send + Sync {
    fn send(&self, channel: &str, bytes: &[u8]) -> Result<(), String>;
}

pub trait HostHttp: Send + Sync {
    fn request(&self, request: HttpRequest) -> Result<HttpResponse, String>;
}

pub trait HostStorage: Send + Sync {
    fn read(&self, key: &str) -> Result<Option<Vec<u8>>, String>;
    fn write(&self, key: &str, bytes: &[u8]) -> Result<(), String>;
    fn list(&self, prefix: &str) -> Result<Vec<String>, String>;
}

pub trait HostScheduler: Send + Sync {
    /// Ask the platform to deliver [`crate::CoreEvent::TimerTick`] after `delay_ms`.
    fn schedule_tick(&self, delay_ms: u64);
}

pub struct PlatformServices {
    pub clock: Box<dyn HostClock>,
    pub log: Box<dyn HostLog>,
    pub paths: Box<dyn HostFilePaths>,
    pub transport: Box<dyn HostTransport>,
    pub http: Box<dyn HostHttp>,
    pub storage: Box<dyn HostStorage>,
    pub scheduler: Box<dyn HostScheduler>,
}

/// Host-side stand-ins used by unit tests and `r2c-replay`.
pub struct NullClock;
impl HostClock for NullClock {
    fn monotonic_us(&self) -> i64 {
        0
    }
    fn wall_ms(&self) -> i64 {
        0
    }
}

pub struct NullLog;
impl HostLog for NullLog {
    fn log(&self, _level: i32, _message: &str) {}
}

pub struct NullPaths;
impl HostFilePaths for NullPaths {
    fn path_for(&self, key: &str) -> String {
        key.to_string()
    }
}

pub struct NullTransport;
impl HostTransport for NullTransport {
    fn send(&self, _channel: &str, _bytes: &[u8]) -> Result<(), String> {
        Ok(())
    }
}

pub struct NullHttp;
impl HostHttp for NullHttp {
    fn request(&self, _request: HttpRequest) -> Result<HttpResponse, String> {
        Err("http callback is platform-owned".into())
    }
}

pub struct NullStorage;
impl HostStorage for NullStorage {
    fn read(&self, _key: &str) -> Result<Option<Vec<u8>>, String> {
        Ok(None)
    }
    fn write(&self, _key: &str, _bytes: &[u8]) -> Result<(), String> {
        Ok(())
    }
    fn list(&self, _prefix: &str) -> Result<Vec<String>, String> {
        Ok(Vec::new())
    }
}

pub struct NullScheduler;
impl HostScheduler for NullScheduler {
    fn schedule_tick(&self, _delay_ms: u64) {}
}

impl PlatformServices {
    pub fn null() -> Self {
        Self {
            clock: Box::new(NullClock),
            log: Box::new(NullLog),
            paths: Box::new(NullPaths),
            transport: Box::new(NullTransport),
            http: Box::new(NullHttp),
            storage: Box::new(NullStorage),
            scheduler: Box::new(NullScheduler),
        }
    }
}

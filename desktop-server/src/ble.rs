//! Bluetooth mode: the PC acts as a Bluetooth LE peripheral and browsers connect with Web Bluetooth
//! (the joystick page published on GitHub Pages; Web Bluetooth needs HTTPS). Each phone is a player.
use crate::uinput::{VirtualGamepad, NEUTRAL_REPORT};
use crate::AppState;
use bluer::adv::{Advertisement, AdvertisementHandle};
use bluer::gatt::local::{
    Application, ApplicationHandle, Characteristic, CharacteristicRead, CharacteristicWrite, CharacteristicWriteMethod,
    Service,
};
use bluer::{Address, Uuid};
use futures_util::FutureExt;
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::runtime::Handle;
use tracing::{info, warn};

// Shared with the web client (WebBluetooth.kt)
pub const SERVICE_UUID: Uuid = Uuid::from_u128(0x7b1c0001_5a1e_4c2e_9c1d_717561636b00);
const INPUT_UUID: Uuid = Uuid::from_u128(0x7b1c0002_5a1e_4c2e_9c1d_717561636b00);
const PING_UUID: Uuid = Uuid::from_u128(0x7b1c0003_5a1e_4c2e_9c1d_717561636b00);
const SLOT_UUID: Uuid = Uuid::from_u128(0x7b1c0004_5a1e_4c2e_9c1d_717561636b00);

pub const PAGE_URL: &str = "https://liberquack.github.io/quack-troller/";

// Pages send 50 Hz heartbeats; silence this long means the phone left
const PLAYER_TIMEOUT: Duration = Duration::from_millis(1500);

struct Player {
    slot: usize,
    conn_id: u64,
    pad: Option<Arc<VirtualGamepad>>,
    last_seq: Option<u16>,
    last_seen: Instant,
}

#[derive(Clone, Default)]
pub struct BleStatus {
    pub on: bool,
    pub starting: bool,
    pub error: Option<String>,
}

pub struct BleHost {
    rt: Handle,
    state: Arc<AppState>,
    players: Arc<Mutex<HashMap<Address, Player>>>,
    handles: Arc<Mutex<Option<(AdvertisementHandle, ApplicationHandle)>>>,
    status: Arc<Mutex<BleStatus>>,
}

fn is_newer(seq: u16, last: Option<u16>) -> bool {
    let Some(last) = last else { return true };
    (seq.wrapping_sub(last) as i16) > 0
}

impl BleHost {
    pub fn new(rt: Handle, state: Arc<AppState>) -> Arc<Self> {
        let host = Arc::new(BleHost {
            rt,
            state,
            players: Arc::new(Mutex::new(HashMap::new())),
            handles: Arc::new(Mutex::new(None)),
            status: Arc::new(Mutex::new(BleStatus::default())),
        });
        let reaper = Arc::clone(&host);
        host.rt.spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(500)).await;
                reaper.release_silent();
            }
        });
        host
    }

    pub fn status(&self) -> BleStatus {
        self.status.lock().unwrap().clone()
    }

    pub fn start(self: &Arc<Self>) {
        {
            let mut s = self.status.lock().unwrap();
            if s.on || s.starting {
                return;
            }
            s.starting = true;
            s.error = None;
        }
        let this = Arc::clone(self);
        self.rt.spawn(async move {
            let result = this.serve().await;
            let mut s = this.status.lock().unwrap();
            s.starting = false;
            match result {
                Ok(handles) => {
                    *this.handles.lock().unwrap() = Some(handles);
                    s.on = true;
                    info!("Bluetooth host advertising; players connect from {PAGE_URL}");
                }
                Err(e) => {
                    warn!("Bluetooth host failed: {e}");
                    s.error = Some(explain(&e));
                }
            }
        });
    }

    pub fn stop(&self) {
        *self.handles.lock().unwrap() = None;
        self.status.lock().unwrap().on = false;
        let addresses: Vec<Address> = self.players.lock().unwrap().keys().copied().collect();
        for address in addresses {
            self.release(address);
        }
    }

    async fn serve(self: &Arc<Self>) -> bluer::Result<(AdvertisementHandle, ApplicationHandle)> {
        let session = bluer::Session::new().await?;
        let adapter = session.default_adapter().await?;
        adapter.set_powered(true).await?;
        let advertisement = Advertisement {
            service_uuids: [SERVICE_UUID].into_iter().collect(),
            discoverable: Some(true),
            local_name: Some("Quack-Troller".into()),
            ..Default::default()
        };
        let adv = adapter.advertise(advertisement).await?;
        let input_host = Arc::clone(self);
        let ping_host = Arc::clone(self);
        let slot_host = Arc::clone(self);
        let app = Application {
            services: vec![Service {
                uuid: SERVICE_UUID,
                primary: true,
                characteristics: vec![
                    Characteristic {
                        uuid: INPUT_UUID,
                        write: Some(CharacteristicWrite {
                            write_without_response: true,
                            method: CharacteristicWriteMethod::Fun(Box::new(move |value, req| {
                                input_host.on_input(req.device_address, &value);
                                async { Ok(()) }.boxed()
                            })),
                            ..Default::default()
                        }),
                        ..Default::default()
                    },
                    Characteristic {
                        uuid: PING_UUID,
                        // Acknowledged writes: the browser times the round trip and sends its last measurement
                        write: Some(CharacteristicWrite {
                            write: true,
                            method: CharacteristicWriteMethod::Fun(Box::new(move |value, req| {
                                ping_host.on_ping(req.device_address, &value);
                                async { Ok(()) }.boxed()
                            })),
                            ..Default::default()
                        }),
                        ..Default::default()
                    },
                    Characteristic {
                        uuid: SLOT_UUID,
                        read: Some(CharacteristicRead {
                            read: true,
                            fun: Box::new(move |req| {
                                let slot = slot_host.player(req.device_address);
                                async move { Ok(vec![slot as u8]) }.boxed()
                            }),
                            ..Default::default()
                        }),
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }],
            ..Default::default()
        };
        let app = adapter.serve_gatt_application(app).await?;
        Ok((adv, app))
    }

    /// The player slot for a phone, assigned on first contact
    fn player(&self, address: Address) -> usize {
        let mut players = self.players.lock().unwrap();
        if let Some(p) = players.get_mut(&address) {
            p.last_seen = Instant::now();
            return p.slot;
        }
        let (slot, conn_id, _, pad, _) = self.state.slot_manager.lock().unwrap().assign_slot(&format!("bt_{}", address));
        if let Some(entry) = self.state.slot_manager.lock().unwrap().slots.iter_mut().find(|s| s.slot == slot) {
            entry.transport = "Bluetooth".into();
        }
        self.state.active_clients.fetch_add(1, Ordering::SeqCst);
        info!("Bluetooth player {address} joined as P{slot}");
        players.insert(address, Player { slot, conn_id, pad, last_seq: None, last_seen: Instant::now() });
        slot
    }

    fn on_input(&self, address: Address, frame: &[u8]) {
        if frame.len() != 18 {
            return;
        }
        self.player(address);
        let mut players = self.players.lock().unwrap();
        let Some(p) = players.get_mut(&address) else { return };
        let seq = u16::from_le_bytes([frame[0], frame[1]]);
        if !is_newer(seq, p.last_seq) {
            return;
        }
        p.last_seq = Some(seq);
        self.state.total_reports.fetch_add(1, Ordering::Relaxed);
        if let Some(pad) = &p.pad {
            let _ = pad.send_report(&frame[2..]);
        }
    }

    fn on_ping(&self, address: Address, value: &[u8]) {
        let slot = self.player(address);
        let Ok(bytes) = <[u8; 4]>::try_from(value) else { return };
        let ms = f32::from_le_bytes(bytes);
        if let Some(entry) = self.state.slot_manager.lock().unwrap().slots.iter_mut().find(|s| s.slot == slot) {
            entry.latency_ms = (ms > 0.0).then_some(ms);
        }
    }

    fn release_silent(&self) {
        let silent: Vec<Address> = self
            .players
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, p)| p.last_seen.elapsed() > PLAYER_TIMEOUT)
            .map(|(a, _)| *a)
            .collect();
        for address in silent {
            self.release(address);
        }
    }

    fn release(&self, address: Address) {
        let Some(p) = self.players.lock().unwrap().remove(&address) else { return };
        if let Some(pad) = self.state.slot_manager.lock().unwrap().release_connection(p.slot, p.conn_id) {
            let _ = pad.send_report(&NEUTRAL_REPORT);
        }
        self.state.active_clients.fetch_sub(1, Ordering::SeqCst);
        info!("Bluetooth player {address} (P{}) left", p.slot);
    }
}

fn explain(e: &bluer::Error) -> String {
    let text = e.to_string();
    if text.contains("NotReady") || text.contains("not powered") || text.contains("Blocked") {
        return "Bluetooth is off or blocked on this PC: turn it on (or unblock it with rfkill) and try again.".into();
    }
    if text.contains("ServiceUnknown") || text.contains("org.bluez") && text.contains("not provided") {
        return "The Bluetooth service (bluetoothd) isn't running: start it with systemctl start bluetooth.".into();
    }
    if text.contains("NoAdapter") || text.contains("No default adapter") {
        return "No Bluetooth adapter found.".into();
    }
    format!("Bluetooth couldn't start: {text}")
}

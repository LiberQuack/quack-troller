use evdev::uinput::VirtualDevice;
use evdev::{
    AbsInfo, AbsoluteAxisCode, AttributeSet, BusType, EventType, InputEvent, InputId, KeyCode,
    UinputAbsSetup,
};
use std::sync::Mutex;
use tracing::info;

/// 16-byte Xbox BLE HID input report (same bytes the Android app sends over Bluetooth)
pub const REPORT_LEN: usize = 16;
pub const NEUTRAL_REPORT: [u8; REPORT_LEN] = [0x00, 0x80, 0x00, 0x80, 0x00, 0x80, 0x00, 0x80, 0, 0, 0, 0, 0, 0, 0, 0];

// (report byte, bit, key). Key codes sort into the xpad button order SDL expects for 28de:11ff
const BUTTONS: [(usize, u8, KeyCode); 12] = [
    (13, 0, KeyCode::BTN_SOUTH),
    (13, 1, KeyCode::BTN_EAST),
    (13, 3, KeyCode::BTN_NORTH),
    (13, 4, KeyCode::BTN_WEST),
    (13, 6, KeyCode::BTN_TL),
    (13, 7, KeyCode::BTN_TR),
    (14, 2, KeyCode::BTN_SELECT),
    (14, 3, KeyCode::BTN_START),
    (14, 4, KeyCode::BTN_MODE),
    (14, 5, KeyCode::BTN_THUMBL),
    (14, 6, KeyCode::BTN_THUMBR),
    (15, 0, KeyCode::BTN_TRIGGER_HAPPY1),
];

// Hat values 1..8 clockwise from north
const HAT_X: [i32; 9] = [0, 0, 1, 1, 1, 0, -1, -1, -1];
const HAT_Y: [i32; 9] = [0, -1, -1, 0, 1, 1, 1, 0, -1];

pub struct VirtualGamepad {
    device: Mutex<VirtualDevice>,
}

fn read_u16(r: &[u8], offset: usize) -> i32 {
    r[offset] as i32 | ((r[offset + 1] as i32) << 8)
}

impl VirtualGamepad {
    pub fn new(name: &str) -> Result<Self, std::io::Error> {
        let mut keys = AttributeSet::<KeyCode>::new();
        for (_, _, key) in BUTTONS {
            keys.insert(key);
        }

        let stick_info = AbsInfo::new(0, -32768, 32767, 16, 128, 0);
        let trigger_info = AbsInfo::new(0, 0, 1023, 0, 0, 0);
        let hat_info = AbsInfo::new(0, -1, 1, 0, 0, 0);
        // Xbox 360 wired pad IDs, the layout xpad uses: Steam, SDL and games map it as a standard controller.
        // (Valve's own 28de:11ff is ignored by Steam, which hides its virtual pads from itself.)
        let input_id = InputId::new(BusType::BUS_USB, 0x045e, 0x028e, 0x0110);

        // xpad axis layout: sticks on X/Y and RX/RY, LT on Z, RT on RZ
        let device = VirtualDevice::builder()?
            .name(name)
            .input_id(input_id)
            .with_keys(&keys)?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_X, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_Y, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RX, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RY, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_Z, trigger_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RZ, trigger_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_HAT0X, hat_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_HAT0Y, hat_info))?
            .build()?;

        info!("Created virtual uinput gamepad: {}", name);
        Ok(Self {
            device: Mutex::new(device),
        })
    }

    pub fn send_report(&self, r: &[u8]) -> Result<(), std::io::Error> {
        if r.len() < REPORT_LEN {
            return Ok(());
        }
        let abs = |axis: AbsoluteAxisCode, value: i32| InputEvent::new(EventType::ABSOLUTE.0, axis.0, value);
        let mut hat = (r[12] & 0x0F) as usize;
        if hat > 8 {
            hat = 0;
        }

        let mut events = vec![
            abs(AbsoluteAxisCode::ABS_X, read_u16(r, 0) - 32768),
            abs(AbsoluteAxisCode::ABS_Y, read_u16(r, 2) - 32768),
            abs(AbsoluteAxisCode::ABS_RX, read_u16(r, 4) - 32768),
            abs(AbsoluteAxisCode::ABS_RY, read_u16(r, 6) - 32768),
            abs(AbsoluteAxisCode::ABS_Z, read_u16(r, 8) & 0x3FF),
            abs(AbsoluteAxisCode::ABS_RZ, read_u16(r, 10) & 0x3FF),
            abs(AbsoluteAxisCode::ABS_HAT0X, HAT_X[hat]),
            abs(AbsoluteAxisCode::ABS_HAT0Y, HAT_Y[hat]),
        ];
        for (byte, bit, key) in BUTTONS {
            events.push(InputEvent::new(EventType::KEY.0, key.0, ((r[byte] >> bit) & 1) as i32));
        }

        self.device.lock().unwrap().emit(&events)?;
        Ok(())
    }
}

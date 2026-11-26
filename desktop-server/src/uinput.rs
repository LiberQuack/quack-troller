use evdev::uinput::VirtualDevice;
use evdev::{
    AbsInfo, AbsoluteAxisCode, AttributeSet, BusType, EventType, InputEvent, InputId, KeyCode,
    UinputAbsSetup,
};
use std::sync::Mutex;
use tracing::info;

pub struct VirtualGamepad {
    device: Mutex<VirtualDevice>,
}

#[derive(Debug, Clone, Copy, Default, serde::Deserialize, serde::Serialize)]
pub struct GamepadReport {
    /// 32-bit button mask matching XboxButtons in BleGamepadServer.kt
    pub buttons: u32,
    /// Left thumbstick X: normalized [-1.0, 1.0]
    #[serde(default)]
    pub lx: f32,
    /// Left thumbstick Y: normalized [-1.0, 1.0]
    #[serde(default)]
    pub ly: f32,
    /// Right thumbstick X: normalized [-1.0, 1.0]
    #[serde(default)]
    pub rx: f32,
    /// Right thumbstick Y: normalized [-1.0, 1.0]
    #[serde(default)]
    pub ry: f32,
    /// Left trigger (LT / Brake): [0.0, 1.0]
    #[serde(default)]
    pub lt: f32,
    /// Right trigger (RT / Gas): [0.0, 1.0]
    #[serde(default)]
    pub rt: f32,
}

#[allow(dead_code)]
pub mod buttons {
    pub const A: u32 = 1 << 0;
    pub const B: u32 = 1 << 1;
    pub const C: u32 = 1 << 2;
    pub const X: u32 = 1 << 3;
    pub const Y: u32 = 1 << 4;
    pub const Z: u32 = 1 << 5;
    pub const LB: u32 = 1 << 6;
    pub const RB: u32 = 1 << 7;
    pub const LT_DIGITAL: u32 = 1 << 8;
    pub const RT_DIGITAL: u32 = 1 << 9;
    pub const VIEW: u32 = 1 << 10;
    pub const MENU: u32 = 1 << 11;
    pub const GUIDE: u32 = 1 << 12;
    pub const LSB: u32 = 1 << 13;
    pub const RSB: u32 = 1 << 14;
    pub const SHARE: u32 = 1 << 15;

    pub const DPAD_UP: u32 = 1 << 16;
    pub const DPAD_DOWN: u32 = 1 << 17;
    pub const DPAD_LEFT: u32 = 1 << 18;
    pub const DPAD_RIGHT: u32 = 1 << 19;
}

impl VirtualGamepad {
    pub fn new(name: &str) -> Result<Self, std::io::Error> {
        let mut keys = AttributeSet::<KeyCode>::new();
        keys.insert(KeyCode::BTN_SOUTH); // A
        keys.insert(KeyCode::BTN_EAST);  // B
        keys.insert(KeyCode::BTN_NORTH); // X
        keys.insert(KeyCode::BTN_WEST);  // Y
        keys.insert(KeyCode::BTN_TL);    // LB
        keys.insert(KeyCode::BTN_TR);    // RB
        keys.insert(KeyCode::BTN_SELECT);// VIEW
        keys.insert(KeyCode::BTN_START); // MENU
        keys.insert(KeyCode::BTN_MODE);  // GUIDE
        keys.insert(KeyCode::BTN_THUMBL);// LSB / L3
        keys.insert(KeyCode::BTN_THUMBR);// RSB / R3
        keys.insert(KeyCode::BTN_TRIGGER_HAPPY1); // SHARE
        keys.insert(KeyCode::BTN_DPAD_UP);
        keys.insert(KeyCode::BTN_DPAD_DOWN);
        keys.insert(KeyCode::BTN_DPAD_LEFT);
        keys.insert(KeyCode::BTN_DPAD_RIGHT);

        let stick_info = AbsInfo::new(0, -32768, 32767, 16, 128, 0);
        let trigger_info = AbsInfo::new(0, 0, 1023, 0, 0, 0);
        let hat_info = AbsInfo::new(0, -1, 1, 0, 0, 0);

        let input_id = InputId::new(BusType::BUS_USB, 0x28de, 0x11ff, 1);

        let device = VirtualDevice::builder()?
            .name(name)
            .input_id(input_id)
            .with_keys(&keys)?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_X, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_Y, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_Z, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RZ, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RX, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RY, stick_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_HAT0X, hat_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_HAT0Y, hat_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_BRAKE, trigger_info))?
            .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_GAS, trigger_info))?
            .build()?;

        info!("Created virtual uinput gamepad: {}", name);
        Ok(Self {
            device: Mutex::new(device),
        })
    }

    pub fn send_report(&self, report: &GamepadReport) -> Result<(), std::io::Error> {
        let mask = report.buttons;
        let mut events = Vec::with_capacity(32);

        // Buttons helper
        let mut add_key = |key: KeyCode, pressed: bool| {
            events.push(InputEvent::new(
                EventType::KEY.0,
                key.0,
                if pressed { 1 } else { 0 },
            ));
        };

        add_key(KeyCode::BTN_SOUTH, (mask & buttons::A) != 0);
        add_key(KeyCode::BTN_EAST, (mask & buttons::B) != 0);
        add_key(KeyCode::BTN_NORTH, (mask & buttons::X) != 0);
        add_key(KeyCode::BTN_WEST, (mask & buttons::Y) != 0);
        add_key(KeyCode::BTN_TL, (mask & buttons::LB) != 0);
        add_key(KeyCode::BTN_TR, (mask & buttons::RB) != 0);
        add_key(KeyCode::BTN_SELECT, (mask & buttons::VIEW) != 0);
        add_key(KeyCode::BTN_START, (mask & buttons::MENU) != 0);
        add_key(KeyCode::BTN_MODE, (mask & buttons::GUIDE) != 0);
        add_key(KeyCode::BTN_THUMBL, (mask & buttons::LSB) != 0);
        add_key(KeyCode::BTN_THUMBR, (mask & buttons::RSB) != 0);
        add_key(KeyCode::BTN_TRIGGER_HAPPY1, (mask & buttons::SHARE) != 0);

        let dpad_up = (mask & buttons::DPAD_UP) != 0;
        let dpad_down = (mask & buttons::DPAD_DOWN) != 0;
        let dpad_left = (mask & buttons::DPAD_LEFT) != 0;
        let dpad_right = (mask & buttons::DPAD_RIGHT) != 0;

        add_key(KeyCode::BTN_DPAD_UP, dpad_up);
        add_key(KeyCode::BTN_DPAD_DOWN, dpad_down);
        add_key(KeyCode::BTN_DPAD_LEFT, dpad_left);
        add_key(KeyCode::BTN_DPAD_RIGHT, dpad_right);

        // Hat
        let hat_x = if dpad_right { 1 } else if dpad_left { -1 } else { 0 };
        let hat_y = if dpad_down { 1 } else if dpad_up { -1 } else { 0 };
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_HAT0X.0, hat_x));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_HAT0Y.0, hat_y));

        // Sticks
        let to_raw = |v: f32| -> i32 {
            (v * 32767.0).clamp(-32768.0, 32767.0) as i32
        };
        let lx_raw = to_raw(report.lx);
        let ly_raw = to_raw(report.ly);
        let rx_raw = to_raw(report.rx);
        let ry_raw = to_raw(report.ry);

        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_X.0, lx_raw));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_Y.0, ly_raw));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_Z.0, rx_raw));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_RZ.0, ry_raw));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_RX.0, rx_raw));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_RY.0, ry_raw));

        // Triggers
        let lt_raw = (report.lt.clamp(0.0, 1.0) * 1023.0) as i32;
        let rt_raw = (report.rt.clamp(0.0, 1.0) * 1023.0) as i32;
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_BRAKE.0, lt_raw));
        events.push(InputEvent::new(EventType::ABSOLUTE.0, AbsoluteAxisCode::ABS_GAS.0, rt_raw));

        // Emit batch
        let mut dev = self.device.lock().unwrap();
        dev.emit(&events)?;
        Ok(())
    }
}

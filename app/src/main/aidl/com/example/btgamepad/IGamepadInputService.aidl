// IGamepadInputService.aidl
package com.example.btgamepad;

import com.example.btgamepad.IKeyListener;

interface IGamepadInputService {
    boolean initVirtualGamepad(String deviceName, int vendorId, int productId) = 1;
    // 16-byte Xbox BLE HID input report, same bytes the Bluetooth mode sends
    void sendReport(in byte[] report) = 2;
    void releaseDevice() = 4;
    // Swallows these Linux key codes from their physical devices and reports them to the listener
    void grabKeys(in int[] codes, IKeyListener listener) = 5;
    void releaseKeys() = 6;
    void destroy() = 16777114;
}

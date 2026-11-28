// IGamepadInputService.aidl
package com.example.btgamepad;

interface IGamepadInputService {
    boolean initVirtualGamepad(String deviceName, int vendorId, int productId) = 1;
    // 16-byte Xbox BLE HID input report, same bytes the Bluetooth mode sends
    void sendReport(in byte[] report) = 2;
    void releaseDevice() = 4;
    void destroy() = 16777114;
}

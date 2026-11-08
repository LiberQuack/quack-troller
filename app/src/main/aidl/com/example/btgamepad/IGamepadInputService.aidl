// IGamepadInputService.aidl
package com.example.btgamepad;

interface IGamepadInputService {
    boolean initVirtualGamepad(String deviceName, int vendorId, int productId) = 1;
    void sendState(int buttonsMask, int leftStickX, int leftStickY, int rightStickX, int rightStickY) = 2;
    void sendFullReport(int buttonsMask, int leftStickX, int leftStickY, int rightStickX, int rightStickY, int leftTrigger, int rightTrigger) = 3;
    void releaseDevice() = 4;
    void destroy() = 16777114;
}

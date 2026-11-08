package com.example.btgamepad.service

import android.content.Context
import android.os.Process
import com.example.btgamepad.IGamepadInputService

class GamepadUserService(private val context: Context? = null) : IGamepadInputService.Stub() {

    init {
        try {
            System.loadLibrary("uinput_driver")
        } catch (e: UnsatisfiedLinkError) {
            val nativeDir = context?.applicationInfo?.nativeLibraryDir
            if (nativeDir != null) {
                System.load("$nativeDir/libuinput_driver.so")
            } else {
                throw e
            }
        }
    }

    override fun initVirtualGamepad(deviceName: String, vendorId: Int, productId: Int): Boolean {
        return nativeInit(deviceName, vendorId, productId)
    }

    override fun sendState(buttonsMask: Int, lx: Int, ly: Int, rx: Int, ry: Int) {
        nativeSendState(buttonsMask, lx, ly, rx, ry)
    }

    override fun sendFullReport(buttonsMask: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int) {
        nativeSendFullReport(buttonsMask, lx, ly, rx, ry, lt, rt)
    }

    override fun releaseDevice() {
        nativeRelease()
    }

    override fun destroy() {
        nativeRelease()
        Process.killProcess(Process.myPid())
    }

    private external fun nativeInit(name: String, vid: Int, pid: Int): Boolean
    private external fun nativeSendState(mask: Int, lx: Int, ly: Int, rx: Int, ry: Int)
    private external fun nativeSendFullReport(mask: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int)
    private external fun nativeRelease()
}

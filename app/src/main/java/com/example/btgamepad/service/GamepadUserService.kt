package com.example.btgamepad.service

import android.content.Context
import android.os.Process
import com.example.btgamepad.IGamepadInputService
import com.example.btgamepad.IKeyListener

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

    override fun sendReport(report: ByteArray) {
        nativeSendReport(report)
    }

    override fun releaseDevice() {
        nativeRelease()
    }

    private var keyReader: Thread? = null

    @Synchronized
    override fun grabKeys(codes: IntArray, listener: IKeyListener) {
        releaseKeys()
        if (nativeGrabKeys(codes) == 0) {
            nativeCloseKeys()
            return
        }
        keyReader = Thread {
            while (true) {
                val event = nativeReadKey()
                if (event < 0) {
                    break
                }
                try {
                    listener.onKey(event shr 1, (event and 1) == 1)
                } catch (_: Exception) {
                    break
                }
            }
            nativeCloseKeys()
        }.apply { start() }
    }

    @Synchronized
    override fun releaseKeys() {
        val reader = keyReader ?: return
        nativeWakeKeyReader()
        reader.join(1000)
        keyReader = null
    }

    override fun destroy() {
        releaseKeys()
        nativeRelease()
        Process.killProcess(Process.myPid())
    }

    private external fun nativeInit(name: String, vid: Int, pid: Int): Boolean
    private external fun nativeSendReport(report: ByteArray)
    private external fun nativeRelease()
    private external fun nativeGrabKeys(codes: IntArray): Int
    private external fun nativeReadKey(): Int
    private external fun nativeWakeKeyReader()
    private external fun nativeCloseKeys()
}

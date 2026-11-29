// IKeyListener.aidl
package com.example.btgamepad;

// Linux key code (KEY_VOLUMEUP...) from a grabbed physical key
interface IKeyListener {
    oneway void onKey(int code, boolean down);
}

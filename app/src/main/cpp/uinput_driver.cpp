#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <cstring>
#include <linux/uinput.h>
#include <android/log.h>

#define LOG_TAG "UInputGamepad"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static int g_uinput_fd = -1;

static inline void emit_event(int fd, uint16_t type, uint16_t code, int32_t val) {
    struct input_event ie;
    std::memset(&ie, 0, sizeof(ie));
    ie.type  = type;
    ie.code  = code;
    ie.value = val;
    write(fd, &ie, sizeof(ie));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeInit(
    JNIEnv* env, jobject /* thiz */, jstring name, jint vid, jint pid) {

    if (g_uinput_fd >= 0) {
        ioctl(g_uinput_fd, UI_DEV_DESTROY);
        close(g_uinput_fd);
        g_uinput_fd = -1;
    }

    g_uinput_fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (g_uinput_fd < 0) {
        LOGE("Failed to open /dev/uinput. Verify shell group permissions.");
        return JNI_FALSE;
    }

    ioctl(g_uinput_fd, UI_SET_EVBIT, EV_KEY);
    ioctl(g_uinput_fd, UI_SET_EVBIT, EV_ABS);
    ioctl(g_uinput_fd, UI_SET_EVBIT, EV_SYN);

    const int button_codes[] = {
        BTN_A, BTN_B, BTN_X, BTN_Y,
        BTN_TL, BTN_TR, BTN_SELECT, BTN_START,
        BTN_THUMBL, BTN_THUMBR, BTN_MODE,
        BTN_DPAD_UP, BTN_DPAD_DOWN, BTN_DPAD_LEFT, BTN_DPAD_RIGHT,
        BTN_TRIGGER_HAPPY1
    };
    for (int code : button_codes) {
        ioctl(g_uinput_fd, UI_SET_KEYBIT, code);
    }

    const int abs_axes[] = {
        ABS_X, ABS_Y, ABS_Z, ABS_RX, ABS_RY, ABS_RZ,
        ABS_HAT0X, ABS_HAT0Y, ABS_BRAKE, ABS_GAS
    };
    for (int axis : abs_axes) {
        ioctl(g_uinput_fd, UI_SET_ABSBIT, axis);
    }

    struct uinput_user_dev uidev;
    std::memset(&uidev, 0, sizeof(uidev));

    const char* native_name = env->GetStringUTFChars(name, nullptr);
    if (native_name) {
        std::strncpy(uidev.name, native_name, UINPUT_MAX_NAME_SIZE - 1);
        env->ReleaseStringUTFChars(name, native_name);
    } else {
        std::strncpy(uidev.name, "Xbox 360 Virtual Pad", UINPUT_MAX_NAME_SIZE - 1);
    }

    uidev.id.bustype = BUS_USB;
    uidev.id.vendor  = static_cast<uint16_t>(vid);
    uidev.id.product = static_cast<uint16_t>(pid);
    uidev.id.version = 1;

    const int stick_axes[] = { ABS_X, ABS_Y, ABS_Z, ABS_RX, ABS_RY, ABS_RZ };
    for (int axis : stick_axes) {
        uidev.absmin[axis]  = -32768;
        uidev.absmax[axis]  = 32767;
        uidev.absfuzz[axis] = 16;
        uidev.absflat[axis] = 128;
    }

    uidev.absmin[ABS_BRAKE] = 0;
    uidev.absmax[ABS_BRAKE] = 1023;
    uidev.absmin[ABS_GAS]   = 0;
    uidev.absmax[ABS_GAS]   = 1023;

    uidev.absmin[ABS_HAT0X] = -1;
    uidev.absmax[ABS_HAT0X] = 1;
    uidev.absmin[ABS_HAT0Y] = -1;
    uidev.absmax[ABS_HAT0Y] = 1;

    if (write(g_uinput_fd, &uidev, sizeof(uidev)) < 0) {
        LOGE("Failed to write uinput_user_dev");
        close(g_uinput_fd);
        g_uinput_fd = -1;
        return JNI_FALSE;
    }

    if (ioctl(g_uinput_fd, UI_DEV_CREATE) < 0) {
        LOGE("Failed UI_DEV_CREATE");
        close(g_uinput_fd);
        g_uinput_fd = -1;
        return JNI_FALSE;
    }

    LOGI("uinput virtual gamepad initialized successfully");
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeSendFullReport(
    JNIEnv* /* env */, jobject /* thiz */,
    jint mask, jint lx, jint ly, jint rx, jint ry, jint lt, jint rt) {

    if (g_uinput_fd < 0) return;

    // Face buttons: supports both blueprint bit 0..3 and bitmask mapping
    emit_event(g_uinput_fd, EV_KEY, BTN_A, (mask & (1 << 0)) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_B, (mask & (1 << 1)) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_X, ((mask & (1 << 2)) || (mask & (1 << 3))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_Y, ((mask & (1 << 3)) || (mask & (1 << 4))) ? 1 : 0);

    // Bumpers
    emit_event(g_uinput_fd, EV_KEY, BTN_TL, ((mask & (1 << 4)) || (mask & (1 << 6))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_TR, ((mask & (1 << 5)) || (mask & (1 << 7))) ? 1 : 0);

    // System
    emit_event(g_uinput_fd, EV_KEY, BTN_SELECT, ((mask & (1 << 6)) || (mask & (1 << 10))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_START,  ((mask & (1 << 7)) || (mask & (1 << 11))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_MODE,   ((mask & (1 << 10)) || (mask & (1 << 12))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_THUMBL, ((mask & (1 << 8)) || (mask & (1 << 13))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_THUMBR, ((mask & (1 << 9)) || (mask & (1 << 14))) ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_TRIGGER_HAPPY1, (mask & (1 << 15)) ? 1 : 0);

    // D-Pad
    bool dpad_up    = ((mask & (1 << 11)) || (mask & (1 << 16)));
    bool dpad_down  = ((mask & (1 << 12)) || (mask & (1 << 17)));
    bool dpad_left  = ((mask & (1 << 13)) || (mask & (1 << 18)));
    bool dpad_right = ((mask & (1 << 14)) || (mask & (1 << 19)));

    emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_UP,    dpad_up ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_DOWN,  dpad_down ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_LEFT,  dpad_left ? 1 : 0);
    emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_RIGHT, dpad_right ? 1 : 0);

    int hat_x = dpad_right ? 1 : (dpad_left ? -1 : 0);
    int hat_y = dpad_down ? 1 : (dpad_up ? -1 : 0);
    emit_event(g_uinput_fd, EV_ABS, ABS_HAT0X, hat_x);
    emit_event(g_uinput_fd, EV_ABS, ABS_HAT0Y, hat_y);

    // Analog sticks
    emit_event(g_uinput_fd, EV_ABS, ABS_X, lx);
    emit_event(g_uinput_fd, EV_ABS, ABS_Y, ly);
    emit_event(g_uinput_fd, EV_ABS, ABS_Z, rx);
    emit_event(g_uinput_fd, EV_ABS, ABS_RZ, ry);
    emit_event(g_uinput_fd, EV_ABS, ABS_RX, rx);
    emit_event(g_uinput_fd, EV_ABS, ABS_RY, ry);

    // Triggers
    emit_event(g_uinput_fd, EV_ABS, ABS_BRAKE, lt);
    emit_event(g_uinput_fd, EV_ABS, ABS_GAS, rt);

    emit_event(g_uinput_fd, EV_SYN, SYN_REPORT, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeSendState(
    JNIEnv* env, jobject thiz,
    jint mask, jint lx, jint ly, jint rx, jint ry) {
    Java_com_example_btgamepad_service_GamepadUserService_nativeSendFullReport(env, thiz, mask, lx, ly, rx, ry, 0, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeRelease(
    JNIEnv* /* env */, jobject /* thiz */) {
    if (g_uinput_fd >= 0) {
        ioctl(g_uinput_fd, UI_DEV_DESTROY);
        close(g_uinput_fd);
        g_uinput_fd = -1;
    }
}

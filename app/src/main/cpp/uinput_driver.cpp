#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <poll.h>
#include <cstring>
#include <string>
#include <vector>
#include <linux/uinput.h>
#include <android/log.h>

#define LOG_TAG "UInputGamepad"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

// Axes follow the Xbox 360 (045e:028e) key layout Android ships:
// left stick X/Y, right stick RX/RY, LT = Z, RT = RZ, D-pad = HAT0
static int g_uinput_fd = -1;

// Report byte 13/14 bit -> evdev key, matching XboxButtons in GamepadReport.kt
struct ButtonBit {
    int byte;
    int bit;
    int code;
};

static const ButtonBit kButtons[] = {
    {13, 0, BTN_A},
    {13, 1, BTN_B},
    {13, 3, BTN_X},
    {13, 4, BTN_Y},
    {13, 6, BTN_TL},
    {13, 7, BTN_TR},
    {14, 2, BTN_SELECT},
    {14, 3, BTN_START},
    {14, 4, BTN_MODE},
    {14, 5, BTN_THUMBL},
    {14, 6, BTN_THUMBR},
};

// Hat values 1..8 clockwise from north
static const int kHatX[] = {0, 0, 1, 1, 1, 0, -1, -1, -1};
static const int kHatY[] = {0, -1, -1, 0, 1, 1, 1, 0, -1};

static void emit_event(int fd, uint16_t type, uint16_t code, int32_t val) {
    struct input_event ie;
    std::memset(&ie, 0, sizeof(ie));
    ie.type = type;
    ie.code = code;
    ie.value = val;
    write(fd, &ie, sizeof(ie));
}

static int read_u16(const jbyte* r, int offset) {
    return (r[offset] & 0xFF) | ((r[offset + 1] & 0xFF) << 8);
}

static void release_device() {
    if (g_uinput_fd < 0) {
        return;
    }
    ioctl(g_uinput_fd, UI_DEV_DESTROY);
    close(g_uinput_fd);
    g_uinput_fd = -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeInit(
    JNIEnv* env, jobject /* thiz */, jstring name, jint vid, jint pid) {

    release_device();

    g_uinput_fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (g_uinput_fd < 0) {
        LOGE("Failed to open /dev/uinput. Verify shell group permissions.");
        return JNI_FALSE;
    }

    ioctl(g_uinput_fd, UI_SET_EVBIT, EV_KEY);
    ioctl(g_uinput_fd, UI_SET_EVBIT, EV_ABS);
    ioctl(g_uinput_fd, UI_SET_EVBIT, EV_SYN);
    for (const ButtonBit& b : kButtons) {
        ioctl(g_uinput_fd, UI_SET_KEYBIT, b.code);
    }

    struct uinput_user_dev uidev;
    std::memset(&uidev, 0, sizeof(uidev));

    const char* native_name = env->GetStringUTFChars(name, nullptr);
    std::strncpy(uidev.name, native_name, UINPUT_MAX_NAME_SIZE - 1);
    env->ReleaseStringUTFChars(name, native_name);

    uidev.id.bustype = BUS_USB;
    uidev.id.vendor = static_cast<uint16_t>(vid);
    uidev.id.product = static_cast<uint16_t>(pid);
    uidev.id.version = 1;

    const int stick_axes[] = {ABS_X, ABS_Y, ABS_RX, ABS_RY};
    for (int axis : stick_axes) {
        ioctl(g_uinput_fd, UI_SET_ABSBIT, axis);
        uidev.absmin[axis] = -32768;
        uidev.absmax[axis] = 32767;
        uidev.absfuzz[axis] = 16;
        uidev.absflat[axis] = 128;
    }
    const int trigger_axes[] = {ABS_Z, ABS_RZ};
    for (int axis : trigger_axes) {
        ioctl(g_uinput_fd, UI_SET_ABSBIT, axis);
        uidev.absmax[axis] = 1023;
    }
    const int hat_axes[] = {ABS_HAT0X, ABS_HAT0Y};
    for (int axis : hat_axes) {
        ioctl(g_uinput_fd, UI_SET_ABSBIT, axis);
        uidev.absmin[axis] = -1;
        uidev.absmax[axis] = 1;
    }

    if (write(g_uinput_fd, &uidev, sizeof(uidev)) < 0 || ioctl(g_uinput_fd, UI_DEV_CREATE) < 0) {
        LOGE("Failed to create uinput device");
        close(g_uinput_fd);
        g_uinput_fd = -1;
        return JNI_FALSE;
    }

    LOGI("uinput virtual gamepad initialized successfully");
    return JNI_TRUE;
}

// Takes the same 16-byte Xbox BLE HID input report the Bluetooth mode sends
extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeSendReport(
    JNIEnv* env, jobject /* thiz */, jbyteArray report) {

    if (g_uinput_fd < 0 || env->GetArrayLength(report) < 16) {
        return;
    }
    jbyte r[16];
    env->GetByteArrayRegion(report, 0, 16, r);

    emit_event(g_uinput_fd, EV_ABS, ABS_X, read_u16(r, 0) - 32768);
    emit_event(g_uinput_fd, EV_ABS, ABS_Y, read_u16(r, 2) - 32768);
    emit_event(g_uinput_fd, EV_ABS, ABS_RX, read_u16(r, 4) - 32768);
    emit_event(g_uinput_fd, EV_ABS, ABS_RY, read_u16(r, 6) - 32768);
    emit_event(g_uinput_fd, EV_ABS, ABS_Z, read_u16(r, 8) & 0x3FF);
    emit_event(g_uinput_fd, EV_ABS, ABS_RZ, read_u16(r, 10) & 0x3FF);

    int hat = r[12] & 0x0F;
    if (hat > 8) {
        hat = 0;
    }
    emit_event(g_uinput_fd, EV_ABS, ABS_HAT0X, kHatX[hat]);
    emit_event(g_uinput_fd, EV_ABS, ABS_HAT0Y, kHatY[hat]);

    for (const ButtonBit& b : kButtons) {
        emit_event(g_uinput_fd, EV_KEY, b.code, (r[b.byte] >> b.bit) & 1);
    }
    emit_event(g_uinput_fd, EV_SYN, SYN_REPORT, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeRelease(
    JNIEnv* /* env */, jobject /* thiz */) {
    release_device();
}

// Physical keys (volume...) read straight from their input devices while the overlay runs.
// A grabbed device stops reaching Android, so a bound volume key no longer changes the volume.
static std::vector<int> g_key_fds;
static int g_wake_pipe[2] = {-1, -1};

static bool device_has_key(int fd, int code) {
    unsigned long bits[KEY_MAX / (8 * sizeof(unsigned long)) + 1];
    std::memset(bits, 0, sizeof(bits));
    if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(bits)), bits) < 0) {
        return false;
    }
    const size_t per_word = 8 * sizeof(unsigned long);
    return (bits[code / per_word] >> (code % per_word)) & 1UL;
}

static void close_key_devices() {
    for (int fd : g_key_fds) {
        ioctl(fd, EVIOCGRAB, 0);
        close(fd);
    }
    g_key_fds.clear();
    for (int& end : g_wake_pipe) {
        if (end >= 0) {
            close(end);
            end = -1;
        }
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeGrabKeys(
    JNIEnv* env, jobject /* thiz */, jintArray codes) {

    close_key_devices();
    jsize count = env->GetArrayLength(codes);
    std::vector<jint> wanted(count);
    env->GetIntArrayRegion(codes, 0, count, wanted.data());

    DIR* dir = opendir("/dev/input");
    if (dir == nullptr) {
        LOGE("Cannot list /dev/input");
        return 0;
    }
    while (dirent* entry = readdir(dir)) {
        if (std::strncmp(entry->d_name, "event", 5) != 0) {
            continue;
        }
        std::string path = std::string("/dev/input/") + entry->d_name;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK);
        if (fd < 0) {
            continue;
        }
        bool wanted_here = false;
        for (jint code : wanted) {
            wanted_here = wanted_here || device_has_key(fd, code);
        }
        // Never take the power key away from the system
        if (!wanted_here || device_has_key(fd, KEY_POWER)) {
            close(fd);
            continue;
        }
        if (ioctl(fd, EVIOCGRAB, 1) < 0) {
            LOGE("EVIOCGRAB failed for %s", path.c_str());
        }
        g_key_fds.push_back(fd);
        LOGI("Grabbed key device %s", path.c_str());
    }
    closedir(dir);
    if (pipe(g_wake_pipe) < 0) {
        LOGE("pipe failed");
    }
    return static_cast<jint>(g_key_fds.size());
}

// Blocks until a key goes down or up: returns (code << 1) | down, or -1 once released
extern "C" JNIEXPORT jint JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeReadKey(
    JNIEnv* /* env */, jobject /* thiz */) {

    std::vector<pollfd> fds;
    fds.push_back({g_wake_pipe[0], POLLIN, 0});
    for (int fd : g_key_fds) {
        fds.push_back({fd, POLLIN, 0});
    }
    while (true) {
        if (poll(fds.data(), fds.size(), -1) < 0) {
            return -1;
        }
        if (fds[0].revents != 0) {
            return -1;
        }
        for (size_t i = 1; i < fds.size(); i++) {
            if ((fds[i].revents & POLLIN) == 0) {
                continue;
            }
            input_event ev;
            while (read(fds[i].fd, &ev, sizeof(ev)) == sizeof(ev)) {
                // value 2 is auto-repeat while held
                if (ev.type == EV_KEY && ev.value != 2) {
                    return (ev.code << 1) | (ev.value ? 1 : 0);
                }
            }
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeWakeKeyReader(
    JNIEnv* /* env */, jobject /* thiz */) {
    if (g_wake_pipe[1] >= 0) {
        write(g_wake_pipe[1], "x", 1);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_btgamepad_service_GamepadUserService_nativeCloseKeys(
    JNIEnv* /* env */, jobject /* thiz */) {
    close_key_devices();
}

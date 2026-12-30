#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <mutex>
#include <string>
#include <sys/epoll.h>
#include <sys/ioctl.h>
#include <thread>
#include <time.h>
#include <unistd.h>
#include <vector>

#define LOG_TAG "SakibNativeInput"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr jint PROBE_VOLUME_READABLE  = 1 << 0;
constexpr jint PROBE_VOLUME_GRABBABLE = 1 << 1;
constexpr jint PROBE_UINPUT_WRITABLE  = 1 << 2;
constexpr jint PROBE_TOUCH_GRABBABLE  = 1 << 3;

constexpr int ANDROID_KEYCODE_VOLUME_UP   = 24;
constexpr int ANDROID_KEYCODE_VOLUME_DOWN = 25;
constexpr int64_t EMERGENCY_CHORD_NS      = 2500LL * 1000000LL; // 2.5 seconds

static bool testBit(const unsigned long* bits, int bit) {
    constexpr int bitsPerLong = static_cast<int>(sizeof(unsigned long) * 8);
    return (bits[bit / bitsPerLong] & (1UL << (bit % bitsPerLong))) != 0;
}

static int64_t monotonicNowNs() {
    struct timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}

static void emitUinputEvent(int ufd, uint16_t type, uint16_t code, int32_t value) {
    if (ufd < 0) return;
    struct input_event ev {};
    ev.type = type;
    ev.code = code;
    ev.value = value;
    ssize_t ignored = write(ufd, &ev, sizeof(ev));
    (void)ignored;
}

/**
 * Discovers ALL non-touchscreen /dev/input/event* nodes advertising KEY_VOLUMEUP
 * OR KEY_VOLUMEDOWN (handles Vivo/MediaTek/Qualcomm split PMIC+GPIO button nodes).
 */
static std::vector<std::string> findVolumeKeyDevicePaths() {
    std::vector<std::string> results;
    DIR* dir = opendir("/dev/input");
    if (!dir) return results;

    struct dirent* entry = nullptr;
    while ((entry = readdir(dir)) != nullptr) {
        if (std::strncmp(entry->d_name, "event", 5) != 0) continue;
        std::string path = std::string("/dev/input/") + entry->d_name;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;

        char devName[128] = {};
        ioctl(fd, EVIOCGNAME(sizeof(devName)), devName);
        if (std::strstr(devName, "sakib-") != nullptr) {
            close(fd);
            continue;
        }

        unsigned long evBits[(EV_MAX + 63) / 64] = {};
        unsigned long keyBits[(KEY_MAX + 63) / 64] = {};
        unsigned long absBits[(ABS_MAX + 63) / 64] = {};

        bool hasEvKey = (ioctl(fd, EVIOCGBIT(0, sizeof(evBits)), evBits) >= 0) &&
                        testBit(evBits, EV_KEY);
        bool hasVolKey = hasEvKey &&
                         (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keyBits)), keyBits) >= 0) &&
                         (testBit(keyBits, KEY_VOLUMEUP) || testBit(keyBits, KEY_VOLUMEDOWN));

        bool isTouch = false;
        if (testBit(evBits, EV_ABS) &&
            ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absBits)), absBits) >= 0) {
            isTouch = testBit(absBits, ABS_MT_POSITION_X) && testBit(absBits, ABS_MT_POSITION_Y);
        }

        close(fd);
        if (hasVolKey && !isTouch) {
            LOGI("Matched volume node %s (%s)", path.c_str(), devName);
            results.push_back(path);
        }
    }
    closedir(dir);
    return results;
}

static std::string findTouchscreenDevicePath() {
    DIR* dir = opendir("/dev/input");
    if (!dir) return {};

    std::string found;
    struct dirent* entry = nullptr;
    while ((entry = readdir(dir)) != nullptr) {
        if (std::strncmp(entry->d_name, "event", 5) != 0) continue;
        std::string path = std::string("/dev/input/") + entry->d_name;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;

        char devName[128] = {};
        ioctl(fd, EVIOCGNAME(sizeof(devName)), devName);
        if (std::strstr(devName, "sakib-") != nullptr) {
            close(fd);
            continue;
        }

        unsigned long evBits[(EV_MAX + 63) / 64] = {};
        unsigned long absBits[(ABS_MAX + 63) / 64] = {};
        unsigned long propBits[(INPUT_PROP_MAX + 63) / 64] = {};

        bool isTouch = (ioctl(fd, EVIOCGBIT(0, sizeof(evBits)), evBits) >= 0) &&
                       testBit(evBits, EV_ABS) &&
                       (ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absBits)), absBits) >= 0) &&
                       testBit(absBits, ABS_MT_POSITION_X) &&
                       testBit(absBits, ABS_MT_POSITION_Y);

        bool isDirect = (ioctl(fd, EVIOCGPROP(sizeof(propBits)), propBits) >= 0) &&
                        testBit(propBits, INPUT_PROP_DIRECT);

        close(fd);
        if (isTouch && isDirect) {
            found = path;
            break;
        }
    }
    closedir(dir);
    return found;
}

// ============================================================================
// PART 1: VOLUME KEY EXCLUSIVE GRABBER + MINIMAL /dev/uinput PASS-THROUGH
// ============================================================================

static int createMinimalPassThroughUinput() {
    int ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (ufd < 0) {
        LOGW("Cannot open /dev/uinput: %s", strerror(errno));
        return -1;
    }

    ioctl(ufd, UI_SET_EVBIT, EV_KEY);
    ioctl(ufd, UI_SET_EVBIT, EV_SYN);
    ioctl(ufd, UI_SET_KEYBIT, KEY_POWER);
    ioctl(ufd, UI_SET_KEYBIT, KEY_VOLUMEUP);
    ioctl(ufd, UI_SET_KEYBIT, KEY_VOLUMEDOWN);

    struct uinput_setup usetup {};
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor  = 0x18D1;
    usetup.id.product = 0x5A4B;
    usetup.id.version = 1;
    std::strncpy(usetup.name, "sakib-vol-passthrough", UINPUT_MAX_NAME_SIZE - 1);

    if (ioctl(ufd, UI_DEV_SETUP, &usetup) < 0 || ioctl(ufd, UI_DEV_CREATE) < 0) {
        LOGW("UI_DEV_SETUP/CREATE failed: %s", strerror(errno));
        close(ufd);
        return -1;
    }
    return ufd;
}

std::mutex gVolMutex;
std::atomic<bool> gVolRunning{false};
std::atomic<bool> gSuppressVolUp{true};
std::atomic<bool> gSuppressVolDown{true};
std::thread gVolWorkerThread;
JavaVM* gJvm = nullptr;
jobject gCallbackGlobalRef = nullptr;
jmethodID gOnVolumeKeyMethod = nullptr;
jmethodID gOnEmergencyUngrabMethod = nullptr;

// Forward declaration for emergency ungrab release
static void stopTouchReaderInternal();

static void stopVolWorkerLocked() {
    gVolRunning.store(false);
    if (gVolWorkerThread.joinable()) {
        gVolWorkerThread.join();
    }
    if (gCallbackGlobalRef && gJvm) {
        JNIEnv* env = nullptr;
        bool attached = false;
        if (gJvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
            if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                attached = true;
            }
        }
        if (env) {
            env->DeleteGlobalRef(gCallbackGlobalRef);
            gCallbackGlobalRef = nullptr;
        }
        if (attached) {
            gJvm->DetachCurrentThread();
        }
    }
}

static void volumeGrabLoop(std::vector<std::string> devPaths) {
    int epfd = epoll_create1(0);
    if (epfd < 0) {
        gVolRunning.store(false);
        return;
    }

    std::vector<int> grabbedFds;
    for (const auto& path : devPaths) {
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;
        if (ioctl(fd, EVIOCGRAB, 1) < 0) {
            LOGW("EVIOCGRAB failed on %s: %s", path.c_str(), strerror(errno));
            close(fd);
            continue;
        }
        struct epoll_event ev {};
        ev.events = EPOLLIN;
        ev.data.fd = fd;
        if (epoll_ctl(epfd, EPOLL_CTL_ADD, fd, &ev) == 0) {
            grabbedFds.push_back(fd);
            LOGI("Native EVIOCGRAB active on %s", path.c_str());
        } else {
            ioctl(fd, EVIOCGRAB, 0);
            close(fd);
        }
    }

    if (grabbedFds.empty()) {
        close(epfd);
        gVolRunning.store(false);
        return;
    }

    int ufd = createMinimalPassThroughUinput();

    JNIEnv* env = nullptr;
    bool attached = false;
    if (gJvm && gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
        attached = true;
    }

    bool volUpHeld = false;
    bool volDownHeld = false;
    int64_t dualHoldStartNs = 0;

    struct epoll_event events[8];
    while (gVolRunning.load()) {
        int nfds = epoll_wait(epfd, events, 8, 50);

        // Emergency 2.5s dual-volume ungrab chord releases BOTH volume & touch grabs
        if (volUpHeld && volDownHeld && dualHoldStartNs > 0) {
            if (monotonicNowNs() - dualHoldStartNs >= EMERGENCY_CHORD_NS) {
                LOGW("Emergency 2.5s dual-volume ungrab chord triggered!");
                stopTouchReaderInternal();
                if (env && gCallbackGlobalRef && gOnEmergencyUngrabMethod) {
                    env->CallVoidMethod(gCallbackGlobalRef, gOnEmergencyUngrabMethod);
                }
                break;
            }
        }

        if (nfds <= 0) continue;

        for (int i = 0; i < nfds; ++i) {
            int fd = events[i].data.fd;
            struct input_event ie {};
            while (read(fd, &ie, sizeof(ie)) == static_cast<ssize_t>(sizeof(ie))) {
                if (ie.type != EV_KEY) continue;
                if (ie.value == 2) continue;

                const bool isDown = (ie.value == 1);

                if (ie.code == KEY_VOLUMEUP) {
                    volUpHeld = isDown;
                    if (volUpHeld && volDownHeld) {
                        if (dualHoldStartNs == 0) dualHoldStartNs = monotonicNowNs();
                    } else {
                        dualHoldStartNs = 0;
                    }
                    if (gSuppressVolUp.load()) {
                        if (env && gCallbackGlobalRef && gOnVolumeKeyMethod) {
                            env->CallVoidMethod(
                                gCallbackGlobalRef,
                                gOnVolumeKeyMethod,
                                ANDROID_KEYCODE_VOLUME_UP,
                                isDown ? JNI_TRUE : JNI_FALSE
                            );
                        }
                    } else {
                        emitUinputEvent(ufd, EV_KEY, KEY_VOLUMEUP, ie.value);
                        emitUinputEvent(ufd, EV_SYN, SYN_REPORT, 0);
                    }
                } else if (ie.code == KEY_VOLUMEDOWN) {
                    volDownHeld = isDown;
                    if (volUpHeld && volDownHeld) {
                        if (dualHoldStartNs == 0) dualHoldStartNs = monotonicNowNs();
                    } else {
                        dualHoldStartNs = 0;
                    }
                    if (gSuppressVolDown.load()) {
                        if (env && gCallbackGlobalRef && gOnVolumeKeyMethod) {
                            env->CallVoidMethod(
                                gCallbackGlobalRef,
                                gOnVolumeKeyMethod,
                                ANDROID_KEYCODE_VOLUME_DOWN,
                                isDown ? JNI_TRUE : JNI_FALSE
                            );
                        }
                    } else {
                        emitUinputEvent(ufd, EV_KEY, KEY_VOLUMEDOWN, ie.value);
                        emitUinputEvent(ufd, EV_SYN, SYN_REPORT, 0);
                    }
                } else {
                    emitUinputEvent(ufd, EV_KEY, ie.code, ie.value);
                    emitUinputEvent(ufd, EV_SYN, SYN_REPORT, 0);
                }
            }
        }
    }

    for (int fd : grabbedFds) {
        ioctl(fd, EVIOCGRAB, 0);
        close(fd);
    }
    close(epfd);
    if (ufd >= 0) {
        ioctl(ufd, UI_DEV_DESTROY);
        close(ufd);
    }

    if (attached && gJvm) {
        gJvm->DetachCurrentThread();
    }
    gVolRunning.store(false);
    LOGI("Native EVIOCGRAB released cleanly on %zu volume node(s)", grabbedFds.size());
}

// ============================================================================
// PART 2: SAFE PHYSICAL TOUCH READER -> InputManagerGlobal COMPOSITOR
// ============================================================================
// Zero /dev/uinput touchscreen! Physical fingers (slots 0..9) are read from
// evdev and streamed in-process over JNI into ShizukuInputUserService, where
// they merge with synthetic sniper taps (slots 10..19) into ONE single
// MotionEvent stream (deviceId=0) via InputManagerGlobal.injectInputEvent().
// Because both physical thumbs and synthetic taps share ONE deviceId,
// Android 14-16 InputDispatcher NEVER sends ACTION_CANCEL to real fingers!

struct PhysSlotState {
    bool active = false;
    int32_t trackingId = -1;
    int32_t rawX = 0;
    int32_t rawY = 0;
};

std::mutex gTouchLifecycleMutex;
std::atomic<bool> gTouchRunning{false};
std::atomic<bool> gTouchReady{false};
std::thread gTouchWorkerThread;
jobject gTouchCallbackGlobalRef = nullptr;
jmethodID gOnTouchFrameMethod = nullptr;

static void releaseTouchCallbackLocked() {
    if (gTouchCallbackGlobalRef && gJvm) {
        JNIEnv* env = nullptr;
        bool attached = false;
        if (gJvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
            if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                attached = true;
            }
        }
        if (env) {
            env->DeleteGlobalRef(gTouchCallbackGlobalRef);
            gTouchCallbackGlobalRef = nullptr;
        }
        if (attached) {
            gJvm->DetachCurrentThread();
        }
    }
}

static void touchReaderLoop(std::string touchPath) {
    int tfd = open(touchPath.c_str(), O_RDONLY | O_NONBLOCK);
    if (tfd < 0) {
        LOGE("Touch reader failed to open %s: %s", touchPath.c_str(), strerror(errno));
        gTouchRunning.store(false);
        return;
    }

    struct input_absinfo absX {}, absY {}, absSlot {};
    if (ioctl(tfd, EVIOCGABS(ABS_MT_POSITION_X), &absX) < 0 ||
        ioctl(tfd, EVIOCGABS(ABS_MT_POSITION_Y), &absY) < 0 ||
        absX.maximum <= absX.minimum || absY.maximum <= absY.minimum) {
        LOGE("Touch reader failed to read ABS bounds on %s", touchPath.c_str());
        close(tfd);
        gTouchRunning.store(false);
        return;
    }

    int currentSlot = 0;
    if (ioctl(tfd, EVIOCGABS(ABS_MT_SLOT), &absSlot) == 0) {
        currentSlot = std::clamp(static_cast<int>(absSlot.value), 0, 9);
    }

    const float spanX = static_cast<float>(absX.maximum - absX.minimum);
    const float spanY = static_cast<float>(absY.maximum - absY.minimum);
    const jboolean portraitPanel = (spanY > spanX) ? JNI_TRUE : JNI_FALSE;

    JNIEnv* env = nullptr;
    bool attached = false;
    if (gJvm && gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
        attached = true;
    }
    if (!env || !gTouchCallbackGlobalRef || !gOnTouchFrameMethod) {
        close(tfd);
        if (attached && gJvm) gJvm->DetachCurrentThread();
        gTouchRunning.store(false);
        return;
    }

    // Grab physical touchscreen ONLY after bounds & JNI env are verified
    if (ioctl(tfd, EVIOCGRAB, 1) < 0) {
        LOGE("Touch reader EVIOCGRAB failed on %s: %s", touchPath.c_str(), strerror(errno));
        close(tfd);
        if (attached && gJvm) gJvm->DetachCurrentThread();
        gTouchRunning.store(false);
        return;
    }

    int epfd = epoll_create1(0);
    if (epfd < 0) {
        ioctl(tfd, EVIOCGRAB, 0);
        close(tfd);
        if (attached && gJvm) gJvm->DetachCurrentThread();
        gTouchRunning.store(false);
        return;
    }
    struct epoll_event ev {};
    ev.events = EPOLLIN;
    ev.data.fd = tfd;
    epoll_ctl(epfd, EPOLL_CTL_ADD, tfd, &ev);

    // Pre-allocate reusable JNI arrays (zero per-frame heap allocation)
    jintArray jIds = env->NewIntArray(10);
    jfloatArray jNormXs = env->NewFloatArray(10);
    jfloatArray jNormYs = env->NewFloatArray(10);

    PhysSlotState slots[10];
    jint idsBuf[10];
    jfloat xBuf[10];
    jfloat yBuf[10];

    gTouchReady.store(true);
    LOGI("Safe evdev->InputManagerGlobal Touch Reader ACTIVE on %s (X:[%d..%d] Y:[%d..%d] portrait=%d)",
         touchPath.c_str(), absX.minimum, absX.maximum, absY.minimum, absY.maximum, portraitPanel == JNI_TRUE ? 1 : 0);

    bool dirty = false;
    struct epoll_event events[4];
    while (gTouchRunning.load()) {
        int nfds = epoll_wait(epfd, events, 4, 25);
        if (nfds <= 0) continue;

        struct input_event ie {};
        while (read(tfd, &ie, sizeof(ie)) == static_cast<ssize_t>(sizeof(ie))) {
            if (ie.type == EV_ABS) {
                switch (ie.code) {
                    case ABS_MT_SLOT:
                        currentSlot = std::clamp(static_cast<int>(ie.value), 0, 9);
                        break;
                    case ABS_MT_TRACKING_ID:
                        if (ie.value >= 0) {
                            slots[currentSlot].active = true;
                            slots[currentSlot].trackingId = ie.value;
                        } else {
                            slots[currentSlot].active = false;
                            slots[currentSlot].trackingId = -1;
                        }
                        dirty = true;
                        break;
                    case ABS_MT_POSITION_X:
                        slots[currentSlot].rawX = ie.value;
                        dirty = true;
                        break;
                    case ABS_MT_POSITION_Y:
                        slots[currentSlot].rawY = ie.value;
                        dirty = true;
                        break;
                    default:
                        break;
                }
            } else if (ie.type == EV_KEY && ie.code == BTN_TOUCH && ie.value == 0) {
                // Driver explicitly signaled all touches released
                for (int i = 0; i < 10; ++i) {
                    slots[i].active = false;
                    slots[i].trackingId = -1;
                }
                dirty = true;
            } else if (ie.type == EV_SYN) {
                if (ie.code == SYN_DROPPED) {
                    for (int i = 0; i < 10; ++i) {
                        slots[i].active = false;
                        slots[i].trackingId = -1;
                    }
                    env->CallVoidMethod(gTouchCallbackGlobalRef, gOnTouchFrameMethod,
                                        0, jIds, jNormXs, jNormYs, portraitPanel);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                    dirty = false;
                } else if (ie.code == SYN_REPORT && dirty) {
                    int count = 0;
                    for (int i = 0; i < 10; ++i) {
                        if (slots[i].active) {
                            idsBuf[count] = i;
                            xBuf[count] = std::clamp(
                                static_cast<float>(slots[i].rawX - absX.minimum) / spanX,
                                0.0f, 1.0f
                            );
                            yBuf[count] = std::clamp(
                                static_cast<float>(slots[i].rawY - absY.minimum) / spanY,
                                0.0f, 1.0f
                            );
                            ++count;
                        }
                    }
                    if (count > 0) {
                        env->SetIntArrayRegion(jIds, 0, count, idsBuf);
                        env->SetFloatArrayRegion(jNormXs, 0, count, xBuf);
                        env->SetFloatArrayRegion(jNormYs, 0, count, yBuf);
                    }
                    env->CallVoidMethod(gTouchCallbackGlobalRef, gOnTouchFrameMethod,
                                        count, jIds, jNormXs, jNormYs, portraitPanel);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                    dirty = false;
                }
            }
        }
    }

    // Release EVIOCGRAB FIRST so hardware touchscreen returns to OS instantaneously!
    ioctl(tfd, EVIOCGRAB, 0);
    close(epfd);
    close(tfd);

    // Emit final empty frame to cleanly lift any lingering physical pointers in Kotlin
    if (gTouchCallbackGlobalRef && gOnTouchFrameMethod) {
        env->CallVoidMethod(gTouchCallbackGlobalRef, gOnTouchFrameMethod,
                            0, jIds, jNormXs, jNormYs, portraitPanel);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    env->DeleteLocalRef(jIds);
    env->DeleteLocalRef(jNormXs);
    env->DeleteLocalRef(jNormYs);

    if (attached && gJvm) {
        gJvm->DetachCurrentThread();
    }
    gTouchReady.store(false);
    gTouchRunning.store(false);
    LOGI("Safe Touch Reader stopped and EVIOCGRAB released on %s", touchPath.c_str());
}

static void stopTouchReaderInternal() {
    std::lock_guard<std::mutex> lock(gTouchLifecycleMutex);
    gTouchRunning.store(false);
    gTouchReady.store(false);
    if (gTouchWorkerThread.joinable()) {
        // Avoid self-join deadlock if triggered from inside the JNI callback thread
        if (gTouchWorkerThread.get_id() == std::this_thread::get_id()) {
            gTouchWorkerThread.detach();
            return;
        }
        gTouchWorkerThread.join();
    }
    releaseTouchCallbackLocked();
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    gJvm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeProbeCapabilities(
    JNIEnv*,
    jobject
) {
    jint mask = 0;

    auto volPaths = findVolumeKeyDevicePaths();
    if (!volPaths.empty()) {
        mask |= PROBE_VOLUME_READABLE;
        for (const auto& volPath : volPaths) {
            int fd = open(volPath.c_str(), O_RDONLY | O_NONBLOCK);
            if (fd >= 0) {
                if (ioctl(fd, EVIOCGRAB, 1) == 0) {
                    ioctl(fd, EVIOCGRAB, 0);
                    mask |= PROBE_VOLUME_GRABBABLE;
                }
                close(fd);
            }
        }
    }

    int ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (ufd >= 0) {
        mask |= PROBE_UINPUT_WRITABLE;
        close(ufd);
    }

    std::string touchPath = findTouchscreenDevicePath();
    if (!touchPath.empty()) {
        int tfd = open(touchPath.c_str(), O_RDONLY | O_NONBLOCK);
        if (tfd >= 0) {
            if (ioctl(tfd, EVIOCGRAB, 1) == 0) {
                ioctl(tfd, EVIOCGRAB, 0);
                mask |= PROBE_TOUCH_GRABBABLE;
            }
            close(tfd);
        }
    }

    return mask;
}

JNIEXPORT jboolean JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeStartVolumeGrab(
    JNIEnv* env,
    jobject,
    jobject callbackObj,
    jboolean suppressVolUp,
    jboolean suppressVolDown
) {
    std::lock_guard<std::mutex> lock(gVolMutex);
    stopVolWorkerLocked();

    auto volPaths = findVolumeKeyDevicePaths();
    if (volPaths.empty()) return JNI_FALSE;

    bool anyGrabbable = false;
    for (const auto& p : volPaths) {
        int testFd = open(p.c_str(), O_RDONLY | O_NONBLOCK);
        if (testFd >= 0) {
            if (ioctl(testFd, EVIOCGRAB, 1) == 0) {
                ioctl(testFd, EVIOCGRAB, 0);
                anyGrabbable = true;
            }
            close(testFd);
        }
    }
    if (!anyGrabbable) return JNI_FALSE;

    jclass cls = env->GetObjectClass(callbackObj);
    gOnVolumeKeyMethod = env->GetMethodID(cls, "onNativeVolumeKey", "(IZ)V");
    gOnEmergencyUngrabMethod = env->GetMethodID(cls, "onNativeEmergencyUngrab", "()V");
    if (!gOnVolumeKeyMethod || !gOnEmergencyUngrabMethod) return JNI_FALSE;

    gCallbackGlobalRef = env->NewGlobalRef(callbackObj);
    gSuppressVolUp.store(suppressVolUp == JNI_TRUE);
    gSuppressVolDown.store(suppressVolDown == JNI_TRUE);
    gVolRunning.store(true);
    gVolWorkerThread = std::thread(volumeGrabLoop, std::move(volPaths));
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeUpdateVolumeSuppression(
    JNIEnv*,
    jobject,
    jboolean suppressVolUp,
    jboolean suppressVolDown
) {
    gSuppressVolUp.store(suppressVolUp == JNI_TRUE);
    gSuppressVolDown.store(suppressVolDown == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeStopVolumeGrab(
    JNIEnv*,
    jobject
) {
    std::lock_guard<std::mutex> lock(gVolMutex);
    stopVolWorkerLocked();
}

JNIEXPORT jboolean JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeStartTouchReader(
    JNIEnv* env,
    jobject,
    jobject callbackObj
) {
    std::lock_guard<std::mutex> lock(gTouchLifecycleMutex);
    if (gTouchRunning.load() && gTouchReady.load()) return JNI_TRUE;

    gTouchRunning.store(false);
    gTouchReady.store(false);
    if (gTouchWorkerThread.joinable()) gTouchWorkerThread.join();
    releaseTouchCallbackLocked();

    std::string touchPath = findTouchscreenDevicePath();
    if (touchPath.empty()) {
        LOGW("No grabbable touchscreen evdev node found");
        return JNI_FALSE;
    }

    jclass cls = env->GetObjectClass(callbackObj);
    gOnTouchFrameMethod = env->GetMethodID(cls, "onPhysicalTouchFrame", "(I[I[F[FZ)V");
    if (!gOnTouchFrameMethod) {
        LOGE("Missing onPhysicalTouchFrame callback method");
        return JNI_FALSE;
    }

    gTouchCallbackGlobalRef = env->NewGlobalRef(callbackObj);
    gTouchRunning.store(true);
    gTouchWorkerThread = std::thread(touchReaderLoop, touchPath);

    for (int i = 0; i < 25; ++i) {
        if (!gTouchRunning.load()) return JNI_FALSE;
        if (gTouchReady.load()) return JNI_TRUE;
        usleep(10000);
    }
    return (gTouchRunning.load() && gTouchReady.load()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeStopTouchReader(
    JNIEnv*,
    jobject
) {
    stopTouchReaderInternal();
}

JNIEXPORT jboolean JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeIsTouchReaderActive(
    JNIEnv*,
    jobject
) {
    return (gTouchRunning.load() && gTouchReady.load()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeSleepUntilMonotonicNs(
    JNIEnv*,
    jobject,
    jlong targetMonotonicNs
) {
    if (targetMonotonicNs <= 0) return;
    struct timespec ts {};
    ts.tv_sec = static_cast<time_t>(targetMonotonicNs / 1000000000LL);
    ts.tv_nsec = static_cast<long>(targetMonotonicNs % 1000000000LL);
    while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, nullptr) == EINTR) {
        // resume until exact monotonic deadline
    }
}

JNIEXPORT jlong JNICALL
Java_com_sakib_gamingbooster_vip_shizuku_NativeEvdevBridge_nativeMonotonicNowNs(
    JNIEnv*,
    jobject
) {
    return static_cast<jlong>(monotonicNowNs());
}

} // extern "C"

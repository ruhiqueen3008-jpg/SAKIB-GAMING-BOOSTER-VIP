<p align="center">
  <img src="docs/assets/banner.svg" alt="SAKIB GAMING BOOSTER VIP Banner" width="100%"/>
</p>

<p align="center">
  <a href="https://developer.android.com"><img src="https://img.shields.io/badge/Android-14%20%E2%80%93%2016%20(API%2034--36)-00E5FF?style=for-the-badge&logo=android&logoColor=0D0F14" alt="Android 14-16"/></a>
  <a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/Kotlin-2.1%20%2B%20Compose-7C4DFF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin"/></a>
  <a href="https://shizuku.rikka.app"><img src="https://img.shields.io/badge/Shizuku-UID%202000%20UserService-10B981?style=for-the-badge" alt="Shizuku"/></a>
  <a href="#16-kb-page-size-compliance"><img src="https://img.shields.io/badge/ELF%20Alignment-16%20KB%20Ready-38BDF8?style=for-the-badge" alt="16KB"/></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge" alt="MIT License"/></a>
</p>

<p align="center">
  <a href="#-key-features">Features</a> •
  <a href="#-system-architecture">Architecture</a> •
  <a href="#-3-layer-anti-spam-panic-guard">Anti-Spam Engine</a> •
  <a href="#-5-layer-anti-lockup-safety">Safety Failsafes</a> •
  <a href="#-oem-setup-guide">OEM Guide</a> •
  <a href="#-build-from-source">Build</a>
</p>

---

**SAKIB GAMING BOOSTER VIP** is a zero-bloat, personal-use Android 14–16 game overlay, hardware volume keymapper, macro engine, and real-time touch compositor powered by a two-process **Shizuku `UserService` (`UID 2000`)** and a 16 KB page-aligned native **C++17 `evdev`/`uinput`** library — with **zero `AccessibilityService`**, **zero `QUERY_ALL_PACKAGES`**, and **zero ads or paywalls**.

---

## ✨ Key Features

| Module | Capability |
| :--- | :--- |
| **🎯 Zero-Freeze 20-Pointer Sniper Aim** | Merges real fingers (`slots 0..9`) from `evdev` with synthetic keymap/macro taps (`slots 10..19`) into **one unified `InputManagerGlobal` `MotionEvent` stream (`deviceId = 0`)**. Eliminates Android 14–16 `InputDispatcher` `ACTION_CANCEL` aim/gyro freezes without using unstable virtual `/dev/uinput` touchscreens. |
| **🔇 Silent Volume Key Remapping** | Native multi-node `EVIOCGRAB` (`KEY_VOLUMEUP \|\| KEY_VOLUMEDOWN` for split PMIC/GPIO nodes on Vivo/MediaTek/Qualcomm) paired with a minimal `/dev/uinput` pass-through mirror so Volume Up/Down triggers fire with **zero system Volume HUD popup**. |
| **🛡️ 3-Layer Anti-Spam Panic Guard** | Built for fast shooters (e.g., Gloo Wall placement): absorbs 5–6 rapid panic taps in the same spot into **1 clean fire** (or configurable `1×`/`2×`/`3×`), while **Smart Gyro (`>= 14°`) + Aim-Thumb Swipe (`>= 75px`) Early Unlock** lets 360° side-by-side placements fire with `0 ms` wait. Supports **Direct Button Guard** (0 linked components) directly over any in-game button. |
| **🎛️ Curved Radial Overlay & Editor** | Zero-allocation custom `Canvas` radial menu (`RadialDrawerView`), magnetic alignment guides, pixel-level fine-nudge D-pad, `Press` / `Tap` / `Crazy Tap` / `Multi-Tap` / `Release Tap`, precision `Tap Duration (ms)` slider (`−`/`+`), and per-game auto-save/load + JSON export/import. |
| **⚡ Low-Jitter Macro System** | Dedicated `THREAD_PRIORITY_URGENT_AUDIO` executor, 24-byte `ParcelFileDescriptor.createSocketPair()` binary data plane, and native `clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME)` scheduling. |
| **🧼 Strict Zero-Bloat Privacy** | Requests **only** `SYSTEM_ALERT_WINDOW` and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (plus install-time `FOREGROUND_SERVICE_SPECIAL_USE`). No accounts, no analytics, no ads, no VIP paywalls, no `AccessibilityService`. |

---

## 🏗️ System Architecture

<p align="center">
  <img src="docs/assets/architecture.svg" alt="Two-Process Shizuku Architecture" width="100%"/>
</p>

### Why Android 14–16 Causes Aim Freezes (and How v4.2+ Solves It)
In Android 14–16, `InputDispatcher` / `InputState` rejects simultaneous touch streams from two different `deviceId`s targeting the same window by sending `ACTION_CANCEL` to the active physical touchscreen stream whenever `InputManagerGlobal.injectInputEvent()` injects with `deviceId = 0`.

Instead of creating an unassociated `/dev/uinput` virtual touchscreen (which can lock up OEM ROMs lacking `.idc` bindings), **SAKIB GAMING BOOSTER VIP** reads physical multi-touch frames (`slots 0..9`) from `evdev` in native C++, streams them in-process over JNI into `ShizukuInputUserService`, merges them with synthetic pointers (`slots 10..19`), and emits **one single `MotionEvent` stream** through `InputManagerGlobal.injectInputEvent(ev, 0)` with `InputEvent.setDisplayId(0)`.

```mermaid
sequenceDiagram
    participant Finger as Physical Thumbs (evdev 0..9)
    participant Vol as Volume Up (EVIOCGRAB)
    participant Native as libnative_input.so (C++17)
    participant Svc as ShizukuInputUserService (UID 2000)
    participant Game as Target Game (Display 0)

    Finger->>Native: ABS_MT_SLOT / X / Y / SYN_REPORT
    Native->>Svc: JNI onPhysicalTouchFrame(0..9)
    Vol->>Native: EV_KEY KEY_VOLUMEUP (suppressed, no HUD)
    Native->>Svc: MacroEngine → SocketPair (slots 10..19)
    Svc->>Svc: Merge 0..9 + 10..19 into ONE deviceId=0 MotionEvent
    Svc->>Game: InputManagerGlobal.injectInputEvent(ASYNC)
    Note over Game: Zero ACTION_CANCEL • Smooth 120Hz+ Aim & Gyro
```

---

## 🛡️ 3-Layer Anti-Spam Panic Guard

Designed specifically so rapid panic-mashing never wastes resources (like dropping 5–6 Gloo Walls on one spot), while intentional 360° placements remain instant:

1. **Layer 1 — Leading-Edge Eager Fire + Sliding Silence Window:** The 1st press fires at **`0 ms` added latency**. Once `Max Fires Per Burst` (`1×`, `2×`, or `3×`) is reached, every subsequent panic click inside the lockout window (`100–800 ms`, default `280 ms`) is silently dropped **and slides the timer forward**, absorbing 5–10 continuous panic clicks as a single burst.
2. **Layer 2 — Smart Turn / Swipe Early Unlock:** Passively monitors `Sensor.TYPE_GYROSCOPE` (`>= 14°` camera rotation) and non-guard physical finger travel (`>= 75 px` aim swipe). Rotating to a new angle unlocks the burst immediately for instant 360° / side-by-side placement.
3. **Layer 3 — Direct Button Guard + Busy-Guard:** Placing a `Touch` trigger with `Linked Components (0)` and `Anti-Spam ON` directly over an in-game button filters real physical taps inside `ShizukuInputUserService` with **no blocking overlay hitbox** and prevents duplicate clicks from cutting a running macro mid-sequence.

---

## 🔒 5-Layer Anti-Lockup Safety

| Layer | Protection Mechanism |
| :--- | :--- |
| **1. Zero `/dev/uinput` Touchscreen** | Uses only verified `InputManagerGlobal.injectInputEvent()` output (no unassociated virtual touchscreen). |
| **2. Instant 3-Failure Auto-Ungrab** | If `injectInputEvent()` fails 3 consecutive times, `EVIOCGRAB` releases in `< 5 ms` returning native hardware touch immediately. |
| **3. Screen-Off & Edit-Mode Auto-Release** | `ACTION_SCREEN_OFF` and opening Edit Mode immediately release touchscreen grab so lockscreen PIN/biometrics and node dragging are always 100% native. |
| **4. Live `DisplayManager` Rotation Sync** | Tracks `ROTATION_0`, `90`, `180`, and `270` in real time from `Display.DEFAULT_DISPLAY` for pixel-accurate mapping. |
| **5. Emergency Chord & `linkToDeath`** | Holding **Volume Up + Volume Down for 2.5 seconds** releases all grabs; `IBinder.linkToDeath()` guarantees cleanup on app crash or force-stop. |

---

## 📱 OEM Setup Guide

Android 14–16 OEMs enforce extra developer toggles before shell-level `INJECT_EVENTS` is permitted. See **[docs/OEM_SETUP_GUIDE.md](docs/OEM_SETUP_GUIDE.md)** for full step-by-step instructions for:
- **Vivo / iQOO (FuntouchOS / OriginOS)** *(Verified on Vivo V2357, Android 16 / API 36)*
- **Xiaomi / POCO / Redmi (HyperOS / MIUI)**
- **OPPO / OnePlus / Realme (ColorOS / OxygenOS)**
- **Samsung (One UI 6–7)**

---

## 🛠️ Build From Source

### Prerequisites
- **JDK 17**
- **Android SDK** (`compileSdk = 36`, `minSdk = 34`, Build-Tools `36.0.0`)
- **Android NDK r27c** + **CMake 3.22.1+** (for 16 KB ELF page-aligned `libnative_input.so`)

### Compile & Test
```bash
# Run unit tests (including AntiSpamPanicGuard, SocketProtocol, VolumeKeyEventParser)
gradle testDebugUnitTest

# Build Debug APK
gradle assembleDebug

# Build Signed Release APK (supply your own keystore via env vars)
export SAKIB_KEYSTORE_PATH=/path/to/release.keystore
export SAKIB_STORE_PASS="your_store_password"
export SAKIB_KEY_ALIAS="your_key_alias"
export SAKIB_KEY_PASS="your_key_password"
gradle assembleRelease
```

### 16 KB Page-Size Compliance
`app/src/main/cpp/CMakeLists.txt` links `libnative_input.so` with `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`. Verify any built APK with:
```bash
zipalign -c -P 16 -v 4 app/build/outputs/apk/release/app-release.apk
```

---

## 📂 Project Structure

```text
├── .github/
│   ├── workflows/android-ci.yml      # Automated NDK + Unit Tests + APK CI/CD
│   ├── ISSUE_TEMPLATE/               # Structured Bug & Feature YAML forms
│   └── PULL_REQUEST_TEMPLATE.md
├── app/src/main/
│   ├── aidl/.../shizuku/             # Binder AIDL control plane
│   ├── cpp/evdev_engine.cpp          # C++17 Volume EVIOCGRAB + Physical Touch Reader
│   └── java/com/sakib/gamingbooster/vip/
│       ├── engine/                   # MacroEngine, AntiSpamPanicGuard, KeymapModels
│       ├── overlay/                  # OverlayService, RadialDrawerView
│       ├── shizuku/                  # ShizukuInputUserService, ShizukuBridge, SocketProtocol
│       └── ui/                       # Jetpack Compose Landscape Launcher & Settings
├── docs/
│   ├── assets/                       # Hero banner & architecture SVGs
│   ├── OEM_SETUP_GUIDE.md
│   └── RELEASE_NOTES_v4.3.1.md
├── CHANGELOG.md
├── CONTRIBUTING.md
├── SECURITY.md
└── LICENSE
```

---

## 📄 License & Disclaimer

Released under the **[MIT License](LICENSE)**. Built strictly for personal device accessibility, ergonomics, and Android input-subsystem research. Users are solely responsible for complying with the terms of service of any third-party applications or games.

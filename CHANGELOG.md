# Changelog

All notable changes to **SAKIB GAMING BOOSTER VIP** are documented here.

## [4.3.1] - 2026-12-30
### Fixed
- **Direct Button Anti-Spam Guard:** 0-target `Touch` triggers placed directly over an in-game button (e.g., Gloo Wall) no longer create a blocking overlay hitbox; real physical touches are now filtered directly inside `ShizukuInputUserService.onPhysicalTouchFrame()`.
- Aim-swipe travel for Smart Turn/Swipe Unlock now ignores micro-movements inside guard zones so shaky panic taps never trigger false early unlocks.
- Suppressed false "Activate Shizuku" toasts when Anti-Spam intentionally blocks a duplicate click.

## [4.3.0] - 2026-12-30
### Added
- **3-Layer Zero-Latency Anti-Spam Panic Guard (`AntiSpamPanicGuard`):** Leading-Edge Eager Fire (`0 ms` on 1st click), Sliding Silence Lockout (`100–800 ms`), configurable `Max Fires Per Burst` (`1×`/`2×`/`3×`), Smart Gyro (`>= 14°`) + Swipe (`>= 75 px`) Early Unlock for 360° placements, and Busy-Guard.
- Unit test suite (`AntiSpamPanicGuardTest`).

## [4.2.0] - 2026-12-29
### Added
- **Zero-Freeze 20-Pointer Sniper Aim Engine:** Replaced virtual `/dev/uinput` touchscreen with a safe in-process `evdev` → `InputManagerGlobal` unified compositor (`slots 0..9` physical + `10..19` synthetic on single `deviceId = 0`), eliminating Android 14–16 `ACTION_CANCEL` aim freezes with zero screen lockup risk.
- Live `DisplayManager.DisplayListener` rotation sync (`ROTATION_0/90/180/270`).
- 5-Layer Anti-Lockup Failsafe (3-failure auto-ungrab, `ACTION_SCREEN_OFF` release, Edit-Mode pause, `Zero-Freeze Sniper Aim` toggle, 2.5s `Vol+`+`Vol-` chord & `linkToDeath`).

## [4.0.1] - 2026-12-29
### Fixed
- Multi-node `evdev` discovery (`KEY_VOLUMEUP || KEY_VOLUMEDOWN`) for split PMIC/GPIO nodes (Vivo/MediaTek/Qualcomm).
- Automatic volume key re-binding on Save, JSON Import, and Shizuku reconnect.
- Raw hex + symbolic `VolumeKeyEventParser` and resilient `getevent -lq` watchdog.

## [4.0.0] - 2026-12-28
### Added
- Full Android 14–16 Shizuku `UserService` (`UID 2000`) architecture, `HiddenApiBypass 6.1`, 16 KB ELF C++17 `evdev_engine.cpp`, `ParcelFileDescriptor.createSocketPair()` binary data plane, and Compose Obsidian/Cyan/Indigo UI.

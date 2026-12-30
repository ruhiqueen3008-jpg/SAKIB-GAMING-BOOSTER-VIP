# Security & Permission Transparency

## Strict Minimal Permissions
SAKIB GAMING BOOSTER VIP requests **zero** accessibility, storage, contacts, location, or network permissions:
- `SYSTEM_ALERT_WINDOW` — renders the floating radial overlay and keymap editor.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` — prevents OEMs from killing the overlay service mid-session.
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` — required by Android 14+ for persistent overlays.
- `moe.shizuku.manager.permission.API_V23` — binds the local `UID 2000` Shizuku `UserService` exclusively for input composition and hardware key reading.

## Reporting a Vulnerability
Please open a private security advisory on GitHub rather than posting exploit details in public issues.

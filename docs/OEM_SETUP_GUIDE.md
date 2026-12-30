# OEM Survival & Setup Guide (Android 14–16)

Some OEM ROMs restrict shell-level `INJECT_EVENTS` or kill background services until specific Developer Options are toggled:

## Vivo / iQOO (FuntouchOS / OriginOS)
1. Enable **Developer Options → USB Debugging** and **Wireless Debugging**.
2. Enable **USB Debugging (Security Settings)** if shown.
3. Start **Shizuku** via Wireless Debugging, then complete the 3-step Activation Assistant inside the app.
4. Set Battery Optimization for both **Shizuku** and **SAKIB GAMING BOOSTER VIP** to **Unrestricted**.

## Xiaomi / Redmi / POCO (HyperOS / MIUI)
1. Enable **Developer Options → USB Debugging** AND **USB Debugging (Security Settings)** *(mandatory for `INJECT_EVENTS`)*.
2. Enable **Autostart** and set Battery Saver to **No restrictions** for Shizuku and this app.

## OPPO / OnePlus / Realme (ColorOS / OxygenOS)
1. Enable **Developer Options → Disable Permission Monitoring** *(mandatory for Binder IPC & `INJECT_EVENTS`)*.
2. Lock Shizuku in Recents and disable background app freezing.

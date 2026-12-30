package com.sakib.gamingbooster.vip.shizuku;

oneway interface IVolumeKeyCallback {
    void onVolumeKeyEvent(int keyCode, boolean isDown);
    void onEmergencyUngrab();
}

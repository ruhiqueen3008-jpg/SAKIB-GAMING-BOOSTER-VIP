package com.sakib.gamingbooster.vip.shizuku;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import com.sakib.gamingbooster.vip.shizuku.IVolumeKeyCallback;
import com.sakib.gamingbooster.vip.shizuku.IForegroundAppCallback;

interface IShizukuInputBridge {
    void destroy() = 16777114;
    int getUid() = 1;
    boolean canInjectEvents() = 2;
    boolean canAccessUinput() = 3;
    boolean canReadEvdevVolume() = 4;
    boolean canGrabEvdevVolume() = 5;
    boolean canGrabEvdevTouch() = 6;
    boolean injectTouchEvent(int pointerId, int action, float x, float y, long downTimeMs, long eventTimeMs) = 7;
    boolean injectTap(float x, float y, int durationMs) = 8;
    void cancelAllPointers() = 9;
    int startVolumeKeyMonitor(IVolumeKeyCallback callback, boolean preferExclusiveGrab, boolean suppressVolUp, boolean suppressVolDown) = 10;
    void updateVolumeSuppression(boolean suppressVolUp, boolean suppressVolDown) = 11;
    void stopVolumeKeyMonitor() = 12;
    boolean attachDataSocket(in ParcelFileDescriptor fd) = 13;
    void registerClientToken(IBinder token) = 14;
    void startForegroundMonitor(IForegroundAppCallback callback) = 15;
    void stopForegroundMonitor() = 16;
    boolean startTouchCompositor() = 17;
    void stopTouchCompositor() = 18;
    boolean isTouchCompositorActive() = 19;
    void setDisplayGeometry(int width, int height, int rotation) = 20;
    float getPhysicalTouchTravelPx() = 21;
    void setDirectGuardZones(in float[] packedZones) = 22;
    void setGyroRotationDegrees(float cumulativeDeg) = 23;
}

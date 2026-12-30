package com.sakib.gamingbooster.vip

import android.app.Application
import com.sakib.gamingbooster.vip.shizuku.ShizukuBridge
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class KeymapApp : Application() {
    @Inject lateinit var shizukuBridge: ShizukuBridge

    override fun onCreate() {
        super.onCreate()
        shizukuBridge.initialize()
    }
}

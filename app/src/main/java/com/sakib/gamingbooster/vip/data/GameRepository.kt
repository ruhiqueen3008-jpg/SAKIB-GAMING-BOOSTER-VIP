package com.sakib.gamingbooster.vip.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.sakib.gamingbooster.vip.engine.GameProfile
import com.sakib.gamingbooster.vip.engine.KeymapTargetNode
import com.sakib.gamingbooster.vip.engine.MacroDefinition
import com.sakib.gamingbooster.vip.engine.ProfileJsonCodec
import com.sakib.gamingbooster.vip.engine.TapActionType
import com.sakib.gamingbooster.vip.engine.TriggerAreaNode
import com.sakib.gamingbooster.vip.engine.TriggerMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class LaunchableApp(
    val packageName: String,
    val displayName: String,
    val isDetectedGame: Boolean
)

@Singleton
class GameRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gameDao: GameDao,
    private val profileDao: ProfileDao
) {
    companion object {
        private val KNOWN_GAMES = setOf(
            "com.dts.freefireth",
            "com.dts.freefiremax",
            "com.pubg.imobile",
            "com.tencent.ig",
            "com.activision.callofduty.shooter",
            "com.garena.game.codm",
            "com.miHoYo.GenshinImpact",
            "com.mobile.legends",
            "com.supercell.clashofclans",
            "com.supercell.brawlstars",
            "com.mojang.minecraftpe",
            "com.roblox.client"
        )
    }

    fun observeGames(): Flow<List<GameEntity>> = gameDao.observeGames()
    fun observeAllProfiles(): Flow<List<GameProfileEntity>> = profileDao.observeAll()

    suspend fun scanLaunchableApps(): List<LaunchableApp> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val seen = HashSet<String>()
        val result = mutableListOf<LaunchableApp>()
        for (ri in infos) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val appInfo = ri.activityInfo.applicationInfo
            val label = ri.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
            val isGame = (appInfo.category == ApplicationInfo.CATEGORY_GAME) ||
                KNOWN_GAMES.contains(pkg) ||
                @Suppress("DEPRECATION") ((appInfo.flags and ApplicationInfo.FLAG_IS_GAME) != 0)
            result.add(LaunchableApp(pkg, label, isGame))
        }
        result.sortedWith(compareByDescending<LaunchableApp> { it.isDetectedGame }.thenBy { it.displayName.lowercase() })
    }

    suspend fun syncDetectedGames(): Int = withContext(Dispatchers.IO) {
        val detected = scanLaunchableApps().filter { it.isDetectedGame }
        val toInsert = detected.map { GameEntity(it.packageName, it.displayName) }
        if (toInsert.isNotEmpty()) gameDao.insertGames(toInsert)
        toInsert.size
    }

    suspend fun addGame(pkg: String, name: String) {
        gameDao.upsertGame(GameEntity(packageName = pkg, displayName = name, isManual = true))
    }

    suspend fun removeGame(pkg: String) {
        gameDao.deleteGame(pkg)
    }

    suspend fun recordLaunch(pkg: String) {
        gameDao.recordLaunch(pkg, System.currentTimeMillis())
    }

    suspend fun loadProfile(packageName: String, displayName: String = ""): GameProfile {
        val entity = profileDao.getProfile(packageName)
        if (entity != null) {
            ProfileJsonCodec.decode(entity.profileJson, packageName)?.let { return it }
        }
        return GameProfile(
            packageName = packageName,
            displayName = displayName,
            triggers = listOf(
                TriggerAreaNode(
                    name = "Trigger Area",
                    normX = 0.22f,
                    normY = 0.45f,
                    radiusDp = 44f,
                    triggerMode = TriggerMode.TOUCH,
                    targets = listOf(
                        KeymapTargetNode(
                            label = "0",
                            normX = 0.72f,
                            normY = 0.58f,
                            actionType = TapActionType.TAP,
                            durationMs = 35
                        )
                    )
                )
            ),
            macros = listOf(
                MacroDefinition(name = "Quick Combo")
            )
        )
    }

    suspend fun saveProfile(profile: GameProfile) {
        val updated = profile.copy(updatedAt = System.currentTimeMillis())
        val json = ProfileJsonCodec.encode(updated)
        profileDao.upsert(GameProfileEntity(updated.packageName, json, updated.updatedAt))
    }

    suspend fun resetProfile(packageName: String) {
        profileDao.delete(packageName)
    }

    suspend fun clearAllProfiles() {
        profileDao.clearAll()
    }
}

package com.sakib.gamingbooster.vip.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.v3DataStore: DataStore<Preferences> by preferencesDataStore(name = "sakib_keymap_v3")

data class OverlayHandlePrefs(
    val snapLeft: Boolean = true,
    val portraitY: Int = 260,
    val landscapeY: Int = 140
)

@Singleton
class PreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val SNAP_LEFT = booleanPreferencesKey("handle_snap_left")
        val PORTRAIT_Y = intPreferencesKey("handle_portrait_y")
        val LANDSCAPE_Y = intPreferencesKey("handle_landscape_y")
    }

    val handlePrefsFlow: Flow<OverlayHandlePrefs> = context.v3DataStore.data.map { p ->
        OverlayHandlePrefs(
            snapLeft = p[Keys.SNAP_LEFT] ?: true,
            portraitY = p[Keys.PORTRAIT_Y] ?: 260,
            landscapeY = p[Keys.LANDSCAPE_Y] ?: 140
        )
    }

    suspend fun current(): OverlayHandlePrefs = handlePrefsFlow.first()

    suspend fun saveHandlePosition(snapLeft: Boolean, isLandscape: Boolean, y: Int) {
        context.v3DataStore.edit {
            it[Keys.SNAP_LEFT] = snapLeft
            if (isLandscape) it[Keys.LANDSCAPE_Y] = y else it[Keys.PORTRAIT_Y] = y
        }
    }

    suspend fun resetAll() {
        context.v3DataStore.edit { it.clear() }
    }
}

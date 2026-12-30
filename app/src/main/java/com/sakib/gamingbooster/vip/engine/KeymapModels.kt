package com.sakib.gamingbooster.vip.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
enum class TriggerMode(val label: String) {
    TOUCH("Touch"),
    VOLUME_UP("Volume Up"),
    VOLUME_DOWN("Volume Down"),
    TOUCH_AND_VOLUME("Touch + Vol")
}

@Serializable
enum class TapActionType(val label: String) {
    PRESS("Press"),
    TAP("Tap"),
    CRAZY_TAP("Crazy Tap"),
    MULTI_TAP("Multi-Tap"),
    RELEASE_TAP("Release Tap")
}

@Serializable
enum class NodeKind { TAP, MACRO_TRIGGER }

@Serializable
enum class ProfileOrientation { LANDSCAPE, REVERSE_LANDSCAPE, PORTRAIT }

@Serializable
data class KeymapTargetNode(
    val id: String = UUID.randomUUID().toString(),
    val kind: NodeKind = NodeKind.TAP,
    val label: String = "0",
    val normX: Float = 0.72f,
    val normY: Float = 0.56f,
    val actionType: TapActionType = TapActionType.TAP,
    val durationMs: Int = 35,
    val intervalMs: Int = 60,
    val repeatCount: Int = 3,
    val simultaneous: Boolean = false,
    val spatialJitterPx: Int = 0,
    val macroId: String? = null
)

@Serializable
data class TriggerAreaNode(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Trigger Area",
    val normX: Float = 0.24f,
    val normY: Float = 0.48f,
    val radiusDp: Float = 46f,
    val triggerMode: TriggerMode = TriggerMode.TOUCH,
    val blockOriginalTouch: Boolean = false,
    val antiSpamEnabled: Boolean = false,
    val antiSpamMaxFires: Int = 1,
    val antiSpamLockoutMs: Int = 280,
    val antiSpamTurnUnlock: Boolean = true,
    val targets: List<KeymapTargetNode> = emptyList()
)

@Serializable
enum class MacroStepType(val label: String) {
    TOUCH_DOWN("Touch Down"),
    TOUCH_MOVE("Touch Move"),
    TOUCH_UP("Touch Up"),
    DELAY("Delay")
}

@Serializable
data class MacroStep(
    val id: String = UUID.randomUUID().toString(),
    val type: MacroStepType = MacroStepType.TOUCH_DOWN,
    val slot: Int = 10,
    val normX: Float = 0.5f,
    val normY: Float = 0.5f,
    val durationMs: Int = 35,
    val delayMs: Int = 40
)

@Serializable
data class MacroDefinition(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "New Macro",
    val repeatCount: Int = 1,
    val steps: List<MacroStep> = listOf(
        MacroStep(type = MacroStepType.TOUCH_DOWN, normX = 0.72f, normY = 0.56f, durationMs = 35),
        MacroStep(type = MacroStepType.DELAY, delayMs = 50),
        MacroStep(type = MacroStepType.TOUCH_UP, normX = 0.72f, normY = 0.56f)
    )
)

@Serializable
data class GameProfile(
    val schemaVersion: Int = 2,
    val packageName: String,
    val displayName: String = "",
    val orientation: ProfileOrientation = ProfileOrientation.LANDSCAPE,
    val overlayOpacity: Float = 0.65f,
    val showIndicators: Boolean = true,
    val dashedIndicators: Boolean = true,
    val passThroughLocked: Boolean = false,
    val enableEvdevVolumeGrab: Boolean = true,
    val enableZeroFreezeAim: Boolean = true,
    val autoHideOutsideGame: Boolean = false,
    val triggers: List<TriggerAreaNode> = emptyList(),
    val macros: List<MacroDefinition> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis()
)

object ProfileJsonCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        coerceInputValues = true
    }

    fun encode(profile: GameProfile): String = json.encodeToString(profile)

    fun decode(raw: String, fallbackPackage: String): GameProfile {
        if (raw.isBlank()) return GameProfile(packageName = fallbackPackage)
        return runCatching {
            val decoded = json.decodeFromString<GameProfile>(raw)
            if (decoded.packageName.isBlank()) decoded.copy(packageName = fallbackPackage) else decoded
        }.getOrElse {
            GameProfile(packageName = fallbackPackage)
        }
    }
}

package com.sakib.gamingbooster.vip

import android.view.KeyEvent
import com.sakib.gamingbooster.vip.engine.GameProfile
import com.sakib.gamingbooster.vip.engine.KeymapTargetNode
import com.sakib.gamingbooster.vip.engine.MacroDefinition
import com.sakib.gamingbooster.vip.engine.MacroStep
import com.sakib.gamingbooster.vip.engine.MacroStepType
import com.sakib.gamingbooster.vip.engine.NodeKind
import com.sakib.gamingbooster.vip.engine.ProfileJsonCodec
import com.sakib.gamingbooster.vip.engine.TapActionType
import com.sakib.gamingbooster.vip.engine.TriggerAreaNode
import com.sakib.gamingbooster.vip.engine.TriggerMode
import com.sakib.gamingbooster.vip.shizuku.SocketProtocol
import com.sakib.gamingbooster.vip.shizuku.VolumeKeyEventParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileAndVolumeUnitTest {

    @Test
    fun profileJsonRoundTripPreservesTriggersMacrosAndSettings() {
        val macro = MacroDefinition(
            id = "m1",
            name = "Quick Scope",
            repeatCount = 2,
            steps = listOf(
                MacroStep(id = "s1", type = MacroStepType.TOUCH_DOWN, slot = 10, normX = 0.8f, normY = 0.4f, durationMs = 30),
                MacroStep(id = "s2", type = MacroStepType.DELAY, delayMs = 45),
                MacroStep(id = "s3", type = MacroStepType.TOUCH_UP, slot = 10, normX = 0.8f, normY = 0.4f)
            )
        )
        val trigger = TriggerAreaNode(
            id = "t1",
            name = "Vol Up Fire",
            normX = 0.25f,
            normY = 0.50f,
            triggerMode = TriggerMode.VOLUME_UP,
            blockOriginalTouch = true,
            targets = listOf(
                KeymapTargetNode(
                    id = "n1",
                    kind = NodeKind.TAP,
                    label = "Fire",
                    normX = 0.78f,
                    normY = 0.62f,
                    actionType = TapActionType.CRAZY_TAP,
                    durationMs = 28,
                    intervalMs = 40,
                    spatialJitterPx = 3
                ),
                KeymapTargetNode(
                    id = "n2",
                    kind = NodeKind.MACRO_TRIGGER,
                    label = "Scope",
                    normX = 0.85f,
                    normY = 0.35f,
                    macroId = "m1"
                )
            )
        )
        val profile = GameProfile(
            packageName = "com.pubg.imobile",
            displayName = "BGMI",
            overlayOpacity = 0.60f,
            enableEvdevVolumeGrab = true,
            autoHideOutsideGame = true,
            triggers = listOf(trigger),
            macros = listOf(macro)
        )

        val encoded = ProfileJsonCodec.encode(profile)
        val decoded = ProfileJsonCodec.decode(encoded, "fallback")

        assertEquals("com.pubg.imobile", decoded.packageName)
        assertEquals(0.60f, decoded.overlayOpacity, 0.001f)
        assertTrue(decoded.enableEvdevVolumeGrab)
        assertTrue(decoded.autoHideOutsideGame)
        assertEquals(1, decoded.triggers.size)
        assertEquals(TriggerMode.VOLUME_UP, decoded.triggers[0].triggerMode)
        assertTrue(decoded.triggers[0].blockOriginalTouch)
        assertEquals(2, decoded.triggers[0].targets.size)
        assertEquals(3, decoded.triggers[0].targets[0].spatialJitterPx)
        assertEquals("m1", decoded.triggers[0].targets[1].macroId)
        assertEquals(1, decoded.macros.size)
        assertEquals(3, decoded.macros[0].steps.size)
    }

    @Test
    fun socketProtocolEncodeDecodeMatchesExactly() {
        val raw = SocketProtocol.encode(
            op = SocketProtocol.OP_TOUCH_EVENT,
            pointerId = 14,
            actionOrDuration = 0,
            x = 1234.5f,
            y = 567.25f,
            downTimeMs = 987654321L
        )
        assertEquals(SocketProtocol.FRAME_SIZE, raw.size)
        val frame = SocketProtocol.decode(raw)
        assertNotNull(frame)
        assertEquals(SocketProtocol.OP_TOUCH_EVENT, frame!!.op)
        assertEquals(14, frame.pointerId)
        assertEquals(0, frame.actionOrDuration)
        assertEquals(1234.5f, frame.x, 0.001f)
        assertEquals(567.25f, frame.y, 0.001f)
        assertEquals(987654321L, frame.downTimeMs)
    }

    @Test
    fun volumeKeyEventParserParsesGeteventLines() {
        val down = VolumeKeyEventParser.parseLine("/dev/input/event2: EV_KEY       KEY_VOLUMEUP         DOWN")
        assertNotNull(down)
        assertEquals(KeyEvent.KEYCODE_VOLUME_UP, down!!.keyCode)
        assertTrue(down.isDown)

        val up = VolumeKeyEventParser.parseLine("/dev/input/event2: EV_KEY       KEY_VOLUMEDOWN       UP")
        assertNotNull(up)
        assertEquals(KeyEvent.KEYCODE_VOLUME_DOWN, up!!.keyCode)
        assertFalse(up.isDown)

        assertNull(VolumeKeyEventParser.parseLine("/dev/input/event2: EV_SYN       SYN_REPORT           00000000"))
    }
}

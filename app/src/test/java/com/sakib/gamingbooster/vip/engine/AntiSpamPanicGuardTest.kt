package com.sakib.gamingbooster.vip.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntiSpamPanicGuardTest {

    @Test
    fun panicMashSixClicksFiresOnlyOnceWithMaxFiresOne() {
        val guard = AntiSpamPanicGuard()
        val times = listOf(1000L, 1080L, 1160L, 1240L, 1320L, 1400L)
        val results = times.map { t ->
            guard.allowTriggerDown(
                triggerId = "gloo",
                maxFires = 1,
                lockoutMs = 280,
                turnUnlockEnabled = true,
                isBusy = false,
                nowMs = t,
                currentGyroDeg = 0f,
                currentSwipePx = 0f
            )
        }
        assertEquals(listOf(true, false, false, false, false, false), results)
        assertTrue(guard.consumeWasBlockedOnDown("gloo"))

        // After 280ms silence pause (1400 + 280 = 1680), next intentional click fires immediately
        assertTrue(
            guard.allowTriggerDown("gloo", 1, 280, true, false, 1680L, 0f, 0f)
        )
    }

    @Test
    fun panicMashWithMaxFiresTwoAllowsTwoThenBlocksRest() {
        val guard = AntiSpamPanicGuard()
        val times = listOf(1000L, 1090L, 1180L, 1270L, 1360L, 1450L)
        val results = times.map { t ->
            guard.allowTriggerDown("gloo", 2, 280, true, false, t, 0f, 0f)
        }
        assertEquals(listOf(true, true, false, false, false, false), results)
    }

    @Test
    fun smartGyroTurnUnlocksImmediatelyFor360GlooWall() {
        val guard = AntiSpamPanicGuard(gyroUnlockThresholdDeg = 14f, swipeUnlockThresholdPx = 75f)
        assertTrue(guard.allowTriggerDown("gloo", 1, 280, true, false, 1000L, 0f, 0f))
        // Without turning, 90ms later is blocked
        assertFalse(guard.allowTriggerDown("gloo", 1, 280, true, false, 1090L, 4f, 0f))
        // After turning camera 16° via gyro, 120ms later fires immediately!
        assertTrue(guard.allowTriggerDown("gloo", 1, 280, true, false, 1210L, 16f, 0f))
    }

    @Test
    fun smartTouchSwipeUnlocksImmediatelyForNonGyro360Wall() {
        val guard = AntiSpamPanicGuard(gyroUnlockThresholdDeg = 14f, swipeUnlockThresholdPx = 75f)
        assertTrue(guard.allowTriggerDown("gloo", 1, 280, true, false, 1000L, 0f, 100f))
        // Thumb swiped 90px to aim at another side -> unlocks immediately even 80ms later!
        assertTrue(guard.allowTriggerDown("gloo", 1, 280, true, false, 1080L, 0f, 190f))
    }

    @Test
    fun busyGuardBlocksDuplicateClickWhileMacroIsRunning() {
        val guard = AntiSpamPanicGuard()
        assertFalse(guard.allowTriggerDown("gloo", 2, 280, true, isBusy = true, 1000L, 0f, 0f))
        assertTrue(guard.consumeWasBlockedOnDown("gloo"))
    }
}

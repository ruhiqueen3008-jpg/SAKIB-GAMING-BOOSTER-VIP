package com.sakib.gamingbooster.vip.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * 3-Layer Zero-Latency Anti-Spam Panic Guard (designed for Free Fire MAX Gloo Wall
 * and rapid-trigger macros):
 *
 *  Layer 1 — Leading-Edge Eager Fire + Sliding Silence Window:
 *    - 1st press fires immediately (0ms added latency).
 *    - Once `maxFires` (1..3) is reached within a burst, any additional panic click
 *      arriving within `lockoutMs` is BLOCKED AND slides the lockout timer forward,
 *      absorbing 5-6+ panic clicks as ONE burst without requiring the user to count.
 *
 *  Layer 2 — Smart Aim-Turn / Swipe Early Unlock (360° / Side-by-Side Placement):
 *    - If `turnUnlockEnabled` is true and the player rotates their camera via
 *      gyroscope (>= 14°) OR swipes their aiming thumb (>= 75px) after the last fire,
 *      the burst counter unlocks immediately so multi-side Gloo Walls fire with zero wait.
 *
 *  Layer 3 — Strict Busy-Guard:
 *    - If the trigger's macro/tap sequence is still running (`isBusy == true`), duplicate
 *      presses on the same trigger are silently absorbed and slide the burst timer.
 */
class AntiSpamPanicGuard(
    private val gyroUnlockThresholdDeg: Float = 14f,
    private val swipeUnlockThresholdPx: Float = 75f
) {
    private data class BurstState(
        var firesInBurst: Int = 0,
        var lastEventMs: Long = 0L,
        var anchorGyroDeg: Float = 0f,
        var anchorSwipePx: Float = 0f
    )

    private val states = ConcurrentHashMap<String, BurstState>()
    private val blockedDownTriggers = ConcurrentHashMap.newKeySet<String>()

    /**
     * Evaluates whether a trigger DOWN event should fire.
     * Returns true if allowed (0ms eager fire), false if absorbed as panic spam.
     */
    fun allowTriggerDown(
        triggerId: String,
        maxFires: Int,
        lockoutMs: Int,
        turnUnlockEnabled: Boolean,
        isBusy: Boolean,
        nowMs: Long,
        currentGyroDeg: Float,
        currentSwipePx: Float
    ): Boolean {
        val safeMax = maxFires.coerceIn(1, 5)
        val safeLockout = lockoutMs.coerceIn(100, 800).toLong()
        val state = states.computeIfAbsent(triggerId) { BurstState() }

        synchronized(state) {
            // Layer 3: Never cut or double-fire while the same trigger is actively executing
            if (isBusy) {
                state.lastEventMs = nowMs
                blockedDownTriggers.add(triggerId)
                return false
            }

            // Layer 2: Smart Aim-Turn / Swipe Early Unlock for fast 360° / side-by-side placement
            if (turnUnlockEnabled && state.firesInBurst > 0) {
                val gyroDelta = currentGyroDeg - state.anchorGyroDeg
                val swipeDelta = currentSwipePx - state.anchorSwipePx
                if (gyroDelta >= gyroUnlockThresholdDeg || swipeDelta >= swipeUnlockThresholdPx) {
                    state.firesInBurst = 0
                }
            }

            // Layer 1a: Silence pause elapsed -> clean burst reset
            if (state.lastEventMs > 0L && (nowMs - state.lastEventMs) >= safeLockout) {
                state.firesInBurst = 0
            }

            // Layer 1b: Burst cap reached -> absorb panic spam & slide lockout timer
            if (state.firesInBurst >= safeMax) {
                state.lastEventMs = nowMs
                blockedDownTriggers.add(triggerId)
                return false
            }

            // Allowed! Leading-edge eager fire (0ms delay)
            state.firesInBurst += 1
            state.lastEventMs = nowMs
            state.anchorGyroDeg = currentGyroDeg
            state.anchorSwipePx = currentSwipePx
            blockedDownTriggers.remove(triggerId)
            return true
        }
    }

    /**
     * Returns true if the matching DOWN event for this trigger was blocked as spam,
     * so UP does not cancel a running task or emit a spurious Release Tap.
     */
    fun consumeWasBlockedOnDown(triggerId: String): Boolean =
        blockedDownTriggers.remove(triggerId)

    fun resetAll() {
        states.clear()
        blockedDownTriggers.clear()
    }
}

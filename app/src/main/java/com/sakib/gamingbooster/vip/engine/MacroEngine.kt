package com.sakib.gamingbooster.vip.engine

import android.os.Process
import android.os.SystemClock
import android.view.MotionEvent
import com.sakib.gamingbooster.vip.shizuku.NativeEvdevBridge
import com.sakib.gamingbooster.vip.shizuku.ShizukuBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Low-jitter monotonic macro & keymap scheduler executing on a dedicated
 * THREAD_PRIORITY_URGENT_AUDIO pool.
 *
 * Uses a 10-slot bitmask allocator for synthetic pointers (slots 10..19) so
 * simultaneous Multi-Tap targets and concurrent triggers never collide, paired
 * with native clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME) or hybrid
 * LockSupport.parkNanos() + spin-yield deadlines.
 */
@Singleton
class MacroEngine @Inject constructor(
    private val shizukuBridge: ShizukuBridge
) {
    private val executor: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            r.run()
        }, "SakibMacroScheduler").apply { isDaemon = true }
    }

    // 10-bit mask for synthetic pointer slots 10..19 (bit 0 = slot 10, ..., bit 9 = slot 19)
    private val slotMask = AtomicInteger(0)

    private val activeTasks = ConcurrentHashMap<String, Future<*>>()
    private val releaseTriggers = ConcurrentHashMap<String, TriggerAreaNode>()
    private val panicGuard = AntiSpamPanicGuard()
    @Volatile private var cumulativeGyroDeg: Float = 0f

    fun addGyroRotationDegrees(deltaDeg: Float) {
        if (deltaDeg.isFinite() && deltaDeg > 0f) {
            cumulativeGyroDeg += deltaDeg
        }
    }

    fun allocateSlot(): Int {
        while (true) {
            val cur = slotMask.get()
            val freeBit = Integer.numberOfTrailingZeros(cur.inv())
            if (freeBit >= 10) return 10
            val next = cur or (1 shl freeBit)
            if (slotMask.compareAndSet(cur, next)) {
                return 10 + freeBit
            }
        }
    }

    fun releaseSlot(slot: Int) {
        val bit = slot - 10
        if (bit !in 0..9) return
        while (true) {
            val cur = slotMask.get()
            val next = cur and (1 shl bit).inv()
            if (slotMask.compareAndSet(cur, next)) return
        }
    }

    fun onTriggerDown(
        trigger: TriggerAreaNode,
        macros: List<MacroDefinition>,
        screenW: Int,
        screenH: Int
    ): Boolean {
        if (!shizukuBridge.status.value.isReady || trigger.targets.isEmpty()) return false
        if (trigger.antiSpamEnabled) {
            val isBusy = activeTasks[trigger.id]?.isDone == false
            val swipePx = if (trigger.antiSpamTurnUnlock) shizukuBridge.getPhysicalTouchTravelPx() else 0f
            val allowed = panicGuard.allowTriggerDown(
                triggerId = trigger.id,
                maxFires = trigger.antiSpamMaxFires,
                lockoutMs = trigger.antiSpamLockoutMs,
                turnUnlockEnabled = trigger.antiSpamTurnUnlock,
                isBusy = isBusy,
                nowMs = SystemClock.uptimeMillis(),
                currentGyroDeg = cumulativeGyroDeg,
                currentSwipePx = swipePx
            )
            if (!allowed) return false
        }
        onTriggerUp(trigger.id, macros, screenW, screenH, emitReleaseTap = false)

        val hasReleaseTap = trigger.targets.any { it.kind == NodeKind.TAP && it.actionType == TapActionType.RELEASE_TAP }
        if (hasReleaseTap) releaseTriggers[trigger.id] = trigger

        val future = executor.submit {
            val thread = Thread.currentThread()
            val hasCrazy = trigger.targets.any { it.kind == NodeKind.TAP && it.actionType == TapActionType.CRAZY_TAP }
            val pressTargets = trigger.targets.filter { it.kind == NodeKind.TAP && it.actionType == TapActionType.PRESS }

            // Sustained Press (Hold) for one or more simultaneous Press targets
            if (pressTargets.size == trigger.targets.size && pressTargets.isNotEmpty()) {
                val allocated = mutableListOf<Triple<Int, Float, Float>>()
                val downTime = SystemClock.uptimeMillis()
                try {
                    for (node in pressTargets) {
                        val slot = allocateSlot()
                        val x = node.normX * screenW
                        val y = node.normY * screenH
                        allocated.add(Triple(slot, x, y))
                        val now = SystemClock.uptimeMillis()
                        shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_DOWN, x, y, downTime, now)
                        if (pressTargets.size > 1) sleepMonotonicMs(2)
                    }
                    while (!thread.isInterrupted) {
                        sleepMonotonicMs(25)
                    }
                } finally {
                    for ((slot, x, y) in allocated) {
                        val upTime = SystemClock.uptimeMillis()
                        shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_UP, x, y, downTime, upTime)
                        releaseSlot(slot)
                    }
                }
                return@submit
            }

            // Crazy Tap (Turbo repeat loop until trigger released)
            if (hasCrazy) {
                while (!thread.isInterrupted) {
                    for (node in trigger.targets) {
                        if (thread.isInterrupted) break
                        if (node.kind == NodeKind.MACRO_TRIGGER) {
                            val macro = macros.firstOrNull { it.id == node.macroId }
                            if (macro != null) executeMacro(macro, screenW, screenH, thread)
                        } else if (node.actionType != TapActionType.RELEASE_TAP) {
                            executeSingleNode(node, screenW, screenH, thread)
                        }
                        sleepMonotonicMs(node.intervalMs.coerceIn(10, 2000))
                    }
                }
                return@submit
            }

            // Simultaneous Multi-Tap across multiple TAP nodes
            val multiTapNodes = trigger.targets.filter {
                it.kind == NodeKind.TAP && it.actionType == TapActionType.MULTI_TAP && it.simultaneous
            }
            if (multiTapNodes.size > 1) {
                executeSimultaneousNodes(multiTapNodes, screenW, screenH)
            }

            var firedAny = false
            for (node in trigger.targets) {
                if (thread.isInterrupted) break
                if (node.kind == NodeKind.MACRO_TRIGGER) {
                    val macro = macros.firstOrNull { it.id == node.macroId }
                    if (macro != null) {
                        if (firedAny) sleepMonotonicMs(6)
                        executeMacro(macro, screenW, screenH, thread)
                        firedAny = true
                    }
                } else if (node.actionType != TapActionType.RELEASE_TAP &&
                    !(node.actionType == TapActionType.MULTI_TAP && node.simultaneous && multiTapNodes.size > 1)
                ) {
                    if (firedAny) sleepMonotonicMs(6)
                    executeSingleNode(node, screenW, screenH, thread)
                    firedAny = true
                }
            }
        }
        activeTasks[trigger.id] = future
        return true
    }

    fun onTriggerUp(
        triggerId: String,
        macros: List<MacroDefinition>,
        screenW: Int,
        screenH: Int,
        emitReleaseTap: Boolean = true
    ) {
        if (emitReleaseTap && panicGuard.consumeWasBlockedOnDown(triggerId)) {
            return
        }
        activeTasks.remove(triggerId)?.cancel(true)
        val pendingRelease = releaseTriggers.remove(triggerId)
        if (emitReleaseTap && pendingRelease != null && shizukuBridge.status.value.isReady) {
            executor.submit {
                val t = Thread.currentThread()
                // Enforce minimum 10ms gap before firing Release Tap for clean ADS/peek-cancel
                sleepMonotonicMs(10)
                pendingRelease.targets
                    .filter { it.kind == NodeKind.TAP && it.actionType == TapActionType.RELEASE_TAP }
                    .forEach { node ->
                        executeSingleNode(node, screenW, screenH, t)
                    }
            }
        }
    }

    fun runMacroOnce(macro: MacroDefinition, screenW: Int, screenH: Int): Boolean =
        runMacroStandalone(macro, screenW, screenH)

    fun runMacroStandalone(macro: MacroDefinition, screenW: Int, screenH: Int): Boolean {
        if (!shizukuBridge.status.value.isReady || macro.steps.isEmpty()) return false
        val id = "standalone_${macro.id}"
        activeTasks.remove(id)?.cancel(true)
        val future = executor.submit {
            executeMacro(macro, screenW, screenH, Thread.currentThread())
        }
        activeTasks[id] = future
        return true
    }

    fun cancelAll() = stopAll()

    fun stopAll() {
        val keys = activeTasks.keys.toList()
        for (k in keys) {
            activeTasks.remove(k)?.cancel(true)
        }
        releaseTriggers.clear()
        panicGuard.resetAll()
        slotMask.set(0)
        shizukuBridge.cancelAllPointers()
    }

    private fun executeSimultaneousNodes(
        nodes: List<KeymapTargetNode>,
        screenW: Int,
        screenH: Int
    ) {
        val allocated = mutableListOf<Triple<Int, Float, Float>>()
        val downTime = SystemClock.uptimeMillis()
        val holdMs = nodes.maxOf { it.durationMs }.coerceIn(8, 2000)
        try {
            for (n in nodes) {
                val slot = allocateSlot()
                val x = n.normX * screenW
                val y = n.normY * screenH
                allocated.add(Triple(slot, x, y))
                shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_DOWN, x, y, downTime, SystemClock.uptimeMillis())
                sleepMonotonicMs(2)
            }
            sleepMonotonicMs(holdMs)
        } finally {
            for ((slot, x, y) in allocated) {
                shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_UP, x, y, downTime, SystemClock.uptimeMillis())
                releaseSlot(slot)
            }
        }
    }

    private fun executeSingleNode(
        node: KeymapTargetNode,
        screenW: Int,
        screenH: Int,
        thread: Thread
    ) {
        val baseX = node.normX * screenW
        val baseY = node.normY * screenH
        val dur = node.durationMs.coerceIn(8, 2000)

        fun jitteredCoords(): Pair<Float, Float> {
            val j = node.spatialJitterPx.coerceIn(0, 12)
            if (j == 0) return baseX to baseY
            val jx = (baseX + Random.nextInt(-j, j + 1)).coerceIn(1f, (screenW - 1).toFloat())
            val jy = (baseY + Random.nextInt(-j, j + 1)).coerceIn(1f, (screenH - 1).toFloat())
            return jx to jy
        }

        when (node.actionType) {
            TapActionType.TAP, TapActionType.RELEASE_TAP, TapActionType.PRESS, TapActionType.CRAZY_TAP -> {
                val slot = allocateSlot()
                val (x, y) = jitteredCoords()
                val downTime = SystemClock.uptimeMillis()
                try {
                    shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_DOWN, x, y, downTime, downTime)
                    sleepMonotonicMs(dur)
                } finally {
                    shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_UP, x, y, downTime, SystemClock.uptimeMillis())
                    releaseSlot(slot)
                }
            }

            TapActionType.MULTI_TAP -> {
                val count = node.repeatCount.coerceIn(2, 12)
                val gap = node.intervalMs.coerceIn(10, 1000)
                val slot = allocateSlot()
                try {
                    for (i in 0 until count) {
                        if (thread.isInterrupted) break
                        val (x, y) = jitteredCoords()
                        val downTime = SystemClock.uptimeMillis()
                        shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_DOWN, x, y, downTime, downTime)
                        sleepMonotonicMs(dur)
                        shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_UP, x, y, downTime, SystemClock.uptimeMillis())
                        if (i < count - 1) sleepMonotonicMs(gap)
                    }
                } finally {
                    releaseSlot(slot)
                }
            }
        }
    }

    private fun executeMacro(
        macro: MacroDefinition,
        screenW: Int,
        screenH: Int,
        thread: Thread
    ) {
        val repeats = macro.repeatCount.coerceIn(1, 50)
        val slotDownTimes = HashMap<Int, Long>()
        val slotLastCoords = HashMap<Int, Pair<Float, Float>>()

        try {
            repeat(repeats) {
                if (thread.isInterrupted) return
                for (step in macro.steps) {
                    if (thread.isInterrupted) return
                    val slot = step.slot.coerceIn(10, 19)
                    val x = (step.normX * screenW).coerceIn(1f, (screenW - 1).toFloat())
                    val y = (step.normY * screenH).coerceIn(1f, (screenH - 1).toFloat())

                    when (step.type) {
                        MacroStepType.TOUCH_DOWN -> {
                            val now = SystemClock.uptimeMillis()
                            slotDownTimes[slot] = now
                            slotLastCoords[slot] = x to y
                            shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_DOWN, x, y, now, now)
                            if (step.durationMs > 0) sleepMonotonicMs(step.durationMs.coerceIn(1, 5000))
                        }

                        MacroStepType.TOUCH_MOVE -> {
                            val downTime = slotDownTimes[slot] ?: SystemClock.uptimeMillis().also {
                                slotDownTimes[slot] = it
                                shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_DOWN, x, y, it, it)
                            }
                            val (startX, startY) = slotLastCoords[slot] ?: (x to y)
                            val dur = step.durationMs.coerceIn(8, 5000)
                            val stepCount = (dur / 8).coerceIn(2, 120)
                            val stepInterval = (dur / stepCount).coerceAtLeast(4)
                            for (i in 1..stepCount) {
                                if (thread.isInterrupted) return
                                val t = i.toFloat() / stepCount.toFloat()
                                val cx = startX + (x - startX) * t
                                val cy = startY + (y - startY) * t
                                shizukuBridge.injectTouchEvent(
                                    slot,
                                    MotionEvent.ACTION_MOVE,
                                    cx,
                                    cy,
                                    downTime,
                                    SystemClock.uptimeMillis()
                                )
                                sleepMonotonicMs(stepInterval)
                            }
                            slotLastCoords[slot] = x to y
                        }

                        MacroStepType.TOUCH_UP -> {
                            val downTime = slotDownTimes.remove(slot) ?: SystemClock.uptimeMillis()
                            slotLastCoords.remove(slot)
                            shizukuBridge.injectTouchEvent(
                                slot,
                                MotionEvent.ACTION_UP,
                                x,
                                y,
                                downTime,
                                SystemClock.uptimeMillis()
                            )
                        }

                        MacroStepType.DELAY -> {
                            sleepMonotonicMs(step.delayMs.coerceIn(1, 10000))
                        }
                    }
                }
            }
        } finally {
            val now = SystemClock.uptimeMillis()
            for ((slot, downTime) in slotDownTimes) {
                val (lx, ly) = slotLastCoords[slot] ?: (screenW * 0.5f to screenH * 0.5f)
                shizukuBridge.injectTouchEvent(slot, MotionEvent.ACTION_UP, lx, ly, downTime, now)
            }
            slotDownTimes.clear()
            slotLastCoords.clear()
        }
    }

    private fun sleepMonotonicMs(ms: Int) {
        if (ms <= 0) return
        val durationNs = ms.toLong() * 1_000_000L

        if (NativeEvdevBridge.isLoaded) {
            val targetNs = NativeEvdevBridge.monotonicNowNsSafe() + durationNs
            if (NativeEvdevBridge.sleepUntilMonotonicNsSafe(targetNs)) return
        }

        val deadline = System.nanoTime() + durationNs
        while (!Thread.currentThread().isInterrupted) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) break
            if (remaining > 1_500_000L) {
                LockSupport.parkNanos(remaining - 1_500_000L)
            } else {
                Thread.yield()
            }
        }
    }
}

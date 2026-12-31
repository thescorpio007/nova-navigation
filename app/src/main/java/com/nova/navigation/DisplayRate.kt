package com.nova.navigation

import android.os.SystemClock

/**
 * Build 223: the dot and the map follow are drawn at a speed the device can carry.
 * Every start begins at 30 per second (safe for the car box). Nova times its own drawing steps and the gaps between screen frames
 * for a short window; only with plenty of spare time (and not while moving) it goes up to the screen rate (60). Any sign of
 * stalls takes it straight back to 30, it stays there for the rest of the run, and heavy extra loading waits a few seconds.
 */
object DisplayRate {
    @Volatile var fps = 30
    private var maxFps = 30
    private var vsync = 16_666_667L
    private var lastStepT = 0L
    private var lastFrameT = 0L
    private var winStart = 0L
    private var winSteps = 0
    private var winCostNs = 0L
    private var winJank = 0
    private var winWorst = 0L
    private var noRaise = false
    @Volatile private var holdUntil = 0L
    private var lastLog = 0L

    /** True while the screen was recently stalling: map-item loading and similar extras wait. */
    fun hold(): Boolean = SystemClock.elapsedRealtime() < holdUntil

    fun start(refresh: Float) {
        val r = if (refresh in 20f..240f) refresh else 60f
        vsync = (1e9f / r).toLong()
        maxFps = if (r >= 55f) 60 else 30
        fps = 30; noRaise = false; holdUntil = 0L
        lastStepT = 0L; lastFrameT = 0L; reset(0L)
        NovaLog.info("DISP", "Dot drawing starts at 30 per second (screen ${"%.0f".format(r)} Hz, can rise to $maxFps)")
    }

    private fun reset(now: Long) { winStart = now; winSteps = 0; winCostNs = 0L; winJank = 0; winWorst = 0L }

    /** Called on every screen frame. */
    fun onFrame(t: Long) {
        if (lastFrameT != 0L) {
            val gap = t - lastFrameT
            if (gap > winWorst) winWorst = gap
            if (gap > vsync * 5 / 2) winJank++
        }
        lastFrameT = t
    }

    /** True when a drawing step is due on this frame. */
    fun due(t: Long): Boolean {
        val iv = 1_000_000_000L / fps
        if (lastStepT == 0L || t - lastStepT >= iv - vsync / 2) { lastStepT = t; return true }
        return false
    }

    /** Called after a step with its cost; judges the window every two seconds. */
    fun stepDone(costNs: Long, moving: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (winStart == 0L) winStart = now
        winSteps++; winCostNs += costNs
        if (now - winStart < 2000L || winSteps < 20) return
        val avgMs = winCostNs / winSteps / 1e6
        val share = avgMs * fps / 1000.0
        val worstOk = winWorst < vsync * 2
        if (winJank >= 1) holdUntil = now + 4000L
        if (fps > 30 && (winJank >= 2 || share > 0.5 || winWorst > vsync * 8)) {
            NovaLog.warn("DISP", "Dot drawing back to 30 per second (stalls $winJank, step ${"%.1f".format(avgMs)} ms, worst gap ${winWorst / 1_000_000} ms)")
            fps = 30; noRaise = true
        } else if (fps == 30 && maxFps > 30 && !noRaise && !moving && winJank == 0 && worstOk && avgMs * maxFps < 250.0) {
            NovaLog.info("DISP", "Dot drawing up to $maxFps per second (step ${"%.1f".format(avgMs)} ms, no stalls)")
            fps = maxFps
        } else if (winJank >= 2 && fps == 30) noRaise = true
        if (now - lastLog > 60_000L) {
            lastLog = now
            NovaLog.info("DISP", "Dot drawing $fps per second: step ${"%.1f".format(avgMs)} ms, stalls $winJank, worst gap ${winWorst / 1_000_000} ms")
        }
        lastStepT = lastStepT // unchanged
        reset(now)
    }
}

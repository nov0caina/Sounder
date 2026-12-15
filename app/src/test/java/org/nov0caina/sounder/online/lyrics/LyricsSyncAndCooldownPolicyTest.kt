package org.nov0caina.sounder.online.lyrics

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.LrcLine

class LyricsSyncAndCooldownPolicyTest {

    @Test
    fun findActiveLineIndex_matchesIndexOfLastBehaviorIncludingDuplicates() {
        assertEquals(-1, LyricsSyncPolicy.findActiveLineIndex(emptyList(), 5000L))

        val lines =
            listOf(
                LrcLine(1000L, "Line 0"),
                LrcLine(2500L, "Line 1 (dup a)"),
                LrcLine(2500L, "Line 2 (dup b)"),
                LrcLine(2500L, "Line 3 (dup c)"),
                LrcLine(6000L, "Line 4"),
            )

        assertEquals(-1, LyricsSyncPolicy.findActiveLineIndex(lines, 999L))
        assertEquals(0, LyricsSyncPolicy.findActiveLineIndex(lines, 1000L))
        assertEquals(0, LyricsSyncPolicy.findActiveLineIndex(lines, 2499L))
        assertEquals(3, LyricsSyncPolicy.findActiveLineIndex(lines, 2500L))
        assertEquals(3, LyricsSyncPolicy.findActiveLineIndex(lines, 4000L))
        assertEquals(4, LyricsSyncPolicy.findActiveLineIndex(lines, 6000L))
        assertEquals(4, LyricsSyncPolicy.findActiveLineIndex(lines, 99_000L))
    }

    @Test
    fun manualScrollCooldown_suppressesAutoScrollWhileDraggingAndForCooldownWindow() {
        val cooldown = LyricsManualScrollCooldown(cooldownMs = 3500L)

        // Default allows auto-scroll when enabled, never when disabled
        assertTrue(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 1000L))
        assertFalse(cooldown.shouldAutoScroll(isAutoScrollEnabled = false, nowMs = 1000L))

        // Active user drag blocks auto-scroll
        cooldown.onUserDragStart()
        assertFalse(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 1200L))

        // Settling starts the 3500ms cooldown window
        cooldown.onUserScrollSettled(nowMs = 2000L)
        assertFalse(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 2000L))
        assertFalse(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 5499L))
        assertTrue(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 5500L))

        // Plain scroll touch sequence triggers drag + cooldown and clear() resets immediately
        cooldown.onPlainTouch(MotionEvent.ACTION_DOWN, nowMs = 6000L)
        assertFalse(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 6100L))
        cooldown.onPlainTouch(MotionEvent.ACTION_UP, nowMs = 6200L)
        assertFalse(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 7000L))
        cooldown.clear()
        assertTrue(cooldown.shouldAutoScroll(isAutoScrollEnabled = true, nowMs = 7000L))
    }
}

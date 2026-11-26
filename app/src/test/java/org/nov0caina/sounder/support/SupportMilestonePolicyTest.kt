package org.nov0caina.sounder.support

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportMilestonePolicyTest {

    private val dayMs = 24L * 60L * 60L * 1000L

    @Test
    fun returnsNullBelowInitialThresholds() {
        val result = SupportMilestonePolicy.evaluate(
            state = SupportMilestonePolicy.MilestoneState(),
            currentMonthKey = "2026-11",
            monthlyHours = 4,
            monthlyDownloads = 14,
            nowMs = 100L * dayMs,
        )
        assertNull(result)
    }

    @Test
    fun triggersInitialListeningHoursMilestoneAndEnforcesWeeklyCooldown() {
        val t0 = 100L * dayMs
        val initial = SupportMilestonePolicy.MilestoneState()

        val eval1 = SupportMilestonePolicy.evaluate(
            state = initial,
            currentMonthKey = "2026-11",
            monthlyHours = 6,
            monthlyDownloads = 3,
            nowMs = t0,
        )
        assertNotNull(eval1)
        assertEquals(SupportMilestonePolicy.MilestoneType.LISTENING_HOURS, eval1!!.type)
        assertEquals(6, eval1.value)
        assertEquals(5, eval1.stepReached)

        val afterDismiss = SupportMilestonePolicy.recordPromptShown(initial, "2026-11", eval1, t0)

        // Even if the next step (15h) is crossed 6 days later, weekly cap suppresses it
        val tooSoon = SupportMilestonePolicy.evaluate(
            state = afterDismiss,
            currentMonthKey = "2026-11",
            monthlyHours = 20,
            monthlyDownloads = 50,
            nowMs = t0 + 6L * dayMs,
        )
        assertNull(tooSoon)

        // After 7 days, same step (6h -> step 5) does not re-trigger
        val sameStepAfterWeek = SupportMilestonePolicy.evaluate(
            state = afterDismiss,
            currentMonthKey = "2026-11",
            monthlyHours = 10,
            monthlyDownloads = 5,
            nowMs = t0 + 7L * dayMs,
        )
        assertNull(sameStepAfterWeek)

        // After 7 days and crossing next stepped threshold (15h), triggers again (non-permanent dismiss)
        val nextStepAfterWeek = SupportMilestonePolicy.evaluate(
            state = afterDismiss,
            currentMonthKey = "2026-11",
            monthlyHours = 16,
            monthlyDownloads = 5,
            nowMs = t0 + 7L * dayMs,
        )
        assertNotNull(nextStepAfterWeek)
        assertEquals(15, nextStepAfterWeek!!.stepReached)
    }

    @Test
    fun triggersDownloadMilestoneWhenHoursBelowThreshold() {
        val eval = SupportMilestonePolicy.evaluate(
            state = SupportMilestonePolicy.MilestoneState(),
            currentMonthKey = "2026-11",
            monthlyHours = 2,
            monthlyDownloads = 18,
            nowMs = 100L * dayMs,
        )
        assertNotNull(eval)
        assertEquals(SupportMilestonePolicy.MilestoneType.MONTHLY_DOWNLOADS, eval!!.type)
        assertEquals(18, eval.value)
        assertEquals(15, eval.stepReached)
    }

    @Test
    fun resetsSteppedProgressOnNewMonthWhileRespectingWeeklyCooldown() {
        val t0 = 100L * dayMs
        val novState = SupportMilestonePolicy.MilestoneState(
            lastPromptTimestampMs = t0,
            lastPromptedMonthKey = "2026-11",
            lastPromptedHoursStep = 30,
            lastPromptedDownloadsStep = 40,
        )

        // New month within 7 days still blocked by weekly cap
        assertNull(
            SupportMilestonePolicy.evaluate(
                state = novState,
                currentMonthKey = "2026-12",
                monthlyHours = 5,
                monthlyDownloads = 0,
                nowMs = t0 + 3L * dayMs,
            )
        )

        // New month after 7 days resets stepped progress so 5h is eligible again
        val decEval = SupportMilestonePolicy.evaluate(
            state = novState,
            currentMonthKey = "2026-12",
            monthlyHours = 5,
            monthlyDownloads = 0,
            nowMs = t0 + 7L * dayMs,
        )
        assertNotNull(decEval)
        assertEquals(5, decEval!!.stepReached)
    }

    @Test
    fun heroTopPromotionEnforcesWeeklyCooldown() {
        val t0 = 100L * dayMs
        assertTrue(SupportMilestonePolicy.shouldPromoteHeroToTop(0L, t0))
        assertFalse(SupportMilestonePolicy.shouldPromoteHeroToTop(t0, t0 + 6L * dayMs))
        assertFalse(SupportMilestonePolicy.shouldPromoteHeroToTop(t0, t0 - dayMs))
        assertTrue(SupportMilestonePolicy.shouldPromoteHeroToTop(t0, t0 + 7L * dayMs))
    }
}

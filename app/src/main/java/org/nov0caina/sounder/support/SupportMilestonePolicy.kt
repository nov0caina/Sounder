package org.nov0caina.sounder.support

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Pure policy engine for weekly-capped, stepped monthly usage support milestones.
 * Dismissing a milestone prompt never disables future prompts permanently; instead it
 * defers until at least [WEEKLY_COOLDOWN_MS] has elapsed and a higher monthly step is reached.
 */
object SupportMilestonePolicy {
    val HOURS_STEPS = intArrayOf(5, 15, 30, 60)
    val DOWNLOADS_STEPS = intArrayOf(15, 40, 80, 150)
    const val WEEKLY_COOLDOWN_MS = 7L * 24L * 60L * 60L * 1000L

    enum class MilestoneType {
        LISTENING_HOURS,
        MONTHLY_DOWNLOADS,
    }

    data class MilestoneState(
        val lastPromptTimestampMs: Long = 0L,
        val lastPromptedMonthKey: String = "",
        val lastPromptedHoursStep: Int = 0,
        val lastPromptedDownloadsStep: Int = 0,
    )

    data class MilestoneEvaluation(
        val type: MilestoneType,
        val value: Int,
        val stepReached: Int,
        val highestHoursStep: Int,
        val highestDownloadsStep: Int,
    )

    fun monthKeyForTimestamp(
        timestampMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = timestampMs }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        return String.format(Locale.US, "%04d-%02d", year, month)
    }

    /**
     * Evaluates whether a stepped monthly support milestone prompt should be displayed now.
     * Returns null if within the 7-day weekly cooldown or if no new step has been crossed.
     */
    fun evaluate(
        state: MilestoneState,
        currentMonthKey: String,
        monthlyHours: Int,
        monthlyDownloads: Int,
        nowMs: Long,
    ): MilestoneEvaluation? {
        if (state.lastPromptTimestampMs > 0L) {
            val elapsed = nowMs - state.lastPromptTimestampMs
            if (elapsed < WEEKLY_COOLDOWN_MS) {
                return null
            }
        }

        val isSameMonth = state.lastPromptedMonthKey == currentMonthKey
        val prevHoursStep = if (isSameMonth) state.lastPromptedHoursStep else 0
        val prevDownloadsStep = if (isSameMonth) state.lastPromptedDownloadsStep else 0

        val highestHoursStep = HOURS_STEPS.lastOrNull { monthlyHours >= it } ?: 0
        val highestDownloadsStep = DOWNLOADS_STEPS.lastOrNull { monthlyDownloads >= it } ?: 0

        return when {
            highestHoursStep > prevHoursStep ->
                MilestoneEvaluation(
                    type = MilestoneType.LISTENING_HOURS,
                    value = monthlyHours,
                    stepReached = highestHoursStep,
                    highestHoursStep = highestHoursStep,
                    highestDownloadsStep = highestDownloadsStep,
                )
            highestDownloadsStep > prevDownloadsStep ->
                MilestoneEvaluation(
                    type = MilestoneType.MONTHLY_DOWNLOADS,
                    value = monthlyDownloads,
                    stepReached = highestDownloadsStep,
                    highestHoursStep = highestHoursStep,
                    highestDownloadsStep = highestDownloadsStep,
                )
            else -> null
        }
    }

    /**
     * Produces the updated [MilestoneState] after a milestone prompt is shown/dismissed.
     */
    fun recordPromptShown(
        previous: MilestoneState,
        currentMonthKey: String,
        evaluation: MilestoneEvaluation,
        nowMs: Long,
    ): MilestoneState {
        val isSameMonth = previous.lastPromptedMonthKey == currentMonthKey
        val baseHours = if (isSameMonth) previous.lastPromptedHoursStep else 0
        val baseDownloads = if (isSameMonth) previous.lastPromptedDownloadsStep else 0

        return MilestoneState(
            lastPromptTimestampMs = nowMs,
            lastPromptedMonthKey = currentMonthKey,
            lastPromptedHoursStep = maxOf(baseHours, evaluation.highestHoursStep),
            lastPromptedDownloadsStep = maxOf(baseDownloads, evaluation.highestDownloadsStep),
        )
    }

    /**
     * Returns true when the Inicio Support Hero Banner should be promoted to the top
     * of the feed (at most once every [WEEKLY_COOLDOWN_MS]).
     */
    fun shouldPromoteHeroToTop(
        lastTopShownTimestampMs: Long,
        nowMs: Long,
    ): Boolean {
        if (lastTopShownTimestampMs <= 0L) return true
        val elapsed = nowMs - lastTopShownTimestampMs
        return elapsed >= WEEKLY_COOLDOWN_MS
    }
}

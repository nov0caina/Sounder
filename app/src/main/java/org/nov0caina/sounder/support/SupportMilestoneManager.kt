package org.nov0caina.sounder.support

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.db.PlaybackRecordDao

/**
 * Coordinates on-device monthly support milestones, weekly prompt cooldowns,
 * and process-scoped dismissal of the Inicio Support Hero Banner.
 */
@Singleton
class SupportMilestoneManager @Inject constructor(
    @ApplicationContext context: Context,
    private val playbackRecordDao: PlaybackRecordDao,
    private val onlineSettings: OnlineSettings,
) {
    enum class HeroBannerPlacement {
        TOP,
        BOTTOM,
        HIDDEN,
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var hasEvaluatedTopHeroInSession: Boolean = false

    @Volatile
    private var isHeroAtTopInSession: Boolean = false

    @Volatile
    var isHeroBannerDismissedInSession: Boolean = false
        private set

    @Synchronized
    fun resolveHeroBannerPlacement(
        nowMs: Long = System.currentTimeMillis(),
    ): HeroBannerPlacement {
        if (!hasEvaluatedTopHeroInSession) {
            hasEvaluatedTopHeroInSession = true
            val lastTopMs = prefs.getLong(KEY_LAST_TOP_HERO_MS, 0L)
            if (SupportMilestonePolicy.shouldPromoteHeroToTop(lastTopMs, nowMs)) {
                isHeroAtTopInSession = true
                prefs.edit().putLong(KEY_LAST_TOP_HERO_MS, nowMs).apply()
            }
        }
        return when {
            isHeroAtTopInSession -> HeroBannerPlacement.TOP
            isHeroBannerDismissedInSession -> HeroBannerPlacement.HIDDEN
            else -> HeroBannerPlacement.BOTTOM
        }
    }

    @Synchronized
    fun dismissTopHeroBanner() {
        isHeroAtTopInSession = false
    }

    @Synchronized
    fun dismissHeroBannerForSession() {
        isHeroBannerDismissedInSession = true
    }

    /**
     * Increments the monthly completed download counter in SharedPreferences,
     * resetting automatically when the calendar month rolls over.
     */
    @Synchronized
    fun recordCompletedDownload(nowMs: Long = System.currentTimeMillis()) {
        val monthKey = SupportMilestonePolicy.monthKeyForTimestamp(nowMs)
        val storedMonth = prefs.getString(KEY_DOWNLOADS_MONTH, "")
        val nextCount = if (storedMonth == monthKey) {
            prefs.getInt(KEY_DOWNLOADS_COUNT, 0) + 1
        } else {
            1
        }
        prefs.edit()
            .putString(KEY_DOWNLOADS_MONTH, monthKey)
            .putInt(KEY_DOWNLOADS_COUNT, nextCount)
            .apply()
    }

    /**
     * Evaluates whether a stepped monthly usage milestone prompt is currently eligible.
     */
    suspend fun checkEligibleMilestone(
        nowMs: Long = System.currentTimeMillis(),
    ): SupportMilestonePolicy.MilestoneEvaluation? = withContext(Dispatchers.IO) {
        val currentMonthKey = SupportMilestonePolicy.monthKeyForTimestamp(nowMs)
        val monthlyPlayedMs = if (onlineSettings.enableLocalListeningInsights) {
            playbackRecordDao.getTotalPlayedMsSince(PlaybackRecord.currentMonthStartMs(nowMs))
        } else {
            0L
        }
        val monthlyHours = (monthlyPlayedMs / MILLIS_PER_HOUR).toInt().coerceAtLeast(0)
        val monthlyDownloads = getMonthlyDownloads(currentMonthKey)

        val state = readMilestoneState()
        SupportMilestonePolicy.evaluate(
            state = state,
            currentMonthKey = currentMonthKey,
            monthlyHours = monthlyHours,
            monthlyDownloads = monthlyDownloads,
            nowMs = nowMs,
        )
    }

    /**
     * Records that a milestone prompt was displayed/dismissed, starting the 7-day
     * cooldown without permanently disabling future prompts.
     */
    @Synchronized
    fun markMilestonePromptShown(
        evaluation: SupportMilestonePolicy.MilestoneEvaluation,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val currentMonthKey = SupportMilestonePolicy.monthKeyForTimestamp(nowMs)
        val updated = SupportMilestonePolicy.recordPromptShown(
            previous = readMilestoneState(),
            currentMonthKey = currentMonthKey,
            evaluation = evaluation,
            nowMs = nowMs,
        )
        prefs.edit()
            .putLong(KEY_LAST_PROMPT_MS, updated.lastPromptTimestampMs)
            .putString(KEY_LAST_PROMPT_MONTH, updated.lastPromptedMonthKey)
            .putInt(KEY_LAST_HOURS_STEP, updated.lastPromptedHoursStep)
            .putInt(KEY_LAST_DOWNLOADS_STEP, updated.lastPromptedDownloadsStep)
            .apply()
    }

    private fun getMonthlyDownloads(currentMonthKey: String): Int {
        val storedMonth = prefs.getString(KEY_DOWNLOADS_MONTH, "")
        return if (storedMonth == currentMonthKey) {
            prefs.getInt(KEY_DOWNLOADS_COUNT, 0).coerceAtLeast(0)
        } else {
            0
        }
    }

    private fun readMilestoneState(): SupportMilestonePolicy.MilestoneState =
        SupportMilestonePolicy.MilestoneState(
            lastPromptTimestampMs = prefs.getLong(KEY_LAST_PROMPT_MS, 0L),
            lastPromptedMonthKey = prefs.getString(KEY_LAST_PROMPT_MONTH, "").orEmpty(),
            lastPromptedHoursStep = prefs.getInt(KEY_LAST_HOURS_STEP, 0),
            lastPromptedDownloadsStep = prefs.getInt(KEY_LAST_DOWNLOADS_STEP, 0),
        )

    private companion object {
        const val PREFS_NAME = "sounder_support_milestones"
        const val KEY_DOWNLOADS_MONTH = "downloads_month_key"
        const val KEY_DOWNLOADS_COUNT = "downloads_count"
        const val KEY_LAST_PROMPT_MS = "last_prompt_timestamp_ms"
        const val KEY_LAST_PROMPT_MONTH = "last_prompted_month_key"
        const val KEY_LAST_HOURS_STEP = "last_prompted_hours_step"
        const val KEY_LAST_DOWNLOADS_STEP = "last_prompted_downloads_step"
        const val KEY_LAST_TOP_HERO_MS = "last_top_hero_timestamp_ms"
        const val MILLIS_PER_HOUR = 3_600_000L
    }
}

package org.nov0caina.sounder.playback.queue

/**
 * Pure-JVM policy determining whether the directional "Now playing" jump pill in [QueueFragment]
 * should be hidden or point upward/downward toward [activeIndex].
 */
object QueueJumpPillPolicy {
    enum class Direction {
        HIDDEN,
        UP,
        DOWN,
    }

    const val DEFAULT_MIN_OFFSCREEN_GAP = 3

    fun resolveDirection(
        activeIndex: Int,
        firstVisible: Int,
        lastVisible: Int,
        itemCount: Int,
        minOffscreenGap: Int = DEFAULT_MIN_OFFSCREEN_GAP,
    ): Direction {
        if (itemCount <= 0 || activeIndex !in 0 until itemCount) {
            return Direction.HIDDEN
        }
        if (firstVisible < 0 || lastVisible < 0 || lastVisible < firstVisible) {
            return Direction.HIDDEN
        }
        if (activeIndex in firstVisible..lastVisible) {
            return Direction.HIDDEN
        }
        return when {
            firstVisible - activeIndex >= minOffscreenGap -> Direction.UP
            activeIndex - lastVisible >= minOffscreenGap -> Direction.DOWN
            else -> Direction.HIDDEN
        }
    }
}

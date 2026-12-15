package org.nov0caina.sounder.image.coil

import coil3.decode.DataSource
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.transition.CrossfadeDrawable
import coil3.transition.CrossfadeTransition
import coil3.transition.Transition
import coil3.transition.TransitionTarget

/**
 * Transitions with crossfade ONLY when an image is loaded asynchronously over the network
 * ([DataSource.NETWORK]), snapping immediately with zero fade/flash on memory and disk cache hits.
 */
class NetworkOnlyCrossfadeTransitionFactory : Transition.Factory {
    override fun create(target: TransitionTarget, result: ImageResult): Transition {
        if (result is SuccessResult && !shouldCrossfade(result.dataSource)) {
            return Transition.Factory.NONE.create(target, result)
        }
        return CrossfadeTransition(target, result, CrossfadeDrawable.DEFAULT_DURATION, false)
    }

    companion object {
        @JvmField
        val INSTANCE: NetworkOnlyCrossfadeTransitionFactory = NetworkOnlyCrossfadeTransitionFactory()

        internal fun shouldCrossfade(dataSource: DataSource): Boolean =
            dataSource == DataSource.NETWORK
    }
}

package org.nov0caina.sounder.ui

import androidx.dynamicanimation.animation.SpringForce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

/**
 * Regression tests ensuring [ScrollToTopPillController] assigns isolated [SpringForce] instances
 * to scale, translation, and alpha animations so retargeting translation never overwrites scale's
 * final position (which previously collapsed the pill to scale 0 on reveal).
 */
class ScrollToTopPillSpringForcesTest {

    @Test
    fun createPillSpringForces_returnsDistinctInstancesPreservingPhysics() {
        val spatialTemplate = SpringForce().setStiffness(700f).setDampingRatio(0.9f)
        val alphaTemplate = SpringForce().setStiffness(3800f).setDampingRatio(1.0f)

        val forces = createPillSpringForces(spatialTemplate, alphaTemplate)

        assertNotSame(forces.scale, forces.translation)
        assertNotSame(forces.scale, forces.alpha)
        assertNotSame(forces.translation, forces.alpha)
        assertNotSame(spatialTemplate, forces.scale)
        assertNotSame(spatialTemplate, forces.translation)
        assertNotSame(alphaTemplate, forces.alpha)

        assertEquals(700f, forces.scale.stiffness, 0.001f)
        assertEquals(0.9f, forces.scale.dampingRatio, 0.001f)
        assertEquals(700f, forces.translation.stiffness, 0.001f)
        assertEquals(0.9f, forces.translation.dampingRatio, 0.001f)
        assertEquals(3800f, forces.alpha.stiffness, 0.001f)
        assertEquals(1.0f, forces.alpha.dampingRatio, 0.001f)
    }

    @Test
    fun retargetingTranslationFinalPosition_doesNotOverwriteScaleFinalPosition() {
        val spatialTemplate = SpringForce().setStiffness(700f).setDampingRatio(0.9f)
        val alphaTemplate = SpringForce().setStiffness(3800f).setDampingRatio(1.0f)
        val forces = createPillSpringForces(spatialTemplate, alphaTemplate)

        // Reveal transition: scale -> 1.0f, translation -> 0f, alpha -> 1.0f
        forces.scale.setFinalPosition(1.0f)
        forces.translation.setFinalPosition(0f)
        forces.alpha.setFinalPosition(1.0f)

        assertEquals(1.0f, forces.scale.finalPosition, 0.001f)
        assertEquals(0f, forces.translation.finalPosition, 0.001f)
        assertEquals(1.0f, forces.alpha.finalPosition, 0.001f)

        // Hide transition: scale -> 0.90f, translation -> -60f, alpha -> 0f
        forces.scale.setFinalPosition(0.90f)
        forces.translation.setFinalPosition(-60f)
        forces.alpha.setFinalPosition(0f)

        assertEquals(0.90f, forces.scale.finalPosition, 0.001f)
        assertEquals(-60f, forces.translation.finalPosition, 0.001f)
        assertEquals(0f, forces.alpha.finalPosition, 0.001f)
    }
}

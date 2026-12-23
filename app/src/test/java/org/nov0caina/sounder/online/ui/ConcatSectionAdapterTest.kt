package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for [ConcatSectionSlotController] / [ConcatSectionAdapter] ensuring recycled
 * ViewHolders own distinct wrapper containers and never leave a singleton section view attached to
 * a scrapped or cached holder across rapid visibility toggles, layout passes, and adapter reattach.
 */
class ConcatSectionAdapterTest {

    private class FakeContainer(val id: Int) {
        var attachedToRecycler: Boolean = false
        val children = mutableListOf<FakeSectionView>()

        fun add(view: FakeSectionView) {
            check(view.parent == null) { "View already attached to another parent: ${view.parent}" }
            view.parent = this
            children.add(view)
        }

        fun remove(view: FakeSectionView) {
            if (children.remove(view) && view.parent === this) {
                view.parent = null
            }
        }
    }

    private class FakeSectionView {
        var parent: FakeContainer? = null
        var visible: Boolean = true
    }

    private fun newController(
        view: FakeSectionView,
        initiallyVisible: Boolean = false,
    ) = ConcatSectionSlotController<FakeContainer, FakeSectionView>(
        content = view,
        initiallyVisible = initiallyVisible,
        getParent = { it.parent },
        detachFromParent = { v, p -> p.remove(v) },
        attachToContainer = { v, c -> c.add(v) },
        setContentVisible = { v, vis -> v.visible = vis },
    )

    @Test
    fun rapidHiddenToggleWithMultipleHolders_neverSharesHolderItemViewOrCorruptsScrap() {
        val sectionView = FakeSectionView()
        val controller = newController(sectionView, initiallyVisible = false)

        var inserts = 0
        var removes = 0

        // Search A renders -> Holder 1 created and bound
        controller.setVisible(true, onInserted = { inserts++ }, onRemoved = { removes++ })
        val holder1 = FakeContainer(1).apply { attachedToRecycler = true }
        controller.bind(holder1)
        assertSame(holder1, sectionView.parent)
        assertTrue(sectionView.visible)
        assertEquals(1, inserts)
        assertEquals(0, removes)

        // New search starts while RecyclerView is hidden (startSearchLoading -> populateAllTabs):
        // setVisible(false) followed immediately by setVisible(true) before Holder 1 is recycled.
        controller.setVisible(false, onInserted = { inserts++ }, onRemoved = { removes++ })
        controller.setVisible(true, onInserted = { inserts++ }, onRemoved = { removes++ })
        assertEquals(2, inserts)
        assertEquals(1, removes)

        // Layout pass creates a fresh Holder 2 while Holder 1 is still in scrap/cache.
        // Holder 1 is detached from RecyclerView; Holder 2 is a distinct container instance.
        holder1.attachedToRecycler = false
        val holder2 = FakeContainer(2).apply { attachedToRecycler = true }
        assertNotSame(holder1, holder2)

        // Binding Holder 2 cleanly transfers sectionView out of Holder 1 into Holder 2
        // without mutating RecyclerView attachment of Holder 1.
        controller.bind(holder2)
        assertSame(holder2, sectionView.parent)
        assertTrue(holder1.children.isEmpty())
        assertEquals(listOf(sectionView), holder2.children)
        assertFalse(holder1.attachedToRecycler)

        // Recycling Holder 1 must NOT disturb Holder 2's active binding
        controller.recycle(holder1)
        assertSame(holder2, sectionView.parent)
        assertSame(holder2, controller.activeContainer)
        assertEquals(listOf(sectionView), holder2.children)
    }

    @Test
    fun recycleAndReattach_detachesSectionCleanlyAndRebindsWithoutDuplicates() {
        val sectionView = FakeSectionView()
        val controller = newController(sectionView, initiallyVisible = true)

        val holder1 = FakeContainer(1)
        controller.bind(holder1)
        assertSame(holder1, sectionView.parent)

        // Recycling the active holder detaches the shared section view
        controller.recycle(holder1)
        assertNull(sectionView.parent)
        assertNull(controller.activeContainer)
        assertTrue(holder1.children.isEmpty())

        // Rebinding into a newly created holder succeeds cleanly
        val holder2 = FakeContainer(2)
        controller.bind(holder2)
        assertSame(holder2, sectionView.parent)
        assertSame(holder2, controller.activeContainer)

        // Adapter detach (onDetachedFromRecyclerView) releases the section view cleanly
        controller.detachAll()
        assertNull(sectionView.parent)
        assertNull(controller.activeContainer)
        assertTrue(holder2.children.isEmpty())

        // Reattaching adapter and binding Holder 3 works cleanly with zero stale parent crashes
        val holder3 = FakeContainer(3)
        controller.bind(holder3)
        assertSame(holder3, sectionView.parent)
        assertEquals(listOf(sectionView), holder3.children)
    }

    @Test
    fun duplicateVisibilityCalls_areNoOpsAndDoNotEmitSpuriousNotifications() {
        val sectionView = FakeSectionView()
        val controller = newController(sectionView, initiallyVisible = false)

        var inserts = 0
        var removes = 0
        controller.setVisible(false, onInserted = { inserts++ }, onRemoved = { removes++ })
        assertEquals(0, inserts)
        assertEquals(0, removes)
        assertFalse(controller.visible)

        controller.setVisible(true, onInserted = { inserts++ }, onRemoved = { removes++ })
        controller.setVisible(true, onInserted = { inserts++ }, onRemoved = { removes++ })
        assertEquals(1, inserts)
        assertEquals(0, removes)
        assertTrue(controller.visible)

        // Repeated bind on same container does not duplicate child view
        val holder = FakeContainer(1)
        controller.bind(holder)
        controller.bind(holder)
        assertEquals(1, holder.children.size)
        assertSame(holder, sectionView.parent)
    }

    @Test
    fun failedRecycleWithTransientState_preservesParentUntilRebindOrDetach() {
        val sectionView = FakeSectionView()
        val controller = newController(sectionView, initiallyVisible = true)

        val holder1 = FakeContainer(1)
        controller.bind(holder1)
        assertSame(holder1, sectionView.parent)
        assertSame(holder1, controller.activeContainer)

        // When RecyclerView calls onFailedToRecycleView because a child inside sectionView has
        // transient state, onFailedRecycle must clear activeContainer WITHOUT detaching
        // sectionView synchronously from holder1 (keeping transient state intact during
        // recycleViewHolderInternal).
        controller.onFailedRecycle(holder1)
        assertNull(controller.activeContainer)
        assertSame(holder1, sectionView.parent)
        assertEquals(listOf(sectionView), holder1.children)

        // Subsequent bind onto a fresh Holder 2 cleanly transfers sectionView out of the
        // discarded Holder 1 into Holder 2.
        val holder2 = FakeContainer(2)
        controller.bind(holder2)
        assertSame(holder2, sectionView.parent)
        assertSame(holder2, controller.activeContainer)
        assertTrue(holder1.children.isEmpty())
        assertEquals(listOf(sectionView), holder2.children)

        // If onFailedRecycle is followed directly by onDetachedFromRecyclerView without another
        // bind, detachAll still releases sectionView cleanly from the discarded container.
        controller.onFailedRecycle(holder2)
        assertNull(controller.activeContainer)
        assertSame(holder2, sectionView.parent)
        controller.detachAll()
        assertNull(sectionView.parent)
        assertTrue(holder2.children.isEmpty())
    }
}

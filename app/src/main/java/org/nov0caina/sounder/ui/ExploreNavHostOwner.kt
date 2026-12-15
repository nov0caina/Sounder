package org.nov0caina.sounder.ui

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavController
import androidx.navigation.findNavController
import org.nov0caina.sounder.R

/**
 * Coordinates access to the active primary-tab [NavController] and cross-tab switching when the
 * app shell hosts persistent per-tab [androidx.navigation.fragment.NavHostFragment] instances.
 */
interface ExploreNavHostOwner {
    fun currentExploreNavController(): NavController?

    fun ensureOnlineNavController(): NavController?

    fun ensureLibraryNavController(): NavController?

    fun switchToPrimaryTab(targetGraphId: Int, popToRoot: Boolean = false): NavController?

    companion object {
        fun findOwner(fragment: Fragment): ExploreNavHostOwner? {
            var cursor: Fragment? = fragment.parentFragment
            while (cursor != null) {
                if (cursor is ExploreNavHostOwner) return cursor
                cursor = cursor.parentFragment
            }
            return findOwnerInActivity(fragment.activity)
        }

        private fun findOwnerInActivity(activity: FragmentActivity?): ExploreNavHostOwner? {
            val fm = activity?.supportFragmentManager ?: return null
            for (frag in fm.fragments) {
                if (frag is ExploreNavHostOwner) return frag
                frag.childFragmentManager.fragments.firstOrNull { it is ExploreNavHostOwner }?.let {
                    return it as ExploreNavHostOwner
                }
            }
            return null
        }

        fun findNavController(fragment: Fragment): NavController? =
            findOwner(fragment)?.currentExploreNavController()
                ?: runCatching { fragment.requireActivity().findNavController(R.id.explore_nav_host) }
                    .getOrNull()

        fun ensureOnlineNavController(fragment: Fragment): NavController? {
            val owner = findOwner(fragment)
            if (owner != null) {
                return owner.ensureOnlineNavController()
            }
            return runCatching {
                val nav = fragment.requireActivity().findNavController(R.id.explore_nav_host)
                BottomNavTabPolicy.ensureOnlineTabForCrossTabNav(nav)
                nav
            }.getOrNull()
        }
    }
}

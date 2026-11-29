package org.nov0caina.sounder.online.ui

import android.app.Activity
import android.view.View
import androidx.annotation.StringRes
import com.google.android.material.snackbar.Snackbar
import org.nov0caina.sounder.R

/**
 * Displays a transient confirmation [Snackbar] with an Undo action anchored to the host [Activity]
 * so feedback survives bottom-sheet or dialog dismissal.
 */
object UndoSnackbarHelper {
    fun show(
        activity: Activity?,
        @StringRes messageRes: Int,
        onUndo: () -> Unit,
    ) {
        val act = activity ?: return
        if (act.isFinishing || act.isDestroyed) return
        val anchor = act.findViewById<View>(android.R.id.content) ?: return
        Snackbar.make(anchor, messageRes, Snackbar.LENGTH_LONG)
            .setAction(R.string.lbl_undo) { onUndo() }
            .show()
    }
}

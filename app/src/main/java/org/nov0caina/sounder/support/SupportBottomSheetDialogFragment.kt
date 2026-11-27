package org.nov0caina.sounder.support

import android.os.Bundle
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import dagger.hilt.android.AndroidEntryPoint
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.DialogSupportProjectBinding
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.ViewBindingBottomSheetDialogFragment
import org.nov0caina.sounder.ui.attachSpringTouchFeedback
import org.nov0caina.sounder.util.systemBarInsetsCompat

/**
 * Unified Material 3 bottom sheet surfacing Sounder's Ko-fi and PayPal support channels.
 * Can present either a general support header (from Settings) or a monthly usage milestone summary.
 */
@AndroidEntryPoint
class SupportBottomSheetDialogFragment :
    ViewBindingBottomSheetDialogFragment<DialogSupportProjectBinding>() {

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogSupportProjectBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: DialogSupportProjectBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        val initialBottomPadding = binding.supportSheetContent.paddingBottom
        binding.supportSheetContent.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(bottom = initialBottomPadding + insets.systemBarInsetsCompat.bottom)
            insets
        }

        binding.supportSheetAmbientGlow.bindData(
            R.drawable.ic_sounder_logo,
            "sounder_sheet_support_glow",
        )

        val milestoneTypeName = arguments?.getString(ARG_MILESTONE_TYPE)
        val milestoneValue = arguments?.getInt(ARG_MILESTONE_VALUE, 0) ?: 0
        val milestoneType =
            milestoneTypeName?.let { runCatching { SupportMilestonePolicy.MilestoneType.valueOf(it) }.getOrNull() }

        if (milestoneType != null && milestoneValue > 0) {
            binding.supportSheetMilestoneBadge.isVisible = true
            binding.supportSheetMilestoneBadge.text = when (milestoneType) {
                SupportMilestonePolicy.MilestoneType.LISTENING_HOURS ->
                    getString(R.string.fmt_support_milestone_hours, milestoneValue)
                SupportMilestonePolicy.MilestoneType.MONTHLY_DOWNLOADS ->
                    getString(R.string.fmt_support_milestone_downloads, milestoneValue)
            }
            binding.supportSheetTitle.setText(R.string.support_sheet_title)
            binding.supportSheetBody.setText(R.string.support_milestone_body)
        } else {
            binding.supportSheetMilestoneBadge.isVisible = false
            binding.supportSheetTitle.setText(R.string.support_sheet_title)
            binding.supportSheetBody.setText(R.string.support_sheet_body)
        }

        binding.supportSheetKofiBtn.attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
        binding.supportSheetPaypalBtn.attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)

        binding.supportSheetKofiBtn.setOnClickListener {
            SupportLinks.openKofi(requireContext())
            dismiss()
        }
        binding.supportSheetPaypalBtn.setOnClickListener {
            SupportLinks.openPayPal(requireContext())
            dismiss()
        }
        binding.supportSheetDismissBtn.setOnClickListener { dismiss() }
    }

    override fun onDestroyBinding(binding: DialogSupportProjectBinding) {
        super.onDestroyBinding(binding)
        binding.supportSheetAmbientGlow.clearGlow()
    }

    companion object {
        const val TAG = "SupportBottomSheetDialog"
        private const val ARG_MILESTONE_TYPE = "milestone_type"
        private const val ARG_MILESTONE_VALUE = "milestone_value"

        fun newInstance(
            evaluation: SupportMilestonePolicy.MilestoneEvaluation? = null,
        ): SupportBottomSheetDialogFragment =
            SupportBottomSheetDialogFragment().apply {
                if (evaluation != null) {
                    arguments = Bundle().apply {
                        putString(ARG_MILESTONE_TYPE, evaluation.type.name)
                        putInt(ARG_MILESTONE_VALUE, evaluation.value)
                    }
                }
            }
    }
}

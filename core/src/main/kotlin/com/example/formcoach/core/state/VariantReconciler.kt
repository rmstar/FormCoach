package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant

/**
 * Single place that merges the on-device kinematic variant classification with the AI video review's visual
 * `detected_variant`, for every lift (squat bar/box, sumo vs conventional, close-grip/incline/paused bench,
 * strict vs push press). Used by the first-time pipeline, history repair, and AI re-analysis so a set's label
 * never depends on which path last touched it.
 */
object VariantReconciler {

    fun reconcile(
        liftType: LiftType,
        currentVariant: LiftVariant,
        modelDetectedVariantRaw: String?,
        userPinnedVariant: Boolean,
        squatClassification: SquatClassificationResult? = null,
        ohpClassification: OverheadPressClassificationResult? = null,
        benchClassification: BenchClassificationResult? = null
    ): LiftVariant {
        if (modelDetectedVariantRaw.isNullOrBlank()) {
            return SquatVariantClassifier.lowBarOnlyWhenPicked(currentVariant, userPinnedVariant)
        }
        val reconciled = when {
            liftType == LiftType.BACK_SQUAT && squatClassification != null ->
                SquatVariantClassifier.reconcileWithModelVariant(
                    kinematic = squatClassification,
                    modelDetectedVariantRaw = modelDetectedVariantRaw,
                    userPinnedVariant = userPinnedVariant,
                    pinnedVariant = currentVariant
                )
            liftType == LiftType.OVERHEAD_PRESS && ohpClassification != null ->
                OverheadPressVariantClassifier.reconcileWithModelVariant(
                    kinematic = ohpClassification,
                    modelDetectedVariantRaw = modelDetectedVariantRaw,
                    userPinnedVariant = userPinnedVariant,
                    pinnedVariant = currentVariant
                )
            liftType == LiftType.BENCH_PRESS && benchClassification != null ->
                BenchVariantClassifier.reconcileWithModelVariant(
                    kinematic = benchClassification,
                    modelDetectedVariantRaw = modelDetectedVariantRaw,
                    userPinnedVariant = userPinnedVariant,
                    pinnedVariant = currentVariant
                )
            userPinnedVariant -> currentVariant
            else -> SquatVariantClassifier.parseModelVariant(modelDetectedVariantRaw, liftType) ?: currentVariant
        }
        val sameLift = if (reconciled.liftType == liftType) reconciled else currentVariant
        return SquatVariantClassifier.lowBarOnlyWhenPicked(sameLift, userPinnedVariant)
    }
}

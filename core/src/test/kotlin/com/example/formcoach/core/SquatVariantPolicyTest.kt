package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatVariantClassifier
import com.example.formcoach.core.state.SquatVariantHistoryRef
import com.example.formcoach.core.state.SquatVariantPolicy
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_VAR1 (VAR-1, VAR-2, VAR-3, VAR-4, SQV-1..3, GEM-2, CUE-7, Section 0 #3):
 * Verifies phone squat auto-guessing is off by default, unpicked squat requests withhold phone guesses from
 * Gemini, and the 2-consecutive-set AI confirmation + one-tap suggestion + backfill policy behaves accurately.
 */
class SquatVariantPolicyTest {

    private fun minMs(minutes: Long): Long = minutes * 60_000L

    @Test
    fun `Section 0 #3 M_VAR1 thresholds have expected defaults, round-trip, and appear under Back Squat`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(0.0, defaults.sqPhoneVariantAutoDetectEnabled, 1e-9)
        assertFalse(defaults.phoneAutoDetectsSquatVariant)
        assertEquals(2.0, defaults.sqAiVariantConfirmSets, 1e-9)
        assertEquals(2, defaults.aiSquatVariantConfirmSets)
        assertEquals(60.0, defaults.sqAiVariantSameWorkoutMaxGapMin, 1e-9)

        val custom = ThresholdConfig.fromMap(
            defaults.toMap() + mapOf(
                "sqPhoneVariantAutoDetectEnabled" to 1.0,
                "sqAiVariantConfirmSets" to 3.0,
                "sqAiVariantSameWorkoutMaxGapMin" to 45.0
            )
        )
        assertTrue(custom.phoneAutoDetectsSquatVariant)
        assertEquals(3, custom.aiSquatVariantConfirmSets)
        assertEquals(45.0, custom.sqAiVariantSameWorkoutMaxGapMin, 1e-9)

        val byKey = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        assertEquals("Back Squat", byKey["sqPhoneVariantAutoDetectEnabled"]?.section)
        assertEquals("Back Squat", byKey["sqAiVariantConfirmSets"]?.section)
        assertEquals("sets", byKey["sqAiVariantConfirmSets"]?.unit)
        assertEquals("Back Squat", byKey["sqAiVariantSameWorkoutMaxGapMin"]?.section)
        assertEquals("min", byKey["sqAiVariantSameWorkoutMaxGapMin"]?.unit)
    }

    @Test
    fun `VAR-1 default SquatVariantClassifier does not auto-guess SSB or Box while keeping view angle and picked fallbacks`() {
        for (variant in listOf(LiftVariant.SSB, LiftVariant.BOX_BARBELL, LiftVariant.BOX_SSB)) {
            val frames = SyntheticLiftGenerator.generateRawFrames(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = variant, repCount = 3)
            )
            val loc = SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT)
            val unpicked = SquatVariantClassifier.classify(
                frames = loc.smoothedFrames,
                completedReps = loc.stateMachineSnapshot.completedReps,
                nearSide = loc.nearSide,
                scalePxPerCm = loc.scalePxPerCm,
                fallbackVariant = LiftVariant.HIGH_BAR,
                thresholds = ThresholdConfig.DEFAULTS
            )
            assertEquals("unpicked $variant must stay HIGH_BAR by default", LiftVariant.HIGH_BAR, unpicked.detectedVariant)
            assertFalse("must not auto-infer SSB on $variant", unpicked.isSsbDetected)
            assertFalse("must not auto-infer Box on $variant", unpicked.isBoxSquatDetected)
            assertEquals(CameraViewAngle.SIDE, unpicked.cameraViewAngle)
            assertNull(unpicked.medianForwardHandOffsetCm)
            assertNull(unpicked.medianBottomDwellSec)
            assertNull(unpicked.estimatedBoxDepthBelowKneeCm)

            // Explicit lifter fallback is preserved (including box height for box squats).
            val picked = SquatVariantClassifier.classify(
                frames = loc.smoothedFrames,
                completedReps = loc.stateMachineSnapshot.completedReps,
                nearSide = loc.nearSide,
                scalePxPerCm = loc.scalePxPerCm,
                fallbackVariant = variant,
                thresholds = ThresholdConfig.DEFAULTS
            )
            assertEquals(variant, picked.detectedVariant)
            assertEquals(variant.isSsb, picked.isSsbDetected)
            assertEquals(variant.isBoxSquat, picked.isBoxSquatDetected)
            if (variant.isBoxSquat) {
                assertNotNull("picked box squat still computes box height", picked.estimatedBoxDepthBelowKneeCm)
            }
        }
    }

    @Test
    fun `VAR-3 single odd AI answer suggests instead of switching, and 2nd consecutive same-workout set switches and backfills set 1`() {
        val t0 = 1_795_000_000_000L

        // Set 1: isolated AI "BOX_BARBELL" (like Dec 17 9:38 PM rack attachment) -> stays HIGH_BAR + suggestion
        val set1 = SquatVariantPolicy.decide(
            currentSetId = 138L,
            currentRecordedAtMs = t0,
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_BARBELL",
            otherSquatSets = emptyList()
        )
        assertEquals(LiftVariant.HIGH_BAR, set1.finalVariant)
        assertEquals(LiftVariant.BOX_BARBELL, set1.suggestedVariant)
        assertTrue(set1.backfillSetIds.isEmpty())

        // Set 1 followed by Set 2 returning HIGH_BAR -> stays HIGH_BAR, no suggestion
        val set2High = SquatVariantPolicy.decide(
            currentSetId = 139L,
            currentRecordedAtMs = t0 + minMs(4),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "HIGH_BAR",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(138L, t0, LiftVariant.HIGH_BAR, false, LiftVariant.BOX_BARBELL)
            )
        )
        assertEquals(LiftVariant.HIGH_BAR, set2High.finalVariant)
        assertNull(set2High.suggestedVariant)
        assertTrue(set2High.backfillSetIds.isEmpty())

        // Real BOX_SSB block (like Nov 28 sets 83 -> 84 at 32 min gap, then 85 at 11 min gap):
        // Set 83 alone -> HIGH_BAR + suggestion BOX_SSB
        val s83 = SquatVariantPolicy.decide(
            currentSetId = 83L,
            currentRecordedAtMs = t0,
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = emptyList()
        )
        assertEquals(LiftVariant.HIGH_BAR, s83.finalVariant)
        assertEquals(LiftVariant.BOX_SSB, s83.suggestedVariant)
        assertTrue(s83.backfillSetIds.isEmpty())

        // Set 84 (+32 min <= 60 min) also gets BOX_SSB -> auto-switches 84 AND backfills unpinned 83
        val s84 = SquatVariantPolicy.decide(
            currentSetId = 84L,
            currentRecordedAtMs = t0 + minMs(32),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(83L, t0, LiftVariant.HIGH_BAR, false, LiftVariant.BOX_SSB)
            )
        )
        assertEquals(LiftVariant.BOX_SSB, s84.finalVariant)
        assertNull(s84.suggestedVariant)
        assertEquals(listOf(83L), s84.backfillSetIds)

        // Set 85 (+43 min) also gets BOX_SSB after 83 & 84 are already BOX_SSB -> switches 85, no redundant backfill
        val s85 = SquatVariantPolicy.decide(
            currentSetId = 85L,
            currentRecordedAtMs = t0 + minMs(43),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(83L, t0, LiftVariant.BOX_SSB, false, LiftVariant.BOX_SSB),
                SquatVariantHistoryRef(84L, t0 + minMs(32), LiftVariant.BOX_SSB, false, LiftVariant.BOX_SSB)
            )
        )
        assertEquals(LiftVariant.BOX_SSB, s85.finalVariant)
        assertNull(s85.suggestedVariant)
        assertTrue(s85.backfillSetIds.isEmpty())
    }

    @Test
    fun `VAR-3 guards non-consecutive sets, workout gap limit, Low Bar, pinned sets, duplicate recordings, and custom thresholds`() {
        val t0 = 1_795_000_000_000L

        // 1. Intervening HIGH_BAR breaks consecutiveness -> set 3 does NOT auto-switch
        val nonConsecutive = SquatVariantPolicy.decide(
            currentSetId = 3L,
            currentRecordedAtMs = t0 + minMs(12),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(1L, t0, LiftVariant.HIGH_BAR, false, LiftVariant.SSB),
                SquatVariantHistoryRef(2L, t0 + minMs(6), LiftVariant.HIGH_BAR, false, LiftVariant.HIGH_BAR)
            )
        )
        assertEquals(LiftVariant.HIGH_BAR, nonConsecutive.finalVariant)
        assertEquals(LiftVariant.SSB, nonConsecutive.suggestedVariant)

        // 2. Gap > 60 min (different workout) -> does NOT auto-switch
        val differentWorkout = SquatVariantPolicy.decide(
            currentSetId = 2L,
            currentRecordedAtMs = t0 + minMs(75),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(1L, t0, LiftVariant.HIGH_BAR, false, LiftVariant.BOX_SSB)
            )
        )
        assertEquals(LiftVariant.HIGH_BAR, differentWorkout.finalVariant)
        assertEquals(LiftVariant.BOX_SSB, differentWorkout.suggestedVariant)

        // 3. LOW_BAR (even 2 in a row, like Dec 12 sets 111 & 112) is normalized to HIGH_BAR: never switches or suggests
        val twoLowBars = SquatVariantPolicy.decide(
            currentSetId = 112L,
            currentRecordedAtMs = t0 + minMs(9),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "LOW_BAR",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(111L, t0, LiftVariant.HIGH_BAR, false, SquatVariantClassifier.normalizeAiSquatVariant("LOW_BAR"))
            )
        )
        assertEquals(LiftVariant.HIGH_BAR, twoLowBars.finalVariant)
        assertNull(twoLowBars.suggestedVariant)
        assertTrue(twoLowBars.backfillSetIds.isEmpty())

        // 4. User-pinned variation (including "Keep High Bar" dismissal) is never overridden or re-suggested
        val pinned = SquatVariantPolicy.decide(
            currentSetId = 138L,
            currentRecordedAtMs = t0 + minMs(5),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = true,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(137L, t0, LiftVariant.BOX_SSB, false, LiftVariant.BOX_SSB)
            )
        )
        assertEquals(LiftVariant.HIGH_BAR, pinned.finalVariant)
        assertNull(pinned.suggestedVariant)
        assertTrue(pinned.backfillSetIds.isEmpty())

        // 5. Pinned earlier set with matching AI counts toward confirming set 2, without being backfilled
        val pinnedEarlier = SquatVariantPolicy.decide(
            currentSetId = 20L,
            currentRecordedAtMs = t0 + minMs(8),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(19L, t0, LiftVariant.HIGH_BAR, variantUserSelected = true, aiNormalizedVariant = LiftVariant.BOX_SSB)
            )
        )
        assertEquals(LiftVariant.BOX_SSB, pinnedEarlier.finalVariant)
        assertNull(pinnedEarlier.suggestedVariant)
        assertTrue("pinned set 19 must not be backfilled", pinnedEarlier.backfillSetIds.isEmpty())

        // 6. Duplicate recording (same video path or exact timestamp) cannot confirm itself
        val dupRecording = SquatVariantPolicy.decide(
            currentSetId = 2L,
            currentRecordedAtMs = t0 + 5_000L,
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "SSB",
            currentRecordingKey = "/sets/same.mp4",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(1L, t0, LiftVariant.HIGH_BAR, false, LiftVariant.SSB, recordingKey = "/sets/same.mp4")
            )
        )
        assertEquals(LiftVariant.HIGH_BAR, dupRecording.finalVariant)
        assertEquals(LiftVariant.SSB, dupRecording.suggestedVariant)

        // 7. Out-of-order queued analysis: earlier set finishes after later set -> confirms both
        val outOfOrder = SquatVariantPolicy.decide(
            currentSetId = 1L,
            currentRecordedAtMs = t0,
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "BOX_SSB",
            otherSquatSets = listOf(
                SquatVariantHistoryRef(2L, t0 + minMs(8), LiftVariant.HIGH_BAR, false, LiftVariant.BOX_SSB)
            )
        )
        assertEquals(LiftVariant.BOX_SSB, outOfOrder.finalVariant)
        assertNull(outOfOrder.suggestedVariant)
        assertEquals(listOf(2L), outOfOrder.backfillSetIds)

        // 8. Non-squat / blank AI response -> unchanged, no suggestion
        val invalidAi = SquatVariantPolicy.decide(
            currentSetId = 38L,
            currentRecordedAtMs = t0,
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "CONVENTIONAL",
            otherSquatSets = emptyList()
        )
        assertEquals(LiftVariant.HIGH_BAR, invalidAi.finalVariant)
        assertNull(invalidAi.suggestedVariant)

        // 9. Named threshold sqAiVariantConfirmSets = 1 switches immediately; 3 requires 3 sets
        val immediateCfg = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("sqAiVariantConfirmSets" to 1.0))
        val immediate = SquatVariantPolicy.decide(
            currentSetId = 1L,
            currentRecordedAtMs = t0,
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "SSB",
            otherSquatSets = emptyList(),
            thresholds = immediateCfg
        )
        assertEquals(LiftVariant.SSB, immediate.finalVariant)
        assertNull(immediate.suggestedVariant)

        val threeCfg = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("sqAiVariantConfirmSets" to 3.0))
        val onlyTwo = SquatVariantPolicy.decide(
            currentSetId = 2L,
            currentRecordedAtMs = t0 + minMs(5),
            currentVariant = LiftVariant.HIGH_BAR,
            userPinnedVariant = false,
            modelDetectedVariantRaw = "SSB",
            otherSquatSets = listOf(SquatVariantHistoryRef(1L, t0, LiftVariant.HIGH_BAR, false, LiftVariant.SSB)),
            thresholds = threeCfg
        )
        assertEquals(LiftVariant.HIGH_BAR, onlyTwo.finalVariant)
        assertEquals(LiftVariant.SSB, onlyTwo.suggestedVariant)
    }

    @Test
    fun `VAR-4 unpicked squat withholds phone guess from kinematic JSON and prompt while picked squats and other lifts send it`() {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 1)
        )
        val loc = SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT)
        val reps = loc.stateMachineSnapshot.completedReps
        val ruleEval = RulesEngine.evaluateSet(reps, LiftType.BACK_SQUAT, loc.nearSide, loc.scalePxPerCm)
        val mapping = RecordingTimeMapping(0L, 6_000L, RestCompressionTable.identity(6_000L))

        val unpickedPayload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.SSB,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = loc.nearSide,
            scalePxPerCm = loc.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = reps,
            ruleEvaluation = ruleEval,
            timeMapping = mapping,
            variantUserSelected = false
        )
        assertEquals(KinematicJsonBuilder.UNSPECIFIED_VARIANT_JSON, unpickedPayload.variant)
        val unpickedJson = KinematicJsonBuilder.buildJsonString(unpickedPayload)
        assertTrue(unpickedJson.contains("\"variant\":\"UNSPECIFIED\""))
        assertFalse(unpickedJson.contains("\"SSB\""))

        val unpickedPrompt = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = LiftType.BACK_SQUAT.displayName,
                variantDisplayName = unpickedPayload.variant,
                loadValue = 100.0,
                loadUnitsSymbol = "kg",
                targetReps = 1,
                lifterHeightCm = 175.0,
                experienceLevel = "INTERMEDIATE",
                coachNotes = "",
                sentClipDurationSec = 6.0,
                wasClipCappedTo90Sec = false,
                sampledFps = 8,
                kinematicJson = unpickedJson
            )
        )
        assertTrue(unpickedPrompt.contains("Lift: Back Squat (${GeminiDynamicPromptBuilder.UNSPECIFIED_VARIANT_PROMPT})"))
        assertFalse(unpickedPrompt.contains("Lift: Back Squat (SSB)"))

        // Explicitly picked squat sends the lifter's chosen variation
        val pickedPayload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.SSB,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = loc.nearSide,
            scalePxPerCm = loc.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = reps,
            ruleEvaluation = ruleEval,
            timeMapping = mapping,
            variantUserSelected = true
        )
        assertEquals(LiftVariant.SSB.name, pickedPayload.variant)

        // Non-squat lift still sends its variant even when not user-selected
        val dlPayload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = loc.nearSide,
            scalePxPerCm = loc.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = emptyList(),
            ruleEvaluation = RulesEngine.evaluateSet(emptyList(), LiftType.DEADLIFT, loc.nearSide, loc.scalePxPerCm),
            timeMapping = mapping,
            variantUserSelected = false
        )
        assertEquals(LiftVariant.CONVENTIONAL.name, dlPayload.variant)

        // Prompt static prefix tightens Box Squat and SSB instructions against rack attachments & occluded shoulders
        val prefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(prefix.contains("glutes/hamstrings actually touch or sit onto a plyo box"))
        assertTrue(prefix.contains("NEVER label a squat as a box squat because of rack attachments"))
        assertTrue(prefix.contains("Do NOT guess `SSB` when plates or the rack hide the shoulders and hands"))
    }
}

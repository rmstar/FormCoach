package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueArbiter
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.SquatDepthContext
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.NextSetFocusBuilder
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.SquatHipShiftNotMeasured
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_CUE3 (CUE-2, CUE-7, CUE-9, SQ-11, OP-8, BP-8, ADR 19):
 * Verifies directional asymmetry cues (spoken, pre-cached, overlay, and AI fallback preservation)
 * and the default-off on-device SQ-11 gate.
 */
class DirectionalAsymmetryAndHipShiftTest {

    private fun fault(id: String, measured: Double, severity: Int = 2) = DetectedFault(
        faultId = id,
        severity = severity,
        confidence = 0.9,
        phase = RepPhase.CONCENTRIC,
        startFrameIndex = 10,
        endFrameIndex = 20,
        startTimestampMs = 1_000L,
        endTimestampMs = 1_500L,
        measuredValue = measured,
        thresholdUsed = 3.5
    )

    private fun repEval(rep: Int, vararg faults: DetectedFault) = RepRuleEvaluation(
        repNumber = rep,
        counted = true,
        isFailedRep = false,
        faults = faults.toList(),
        notEvaluated = emptyList()
    )

    @Test
    fun `CUE-8 CUE-9 directional phrases obey word limits, are action-oriented, and are pre-cached`() {
        val cached = CueLibrary.allCacheablePhrases().toSet()
        val directional = listOf(
            "SQ-11" to CueLibrary.SQ11_SHIFT_LEFT_CUE,
            "SQ-11" to CueLibrary.SQ11_SHIFT_RIGHT_CUE,
            "OP-8" to CueLibrary.UNEVEN_PRESS_RIGHT_LAGGED_CUE,
            "BP-8" to CueLibrary.UNEVEN_PRESS_LEFT_LAGGED_CUE
        )
        for ((id, phrase) in directional) {
            assertTrue("Missing from SoundPool cache: $phrase", phrase in cached)
            assertTrue("Exceeds 12 words: $phrase", CueLibrary.countWords(phrase) <= 12)
            assertFalse("Must start with imperative action: $phrase", FaultDisplayNames.isSymptomOnlyCue(phrase, id))
            assertTrue("Must name left or right: $phrase", FaultDisplayNames.hasExplicitSide(phrase))
        }
        assertNull(CueLibrary.directionalBetweenRepCueFor("SQ-11", null))
        assertNull(CueLibrary.directionalBetweenRepCueFor("SQ-11", 0.0))
        assertNull(CueLibrary.directionalBetweenRepCueFor("SQ-11", Double.NaN))
        assertNull(CueLibrary.directionalBetweenRepCueFor("SQ-2", 20.0))
    }

    @Test
    fun `CueArbiter speaks and escalates directional SQ-11, OP-8, and BP-8 cues instead of generic text`() {
        val arbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A)
        val r1 = arbiter.onRepCompleted(2_000L, repEval(1, fault("SQ-11", +6.4)), true, true, 28.0, true)
        assertTrue(r1.shouldSpeak)
        assertEquals(CueLibrary.SQ11_SHIFT_LEFT_CUE, r1.textToSpeak)
        assertEquals(CueLibrary.SQ11_SHIFT_LEFT_CUE, r1.logEntry?.text)

        // Rep 2 consecutive repeat suppressed, but card text keeps right-shift direction
        val r2 = arbiter.onRepCompleted(5_000L, repEval(2, fault("SQ-11", -5.1)), true, true, 28.0, true)
        assertFalse(r2.shouldSpeak)
        assertEquals(CueLibrary.SQ11_SHIFT_RIGHT_CUE, r2.repCardCueText)

        // Rep 3 escalation keeps directional cue instead of falling back to generic tip
        val r3 = arbiter.onRepCompleted(8_000L, repEval(3, fault("SQ-11", -7.2)), true, true, 28.0, true)
        assertTrue(r3.shouldSpeak)
        assertEquals(CueLibrary.SQ11_SHIFT_RIGHT_CUE, r3.textToSpeak)

        // OP-8 and BP-8
        val pressArbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A)
        val op = pressArbiter.onRepCompleted(2_000L, repEval(1, fault("OP-8", +4.0)), true, true, 28.0, true)
        assertEquals(CueLibrary.UNEVEN_PRESS_RIGHT_LAGGED_CUE, op.textToSpeak)
        val bp = pressArbiter.onRepCompleted(5_000L, repEval(2, fault("BP-8", -4.0)), true, true, 28.0, true)
        assertEquals(CueLibrary.UNEVEN_PRESS_LEFT_LAGGED_CUE, bp.textToSpeak)
    }

    @Test
    fun `FaultDisplayNames preserves directional AI cues when measuredValue is null and computes sign consensus`() {
        val aiCue = "Push harder through your right heel, hips shifted left out of the hole."
        assertEquals(aiCue, FaultDisplayNames.directionalCueFor("SQ-11", null, aiCue))
        assertEquals(
            "Push evenly through both feet so your hips stay centered.",
            FaultDisplayNames.directionalCueFor("SQ-11", null, "Drive evenly through both feet.")
        )
        assertEquals(CueLibrary.SQ11_SHIFT_LEFT_CUE, FaultDisplayNames.directionalCueFor("SQ-11", +5.5, null))
        assertEquals(CueLibrary.SQ11_SHIFT_RIGHT_CUE, FaultDisplayNames.directionalCueFor("SQ-11", -5.5, null))
        assertEquals(CueLibrary.UNEVEN_PRESS_RIGHT_LAGGED_CUE, FaultDisplayNames.directionalCueFor("BP-8", +3.0, null))
        assertEquals(CueLibrary.UNEVEN_PRESS_LEFT_LAGGED_CUE, FaultDisplayNames.directionalCueFor("OP-8", -3.0, null))
        assertEquals(
            "Drive your left hand faster to keep the bar level.",
            FaultDisplayNames.directionalCueFor("OP-8", null, "Drive your left hand faster to keep the bar level.")
        )

        // Consensus: same sign -> max-abs; mixed sign or empty -> null
        assertEquals(8.5, FaultDisplayNames.consensusSignedValue(listOf(4.2, null, 8.5, 0.0))!!, 1e-9)
        assertEquals(-7.1, FaultDisplayNames.consensusSignedValue(listOf(-3.0, -7.1))!!, 1e-9)
        assertNull(FaultDisplayNames.consensusSignedValue(listOf(+6.0, -4.0)))
        assertNull(FaultDisplayNames.consensusSignedValue(listOf(null, 0.0, Double.NaN)))

        // Trigger-value parsing for Voice Cues dialog
        assertEquals(13.56, FaultDisplayNames.parseMeasuredValueFromTriggerValues("measured=13.56, threshold=3.5")!!, 1e-9)
        assertEquals(-7.36, FaultDisplayNames.parseMeasuredValueFromTriggerValues("measured=-7.36")!!, 1e-9)
        assertNull(FaultDisplayNames.parseMeasuredValueFromTriggerValues("rep=2, pose_seen=0.41"))
    }

    @Test
    fun `NextSetFocusBuilder and RepAnnotationBuilder forward measuredValue and preserve AI side`() {
        val measuredIssue = CoachReportIssueDto(
            id = "SQ-11",
            title = "Hips shifted to one side",
            severity = 2,
            source = IssueSource.MEASURED,
            confidence = 0.9,
            reps = listOf(1, 2),
            timestamps = listOf(IssueTimestampRangeDto(1.0, 2.0)),
            whatISee = "Hips shifted.",
            whyItMatters = "Uneven loading.",
            correctionCue = "Drive evenly through both feet.",
            drill = "Paused squats"
        )
        val focusMeasured = NextSetFocusBuilder.build(
            issues = listOf(measuredIssue),
            nextSetFocus = null,
            countedRepCount = 3,
            measuredValuesByFaultId = mapOf("SQ-11" to +6.0)
        )
        assertEquals(CueLibrary.SQ11_SHIFT_LEFT_CUE, focusMeasured.single().action)
        assertTrue(focusMeasured.single().context!!.contains("left side"))

        // Visual AI issue ignores unrelated phone map and keeps AI's own explicit side
        val visualIssue = measuredIssue.copy(
            title = "Hips shifted right",
            correctionCue = "Push through your left foot, hips shifted right.",
            source = IssueSource.VISUAL
        )
        val focusVisual = NextSetFocusBuilder.build(
            issues = listOf(visualIssue),
            nextSetFocus = null,
            countedRepCount = 3,
            measuredValuesByFaultId = mapOf("SQ-11" to +6.0)
        )
        assertEquals("Push through your left foot, hips shifted right.", focusVisual.single().action)
        assertTrue(focusVisual.single().context!!.contains("right"))

        val phases = PhaseTimestamps(0L, 500L, 500L, 1_000L, 0L, 500L, 1_000L)
        val ann = RepAnnotationBuilder.build(
            faultId = "SQ-11",
            repFrames = emptyList(),
            phases = phases,
            currentFrame = null,
            faultMomentMs = 500L,
            nearSide = com.example.formcoach.core.pose.BodySide.LEFT,
            scalePxPerCm = 3.5,
            measuredValue = -5.4
        )
        assertEquals("Hips shifted toward your right side", ann.title)
        assertEquals(CueLibrary.SQ11_SHIFT_RIGHT_CUE, ann.cue)
    }

    @Test
    fun `ADR 19 sq11PhoneHipShiftEnabled defaults off, round-trips in Settings, updates prompt and hides stored drawings`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(0.0, defaults.sq11PhoneHipShiftEnabled, 1e-9)
        assertFalse(defaults.phoneMeasuresSquatHipShift)
        val desc = ThresholdConfig.DESCRIPTORS.single { it.key == "sq11PhoneHipShiftEnabled" }
        assertEquals("Back Squat", desc.section)
        assertEquals("ratio", desc.unit)
        val on = ThresholdConfig.fromMap(defaults.toMap() + ("sq11PhoneHipShiftEnabled" to 1.0))
        assertTrue(on.phoneMeasuresSquatHipShift)
        assertTrue(ThresholdConfig.fromMap(on.toMap()).phoneMeasuresSquatHipShift)

        // SquatHipShiftNotMeasured helpers
        assertTrue(SquatHipShiftNotMeasured.appliesTo(listOf(SquatHipShiftNotMeasured.ENTRY)))
        assertTrue(SquatHipShiftNotMeasured.appliesToStored(listOf("SQ-11:hip_shift_not_measured")))
        assertFalse(SquatHipShiftNotMeasured.appliesToStored(listOf("SQ-11:front_rear_view")))

        // Dynamic prompt includes SQUAT_HIP_SHIFT_NOT_MEASURED_LINE when off, omits when on
        val ctxOff = SquatDepthContext.forSet(LiftType.BACK_SQUAT, SquatDepthMode.PARALLEL, defaults)!!
        assertFalse(ctxOff.hipShiftMeasuredOnPhone)
        val promptOff = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = "Back Squat",
                variantDisplayName = "High Bar",
                loadValue = 255.0,
                loadUnitsSymbol = "lb",
                targetReps = 3,
                lifterHeightCm = 175.0,
                experienceLevel = "INTERMEDIATE",
                coachNotes = "",
                sentClipDurationSec = 25.0,
                wasClipCappedTo90Sec = false,
                sampledFps = 8,
                kinematicJson = "{}",
                squatDepth = ctxOff
            )
        )
        assertTrue(promptOff.contains(GeminiDynamicPromptBuilder.SQUAT_HIP_SHIFT_NOT_MEASURED_LINE))

        val ctxOn = SquatDepthContext.forSet(LiftType.BACK_SQUAT, SquatDepthMode.PARALLEL, on)!!
        assertTrue(ctxOn.hipShiftMeasuredOnPhone)
        val promptOn = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = "Back Squat",
                variantDisplayName = "High Bar",
                loadValue = 255.0,
                loadUnitsSymbol = "lb",
                targetReps = 3,
                lifterHeightCm = 175.0,
                experienceLevel = "INTERMEDIATE",
                coachNotes = "",
                sentClipDurationSec = 25.0,
                wasClipCappedTo90Sec = false,
                sampledFps = 8,
                kinematicJson = "{}",
                squatDepth = ctxOn
            )
        )
        assertFalse(promptOn.contains(GeminiDynamicPromptBuilder.SQUAT_HIP_SHIFT_NOT_MEASURED_LINE))

        // Static prefix instructs explicit LEFT or RIGHT on asymmetry faults
        val prefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(prefix.contains("LEFT or RIGHT side explicitly"))

        // Stored non-visual SQ-11 overlay is stripped while off, kept when on
        val synth = com.example.formcoach.core.dev.SyntheticLiftGenerator.generateRawFrames(
            com.example.formcoach.core.dev.SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                repCount = 1,
                cameraViewAngle = com.example.formcoach.core.pose.CameraViewAngle.FRONT_REAR,
                injectedFaults = listOf(com.example.formcoach.core.dev.FaultInjection("SQ-11", 6.0))
            )
        )
        val bottom = synth.maxBy { it.imageLandmark(com.example.formcoach.core.pose.LandmarkIndex.LEFT_HIP).y }
        val stored = FaultEvidenceCalculator.compute(
            faultId = "SQ-11",
            currentFrame = bottom,
            nearSide = com.example.formcoach.core.pose.BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = com.example.formcoach.core.pose.CameraViewAngle.FRONT_REAR
        )
        assertTrue(stored.arrows.isNotEmpty())
        assertTrue(FaultEvidenceCalculator.presentable(stored, defaults).arrows.isEmpty())
        assertEquals(stored.arrows.size, FaultEvidenceCalculator.presentable(stored, on).arrows.size)
    }

    @Test
    fun `M_CUE4 CueArbiter routes directional DL-1 setup, between-rep, and 3rd-rep escalation plus OP-3 bent elbows`() {
        val dlArbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A)
        val backSetup = dlArbiter.onSetupEvaluated(1_000L, listOf(fault("DL-1", -5.03)), true, 28.0, true)
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_LIVE_CUE, backSetup.textToSpeak)

        val fwdSetup = dlArbiter.onSetupEvaluated(5_000L, listOf(fault("DL-1", +6.4)), true, 28.0, true)
        assertEquals(CueLibrary.DL1_TOO_FAR_FORWARD_LIVE_CUE, fwdSetup.textToSpeak)

        val r1 = dlArbiter.onRepCompleted(8_000L, repEval(1, fault("DL-1", -5.03)), true, true, 28.0, true)
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE, r1.textToSpeak)
        val r2 = dlArbiter.onRepCompleted(11_000L, repEval(2, fault("DL-1", -5.2)), true, true, 28.0, true)
        assertFalse(r2.shouldSpeak)
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE, r2.repCardCueText)
        val r3 = dlArbiter.onRepCompleted(14_000L, repEval(3, fault("DL-1", -5.4)), true, true, 28.0, true)
        assertTrue(r3.shouldSpeak)
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_TIP, r3.textToSpeak)

        val mutedArbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A, mutedFaultIds = setOf("DL-1"))
        val mutedSetup = mutedArbiter.onSetupEvaluated(1_000L, listOf(fault("DL-1", -5.03)), true, 28.0, true)
        assertFalse(mutedSetup.shouldSpeak)
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_LIVE_CUE, mutedSetup.repCardCueText)

        val opArbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A)
        val op1 = opArbiter.onRepCompleted(2_000L, repEval(1, fault("OP-3", 150.0)), true, true, 28.0, true)
        assertEquals(CueLibrary.OP3_BENT_ELBOWS_BETWEEN_REP_CUE, op1.textToSpeak)
        opArbiter.onRepCompleted(5_000L, repEval(2, fault("OP-3", 148.0)), true, true, 28.0, true)
        val op3 = opArbiter.onRepCompleted(8_000L, repEval(3, fault("OP-3", 152.0)), true, true, 28.0, true)
        assertEquals(CueLibrary.OP3_BENT_ELBOWS_TIP, op3.textToSpeak)
    }

    @Test
    fun `M_CUE4 NextSetFocusBuilder uses measuredValue for BOTH and visualCoachingGuideFor is directional and split`() {
        val bothIssue = CoachReportIssueDto(
            id = "DL-1",
            title = "Bar over midfoot",
            severity = 2,
            source = IssueSource.BOTH,
            confidence = 0.9,
            reps = listOf(3),
            timestamps = listOf(IssueTimestampRangeDto(1.0, 2.0)),
            whatISee = "Bar started behind mid-foot.",
            whyItMatters = "Shifts balance.",
            correctionCue = "Roll the bar back.",
            drill = "Setup checks"
        )
        val focusBoth = NextSetFocusBuilder.build(
            issues = listOf(bothIssue),
            nextSetFocus = null,
            countedRepCount = 3,
            measuredValuesByFaultId = mapOf("DL-1" to -5.03)
        )
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE, focusBoth.single().action)
        assertTrue(focusBoth.single().context!!.contains("behind mid-foot"))

        // Directional greenHowToFix
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("SQ-11", +6.0).greenHowToFix.contains("right foot"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("SQ-11", -6.0).greenHowToFix.contains("left foot"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("BP-8", +3.0).greenHowToFix.contains("right arm"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("BP-8", -3.0).greenHowToFix.contains("left arm"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-8", +3.0).greenHowToFix.contains("right arm"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-8", -3.0).greenHowToFix.contains("left arm"))

        // Split visual guides
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("SQ-7").redWhatHappened.contains("forward and back"))
        assertFalse(FaultDisplayNames.visualCoachingGuideFor("BP-2").redWhatHappened.contains("wrist", ignoreCase = true))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("BP-6").redWhatHappened.contains("Wrists bent backward"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-4").redWhatHappened.contains("Elbows dropped behind"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-6").greenHowToFix.contains("front shoulders"))
    }
}

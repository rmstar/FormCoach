package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.gemini.SquatDepthContext
import com.example.formcoach.core.live.FormCueGate
import com.example.formcoach.core.live.LiveCheckNotes
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.NotEvaluatedReason
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.state.LocalizedSetResult
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepKeyframe
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * M_DEPTH2: while the phone does not measure squat depth (DPT-1, the default), a squat rep is neither flagged nor
 * passed for depth, the AI review is sent no depth reading and is told the lifter's standard (DPT-3), nothing is
 * drawn or praised from the reading (DPT-4), and each keyframe carries the label of its own moment (GEM-3).
 */
class SquatDepthNotMeasuredTest {

    private val off = ThresholdConfig.DEFAULTS
    private val on = PHONE_DEPTH_ON
    private val json = Json { ignoreUnknownKeys = true }

    private class Analysed(val spec: SyntheticSetSpec, val localized: LocalizedSetResult) {
        val reps: List<SegmentedRep> get() = localized.stateMachineSnapshot.completedReps
    }

    private fun analyse(spec: SyntheticSetSpec) = Analysed(
        spec,
        SetLocalizer.localizeAndSegment(
            rawFrames = SyntheticLiftGenerator.generateRawFrames(spec),
            liftType = spec.liftType,
            profileHeightCm = spec.anthropometry.heightCm,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
    )

    private fun evaluate(
        a: Analysed,
        thresholds: ThresholdConfig,
        mode: SquatDepthMode = SquatDepthMode.PARALLEL,
        variant: LiftVariant = a.spec.variant,
        view: CameraViewAngle = a.spec.cameraViewAngle,
        reps: List<SegmentedRep> = a.reps
    ): SetRuleEvaluation = RulesEngine.evaluateSet(
        reps = reps,
        liftType = a.spec.liftType,
        nearSide = a.localized.nearSide,
        scalePxPerCm = a.localized.scalePxPerCm,
        profileHeightCm = a.spec.anthropometry.heightCm,
        squatDepthMode = mode,
        thresholds = thresholds,
        variant = variant,
        cameraViewAngle = view
    )

    /**
     * A squat set that is short of the Competition standard on every rep (hip 0.5 cm below the knee, 2 cm asked)
     * and comes up hips first on every rep.
     */
    private val highSquat = SyntheticSetSpec(
        liftType = LiftType.BACK_SQUAT,
        repCount = 3,
        injectedFaults = listOf(FaultInjection("SQ-1", 0.5), FaultInjection("SQ-2", 1.75))
    )

    private fun depthEntries(eval: SetRuleEvaluation) = eval.repEvaluations.map { r -> r.notEvaluated.filter { it.faultId == "SQ-1" } }

    // ---- DPT-1: the switch, and the rule ----

    @Test
    fun `DPT-1 the switch is a named threshold, off by default, listed with the squat's settings and kept through a save`() {
        assertEquals(0.0, off.sq1PhoneDepthEnabled, 1e-9)
        assertFalse(off.phoneMeasuresSquatDepth)
        assertTrue(on.phoneMeasuresSquatDepth)
        val descriptor = ThresholdConfig.DESCRIPTORS.single { it.key == "sq1PhoneDepthEnabled" }
        assertEquals("Back Squat", descriptor.section)
        assertEquals(0.0, descriptor.defaultValue, 1e-9)
        // What the Threshold Editor does: one press of "+0.5" switches it on, and the value survives the round trip
        val pressedOnce = ThresholdConfig.fromMap(off.toMap() + ("sq1PhoneDepthEnabled" to off.getValue("sq1PhoneDepthEnabled") + 0.5))
        assertTrue(pressedOnce.phoneMeasuresSquatDepth)
        assertEquals(0.5, ThresholdConfig.fromMap(pressedOnce.toMap()).sq1PhoneDepthEnabled, 1e-9)
        assertFalse(ThresholdConfig.fromMap(off.toMap() + ("sq1PhoneDepthEnabled" to 0.49)).phoneMeasuresSquatDepth)
        // Nothing else differs between the two configurations used in these tests
        assertEquals(off.toMap() - "sq1PhoneDepthEnabled", on.toMap() - "sq1PhoneDepthEnabled")
    }

    @Test
    fun `DPT-1 by default no squat rep is flagged for depth and every rep says depth was not measured`() {
        val a = analyse(highSquat)
        assertEquals(3, a.reps.count { it.counted })
        for (mode in SquatDepthMode.entries) {
            for (variant in LiftVariant.entries.filter { it.liftType == LiftType.BACK_SQUAT }) {
                for (view in CameraViewAngle.entries) {
                    val eval = evaluate(a, off, mode = mode, variant = variant, view = view)
                    val where = "$mode $variant $view"
                    assertTrue("$where: no depth flag", eval.repEvaluations.none { r -> r.faults.any { it.faultId == "SQ-1" } })
                    assertTrue("$where: no set-level depth flag", eval.setLevelFaults.none { it.faultId == "SQ-1" })
                    assertEquals(
                        "$where: every rep carries exactly the not-measured entry",
                        List(3) { listOf(SquatDepthNotMeasured.ENTRY) },
                        depthEntries(eval)
                    )
                    assertTrue(eval.repEvaluations.all { SquatDepthNotMeasured.appliesTo(it.notEvaluated) })
                }
            }
        }
        assertEquals("SQ-1:depth_not_measured", SquatDepthNotMeasured.STORED_ENTRY)
        assertTrue(SquatDepthNotMeasured.appliesToStored(listOf("SQ-4:occlusion", "SQ-1:depth_not_measured")))
        assertFalse(SquatDepthNotMeasured.appliesToStored(listOf("SQ-1:occlusion", "SQ-1:oblique_view")))
    }

    @Test
    fun `Section 15 with the reading switched on a set with one deliberately high rep is flagged only on that rep`() {
        val a = analyse(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, injectedFaults = listOf(FaultInjection("SQ-1", -6.0, setOf(2))))
        )
        val flagged = evaluate(a, on, mode = SquatDepthMode.COMPETITION).repEvaluations.map { r -> r.faults.any { it.faultId == "SQ-1" } }
        assertEquals(listOf(false, true, false), flagged)
        // The same set by default: the high rep is not flagged, and no rep is passed either
        val byDefault = evaluate(a, off, mode = SquatDepthMode.COMPETITION)
        assertTrue(byDefault.repEvaluations.none { r -> r.faults.any { it.faultId == "SQ-1" } })
        assertTrue(byDefault.repEvaluations.all { SquatDepthNotMeasured.appliesTo(it.notEvaluated) })
    }

    @Test
    fun `DPT-1 the switch changes nothing but depth, and nothing at all on the other lifts`() {
        val a = analyse(highSquat)
        val with = evaluate(a, on, mode = SquatDepthMode.COMPETITION)
        val without = evaluate(a, off, mode = SquatDepthMode.COMPETITION)
        assertTrue("fixture: with the reading on every rep is flagged high", with.repEvaluations.all { r -> r.faults.any { it.faultId == "SQ-1" } })
        assertTrue("fixture: every rep comes up hips first", without.repEvaluations.all { r -> r.faults.any { it.faultId == "SQ-2" } })
        for ((w, wo) in with.repEvaluations.zip(without.repEvaluations)) {
            assertEquals("rep ${w.repNumber}: the other flags", w.faults.filter { it.faultId != "SQ-1" }, wo.faults)
            assertEquals(
                "rep ${w.repNumber}: the other not-evaluated entries",
                w.notEvaluated.filter { it.faultId != "SQ-1" },
                wo.notEvaluated.filter { it.faultId != "SQ-1" }
            )
        }
        assertEquals(with.setLevelFaults, without.setLevelFaults)

        for (lift in LiftType.entries.filter { it != LiftType.BACK_SQUAT }) {
            val other = analyse(SyntheticSetSpec(liftType = lift, repCount = 2))
            assertEquals("$lift", evaluate(other, on), evaluate(other, off))
            assertTrue("$lift carries no depth entry", evaluate(other, off).repEvaluations.none { r -> r.notEvaluated.any { it.faultId == "SQ-1" } })
        }
    }

    private fun SegmentedRep.withHipsAndKneesHiddenAtTheBottom(): SegmentedRep {
        val bottom = phaseTimestamps.bottomMs ?: phaseTimestamps.midPointMs
        val hidden = setOf(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP, LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE).map { it.index }.toSet()
        return copy(
            frames = frames.map { f ->
                if (abs(f.timestampMs - bottom) > 250L) {
                    f
                } else {
                    f.copy(
                        imageLandmarks = f.imageLandmarks.mapIndexed { i, lm -> if (i in hidden) lm.copy(visibility = 0.1) else lm },
                        worldLandmarks = f.worldLandmarks.mapIndexed { i, lm -> if (i in hidden) lm.copy(visibility = 0.1) else lm }
                    )
                }
            }
        )
    }

    @Test
    fun `CUE-7 a rep whose hip and knee were hidden at the bottom still tells the confidence gate so`() {
        val a = analyse(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2))
        val hiddenOnRep1 = listOf(a.reps[0].withHipsAndKneesHiddenAtTheBottom(), a.reps[1])
        val occlusion = NotEvaluatedReason("SQ-1", "occlusion")
        // With the reading on, as before: the depth check reports that it could not see
        val with = evaluate(a, on, reps = hiddenOnRep1)
        assertEquals(listOf(listOf(occlusion), emptyList()), depthEntries(with))
        // By default: not measured on both reps, and the hidden rep still reports that the camera lost the hip and knee
        val without = evaluate(a, off, reps = hiddenOnRep1)
        assertEquals(listOf(listOf(SquatDepthNotMeasured.ENTRY, occlusion), listOf(SquatDepthNotMeasured.ENTRY)), depthEntries(without))
        // From an angled view the depth check never looked, in either state, so it reports no lost joints
        assertEquals(
            List(2) { listOf(SquatDepthNotMeasured.ENTRY) },
            depthEntries(evaluate(a, off, view = CameraViewAngle.OBLIQUE, reps = hiddenOnRep1))
        )
    }

    // ---- DPT-3 / Section 9.4: the kinematic JSON ----

    private fun kinematicReps(a: Analysed, thresholds: ThresholdConfig) = json.parseToJsonElement(
        KinematicJsonBuilder.buildJsonString(
            KinematicJsonBuilder.buildPayload(
                liftType = a.spec.liftType,
                variant = a.spec.variant,
                load = null,
                units = LoadUnits.LB,
                nearSide = a.localized.nearSide,
                scalePxPerCm = a.localized.scalePxPerCm,
                poseFpsStats = PoseFpsStats(30.0, 27.0),
                segmentedReps = a.reps,
                ruleEvaluation = evaluate(a, thresholds, mode = SquatDepthMode.COMPETITION),
                timeMapping = RecordingTimeMapping(
                    actualSyncTrimStartMs = 0L,
                    storedClipDurationMs = 30_000L,
                    restCompressionTable = RestCompressionTable.identity(30_000L)
                ),
                thresholds = thresholds
            )
        )
    ).jsonObject.getValue("reps").jsonArray.map { it.jsonObject }

    @Test
    fun `DPT-3 the kinematic JSON carries no depth flag and no depth number while depth is not measured`() {
        val a = analyse(highSquat)
        val reps = kinematicReps(a, off)
        assertEquals(3, reps.size)
        for (rep in reps) {
            assertEquals("no depth number", JsonNull, rep.getValue("key_angles").jsonObject.getValue("squat_depth_relative_to_knee_cm"))
            assertTrue("no depth flag", rep.getValue("fault_flags").jsonArray.none { it.jsonObject.getValue("fault_id").jsonPrimitive.content == "SQ-1" })
            assertTrue(
                "depth listed as not evaluated, with the reason",
                rep.getValue("not_evaluated").jsonArray.any {
                    it.jsonObject.getValue("fault_id").jsonPrimitive.content == "SQ-1" &&
                        it.jsonObject.getValue("reason").jsonPrimitive.content == "depth_not_measured"
                }
            )
        }
        assertTrue("the other flags are still sent", reps[1].getValue("fault_flags").jsonArray.any { it.jsonObject.getValue("fault_id").jsonPrimitive.content == "SQ-2" })
        // With the reading switched on the number and the flag are there, as before
        val withReading = kinematicReps(a, on)
        for (rep in withReading) {
            assertTrue(rep.getValue("key_angles").jsonObject.getValue("squat_depth_relative_to_knee_cm") != JsonNull)
            assertTrue(rep.getValue("fault_flags").jsonArray.any { it.jsonObject.getValue("fault_id").jsonPrimitive.content == "SQ-1" })
        }
        // Everything but depth is the same in both
        fun withoutDepth(rep: kotlinx.serialization.json.JsonObject) = rep.toMutableMap().apply {
            put("key_angles", kotlinx.serialization.json.JsonObject(getValue("key_angles").jsonObject - "squat_depth_relative_to_knee_cm"))
            put("fault_flags", kotlinx.serialization.json.JsonArray(getValue("fault_flags").jsonArray.filter { it.jsonObject.getValue("fault_id").jsonPrimitive.content != "SQ-1" }))
            put("not_evaluated", kotlinx.serialization.json.JsonArray(getValue("not_evaluated").jsonArray.filter { it.jsonObject.getValue("fault_id").jsonPrimitive.content != "SQ-1" }))
        }
        assertEquals(withReading.map { withoutDepth(it) }, reps.map { withoutDepth(it) })
    }

    // ---- DPT-3 / GEM-2: what the review is told about depth ----

    private fun requestText(lift: LiftType, depth: SquatDepthContext?, addendum: String? = null) = GeminiDynamicPromptBuilder.buildUserContextText(
        GeminiDynamicPromptParams(
            liftDisplayName = lift.displayName,
            variantDisplayName = "HIGH_BAR",
            loadValue = null,
            loadUnitsSymbol = "lb",
            targetReps = 3,
            lifterHeightCm = 175.0,
            experienceLevel = "INTERMEDIATE",
            coachNotes = "",
            sentClipDurationSec = 20.0,
            wasClipCappedTo90Sec = false,
            sampledFps = 8,
            kinematicJson = "{\"lift\":\"KINEMATIC-JSON-STANDS-HERE\"}",
            customPromptAddendum = addendum,
            squatDepth = depth
        )
    )

    @Test
    fun `DPT-3 a squat request says depth was not measured, states the Parallel standard and rules out depth praise`() {
        val text = requestText(LiftType.BACK_SQUAT, SquatDepthContext(SquatDepthMode.PARALLEL, measuredOnPhone = false), addendum = "ADDENDUM-STANDS-HERE")
        val header = text.indexOf(GeminiDynamicPromptBuilder.SQUAT_DEPTH_HEADER)
        assertTrue("the depth section comes after the kinematic JSON", header > text.indexOf("KINEMATIC-JSON-STANDS-HERE"))
        assertTrue("and before a developer addendum and the closing instruction", header < text.indexOf("ADDENDUM-STANDS-HERE"))
        assertTrue(text.indexOf("ADDENDUM-STANDS-HERE") < text.indexOf("Return ONLY valid JSON"))
        assertEquals("stated once", 1, Regex(Regex.escape(GeminiDynamicPromptBuilder.SQUAT_DEPTH_HEADER)).findAll(text).count())
        assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NOT_MEASURED_LINE))
        assertTrue(text.contains("The phone did NOT measure squat depth on this set."))
        assertTrue(text.contains("Do not work depth out from the joint angles in the JSON"))
        assertTrue(
            text.contains(
                "The lifter's depth standard is PARALLEL: a rep is deep enough when, at its lowest point, the hip crease is " +
                    "level with the top of the knee or lower."
            )
        )
        assertTrue(text.contains("Report `SQ-1` (with `source` = `visual`) only for reps where the hip crease clearly stays above the top of the knee"))
        assertTrue(text.contains("If every rep is deep enough, do not report `SQ-1`."))
        assertTrue(text.contains("On a box squat the box sets the depth instead: report `SQ-1` only for reps where the lifter clearly does not touch the box."))
        assertTrue(text.contains("If the hips or knees are hidden at the bottom of a rep so that its depth cannot be judged, do not report `SQ-1`"))
        assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NO_PRAISE_LINE))
        assertTrue(text.contains("Do not praise squat depth, and do not say that depth was reached, anywhere in the report"))
        assertFalse(text.contains("COMPETITION"))
    }

    @Test
    fun `DPT-3 the Competition standard is stated as clearly below the top of the knee`() {
        val text = requestText(LiftType.BACK_SQUAT, SquatDepthContext(SquatDepthMode.COMPETITION, measuredOnPhone = false))
        assertTrue(
            text.contains(
                "The lifter's depth standard is COMPETITION: a rep is deep enough when, at its lowest point, the hip crease is " +
                    "clearly below the top of the knee."
            )
        )
        assertTrue(text.contains("only for reps where the hip crease clearly does not get below the top of the knee"))
        assertFalse(text.contains("PARALLEL"))
        assertFalse(text.contains("clearly stays above the top of the knee"))
        assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NO_PRAISE_LINE))
    }

    @Test
    fun `GEM-2 with the reading switched on the request states the standard and nothing else about depth`() {
        for (mode in SquatDepthMode.entries) {
            val text = requestText(LiftType.BACK_SQUAT, SquatDepthContext(mode, measuredOnPhone = true))
            assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_HEADER))
            assertTrue(text.contains(GeminiDynamicPromptBuilder.squatDepthStandardSentence(mode) + " On a box squat the box sets the depth instead."))
            assertFalse(text.contains("did NOT measure"))
            assertFalse(text.contains("Do not praise squat depth"))
            assertFalse(text.contains("only for reps where"))
        }
    }

    @Test
    fun `DPT-3 nothing about depth is added to the request of another lift`() {
        for (lift in LiftType.entries) {
            val context = SquatDepthContext.forSet(lift, SquatDepthMode.PARALLEL, off)
            if (lift == LiftType.BACK_SQUAT) {
                assertEquals(
                    SquatDepthContext(
                        SquatDepthMode.PARALLEL,
                        measuredOnPhone = false,
                        heelsMeasuredOnPhone = false,
                        lockoutMeasuredOnPhone = false,
                        hipShiftMeasuredOnPhone = false
                    ),
                    context
                )
                assertEquals(
                    SquatDepthContext(
                        SquatDepthMode.COMPETITION,
                        measuredOnPhone = true,
                        heelsMeasuredOnPhone = false,
                        lockoutMeasuredOnPhone = false,
                        hipShiftMeasuredOnPhone = false
                    ),
                    SquatDepthContext.forSet(lift, SquatDepthMode.COMPETITION, on)
                )
            } else {
                assertNull("$lift", context)
                assertNull("$lift", SquatDepthContext.forSet(lift, SquatDepthMode.COMPETITION, on))
                val text = requestText(lift, context)
                assertFalse("$lift", text.contains("SQUAT DEPTH"))
                assertFalse("$lift", text.contains("depth standard"))
            }
        }
    }

    // ---- GEM-3: each keyframe carries the label of its own moment ----

    @Test
    fun `GEM-3 on a lift with a bottom the picture taken at the bottom is the one labelled as the bottom`() {
        // A squat or bench rep: the way up starts shortly after the bottom
        val rep = PhaseTimestamps(repStartMs = 2_633, concentricStartMs = 5_367, midPointMs = 5_267, lockoutMs = 6_567, eccentricStartMs = 3_933, bottomMs = 5_267, repEndMs = 6_567)
        assertEquals(
            listOf(
                RepKeyframe(RepKeyframe.SETUP_START, 2_633),
                RepKeyframe(RepKeyframe.MID_POINT_OR_BOTTOM, 5_267),
                RepKeyframe(RepKeyframe.EARLY_CONCENTRIC, 5_567),
                RepKeyframe(RepKeyframe.LOCKOUT, 6_567)
            ),
            rep.keyframes()
        )
        assertEquals("the instants themselves are unchanged", listOf(2_633L, 5_267L, 5_567L, 6_567L), rep.keyframeInstantsMs())

        // The way up found before the bottom (a real case: Dec 13 10:35 PM, rep 1): still each its own label
        val early = PhaseTimestamps(repStartMs = 4_100, concentricStartMs = 6_067, midPointMs = 6_300, lockoutMs = 7_900, eccentricStartMs = 4_900, bottomMs = 6_300, repEndMs = 7_900)
        assertEquals(
            listOf(
                RepKeyframe(RepKeyframe.SETUP_START, 4_100),
                RepKeyframe(RepKeyframe.EARLY_CONCENTRIC, 6_267),
                RepKeyframe(RepKeyframe.MID_POINT_OR_BOTTOM, 6_300),
                RepKeyframe(RepKeyframe.LOCKOUT, 7_900)
            ),
            early.keyframes()
        )

        // A deadlift counted from the top (SEG-8): the way up starts at the bottom
        val fromTop = PhaseTimestamps(repStartMs = 1_000, concentricStartMs = 2_500, midPointMs = 2_500, lockoutMs = 4_000, eccentricStartMs = 1_000, bottomMs = 2_500, repEndMs = 4_000)
        assertEquals(RepKeyframe(RepKeyframe.MID_POINT_OR_BOTTOM, 2_500), fromTop.keyframes()[1])
        assertEquals(RepKeyframe(RepKeyframe.EARLY_CONCENTRIC, 2_700), fromTop.keyframes()[2])

        // A lift without a bottom (deadlift from the floor, overhead press): the order and labels it always had
        val noBottom = PhaseTimestamps(repStartMs = 1_000, concentricStartMs = 1_200, midPointMs = 1_900, lockoutMs = 2_600, eccentricStartMs = 2_900, repEndMs = 4_000)
        assertEquals(
            listOf(
                RepKeyframe(RepKeyframe.SETUP_START, 1_000),
                RepKeyframe(RepKeyframe.EARLY_CONCENTRIC, 1_350),
                RepKeyframe(RepKeyframe.MID_POINT_OR_BOTTOM, 1_900),
                RepKeyframe(RepKeyframe.LOCKOUT, 2_600)
            ),
            noBottom.keyframes()
        )
        assertEquals(listOf("setup_start", "early_concentric", "mid_point_or_bottom", "lockout"), noBottom.keyframes().map { it.label })
    }

    @Test
    fun `GEM-3 on segmented squat and bench reps the bottom label sits on the bottom, and the other lifts are unchanged`() {
        for (lift in listOf(LiftType.BACK_SQUAT, LiftType.BENCH_PRESS)) {
            val reps = analyse(SyntheticSetSpec(liftType = lift, repCount = 3)).reps.filter { it.counted }
            assertEquals(3, reps.size)
            for (rep in reps) {
                val bottom = rep.phaseTimestamps.bottomMs
                assertNotNull("$lift reps have a bottom", bottom)
                val frames = rep.phaseTimestamps.keyframes()
                assertEquals("$lift rep ${rep.repNumber}", listOf(bottom), frames.filter { it.label == RepKeyframe.MID_POINT_OR_BOTTOM }.map { it.timestampMs })
                assertEquals("in time order", frames.map { it.timestampMs }.sorted(), frames.map { it.timestampMs })
                assertEquals(RepKeyframe.SETUP_START, frames.first().label)
                assertEquals(RepKeyframe.LOCKOUT, frames.last().label)
                val wayUp = frames.single { it.label == RepKeyframe.EARLY_CONCENTRIC }
                assertEquals(minOf(rep.phaseTimestamps.concentricStartMs + 200L, rep.phaseTimestamps.lockoutMs), wayUp.timestampMs)
            }
        }
        for (lift in listOf(LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS)) {
            for (rep in analyse(SyntheticSetSpec(liftType = lift, repCount = 2)).reps.filter { it.counted }) {
                assertNull("$lift reps have no bottom", rep.phaseTimestamps.bottomMs)
                assertEquals(listOf("setup_start", "early_concentric", "mid_point_or_bottom", "lockout"), rep.phaseTimestamps.keyframes().map { it.label })
                assertEquals(rep.phaseTimestamps.midPointMs, rep.phaseTimestamps.keyframes()[2].timestampMs)
            }
        }
    }

    // ---- DPT-4: nothing is drawn or praised from the reading ----

    @Test
    fun `DPT-4 no depth drawing is made while depth is not measured, from any view`() {
        val a = analyse(highSquat)
        val rep = a.reps.first { it.counted }
        val bottom = rep.phaseTimestamps.bottomMs!!
        val bottomFrame = rep.frames.minBy { abs(it.timestampMs - bottom) }
        for (view in CameraViewAngle.entries) {
            val annotation = RepAnnotationBuilder.build(
                "SQ-1", rep.frames, rep.phaseTimestamps, bottomFrame, bottom, a.localized.nearSide, a.localized.scalePxPerCm, off,
                measuredValue = -6.0, thresholdUsed = 0.0, cameraViewAngle = view
            )
            assertEquals("$view", RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON, annotation.hiddenReason)
            assertFalse(annotation.hasDrawing)
            assertNull("no number", annotation.metricsText)
            assertTrue(annotation.segments.isEmpty() && annotation.texts.isEmpty())
            assertTrue("the issue keeps its title and cue", annotation.title.isNotBlank() && !annotation.cue.isNullOrBlank())
        }
        // The squat's other drawings are untouched
        val hipsFirst = RepAnnotationBuilder.build(
            "SQ-2", rep.frames, rep.phaseTimestamps, bottomFrame, bottom, a.localized.nearSide, a.localized.scalePxPerCm, off
        )
        assertNull(hipsFirst.hiddenReason)

        val spec = FaultEvidenceCalculator.compute(
            faultId = "SQ-1", currentFrame = bottomFrame, nearSide = a.localized.nearSide, scalePxPerCm = a.localized.scalePxPerCm,
            thresholds = off, rep = rep, issueTitle = "Stopping above parallel", whatISee = "Hip crease stays above the knee on rep 1."
        )
        assertTrue("shown as seen in the video, not as measured", spec.isVisualOnly)
        assertEquals("Hips & knees", spec.visualHighlight!!.regionName)
        assertEquals("Hip crease stays above the knee on rep 1.", spec.visualHighlight!!.whatISee)
        assertTrue("no knee-height line or arrow", spec.lines.isEmpty() && spec.arrows.isEmpty() && spec.markers.isEmpty())
        assertTrue("no number", spec.labels.none { it.text.contains("cm") || it.text.contains("Short by") || it.text.contains("Depth") })
        // With the reading on it is the measured drawing, as before
        val measured = FaultEvidenceCalculator.compute(
            faultId = "SQ-1", currentFrame = bottomFrame, nearSide = a.localized.nearSide, scalePxPerCm = a.localized.scalePxPerCm, thresholds = on, rep = rep
        )
        assertFalse(measured.isVisualOnly)
        assertTrue(measured.labels.any { it.text.contains("cm") })

        // A depth drawing an older build stored with a set is reduced to its title; everything else is shown as stored
        val shown = FaultEvidenceCalculator.presentable(measured, off)
        assertEquals(FaultEvidenceOverlaySpec(faultId = "SQ-1", title = measured.title, isVisualOnly = false), shown)
        assertEquals(measured, FaultEvidenceCalculator.presentable(measured, on))
        assertEquals(spec, FaultEvidenceCalculator.presentable(spec, off))
        val heels = FaultEvidenceCalculator.compute(
            faultId = "SQ-4", currentFrame = bottomFrame, nearSide = a.localized.nearSide, scalePxPerCm = a.localized.scalePxPerCm, thresholds = off, rep = rep
        )
        assertEquals(heels, FaultEvidenceCalculator.presentable(heels, off))
    }

    @Test
    fun `DPT-4 depth is praised only when the phone measured it`() {
        val depthLine = "Hit solid, consistent squat depth across all 3 reps."
        assertTrue(depthLine in FaultDisplayNames.positiveHighlightsForSet(LiftType.BACK_SQUAT, 3, emptySet()))
        val notMeasured = FaultDisplayNames.positiveHighlightsForSet(LiftType.BACK_SQUAT, 3, emptySet(), setOf(SquatDepthNotMeasured.FAULT_ID))
        assertTrue("no depth praise: $notMeasured", notMeasured.none { it.contains("depth", ignoreCase = true) })
        assertTrue("the other strengths are still written", notMeasured.any { it.contains("heels planted") } && notMeasured.any { it.contains("chest tall") })
        // Every squat strength ruled out: the plain fallback, still without depth
        val fallback = FaultDisplayNames.positiveHighlightsForSet(LiftType.BACK_SQUAT, 3, setOf("SQ-4", "SQ-2"), setOf(SquatDepthNotMeasured.FAULT_ID))
        assertEquals(listOf("Completed all 3 reps with consistent range of motion and steady effort."), fallback)
        // Another lift is not touched by the squat's not-measured list
        assertEquals(
            FaultDisplayNames.positiveHighlightsForSet(LiftType.DEADLIFT, 3, emptySet()),
            FaultDisplayNames.positiveHighlightsForSet(LiftType.DEADLIFT, 3, emptySet(), setOf(SquatDepthNotMeasured.FAULT_ID))
        )
    }

    // ---- DPT-4: nothing else says the phone tracked or checked depth ----

    private fun standingFrontOn(liftType: LiftType) = SyntheticLiftGenerator.generateRawFrames(
        SyntheticSetSpec(liftType = liftType, repCount = 1, cameraViewAngle = CameraViewAngle.FRONT_REAR)
    ).first()

    @Test
    fun `DPT-4 the note of a squat filmed from the front or behind names depth only when the phone measured it`() {
        val frontOn = standingFrontOn(LiftType.BACK_SQUAT)
        fun note(liftType: LiftType, frame: com.example.formcoach.core.pose.PoseFrame, thresholds: ThresholdConfig): String? {
            val framing = FramingEvaluator.evaluate(frame, liftType, BodySide.LEFT, thresholds)
            return FormCueGate.evaluate(frame, framing, liftType, BodySide.LEFT, thresholds).debriefNote
        }
        val byDefault = note(LiftType.BACK_SQUAT, frontOn, off)
        assertEquals(
            "Camera was in front or behind: knee cave was checked; the side view bar path checks were skipped.",
            byDefault
        )
        assertFalse("by default the note does not say depth was checked", byDefault!!.contains("depth", ignoreCase = true))
        assertFalse("by default the note does not say hip shift was checked", byDefault.contains("hip shift", ignoreCase = true))
        val withReading = note(LiftType.BACK_SQUAT, frontOn, on)
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED, withReading)
        assertTrue("with depth on and hip shift off it names depth and knee cave", withReading!!.contains("depth and knee cave were checked"))
        val withBoth = note(LiftType.BACK_SQUAT, frontOn, on.withOverride("sq11PhoneHipShiftEnabled", 1.0))
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR, withBoth)
        assertTrue("with both readings on it names depth, knee cave and hip shift", withBoth!!.contains("depth, knee cave and hip shift were checked"))
        // All four variants are recognised when read back from a stored review and fit the length the review stores
        for (stored in listOf(
            LiveCheckNotes.SQUAT_FRONT_REAR,
            LiveCheckNotes.SQUAT_FRONT_REAR_DEPTH_NOT_MEASURED,
            LiveCheckNotes.SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED,
            LiveCheckNotes.SQUAT_FRONT_REAR_KNEE_CAVE_ONLY
        )) {
            assertEquals(stored, LiveCheckNotes.matching(stored))
            assertTrue(stored.length <= LiveCheckNotes.STORED_MAX_CHARS)
        }
        // The notes of the other lifts do not depend on the switch
        val frontPress = standingFrontOn(LiftType.OVERHEAD_PRESS)
        for (thresholds in listOf(off, on)) {
            assertEquals(LiveCheckNotes.PRESS_FRONT_REAR, note(LiftType.OVERHEAD_PRESS, frontPress, thresholds))
        }
    }

    @Test
    fun `DPT-4 the camera screen's hint for a squat seen from the front or behind says tracking depth only when the phone measures it`() {
        // The hint is the framing status's guidance message. The camera screen's banner that showed it is not shown at
        // present (FRG-8); the text is kept right so that it cannot come back saying that depth is tracked.
        val frontOn = standingFrontOn(LiftType.BACK_SQUAT)
        val byDefault = FramingEvaluator.evaluate(frontOn, LiftType.BACK_SQUAT, BodySide.LEFT, off)
        assertEquals(CameraViewAngle.FRONT_REAR, byDefault.viewAngle)
        assertEquals(
            "Front/rear view — tracking knee cave (use 20°–45° front-oblique or side for bar path).",
            byDefault.guidanceMessage
        )
        assertFalse(byDefault.guidanceMessage.contains("depth", ignoreCase = true))
        assertFalse(byDefault.guidanceMessage.contains("hip shift", ignoreCase = true))
        val withReading = FramingEvaluator.evaluate(frontOn, LiftType.BACK_SQUAT, BodySide.LEFT, on)
        assertEquals(
            "Front/rear view — tracking depth & knee cave (use 20°–45° front-oblique or side for bar path).",
            withReading.guidanceMessage
        )
        val withHipShiftOnly = FramingEvaluator.evaluate(
            frontOn, LiftType.BACK_SQUAT, BodySide.LEFT, off.withOverride("sq11PhoneHipShiftEnabled", 1.0)
        )
        assertEquals(FramingEvaluator.SQUAT_FRONT_REAR_GUIDANCE_DEPTH_NOT_MEASURED, withHipShiftOnly.guidanceMessage)
        val withBoth = FramingEvaluator.evaluate(
            frontOn, LiftType.BACK_SQUAT, BodySide.LEFT, on.withOverride("sq11PhoneHipShiftEnabled", 1.0)
        )
        assertEquals(
            "Front/rear view — tracking depth, knee cave & hip shift (use 20°–45° front-oblique or side for bar path).",
            withBoth.guidanceMessage
        )
        assertEquals("nothing else on the checklist depends on the switch", byDefault.copy(guidanceMessage = ""), withReading.copy(guidanceMessage = ""))
        // No other hint names depth: every lift, from the side and from the front or behind
        for (liftType in LiftType.entries) {
            for (view in listOf(CameraViewAngle.SIDE, CameraViewAngle.FRONT_REAR)) {
                val frame = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = liftType, repCount = 1, cameraViewAngle = view)).first()
                val hint = FramingEvaluator.evaluate(frame, liftType, BodySide.LEFT, off).guidanceMessage
                assertFalse("$liftType from $view: $hint", hint.contains("depth", ignoreCase = true))
            }
        }
    }

    @Test
    fun `DPT-4 the Coach tab draws no depth picture while depth is not measured`() {
        assertEquals("The phone does not measure squat depth, so nothing is drawn for this.", RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON)
        for (view in CameraViewAngle.entries) {
            for (id in listOf("SQ-1", " sq-1 ")) {
                assertEquals("$id from $view", RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON, FaultEvidenceCalculator.drawingHiddenReason(id, view, off))
                assertNull("$id from $view: with the reading on the picture is drawn, as before", FaultEvidenceCalculator.drawingHiddenReason(id, view, on))
            }
            // The other pictures do not depend on the depth switch
            for (id in listOf("SQ-2", "SQ-8", "SQ-11", "DL-7", "OP-1")) {
                assertEquals(
                    "$id from $view",
                    FaultEvidenceCalculator.drawingHiddenReason(id, view, on),
                    FaultEvidenceCalculator.drawingHiddenReason(id, view, off)
                )
            }
            for (id in listOf("SQ-2", "DL-7", "OP-1")) {
                assertNull("$id from $view", FaultEvidenceCalculator.drawingHiddenReason(id, view, off))
            }
        }
        assertEquals(
            "a knee-cave picture from an angle keeps its own reason",
            FaultEvidenceCalculator.FRONT_OR_BACK_ONLY_REASON,
            FaultEvidenceCalculator.drawingHiddenReason("SQ-8", CameraViewAngle.OBLIQUE, off)
        )
        // Called without thresholds it takes the defaults: the reading off
        assertEquals(RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON, FaultEvidenceCalculator.drawingHiddenReason("SQ-1", CameraViewAngle.SIDE))
    }
}

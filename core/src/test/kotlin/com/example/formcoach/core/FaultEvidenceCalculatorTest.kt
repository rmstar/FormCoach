package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.EvidenceRole
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.state.LiftStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaultEvidenceCalculatorTest {

    private val measuredCatalogByLift = mapOf(
        LiftType.DEADLIFT to listOf("DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "DL-6", "DL-7", "DL-8", "DL-9", "DL-10", "DL-11"),
        LiftType.BACK_SQUAT to listOf("SQ-1", "SQ-2", "SQ-3", "SQ-4", "SQ-5", "SQ-6", "SQ-7"),
        LiftType.BENCH_PRESS to listOf("BP-1", "BP-2", "BP-3", "BP-4", "BP-5", "BP-6", "BP-7"),
        LiftType.OVERHEAD_PRESS to listOf("OP-1", "OP-2", "OP-3", "OP-4", "OP-5", "OP-6")
    )

    @Test
    fun `OVL-7 computes valid normalized overlays for every catalog fault across 3 anthropometries and both sides`() {
        val anthropometries = listOf(Anthropometry.SHORT, Anthropometry.AVERAGE, Anthropometry.TALL)
        val sides = listOf(BodySide.LEFT, BodySide.RIGHT)

        for (anthro in anthropometries) {
            for (side in sides) {
                for ((lift, faultIds) in measuredCatalogByLift) {
                    val variant = SyntheticSetSpec.defaultVariantFor(lift)
                    val spec = SyntheticSetSpec(
                        liftType = lift,
                        variant = variant,
                        anthropometry = anthro,
                        repCount = 2,
                        fps = 30,
                        leadInSec = 0.5,
                        leadOutSec = 0.5,
                        nearSide = side,
                        injectedFaults = faultIds.map { FaultInjection(it, magnitude = 1.0, targetRepNumbers = setOf(1, 2)) }
                    )
                    val frames = SyntheticLiftGenerator.generateRawFrames(spec)
                    val sm = LiftStateMachine(
                        liftType = lift,
                        nearSide = side,
                        scalePxPerCm = spec.scalePxPerCm,
                        profileHeightCm = anthro.heightCm,
                        requireGreenFramingToArm = false
                    )
                    frames.forEach { sm.processFrame(it) }
                    val rep = sm.processFrame(frames.last()).completedReps.firstOrNull()
                    val sampleFrame = rep?.frames?.get(rep.frames.size / 2) ?: frames[frames.size / 2]

                    for (faultId in faultIds) {
                        val overlay = FaultEvidenceCalculator.compute(
                            faultId = faultId,
                            currentFrame = sampleFrame,
                            nearSide = side,
                            scalePxPerCm = spec.scalePxPerCm,
                            profileHeightCm = anthro.heightCm,
                            // DPT-1 / M_CUE2: catalogue drawings for SQ-1/SQ-4/SQ-6 are made with those phone checks on
                            thresholds = PHONE_ALL_SQUAT_CHECKS_ON,
                            rep = rep,
                            baselineBackAngleDeg = if (faultId == "DL-4") 32.0 else null,
                            issueTitle = "Issue $faultId"
                        )
                        assertFalse("Expected measured overlay for $faultId", overlay.isVisualOnly)
                        assertEquals(faultId, overlay.faultId)
                        assertAllCoordinatesInBounds(overlay)
                        assertHasCatalogPrimitives(faultId, overlay)
                    }
                }
            }
        }
    }

    @Test
    fun `OVL-7 visual-only and unknown fault IDs produce region highlight with phase fraction and confidence`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 1,
            fps = 30,
            leadInSec = 0.5,
            leadOutSec = 0.5
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val sm = LiftStateMachine(
            liftType = LiftType.DEADLIFT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm,
            profileHeightCm = 175.0,
            requireGreenFramingToArm = false
        )
        frames.forEach { sm.processFrame(it) }
        val rep = sm.processFrame(frames.last()).completedReps.firstOrNull()
        val midFrame = rep?.frames?.get(rep.frames.size / 2) ?: frames[frames.size / 2]

        val visualIds = listOf("DL-12", "SQ-8", "SQ-9", "BP-8", "BP-9", "other", "CUSTOM-VISUAL")
        for (id in visualIds) {
            assertTrue(FaultEvidenceCalculator.isVisualOnlyFault(id))
            val overlay = FaultEvidenceCalculator.compute(
                faultId = id,
                currentFrame = midFrame,
                nearSide = BodySide.LEFT,
                scalePxPerCm = spec.scalePxPerCm,
                rep = rep,
                issueTitle = "Visual $id",
                whatISee = "Lower back rounds off the floor",
                confidence = 0.78
            )
            assertTrue(overlay.isVisualOnly)
            val vh = overlay.visualHighlight
            assertNotNull(vh)
            assertTrue(vh!!.referencePhaseFraction in 0.0..1.0)
            assertEquals(0.78, vh.confidence, 1e-6)
            assertTrue(overlay.labels.any { it.role == EvidenceRole.VISUAL_HIGHLIGHT && it.text.contains("Visual assessment") })
            assertAllCoordinatesInBounds(overlay)
        }
    }

    private fun assertHasCatalogPrimitives(faultId: String, spec: FaultEvidenceOverlaySpec) {
        when (faultId) {
            "DL-1", "SQ-3", "DL-8", "DL-2", "DL-3", "BP-1", "OP-2", "OP-6" -> {
                assertTrue("$faultId missing band", spec.bands.isNotEmpty())
                assertTrue("$faultId missing reference line", spec.lines.isNotEmpty())
                assertTrue("$faultId missing label", spec.labels.isNotEmpty())
                if (faultId == "BP-1") {
                    assertTrue(spec.labels.all { !it.text.contains("caudal", ignoreCase = true) })
                    assertTrue(spec.bands.all { it.label?.contains("caudal", ignoreCase = true) != true })
                    assertTrue(spec.labels.any { it.text.contains("below shoulder") })
                }
                if (faultId == "DL-1") {
                    assertTrue(spec.labels.any { it.text.contains("mid-foot") })
                }
            }
            "DL-4", "DL-5", "DL-10", "OP-1" -> {
                assertTrue("$faultId missing wedge", spec.wedges.isNotEmpty())
                assertTrue("$faultId missing torso/ref lines", spec.lines.size >= 2)
            }
            "DL-6", "DL-9", "SQ-6", "BP-7", "OP-3", "BP-6", "OP-5" -> {
                assertTrue("$faultId missing angle arc", spec.arcs.isNotEmpty())
            }
            "DL-7", "SQ-2" -> {
                assertTrue("$faultId missing dual arrows", spec.arrows.size >= 4)
                assertTrue("$faultId missing wedge", spec.wedges.isNotEmpty())
                assertTrue("$faultId missing starting vs fault torso lines", spec.lines.size >= 2)
                assertTrue("$faultId label should explain hips rising faster than shoulders", spec.labels.any { it.text.contains("faster than shoulders") })
            }
            "DL-11", "BP-5" -> {
                assertNotNull("$faultId missing insetGraph", spec.insetGraph)
                assertTrue(spec.insetGraph!!.primarySeries.isNotEmpty())
            }
            "SQ-5" -> {
                assertNotNull("SQ-5 missing timerBar", spec.timerBar)
            }
            else -> {
                val totalPrimitives = spec.lines.size + spec.arrows.size + spec.markers.size + spec.polylines.size
                assertTrue("$faultId produced empty primitives", totalPrimitives > 0)
            }
        }
    }

    private fun assertAllCoordinatesInBounds(spec: FaultEvidenceOverlaySpec) {
        spec.lines.forEach {
            assertTrue(it.start.x in 0.0..1.0 && it.start.y in 0.0..1.0)
            assertTrue(it.end.x in 0.0..1.0 && it.end.y in 0.0..1.0)
        }
        spec.arrows.forEach {
            assertTrue(it.start.x in 0.0..1.0 && it.start.y in 0.0..1.0)
            assertTrue(it.end.x in 0.0..1.0 && it.end.y in 0.0..1.0)
        }
        spec.bands.forEach {
            assertTrue(it.topLeft.x in 0.0..1.0 && it.topLeft.y in 0.0..1.0)
            assertTrue(it.bottomRight.x in 0.0..1.0 && it.bottomRight.y in 0.0..1.0)
        }
        spec.markers.forEach {
            assertTrue(it.position.x in 0.0..1.0 && it.position.y in 0.0..1.0)
        }
        spec.visualHighlight?.let {
            assertTrue(it.topLeft.x in 0.0..1.0 && it.topLeft.y in 0.0..1.0)
            assertTrue(it.bottomRight.x in 0.0..1.0 && it.bottomRight.y in 0.0..1.0)
        }
    }

    @Test
    fun `FaultDisplayNames maps all catalog IDs to plain English and strips internal codes`() {
        val allIds = measuredCatalogByLift.values.flatten() + listOf("DL-12", "DL-13", "SQ-8", "SQ-9", "SQ-10", "BP-8", "BP-9")
        for (id in allIds) {
            val human = FaultDisplayNames.shortLabelForFaultId(id)
            assertFalse("Expected human title for $id, got $human", human.contains(id))
            assertTrue(human.length >= 6)
        }
        assertEquals(
            "Hips shot up early",
            FaultDisplayNames.titleFor("DL-7", "#1 Hips Shot Up Early (DL-7)").removePrefix("#1 ")
        )
        assertEquals(
            "Export Fixture",
            FaultDisplayNames.stripInternalCodes("Export Fixture (DEV-6)")
        )
    }

    @Test
    fun `visualCoachingGuideFor uses single-frame telestrator for positional faults and two-step sequence only for hip shoot`() {
        val allIds = measuredCatalogByLift.values.flatten() +
            listOf("DL-12", "DL-13", "SQ-8", "SQ-9", "SQ-10", "BP-8", "BP-9", "other")
        for (id in allIds) {
            val guide = FaultDisplayNames.visualCoachingGuideFor(id, measuredValue = 4.5)
            val expectedTwoStep = id == "DL-7" || id == "SQ-2"
            assertEquals("Unexpected isTwoStepSequence for $id", expectedTwoStep, guide.isTwoStepSequence)
            assertTrue("phaseTitle blank for $id", guide.phaseTitle.isNotBlank())
            assertTrue("redWhatHappened blank for $id", guide.redWhatHappened.isNotBlank())
            assertTrue("greenHowToFix blank for $id", guide.greenHowToFix.isNotBlank())
            assertFalse("Internal code leaked in $id", guide.redWhatHappened.contains(id, ignoreCase = true) && id != "other")
            assertFalse("Ambiguous 'Key Moment' label used for $id", guide.phaseTitle.contains("Key Moment", ignoreCase = true))
        }

        val dl1TooClose = FaultDisplayNames.visualCoachingGuideFor("DL-1", measuredValue = -2.5)
        val dl1TooFar = FaultDisplayNames.visualCoachingGuideFor("DL-1", measuredValue = 5.0)
        assertTrue(dl1TooClose.redWhatHappened.contains("behind mid-foot"))
        assertTrue(dl1TooFar.redWhatHappened.contains("over your toes"))
        assertEquals("Lowering the Bar", FaultDisplayNames.visualCoachingGuideFor("DL-11").phaseTitle)
        assertEquals("Setup on the Floor", FaultDisplayNames.visualCoachingGuideFor("DL-4").phaseTitle)
    }
}

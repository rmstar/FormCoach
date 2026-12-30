package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackedPart
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import com.example.formcoach.core.voice.VoiceCommand
import com.example.formcoach.core.voice.VoiceCommandContextState
import com.example.formcoach.core.voice.VoiceCommandParser
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TRK-1..5: the spoken tracking check ("Coach, check camera" before the set, and a warning after the first rep
 * when the camera lost the lifter during it).
 */
class TrackingCheckTest {

    private fun startPosition(
        lift: LiftType,
        seconds: Double = 3.0,
        viewAngle: CameraViewAngle = if (lift == LiftType.BENCH_PRESS) CameraViewAngle.OBLIQUE else CameraViewAngle.SIDE
    ): List<PoseFrame> {
        val first = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = lift, cameraViewAngle = viewAngle, repCount = 1)
        ).first()
        return List((seconds * 30).toInt()) { i -> first.copy(frameIndex = i, timestampMs = i * 33L) }
    }

    private fun PoseFrame.hiding(vararg joints: LandmarkIndex): PoseFrame {
        val hidden = joints.map { it.index }.toSet()
        return copy(imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i in hidden) lm.copy(visibility = 0.0) else lm })
    }

    private fun PoseFrame.noPose(): PoseFrame =
        copy(imageLandmarks = imageLandmarks.map { it.copy(visibility = 0.0) }, numPosesDetected = 0)

    private val lenientJson = Json { ignoreUnknownKeys = true }
    private val knees = arrayOf(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE)
    private val ankles = arrayOf(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE)
    private val heels = arrayOf(LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL)
    private val feet = arrayOf(
        LandmarkIndex.LEFT_ANKLE,
        LandmarkIndex.RIGHT_ANKLE,
        LandmarkIndex.LEFT_HEEL,
        LandmarkIndex.RIGHT_HEEL
    )

    // ---- Before the set (TRK-1..3) ----

    private val sideSquatMessage = TrackingCheck.SQUAT_SIDE_ON_MESSAGE

    @Test
    fun `TRK-3 a visible side squat gets a caveat without failing the camera check`() {
        val lift = LiftType.BACK_SQUAT
        val rear = startPosition(lift, viewAngle = CameraViewAngle.FRONT_REAR)
        // The generator has no oblique squat preset. Use the staggered feet of the rear-oblique fixture.
        val oblique = rear.map { frame ->
            frame.copy(imageLandmarks = frame.imageLandmarks.mapIndexed { index, lm ->
                if (index == LandmarkIndex.RIGHT_ANKLE.index) lm.copy(y = (lm.y + 0.06).coerceAtMost(0.95)) else lm
            })
        }
        val side = startPosition(lift)
        val flickering = side.take(24) + oblique.slice(24..37)
        assertEquals(sideSquatMessage, TrackingCheck.evaluateBeforeSet(flickering, lift).message)
        val views = mapOf(
            CameraViewAngle.SIDE to side,
            CameraViewAngle.FRONT_REAR to rear,
            CameraViewAngle.OBLIQUE to oblique
        )
        for ((angle, frames) in views) {
            assertEquals(angle, FramingEvaluator.classifyViewAngle(frames.first()))
            val result = TrackingCheck.evaluateBeforeSet(frames, lift)
            assertEquals(angle.name, TrackingCheckVerdict.GOOD, result.verdict)
            val expected = if (angle == CameraViewAngle.SIDE) sideSquatMessage else "Tracking looks good."
            assertEquals(angle.name, expected, result.message)
        }
    }

    @Test
    fun `TRK-2 FRM-2 side squat advice uses only recent tracked frames and the configured share`() {
        val lift = LiftType.BACK_SQUAT
        val side = startPosition(lift)
        val rear = startPosition(lift, viewAngle = CameraViewAngle.FRONT_REAR)
        fun check(frames: List<PoseFrame>, limits: ThresholdConfig = ThresholdConfig.DEFAULTS) =
            TrackingCheck.evaluateBeforeSet(frames, lift, limits).message

        // The last frame alone cannot decide the view (Dec 17 9:51 PM: 24/38 side frames).
        assertEquals(sideSquatMessage, check(side.take(24) + rear.slice(24..37)))
        assertEquals("Tracking looks good.", check(rear.take(24) + side.slice(24..37)))
        // With the nose hidden the standing check is unavailable, but all required squat parts are visible.
        val mixed = side.take(8) + side.slice(8..9).map { it.hiding(LandmarkIndex.NOSE) }
        assertEquals(sideSquatMessage, check(mixed))
        val strict = ThresholdConfig.DEFAULTS.withOverride("frmTrackingCheckMinSeenFraction", 0.81)
        assertEquals("Tracking looks good.", check(mixed, strict))
        // One missing pose is not evidence against standing: still 8/10 tracked frames upright.
        assertEquals(sideSquatMessage, check(mixed + side[10].noPose()))
        val turned = rear.take(70) + side.drop(70)
        assertEquals("Tracking looks good.", check(turned))
        assertEquals(sideSquatMessage, check(turned, ThresholdConfig.DEFAULTS.withOverride("frmTrackingCheckWindowSec", 0.5)))
    }

    @Test
    fun `TRK-3 do not claim to see a standing lifter during a crouch`() {
        val lift = LiftType.BACK_SQUAT
        val crouching = startPosition(lift).map { frame ->
            frame.copy(imageLandmarks = frame.imageLandmarks.mapIndexed { i, lm ->
                when (i) {
                    LandmarkIndex.LEFT_HIP.index -> lm.copy(y = frame.imageLandmark(LandmarkIndex.LEFT_KNEE).y)
                    LandmarkIndex.RIGHT_HIP.index -> lm.copy(y = frame.imageLandmark(LandmarkIndex.RIGHT_KNEE).y)
                    else -> lm
                }
            })
        }
        val result = TrackingCheck.evaluateBeforeSet(crouching, lift)
        assertEquals(TrackingCheckVerdict.GOOD, result.verdict)
        assertEquals("Tracking looks good.", result.message)
    }

    @Test
    fun beforeSet_everythingInView_confirmsVisibilityForEachLift() {
        for (lift in LiftType.values()) {
            val result = TrackingCheck.evaluateBeforeSet(startPosition(lift), lift)
            assertEquals("$lift", TrackingCheckVerdict.GOOD, result.verdict)
            val expectedMsg = when (lift) {
                LiftType.BACK_SQUAT -> sideSquatMessage
                LiftType.OVERHEAD_PRESS -> TrackingCheck.OHP_LOW_HEADROOM_MESSAGE
                else -> "Tracking looks good."
            }
            assertEquals(expectedMsg, result.message)
            assertTrue(result.hiddenParts.isEmpty())
            assertEquals(TrackingCheck.requiredParts(lift).toSet(), result.seenFraction.keys)
            assertTrue(result.seenFraction.values.all { it == 1.0 })
        }
        // Pure 90-degree side view on bench press warns BAD_ANGLE so 45/55 lb plates won't hide the arms
        val sideBench = TrackingCheck.evaluateBeforeSet(
            startPosition(LiftType.BENCH_PRESS, viewAngle = CameraViewAngle.SIDE),
            LiftType.BENCH_PRESS
        )
        assertEquals(TrackingCheckVerdict.BAD_ANGLE, sideBench.verdict)
        assertEquals(TrackingCheck.BENCH_SIDE_ON_MESSAGE, sideBench.message)
    }

    @Test
    fun beforeSet_hiddenParts_areNamedInPlainWords() {
        val frames = startPosition(LiftType.BACK_SQUAT).map { it.hiding(*knees, *feet) }
        val result = TrackingCheck.evaluateBeforeSet(frames, LiftType.BACK_SQUAT)
        assertEquals(TrackingCheckVerdict.PARTS_HIDDEN, result.verdict)
        assertEquals(listOf(TrackedPart.KNEES, TrackedPart.FEET), result.hiddenParts)
        assertEquals(
            "Live tracking can't lock onto your knees and feet from the side. " +
                "Post-set review can still work, or try a 45 degree front angle.",
            result.message
        )

        val bench = startPosition(LiftType.BENCH_PRESS).map { it.hiding(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW) }
        assertEquals(
            "Live tracking can't lock onto your elbows. Post-set review can still work, or move what's in the way.",
            TrackingCheck.evaluateBeforeSet(bench, LiftType.BENCH_PRESS).message
        )
        assertEquals("hands, hips and knees", TrackingCheck.spokenList(listOf(TrackedPart.HANDS, TrackedPart.HIPS, TrackedPart.KNEES)))
    }

    @Test
    fun beforeSet_onlyThePartsTheLiftNeedsAreRequired() {
        // The plates normally hide the feet in a side-on deadlift: that is not a problem for the deadlift...
        val noFeet = startPosition(LiftType.DEADLIFT).map { it.hiding(*feet) }
        assertEquals(TrackingCheckVerdict.GOOD, TrackingCheck.evaluateBeforeSet(noFeet, LiftType.DEADLIFT).verdict)
        // ...but it is for the squat, whose setup and stance checks use the legs.
        val squatNoFeet = startPosition(LiftType.BACK_SQUAT).map { it.hiding(*feet) }
        assertEquals(listOf(TrackedPart.FEET), TrackingCheck.evaluateBeforeSet(squatNoFeet, LiftType.BACK_SQUAT).hiddenParts)
        assertTrue(TrackedPart.FEET !in TrackingCheck.requiredParts(LiftType.DEADLIFT))
        assertTrue(TrackedPart.ELBOWS in TrackingCheck.requiredParts(LiftType.BENCH_PRESS))
        assertTrue(TrackedPart.KNEES !in TrackingCheck.requiredParts(LiftType.BENCH_PRESS))
    }

    @Test
    fun beforeSet_oneSideInViewIsEnough_butAJointOutsideThePictureIsNot() {
        val frame = startPosition(LiftType.BACK_SQUAT).first()
        assertTrue(TrackingCheck.isSeen(frame.hiding(LandmarkIndex.LEFT_KNEE), TrackedPart.KNEES))
        assertTrue(!TrackingCheck.isSeen(frame.hiding(*knees), TrackedPart.KNEES))
        // M_TRK1: visible heel still counts FEET as seen when dark shoes/ankles drop out.
        assertTrue(TrackingCheck.isSeen(frame.hiding(*ankles), TrackedPart.FEET))
        assertTrue(TrackingCheck.isSeen(frame.hiding(*heels), TrackedPart.FEET))
        assertTrue(!TrackingCheck.isSeen(frame.hiding(*feet), TrackedPart.FEET))
        val footIdx = feet.map { it.index }.toSet()
        val feetBelowThePicture = frame.copy(
            imageLandmarks = frame.imageLandmarks.mapIndexed { i, lm ->
                if (i in footIdx) lm.copy(y = 1.08) else lm
            }
        )
        assertTrue(!TrackingCheck.isSeen(feetBelowThePicture, TrackedPart.FEET))
        assertTrue(!TrackingCheck.isSeen(frame.noPose(), TrackedPart.HIPS))
    }

    @Test
    fun beforeSet_nobodyInThePicture_orTooFewFrames() {
        val empty = startPosition(LiftType.BACK_SQUAT).map { it.noPose() }
        val nobody = TrackingCheck.evaluateBeforeSet(empty, LiftType.BACK_SQUAT)
        assertEquals(TrackingCheckVerdict.NO_LIFTER, nobody.verdict)
        assertEquals("I can't see you. Step into the picture.", nobody.message)

        val few = TrackingCheck.evaluateBeforeSet(startPosition(LiftType.BACK_SQUAT).take(4), LiftType.BACK_SQUAT)
        assertEquals(TrackingCheckVerdict.NOT_ENOUGH_FRAMES, few.verdict)
        assertEquals("Hold still for a moment and ask again.", few.message)
        assertEquals(TrackingCheckVerdict.NOT_ENOUGH_FRAMES, TrackingCheck.evaluateBeforeSet(emptyList(), LiftType.DEADLIFT).verdict)
    }

    @Test
    fun beforeSet_onlyTheLastSecondsCount_andTheShareNeededIsASetting() {
        // Knees hidden until 2 s ago (the lifter stepped clear of the rack), in view since
        val frames = startPosition(LiftType.BACK_SQUAT, seconds = 6.0)
        val newestMs = frames.last().timestampMs
        val steppedClear = frames.map { if (it.timestampMs < newestMs - 2_000L) it.hiding(*knees) else it }
        assertEquals(TrackingCheckVerdict.GOOD, TrackingCheck.evaluateBeforeSet(steppedClear, LiftType.BACK_SQUAT).verdict)

        // Knees hidden in 30% of the last 2 s: seen 70% < 80% needed
        val window = frames.filter { it.timestampMs >= newestMs - 2_000L }
        val flickering = window.mapIndexed { i, f -> if (i % 10 < 3) f.hiding(*knees) else f }
        val strict = TrackingCheck.evaluateBeforeSet(flickering, LiftType.BACK_SQUAT)
        assertEquals(listOf(TrackedPart.KNEES), strict.hiddenParts)
        assertEquals(0.7, strict.seenFraction.getValue(TrackedPart.KNEES), 0.03)
        val lenient = ThresholdConfig.DEFAULTS.withOverride("frmTrackingCheckMinSeenFraction", 0.6)
        assertEquals(TrackingCheckVerdict.GOOD, TrackingCheck.evaluateBeforeSet(flickering, LiftType.BACK_SQUAT, lenient).verdict)
    }

    // ---- After the first rep (TRK-4) ----

    /** The frames of one squat rep with the lifter tracked throughout (the generator's walk-off is left out). */
    private val squatRep: List<PoseFrame> =
        SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1))
            .filter { f -> TrackingCheck.requiredParts(LiftType.BACK_SQUAT).all { TrackingCheck.isSeen(f, it) } }

    @Test
    fun firstRep_followedWell_saysNothing() {
        assertNull(TrackingCheck.evaluateFirstRep(squatRep, LiftType.BACK_SQUAT))
        // A blink (10% of the rep) is not worth interrupting the set for
        val blink = squatRep.mapIndexed { i, f -> if (i % 10 == 0) f.noPose() else f }
        assertNull(TrackingCheck.evaluateFirstRep(blink, LiftType.BACK_SQUAT))
        // Too few frames to judge
        assertNull(TrackingCheck.evaluateFirstRep(squatRep.take(5).map { it.noPose() }, LiftType.BACK_SQUAT))
    }

    @Test
    fun firstRep_lifterOrPartsLost_isSaidOnce_withWhatWasLost() {
        val lostLifter = squatRep.mapIndexed { i, f -> if (i % 10 < 3) f.noPose() else f }
        val lost = TrackingCheck.evaluateFirstRep(lostLifter, LiftType.BACK_SQUAT)
        assertNotNull(lost)
        assertEquals(TrackingCheckVerdict.NO_LIFTER, lost!!.verdict)
        assertEquals("I lost sight of you on that rep. Something may be in the way.", lost.message)

        val lostKnees = squatRep.mapIndexed { i, f -> if (i % 10 < 4) f.hiding(*knees) else f }
        val knee = TrackingCheck.evaluateFirstRep(lostKnees, LiftType.BACK_SQUAT)!!
        assertEquals(TrackingCheckVerdict.PARTS_HIDDEN, knee.verdict)
        assertEquals(listOf(TrackedPart.KNEES), knee.hiddenParts)
        assertEquals("I lost sight of your knees on that rep. Something may be in the way.", knee.message)

        // The share that triggers the warning is a setting
        val tolerant = ThresholdConfig.DEFAULTS.withOverride("frmFirstRepMaxLostFraction", 0.6)
        assertNull(TrackingCheck.evaluateFirstRep(lostKnees, LiftType.BACK_SQUAT, tolerant))
    }

    // ---- Voice command (TRK-1) ----

    @Test
    fun voice_checkCamera_isHeardOnlyBeforeTheSet_andNeedsTheWakeWord() {
        fun parse(text: String, state: VoiceCommandContextState = VoiceCommandContextState.FRAMING, enabled: Boolean = true) =
            VoiceCommandParser.parseTranscript(text, state, enabled)
        for (said in listOf(
            "Coach, check camera", "coach check the camera", "Couch, camera check", "Coach, check tracking",
            "coach check my camera please", "coach check", "coats check camera"
        )) {
            assertEquals(said, VoiceCommand.CHECK_CAMERA, parse(said))
        }
        assertNull("no wake word", parse("check camera"))
        assertNull("during the set", parse("Coach, check camera", VoiceCommandContextState.PAUSE))
        assertNull("on the review screen", parse("Coach, check camera", VoiceCommandContextState.REVIEW))
        assertNull("voice commands off", parse("Coach, check camera", enabled = false))
        // The other commands are unchanged
        assertEquals(VoiceCommand.START_SET, parse("Coach, start"))
        assertEquals(VoiceCommand.END_SET, parse("Coach, end set", VoiceCommandContextState.PAUSE))
        assertNull(parse("Coach, check the weather tomorrow"))
    }

    // ---- Settings (TRK-5) ----

    @Test
    fun limits_areNamedSettings() {
        val descriptors = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        for ((key, expected) in mapOf(
            "frmTrackingCheckWindowSec" to 2.0,
            "frmTrackingCheckMinSeenFraction" to 0.8,
            "frmTrackingCheckMinVisibility" to 0.5,
            "frmTrackingCheckMinFrames" to 10.0,
            "frmFirstRepMaxLostFraction" to 0.25
        )) {
            assertEquals("$key is listed under Framing", "Framing", descriptors[key]?.section)
            assertEquals(expected, descriptors[key]!!.defaultValue, 1e-9)
        }
        assertEquals("ratio", descriptors["frmTrackingCheckMinVisibility"]?.unit)
        val roundTripped = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("frmTrackingCheckMinVisibility" to 0.42))
        assertEquals(0.42, roundTripped.frmTrackingCheckMinVisibility, 1e-9)
        assertEquals(0.42, ThresholdConfig.fromMap(roundTripped.toMap()).frmTrackingCheckMinVisibility, 1e-9)
        assertTrue(ModelAndAppSettings().firstRepTrackingCheckEnabled)
        val older = lenientJson.decodeFromString(ModelAndAppSettings.serializer(), """{"voiceCommandsEnabled":true}""")
        assertTrue(older.firstRepTrackingCheckEnabled)
    }

    @Test
    fun `M_TRK1 borderline knee visibility 0_55 passes at 0_5 default and fails when raised to 0_6`() {
        val borderline = startPosition(LiftType.BACK_SQUAT).map { frame ->
            frame.copy(
                imageLandmarks = frame.imageLandmarks.mapIndexed { i, lm ->
                    if (i == LandmarkIndex.LEFT_KNEE.index || i == LandmarkIndex.RIGHT_KNEE.index) {
                        lm.copy(visibility = 0.55)
                    } else {
                        lm
                    }
                }
            )
        }
        assertEquals(TrackingCheckVerdict.GOOD, TrackingCheck.evaluateBeforeSet(borderline, LiftType.BACK_SQUAT).verdict)
        val legacyStrict = ThresholdConfig.DEFAULTS.withOverride("frmTrackingCheckMinVisibility", 0.6)
        val strictRes = TrackingCheck.evaluateBeforeSet(borderline, LiftType.BACK_SQUAT, legacyStrict)
        assertEquals(TrackingCheckVerdict.PARTS_HIDDEN, strictRes.verdict)
        assertEquals(listOf(TrackedPart.KNEES), strictRes.hiddenParts)
    }

    @Test
    fun `M_TRK1 rear-view squat hidden parts keeps non-side wording without 45 degree prompt`() {
        val rearHidden = startPosition(LiftType.BACK_SQUAT, viewAngle = CameraViewAngle.FRONT_REAR).map { it.hiding(*knees) }
        val res = TrackingCheck.evaluateBeforeSet(rearHidden, LiftType.BACK_SQUAT)
        assertEquals(TrackingCheckVerdict.PARTS_HIDDEN, res.verdict)
        assertEquals(
            "Live tracking can't lock onto your knees. Post-set review can still work, or move what's in the way.",
            res.message
        )
    }

    @Test
    fun `M_TRK3 offline NO_LIFTER wording differs for bench vs other lifts and thresholds round-trip`() {
        assertEquals(TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE, TrackingCheck.beforeSetOfflineNoLifterMessage(LiftType.BENCH_PRESS))
        assertTrue(TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE.contains("45 degree"))
        assertTrue(TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE.contains("head"))
        assertEquals(TrackingCheck.GENERIC_OFFLINE_NO_LIFTER_MESSAGE, TrackingCheck.beforeSetOfflineNoLifterMessage(LiftType.BACK_SQUAT))
        assertEquals(TrackingCheck.GENERIC_OFFLINE_NO_LIFTER_MESSAGE, TrackingCheck.beforeSetOfflineNoLifterMessage(LiftType.DEADLIFT))
        assertEquals(TrackingCheck.GENERIC_OFFLINE_NO_LIFTER_MESSAGE, TrackingCheck.beforeSetOfflineNoLifterMessage(LiftType.OVERHEAD_PRESS))
        assertEquals("Checking camera...", TrackingCheck.CHECKING_MESSAGE)
        assertTrue(com.example.formcoach.core.cues.CueLibrary.allCacheablePhrases().contains(TrackingCheck.CHECKING_MESSAGE))

        val descriptors = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        assertEquals("Framing", descriptors["frmCloudCameraCheckEnabled"]?.section)
        assertEquals(1.0, descriptors["frmCloudCameraCheckEnabled"]!!.defaultValue, 1e-9)
        assertEquals("Framing", descriptors["frmCameraCheckTimeoutSec"]?.section)
        assertEquals("s", descriptors["frmCameraCheckTimeoutSec"]?.unit)
        assertEquals(10.0, descriptors["frmCameraCheckTimeoutSec"]!!.defaultValue, 1e-9)
        assertEquals("Framing", descriptors["frmCameraCheckMaxEdgePx"]?.section)
        assertEquals("px", descriptors["frmCameraCheckMaxEdgePx"]?.unit)
        assertEquals(768.0, descriptors["frmCameraCheckMaxEdgePx"]!!.defaultValue, 1e-9)

        val rt = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + mapOf(
                "frmCloudCameraCheckEnabled" to 0.0,
                "frmCameraCheckTimeoutSec" to 6.5,
                "frmCameraCheckMaxEdgePx" to 512.0
            )
        )
        assertEquals(0.0, rt.frmCloudCameraCheckEnabled, 1e-9)
        assertEquals(6.5, rt.frmCameraCheckTimeoutSec, 1e-9)
        assertEquals(512.0, rt.frmCameraCheckMaxEdgePx, 1e-9)

        val benchGuide = FramingEvaluator.cameraSetupGuideFor(LiftType.BENCH_PRESS)
        assertTrue(benchGuide.heightRecommendation.contains("bench-pad height"))
        assertTrue(benchGuide.heightRecommendation.contains("head", ignoreCase = true))
        assertTrue(benchGuide.distanceRecommendation.contains("1.5–2.5 m"))
        assertEquals("gemini-helium", ModelAndAppSettings().cameraCheckModelId)
        val older = lenientJson.decodeFromString(ModelAndAppSettings.serializer(), """{"voiceCommandsEnabled":true}""")
        assertEquals(ModelAndAppSettings.DEFAULT_CAMERA_CHECK_MODEL_ID, older.cameraCheckModelId)
    }
}

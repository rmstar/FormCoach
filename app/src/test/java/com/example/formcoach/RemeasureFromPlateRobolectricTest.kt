package com.example.formcoach

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.PlateDetectionMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.gemini.PlateSizeResult
import com.example.formcoach.core.gemini.PlateCountAgreement
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.pose.BarbellPlateTracker
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.core.pose.PlateFaceMatcher
import com.example.formcoach.core.pose.PlateTrackedSetResult
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.RawPlateDetection
import com.example.formcoach.core.pose.RgbFrame
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.rules.BaselineStartAngles
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepKeyframe
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiBehavior
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiClient
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.pipeline.AndroidVideoPlateTrackRunner
import com.example.formcoach.pipeline.OfflinePlateDetector
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.PlateTrackRunner
import com.example.formcoach.pipeline.ProcessedSetBundle
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import java.net.SocketTimeoutException
import okhttp3.OkHttpClient
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever

/**
 * M_PLT6 (PLT-11, PLT-16, CUE-7, CUE-10): measuring a saved set again from the barbell plate.
 * M_PLT6B (PLT-16): where every plate search on the phone starts.
 * M_CNT1 (PLT-21, PLT-17, REP-AI-4): a plate count that stands alone against body tracking and the AI review
 * leaves the body's reps in place; a hand-made pick is still taken as given; the AI review cannot delete a rep
 * that its own rep times lie on.
 *
 * Every test runs the real [OfflinePosePass], Room, rules engine and [BarbellPlateTracker]. Only two things are
 * stood in for: the video decoder (the tracker is fed drawn frames in which a plate follows the lifter's bar) and
 * the plate finder (it answers with a box the test chooses, and records what it was asked).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemeasureFromPlateRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var tempDir: File
    private lateinit var dsScope: CoroutineScope
    private lateinit var settingsRepo: SettingsRepository
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = File(context.cacheDir, "remeasure_${System.nanoTime()}").apply { mkdirs() }
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "remeasure.preferences_pb") }
        )
        settingsRepo = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
    }

    @After
    fun tearDown() {
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    /**
     * A drawn video (200 x 320) of a yellow 45 cm plate on the bar and a blue plate stored on a rack, on a grey
     * wall. The yellow plate's height follows the bar of [poseFrames] frame by frame ([barY] gives the bar's height
     * in a pose frame), so the reps the plate tracker finds line up in time with the reps body tracking finds. The
     * blue plate never moves: a pick on it cannot be followed through a rep.
     */
    private class PlateScene(val poseFrames: List<PoseFrame>, barY: (PoseFrame) -> Double) {
        val w = 200
        val h = 320
        val radius = 30.0
        val centreX = 110.0
        private val topY = 95.0
        private val travelPx = 65.0
        private val rackX = 40.0
        private val rackY = 270.0
        private val rackRadius = 27.0

        /** The plate centre's height in the picture, per frame. */
        val centreY: DoubleArray
        val rgbFrames: List<RgbFrame>

        /** The first frame at which the plate has travelled half way / all the way from where it started. */
        val firstHalfWayFrame: Int
        val firstTurnFrame: Int

        /** The first frame of each visit of the plate to its far turning point: one per rep. */
        val turnFrames: List<Int>

        /** The frame of most movement that the motion scan reports. */
        var motionFrame: Int

        var detectCalls = 0
        var trackCalls = 0
        var motionScans = 0
        val candidatesSeen = mutableListOf<List<Long>>()

        /** What the plate finder answers; null = it finds nothing. */
        var finderAnswer: (Double?, Boolean, ThresholdConfig) -> PlateAnchorBox?

        init {
            val seen = poseFrames.map { f -> if (f.numPosesDetected >= 1) barY(f) else null }
            val known = seen.filterNotNull()
            val lo = known.min()
            val hi = known.max()
            var last = known.first()
            centreY = DoubleArray(poseFrames.size) { i ->
                val y = seen[i] ?: last
                last = y
                topY + travelPx * (y - lo) / (hi - lo)
            }
            rgbFrames = poseFrames.mapIndexed { i, f -> draw(f.timestampMs, centreY[i]) }
            firstHalfWayFrame = centreY.indexOfFirst { abs(it - centreY[0]) >= 0.5 * travelPx }
            turnFrames = centreY.indices.filter { i ->
                abs(centreY[i] - centreY[0]) >= 0.98 * travelPx && (i == 0 || abs(centreY[i - 1] - centreY[0]) < 0.98 * travelPx)
            }
            firstTurnFrame = turnFrames.first()
            motionFrame = firstHalfWayFrame
            finderAnswer = { scale, reliable, thresholds -> plateAt(firstTurnFrame, scale, reliable, thresholds) }
        }

        private fun draw(ts: Long, cy: Double): RgbFrame {
            val buf = ByteArray(w * h * 3)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val p = (y * w + x) * 3
                    val d = hypot(x - centreX, y - cy)
                    val dRack = hypot(x - rackX, y - rackY)
                    if (d <= radius) {
                        val isHub = d < radius * 0.22
                        buf[p] = (if (isHub) 150 else 235).toByte()
                        buf[p + 1] = (if (isHub) 155 else 200).toByte()
                        buf[p + 2] = (if (isHub) 160 else 30).toByte()
                    } else if (dRack <= rackRadius) {
                        val isHub = dRack < rackRadius * 0.22
                        buf[p] = (if (isHub) 150 else 40).toByte()
                        buf[p + 1] = (if (isHub) 155 else 90).toByte()
                        buf[p + 2] = (if (isHub) 160 else 200).toByte()
                    } else {
                        buf[p] = 105.toByte()
                        buf[p + 1] = 108.toByte()
                        buf[p + 2] = 114.toByte()
                    }
                }
            }
            return RgbFrame(ts, w, h, buf)
        }

        fun timeOf(frame: Int): Long = rgbFrames[frame].timestampMs

        /** The plate's box at [frame], as the phone's own finder would report it. */
        fun plateAt(frame: Int, poseScaleNormPerCm: Double?, poseSizeReliable: Boolean, thresholds: ThresholdConfig): PlateAnchorBox =
            OfflinePlateSelector.buildOfflineAnchorBox(
                timestampMs = timeOf(frame),
                candidate = RawPlateDetection(
                    left = (centreX - radius) / w,
                    top = (centreY[frame] - radius) / h,
                    right = (centreX + radius) / w,
                    bottom = (centreY[frame] + radius) / h,
                    score = 0.52,
                    motionEnergy = 34.0
                ),
                poseScaleNormPerCm = poseScaleNormPerCm,
                poseSizeReliable = poseSizeReliable,
                thresholds = thresholds
            )

        /** The box of the plate stored on the rack, which never moves: a pick that cannot be followed through a rep. */
        fun rackPlateAt(frame: Int, poseScaleNormPerCm: Double?, poseSizeReliable: Boolean, thresholds: ThresholdConfig): PlateAnchorBox =
            OfflinePlateSelector.buildOfflineAnchorBox(
                timestampMs = timeOf(frame),
                candidate = RawPlateDetection(
                    left = (rackX - rackRadius) / w,
                    top = (rackY - rackRadius) / h,
                    right = (rackX + rackRadius) / w,
                    bottom = (rackY + rackRadius) / h,
                    score = 0.52,
                    motionEnergy = 34.0
                ),
                poseScaleNormPerCm = poseScaleNormPerCm,
                poseSizeReliable = poseSizeReliable,
                thresholds = thresholds
            )

        val runner = object : PlateTrackRunner {
            override fun extractAnchorJpegBytes(videoFile: File, anchorTimestampRawMs: Long, clipOriginRawMs: Long): ByteArray = ByteArray(64) { 0x42 }
            override fun findPeakMotionAnchorRawMs(videoFile: File, clipOriginRawMs: Long): Pair<Long, Long> =
                (timeOf(0) to timeOf(motionFrame)).also { motionScans++ }
            override fun videoAspectWOverH(videoFile: File): Double = w.toDouble() / h.toDouble()
            override fun trackPlate(
                videoFile: File,
                anchorBox: PlateAnchorBox,
                repWindowsRawMs: List<AiRepTime>,
                liftType: LiftType,
                clipOriginRawMs: Long,
                timeMapping: RecordingTimeMapping,
                thresholds: ThresholdConfig,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                preferWaveSegmentation: Boolean
            ): PlateTrackedSetResult {
                trackCalls++
                // The drawn frames go through the REAL BarbellPlateTracker (never mocked).
                val (samples, plateH) = BarbellPlateTracker.trackBatch(rgbFrames, anchorBox, thresholds)
                return BarbellPlateTracker.extractReps(
                    samples = samples,
                    repWindowsRawMs = repWindowsRawMs,
                    liftType = liftType,
                    plateHeightPx = plateH,
                    isStandard45cm = anchorBox.isStandard45cm,
                    timeMapping = timeMapping,
                    thresholds = thresholds,
                    anchorBox = anchorBox,
                    poseScaleInTrackFramePxPerCm = poseScaleNormPerCm?.times(h.toDouble()),
                    poseSizeReliable = poseSizeReliable,
                    preferWaveSegmentation = preferWaveSegmentation
                )
            }
        }

        val finder = object : OfflinePlateDetector {
            override fun isModelAvailable(): Boolean = true
            override fun detectMovingPlate(
                videoFile: File,
                clipOriginRawMs: Long,
                candidateTimestampsRawMs: List<Long>,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                thresholds: ThresholdConfig,
                lifterFrames: List<PoseFrame>
            ): PlateAnchorBox? {
                detectCalls += 1
                candidatesSeen += candidateTimestampsRawMs.toList()
                return finderAnswer(poseScaleNormPerCm, poseSizeReliable, thresholds)
            }
        }
    }

    private fun shoulderY(f: PoseFrame): Double =
        (f.imageLandmarks[LandmarkIndex.LEFT_SHOULDER.index].y + f.imageLandmarks[LandmarkIndex.RIGHT_SHOULDER.index].y) / 2.0

    private fun wristY(f: PoseFrame): Double =
        (f.imageLandmarks[LandmarkIndex.LEFT_WRIST.index].y + f.imageLandmarks[LandmarkIndex.RIGHT_WRIST.index].y) / 2.0

    private fun passFor(scene: PlateScene, gemini: GeminiClient? = null): OfflinePosePass = OfflinePosePass(
        context = context,
        database = database,
        geminiClient = gemini,
        settingsRepository = settingsRepo,
        clock = FakeClock(1_796_100_000_000L),
        plateTrackRunner = scene.runner,
        offlinePlateDetector = scene.finder
    )

    /** The set as the phone stores it at the end of a recording with no network: body tracking, form rules, plate. */
    private suspend fun recordOffline(
        pass: OfflinePosePass,
        frames: List<PoseFrame>,
        liftType: LiftType,
        variant: LiftVariant,
        scalePxPerCm: Double,
        fileName: String,
        variantLockedByUser: Boolean = false,
        liveCueLogs: List<CueLogEntry>? = null,
        /** NEVER keeps the set offline (no AI review at set end); any other policy lets the stand-in review run. */
        uploadPolicy: UploadPolicy = UploadPolicy.NEVER,
        /** The limits the recording is analysed with (a re-measure reads them from Settings). */
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        mode: PlateDetectionMode = PlateDetectionMode.OFFLINE_FIRST,
        queued: Boolean = false,
        onSummary: (String) -> Unit = {}
    ): ProcessedSetBundle {
        val video = File(tempDir, fileName)
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)
        if (video.length() <= 40_000L) video.appendBytes(ByteArray(48_000))
        return pass.processRecordedSet(
            SetProcessingRequest(
                liftType = liftType,
                liftVariant = variant,
                variantLockedByUser = variantLockedByUser,
                loadKgOrLb = 225.0,
                rawVideoFile = video,
                preRecordedFrames = frames,
                overrideScalePxPerCm = scalePxPerCm,
                liveCueLogs = liveCueLogs,
                thresholds = thresholds,
                queueForGeminiIfDeferred = queued,
                appSettings = ModelAndAppSettings(
                    uploadPolicy = uploadPolicy,
                    plateDetectionMode = mode,
                    retainUntrimmedRecordingHours = 24
                )
            ),
            onStreamingSummary = onSummary
        )
    }

    private data class RepFlags(val repIndex: Int, val faults: List<String>, val notEvaluated: List<String>)

    private data class FaultRow(
        val repIndex: Int,
        val faultId: String,
        val measuredValue: Double,
        val thresholdUsed: Double,
        val cueSpoken: Boolean,
        val cueText: String?
    )

    private data class SetFlags(val reps: List<RepFlags>, val faultRows: List<FaultRow>)

    /** Everything the form rules left on a set: per rep the flags and the checks that were not run, and the fault rows. */
    private suspend fun flagsOf(setId: Long): SetFlags {
        val dao = database.dao()
        val reps = dao.getRepsForSet(setId).sortedBy { it.repIndex }
        val repIndexById = reps.associate { it.id to it.repIndex }
        val strings = ListSerializer(String.serializer())
        return SetFlags(
            reps = reps.map {
                RepFlags(
                    repIndex = it.repIndex,
                    faults = json.decodeFromString(strings, it.faultsSummaryJson).sorted(),
                    notEvaluated = json.decodeFromString(strings, it.notEvaluatedJson).sorted()
                )
            },
            faultRows = dao.getFaultsForSet(setId).map {
                FaultRow(repIndexById.getValue(it.repId), it.faultId, it.measuredValue, it.thresholdUsed, it.cueSpoken, it.cueText)
            }.sortedWith(compareBy({ it.repIndex }, { it.faultId }))
        )
    }

    private suspend fun savedPick(setId: Long): PlateAnchorBox =
        PlateAnchorContract.decode(database.dao().getSetById(setId)!!.aiPlateBoxJson)!!

    // ---------------------------------------------------------------------------------------------------------
    // PLT-11 / CUE-7: the form flags of a set are the same after it is measured again
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `PLT-11 CUE-7 a squat filmed from behind keeps its knee and hip-shift flags, and its side-view checks stay off, when it is measured again`() = runBlocking {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            leadOutSec = 0.6,
            injectedFaults = listOf(FaultInjection("SQ-8", 0.28, setOf(2)), FaultInjection("SQ-11", 6.0, setOf(3)))
        )
        // ADR 19 / M_CUE3: opt into phone SQ-11 so this test verifies PLT-11 preserves both SQ-8 and SQ-11 flags.
        settingsRepo.updateThreshold("sq11PhoneHipShiftEnabled", 1.0)
        val hipShiftOn = ThresholdConfig.DEFAULTS.withOverride("sq11PhoneHipShiftEnabled", 1.0)
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::shoulderY)
        val pass = passFor(scene)
        val bundle = recordOffline(pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm, "squat_from_behind.mp4", thresholds = hipShiftOn)
        val dao = database.dao()
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)

        val before = flagsOf(bundle.setId)
        assertEquals(3, before.reps.size)
        assertTrue("rep 2 has the knee flag: $before", "SQ-8" in before.reps[1].faults)
        assertTrue("rep 3 has the hip-shift flag: $before", "SQ-11" in before.reps[2].faults)
        val sideViewChecks = listOf("SQ-2", "SQ-3", "SQ-7")
        for (rep in before.reps) {
            for (check in sideViewChecks) {
                assertTrue("rep ${rep.repIndex}: $check is off from behind: ${rep.notEvaluated}", "$check:front_rear_view" in rep.notEvaluated)
                assertFalse("rep ${rep.repIndex}: no $check flag from behind", check in rep.faults)
            }
            assertTrue("rep ${rep.repIndex}: SQ-4 is not measured: ${rep.notEvaluated}", "SQ-4:heels_not_measured" in rep.notEvaluated)
            assertTrue("rep ${rep.repIndex}: SQ-6 is not measured: ${rep.notEvaluated}", "SQ-6:lockout_not_measured" in rep.notEvaluated)
            assertFalse("rep ${rep.repIndex}: no SQ-4 flag from behind", "SQ-4" in rep.faults)
        }

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("the plate was looked for afresh", 2, scene.detectCalls)
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals("flags and switched-off checks are what they were", before, flagsOf(bundle.setId))
    }

    @Test
    fun `PLT-11 CUE-7 a squat filmed at an angle gets no side-view flags when it is measured again`() = runBlocking {
        // The rear-oblique set of SquatVariantAndRulesTest: wrists flickering in and out, one foot drawn lower.
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, cameraViewAngle = CameraViewAngle.FRONT_REAR, repCount = 3, leadOutSec = 0.6)
        val angledFrames = SyntheticLiftGenerator.generateRawFrames(spec).mapIndexed { idx, f ->
            f.copy(
                imageLandmarks = f.imageLandmarks.mapIndexed { lmIdx, lm ->
                    when (lmIdx) {
                        LandmarkIndex.LEFT_WRIST.index -> lm.copy(x = 0.34, visibility = if (idx % 17 in 5..8) 0.85 else 0.10)
                        LandmarkIndex.RIGHT_WRIST.index -> lm.copy(x = 0.66, visibility = if (idx % 19 in 10..14) 0.88 else 0.10)
                        LandmarkIndex.RIGHT_ANKLE.index -> lm.copy(y = (lm.y + 0.06).coerceAtMost(0.95))
                        else -> lm
                    }
                }
            )
        }
        assertEquals(CameraViewAngle.OBLIQUE, FramingEvaluator.classifyViewAngle(angledFrames.first { it.numPosesDetected >= 1 }))
        val scene = PlateScene(angledFrames, ::shoulderY)
        val pass = passFor(scene)
        val bundle = recordOffline(pass, angledFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm, "squat_at_an_angle.mp4")
        assertEquals("PLATE_TRACKED", database.dao().getSetById(bundle.setId)!!.analysisSource)

        val before = flagsOf(bundle.setId)
        assertEquals(3, before.reps.size)
        for (rep in before.reps) {
            // DPT-1: depth is not measured from any view; the squat's other side-view checks are off because of the angle
            assertTrue("rep ${rep.repIndex}: depth is not measured: ${rep.notEvaluated}", "SQ-1:depth_not_measured" in rep.notEvaluated)
            assertFalse("rep ${rep.repIndex}: ${rep.notEvaluated}", "SQ-1:oblique_view" in rep.notEvaluated)
            assertTrue("rep ${rep.repIndex}: hips-first is not judged at an angle: ${rep.notEvaluated}", "SQ-2:oblique_view" in rep.notEvaluated)
        }
        val sideViewFlags = setOf("SQ-1", "SQ-2", "SQ-3", "SQ-4", "SQ-7")
        assertTrue("no side-view flag at set end: $before", before.reps.none { rep -> rep.faults.any { it in sideViewFlags } })

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        val after = flagsOf(bundle.setId)
        assertTrue("no side-view flag after the re-measure: $after", after.reps.none { rep -> rep.faults.any { it in sideViewFlags } })
        assertEquals("flags and switched-off checks are what they were", before, after)
    }

    @Test
    fun `PLT-11 CUE-7 a deadlift judged against the lifter's own baseline is judged against it again when it is measured again`() = runBlocking {
        val dao = database.dao()
        // A stored baseline with a much more upright start than this set's: only against the baseline is the back
        // angle of this set flagged (DL-4). Without a baseline the fixed limit (15 degrees) applies and nothing is.
        val lifterId = dao.upsertLifterProfile(LifterProfileEntity(heightCm = 175.0, createdAt = 1_796_000_000_000L))
        dao.insertBaseline(
            BaselineEntity(
                lifterId = lifterId,
                lift = LiftType.DEADLIFT.name,
                variant = LiftVariant.CONVENTIONAL.name,
                startAnglesJson = BaselineCalculator.encodeStartAnglesJson(
                    BaselineStartAngles(backAngleDeg = 80.0, shinAngleDeg = 75.0, shoulderToBarOffsetCm = 3.0)
                ),
                romCm = 50.0,
                referenceRepId = null,
                normalizedLandmarkSequenceJson = "{}",
                createdAt = 1_796_000_000_000L
            )
        )
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6)
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::wristY)
        val pass = passFor(scene)
        val bundle = recordOffline(pass, scene.poseFrames, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, spec.scalePxPerCm, "deadlift_with_baseline.mp4")
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)

        val before = flagsOf(bundle.setId)
        assertEquals(3, before.reps.size)
        assertTrue("DPT-2: only a squat rep says its depth was not measured: $before", before.reps.none { rep -> rep.notEvaluated.any { it.startsWith("SQ-1:") } })
        val baselineFlag = before.faultRows.filter { it.faultId == "DL-4" }
        assertTrue("the baseline's back-angle check flagged the set: $before", baselineFlag.isNotEmpty())
        assertTrue("the limit used is the baseline's (80 - 8 degrees), not the fixed 15", baselineFlag.all { abs(it.thresholdUsed - 72.0) < 1e-6 })

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("flags are what they were, with the baseline's limit", before, flagsOf(bundle.setId))
    }

    @Test
    fun `PLT-11 a box squat is judged for depth against the same box when it is measured again`() = runBlocking {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.BOX_BARBELL,
            repCount = 4,
            leadOutSec = 0.6,
            injectedFaults = listOf(FaultInjection("SQ-1", -5.5, setOf(3)))
        )
        // DPT-1 / M_VAR1: the box's missed touch and phone box detection run with their opt-in switches on
        settingsRepo.updateThreshold(PHONE_DEPTH_SWITCH, 1.0)
        settingsRepo.updateThreshold("sqPhoneVariantAutoDetectEnabled", 1.0)
        val boxDepthThresholds = ThresholdConfig.fromMap(
            PHONE_DEPTH_ON.toMap() + ("sqPhoneVariantAutoDetectEnabled" to 1.0)
        )
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::shoulderY)
        val pass = passFor(scene)
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm, "box_squat.mp4", thresholds = boxDepthThresholds
        )
        val dao = database.dao()
        val set = dao.getSetById(bundle.setId)!!
        assertEquals("PLATE_TRACKED", set.analysisSource)
        assertEquals("the phone saw the box", LiftVariant.BOX_BARBELL.name, set.variant)

        val before = flagsOf(bundle.setId)
        assertEquals(4, before.reps.size)
        assertEquals("only the rep that stopped above the box is flagged for depth", listOf(3), before.reps.filter { "SQ-1" in it.faults }.map { it.repIndex })

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("flags are what they were", before, flagsOf(bundle.setId))
    }

    @Test
    fun `PLT-11 measuring again judges form over the frames of the stored clip only, as an AI re-analysis does`() = runBlocking {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            leadOutSec = 0.6,
            injectedFaults = listOf(FaultInjection("SQ-8", 0.28, setOf(2)), FaultInjection("SQ-11", 6.0, setOf(3)))
        )
        // ADR 19 / M_CUE3: opt into phone SQ-11 so this test verifies stored-clip scoping on rep 3's SQ-11 flag.
        settingsRepo.updateThreshold("sq11PhoneHipShiftEnabled", 1.0)
        val hipShiftOn = ThresholdConfig.DEFAULTS.withOverride("sq11PhoneHipShiftEnabled", 1.0)
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::shoulderY)
        val pass = passFor(scene)
        val bundle = recordOffline(pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm, "squat_short_clip.mp4", thresholds = hipShiftOn)
        val dao = database.dao()
        val set = dao.getSetById(bundle.setId)!!
        assertEquals("PLATE_TRACKED", set.analysisSource)
        val before = flagsOf(bundle.setId)
        assertTrue("rep 3 has the hip-shift flag: $before", "SQ-11" in before.reps[2].faults)

        // The stored clip is cut short: it ends 0.3 s after rep 2, while the landmark recording runs on through
        // rep 3. An AI re-analysis judges body tracking over the clip's own stretch of time; so does a re-measure.
        val clip = File(set.videoUri!!)
        assertTrue("the stored video is the trimmed clip", clip.exists() && clip.nameWithoutExtension.endsWith("_trimmed"))
        if (clip.length() <= 1024L) clip.appendBytes(ByteArray(2048))
        val endOfRep2 = bundle.localizedSet.stateMachineSnapshot.completedReps[1].phaseTimestamps.repEndMs
        val clipDurationMs = endOfRep2 + 300L - set.trimmedStartMs
        ShadowMediaMetadataRetriever.addMetadata(clip.absolutePath, MediaMetadataRetriever.METADATA_KEY_DURATION, clipDurationMs.toString())

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        val after = flagsOf(bundle.setId)
        assertEquals("the plate (the drawn video is not cut) still gives three reps", 3, after.reps.size)
        assertEquals("the reps inside the clip keep their flags", before.reps.take(2), after.reps.take(2))
        assertEquals(
            "the rep after the clip's end has no body tracking to judge; as a squat rep it still says depth, heels, and lockout were not measured (DPT-2 / M_CUE2)",
            RepFlags(3, emptyList(), listOf("SQ-1:depth_not_measured", "SQ-4:heels_not_measured", "SQ-6:lockout_not_measured")),
            after.reps[2]
        )
    }

    @Test
    fun `DPT-1 a saved squat set keeps its depth flag until it is measured again, and then follows the rule now in force`() = runBlocking {
        // A set as a build before M_DEPTH2 stored it: the phone's depth reading on, rep 2 flagged as high
        settingsRepo.updateThreshold(PHONE_DEPTH_SWITCH, 1.0)
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 3,
            leadOutSec = 0.6,
            injectedFaults = listOf(FaultInjection("SQ-1", -5.5, setOf(2)))
        )
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::shoulderY)
        val pass = passFor(scene)
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm, "saved_high_squat.mp4", thresholds = PHONE_DEPTH_ON
        )
        assertEquals("PLATE_TRACKED", database.dao().getSetById(bundle.setId)!!.analysisSource)
        val saved = flagsOf(bundle.setId)
        assertEquals("the saved set has its depth flag on rep 2", listOf(2), saved.reps.filter { "SQ-1" in it.faults }.map { it.repIndex })
        assertEquals(listOf(2), saved.faultRows.filter { it.faultId == "SQ-1" }.map { it.repIndex })
        assertTrue("and no rep says depth was not measured", saved.reps.none { rep -> rep.notEvaluated.any { it.startsWith("SQ-1:") } })

        // The build with the reading off: turning it off rewrites nothing
        settingsRepo.updateThreshold(PHONE_DEPTH_SWITCH, 0.0)
        assertEquals("the saved set is as it was", saved, flagsOf(bundle.setId))

        // Measured again from the plate, the set follows the rule now in force
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        val after = flagsOf(bundle.setId)
        assertEquals(3, after.reps.size)
        assertTrue("no depth flag is left: $after", after.reps.none { "SQ-1" in it.faults } && after.faultRows.none { it.faultId == "SQ-1" })
        assertTrue("every rep says depth was not measured: $after", after.reps.all { "SQ-1:depth_not_measured" in it.notEvaluated })
        assertEquals("the other flags are what they were", saved.reps.map { it.faults - "SQ-1" }, after.reps.map { it.faults })
    }

    @Test
    fun `DPT-1 an AI re-analysis of a plate-measured saved squat set leaves its reps when the plate is not found again, and writes them by the rule in force when it is`() = runBlocking {
        // A plate-measured set as a build before M_DEPTH2 stored it: the depth reading on, rep 2 flagged as high
        settingsRepo.updateThreshold(PHONE_DEPTH_SWITCH, 1.0)
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 3,
            leadOutSec = 0.6,
            injectedFaults = listOf(FaultInjection("SQ-1", -5.5, setOf(2)))
        )
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::shoulderY)
        val fakeGemini = FakeGeminiClient()
        val pass = passFor(scene, fakeGemini)
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm, "saved_plate_squat_review.mp4", thresholds = PHONE_DEPTH_ON
        )
        val dao = database.dao()
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertFalse("the set was stored without an AI review", bundle.usedGemini)
        val saved = flagsOf(bundle.setId)
        val savedReps = dao.getRepsForSet(bundle.setId)
        assertEquals(listOf(2), saved.reps.filter { "SQ-1" in it.faults }.map { it.repIndex })
        settingsRepo.updateThreshold(PHONE_DEPTH_SWITCH, 0.0)
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedRepTimes = aiRepWindows(scene)

        // The review runs, but this time the plate is not found (its saved pick is gone and the search finds
        // nothing): the plate-measured reps stay as they are stored. They are not replaced by the body tracking's
        // reps for the sake of the depth rule.
        dao.updateSet(dao.getSetById(bundle.setId)!!.copy(aiPlateBoxJson = null))
        scene.finderAnswer = { _, _, _ -> null }
        assertNotNull(pass.reanalyzeExistingSet(setId = bundle.setId, mode = DebriefMode.DEEP))
        assertEquals("the stored reps are untouched", savedReps, dao.getRepsForSet(bundle.setId))
        assertEquals("an unsuccessful plate search cannot relabel retained plate rows",
            SetAnalysisSource.PLATE_TRACKED.name, dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(saved, flagsOf(bundle.setId))

        // The review runs again and the plate is found: the reps are written again, by the rule now in force
        scene.finderAnswer = { scale, reliable, thresholds -> scene.plateAt(scene.firstTurnFrame, scale, reliable, thresholds) }
        assertNotNull(pass.reanalyzeExistingSet(setId = bundle.setId, mode = DebriefMode.DEEP))
        val after = flagsOf(bundle.setId)
        assertEquals(3, after.reps.size)
        assertTrue("no depth flag is left: $after", after.reps.none { "SQ-1" in it.faults } && after.faultRows.none { it.faultId == "SQ-1" })
        assertTrue("every rep says depth was not measured: $after", after.reps.all { "SQ-1:depth_not_measured" in it.notEvaluated })
    }

    // ---------------------------------------------------------------------------------------------------------
    // CUE-10: the "cue was spoken" marks of a set are kept whenever its reps are written again
    // ---------------------------------------------------------------------------------------------------------

    private val hipsShotUp = FaultInjection("DL-7", 1.9, setOf(2))

    /** What the live session logs for a set in which one cue was played aloud and one was only decided on. */
    private fun liveCueLog(spokenAtMs: Long): List<CueLogEntry> = listOf(
        CueLogEntry(
            timestampMs = spokenAtMs,
            faultIdOrEvent = "DL-7",
            text = "Chest up as you push.",
            triggerValues = "measured=1.9, threshold=1.5",
            delivered = true,
            spoken = true
        ),
        CueLogEntry(
            timestampMs = spokenAtMs + 4_000L,
            faultIdOrEvent = "DL-13",
            text = "Last reps are slowing.",
            triggerValues = "measured=0.3, threshold=0.2",
            delivered = true,
            spoken = false
        )
    )

    private fun assertCueMarkKept(flags: SetFlags, what: String) {
        val spokenRows = flags.faultRows.filter { it.faultId == "DL-7" }
        assertTrue("$what: the flag the cue was about is there: $flags", spokenRows.isNotEmpty())
        assertTrue("$what: its rows say the cue was spoken: $spokenRows", spokenRows.all { it.cueSpoken && it.cueText == "Chest up as you push." })
        assertTrue("$what: no other row is marked: $flags", flags.faultRows.filter { it.faultId != "DL-7" }.none { it.cueSpoken || it.cueText != null })
    }

    @Test
    fun `CUE-10 a spoken cue stays marked on its fault rows when the set is measured again from the plate`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6, injectedFaults = listOf(hipsShotUp))
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::wristY)
        val pass = passFor(scene)
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, spec.scalePxPerCm, "deadlift_spoken_cue.mp4",
            liveCueLogs = liveCueLog(spokenAtMs = scene.timeOf(scene.firstTurnFrame) + 2_000L)
        )
        val dao = database.dao()
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(2, dao.getCueLogsForSet(bundle.setId).size)
        val before = flagsOf(bundle.setId)
        assertCueMarkKept(before, "at set end")

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        val after = flagsOf(bundle.setId)
        assertCueMarkKept(after, "after the re-measure")
        assertEquals(before, after)
        assertEquals("the cue log itself is untouched", 2, dao.getCueLogsForSet(bundle.setId).size)
    }

    @Test
    fun `CUE-10 a spoken cue stays marked when an AI review of a plate-measured set measures it from the plate again`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6, injectedFaults = listOf(hipsShotUp))
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::wristY)
        val fakeGemini = FakeGeminiClient()
        val pass = passFor(scene, fakeGemini)
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, spec.scalePxPerCm, "deadlift_spoken_cue_review.mp4",
            liveCueLogs = liveCueLog(spokenAtMs = scene.timeOf(scene.firstTurnFrame) + 2_000L)
        )
        val dao = database.dao()
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertFalse("the set was stored without an AI review", bundle.usedGemini)
        val before = flagsOf(bundle.setId)
        assertCueMarkKept(before, "at set end")

        val report = pass.reanalyzeExistingSet(setId = bundle.setId, mode = DebriefMode.DEEP)
        assertNotNull(report)
        assertEquals("deep", report!!.mode)
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertCueMarkKept(flagsOf(bundle.setId), "after the AI review")
    }

    @Test
    fun `CUE-10 a spoken cue stays marked when an AI review drops a rep and when the landmarks are repaired`() = runBlocking {
        // A set measured from body tracking (no plate found): both paths write its reps and fault rows again.
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 5, leadOutSec = 0.6, injectedFaults = listOf(hipsShotUp))
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val scene = PlateScene(frames, ::wristY).apply { finderAnswer = { _, _, _ -> null } }
        val fakeGemini = FakeGeminiClient()
        val pass = passFor(scene, fakeGemini)
        val bundle = recordOffline(
            pass, frames, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, spec.scalePxPerCm, "deadlift_body_tracked_spoken_cue.mp4",
            liveCueLogs = liveCueLog(spokenAtMs = scene.timeOf(scene.firstTurnFrame) + 2_000L)
        )
        val dao = database.dao()
        assertNotEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(5, dao.getRepsForSet(bundle.setId).count { it.counted })
        assertCueMarkKept(flagsOf(bundle.setId), "at set end")

        // 1. Landmark repair writes the reps again.
        assertTrue(pass.repairSetSegmentationFromLandmarks(bundle.setId, allowAiReanalysis = false))
        assertEquals(5, dao.getRepsForSet(bundle.setId).count { it.counted })
        assertCueMarkKept(flagsOf(bundle.setId), "after the landmark repair")

        // 2. An AI review says rep 1 was not a rep: the reps are written again, one fewer.
        fakeGemini.simulatedObservedRepCount = 4
        fakeGemini.simulatedFalseRepIndices = listOf(1)
        fakeGemini.simulatedRepCountNote = "Rep 1 was walking into the bar before lifting."
        assertNotNull(pass.reanalyzeExistingSet(setId = bundle.setId, mode = DebriefMode.DEEP))
        assertEquals(4, dao.getRepsForSet(bundle.setId).count { it.counted })
        val afterReview = flagsOf(bundle.setId)
        assertCueMarkKept(afterReview, "after the AI review dropped a rep")
        assertEquals("the flagged rep moved up one place", listOf(1), afterReview.faultRows.filter { it.faultId == "DL-7" }.map { it.repIndex })
    }

    // ---------------------------------------------------------------------------------------------------------
    // PLT-16: which saved plate pick is looked for afresh, where the search starts, and what a failure leaves
    // ---------------------------------------------------------------------------------------------------------

    /** A plate-measured 3-rep squat whose saved pick the phone found by itself, with AI rep times stored on the set. */
    private suspend fun plateMeasuredSquat(scene: PlateScene, pass: OfflinePosePass, fileName: String): ProcessedSetBundle {
        val bundle = recordOffline(pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, fileName)
        val dao = database.dao()
        val set = dao.getSetById(bundle.setId)!!
        assertEquals("PLATE_TRACKED", set.analysisSource)
        assertTrue(OfflinePlateSelector.isOnDeviceAnchor(PlateAnchorContract.decode(set.aiPlateBoxJson)!!))
        assertEquals(1, scene.detectCalls)
        // What an AI review leaves on a set: the times of the reps it saw (here: the reps body tracking found).
        val aiRepTimes = bundle.localizedSet.stateMachineSnapshot.completedReps.map {
            AiRepTime(it.phaseTimestamps.repStartMs, it.phaseTimestamps.repEndMs)
        }
        assertEquals(3, aiRepTimes.size)
        dao.updateSet(set.copy(aiRepTimesJson = json.encodeToString(ListSerializer(AiRepTime.serializer()), aiRepTimes)))
        return bundle
    }

    private fun squatScene(): PlateScene =
        PlateScene(SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, leadOutSec = 0.6)), ::shoulderY)

    @Test
    fun `PLT-16 a saved pick the phone found by itself is looked for afresh, starting at the moment of most movement`() = runBlocking {
        val scene = squatScene()
        val pass = passFor(scene)
        val bundle = plateMeasuredSquat(scene, pass, "squat_look_afresh.mp4")
        val dao = database.dao()
        val set = dao.getSetById(bundle.setId)!!
        val firstPick = savedPick(bundle.setId)
        assertEquals(scene.timeOf(scene.firstTurnFrame), firstPick.timestampMs)
        val repsBefore = dao.getRepsForSet(bundle.setId)

        // The AI's first rep and the moment of most movement are different moments of the set: the motion scan
        // reports the second rep, and this time the finder answers with the plate at the bottom of that rep.
        val aiFirstRep = json.decodeFromString(ListSerializer(AiRepTime.serializer()), set.aiRepTimesJson!!).first()
        val aiMoment = PlateAnchorContract.chooseAnchorTimestampRawMs(LiftType.BACK_SQUAT, aiFirstRep)
        val secondRepBottom = (scene.firstTurnFrame + 1 until scene.centreY.size).first { i ->
            scene.centreY[i] >= scene.centreY[scene.firstTurnFrame] - 0.5 && scene.centreY[i - 1] < scene.centreY[i] &&
                scene.timeOf(i) > aiFirstRep.endMs
        }
        scene.motionFrame = secondRepBottom - 12
        val motionMoment = scene.timeOf(scene.motionFrame)
        assertTrue("the two moments are well apart", abs(motionMoment - aiMoment) > 800L)
        scene.finderAnswer = { scale, reliable, thresholds -> scene.plateAt(secondRepBottom, scale, reliable, thresholds) }

        assertTrue(
            "the button is offered on a healthy plate-measured set whose plate the phone found",
            com.example.formcoach.ui.SetAnalysisNotices.offersPlateRemeasure(
                analysisSource = set.analysisSource, hasVideo = true, aiCountDiffers = false,
                plateAnchorJson = set.aiPlateBoxJson, plateTrackingEnabled = true
            )
        )
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))

        assertEquals("the finder was asked again", 2, scene.detectCalls)
        assertEquals("at set end, with no AI review, the search started at the moment of most movement", listOf(scene.timeOf(scene.firstHalfWayFrame)), scene.candidatesSeen[0])
        assertEquals("the re-measure looks at the moment of most movement first and at the AI's first rep after it", listOf(motionMoment, aiMoment), scene.candidatesSeen[1])
        val newPick = savedPick(bundle.setId)
        assertEquals("the new pick is saved", scene.timeOf(secondRepBottom), newPick.timestampMs)
        assertTrue(OfflinePlateSelector.isOnDeviceAnchor(newPick))
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        // The same plate found at another moment measures the same set.
        val repsAfter = dao.getRepsForSet(bundle.setId)
        assertEquals(repsBefore.size, repsAfter.size)
        repsBefore.zip(repsAfter).forEach { (b, a) ->
            assertEquals(b.romCm, a.romCm, 2.0)
            assertEquals(b.meanVelocityMpS, a.meanVelocityMpS, 0.04)
        }
    }

    @Test
    fun `PLT-16 a saved pick from the cloud locator or one made by hand is kept and the finder is not asked`() = runBlocking {
        val scene = squatScene()
        val pass = passFor(scene)
        val bundle = plateMeasuredSquat(scene, pass, "squat_keep_pick.mp4")
        val dao = database.dao()
        val phonePick = savedPick(bundle.setId)
        // The finder would answer with the plate stored on the rack: if it were asked, the set could not be measured.
        scene.finderAnswer = { scale, reliable, thresholds -> scene.rackPlateAt(scene.firstTurnFrame, scale, reliable, thresholds) }

        // 1. The same box as the cloud locator stores it.
        val cloudJson = PlateAnchorContract.encode(
            phonePick.copy(isStandard45cm = true, label = "45 lb bumper plate", estimatedDiameterCm = 45.0, diameterConfidence = "HIGH")
        )
        dao.updateSet(dao.getSetById(bundle.setId)!!.copy(aiPlateBoxJson = cloudJson))
        assertFalse(
            "nothing to re-measure on a plate the cloud locator picked",
            com.example.formcoach.ui.SetAnalysisNotices.offersPlateRemeasure("PLATE_TRACKED", true, false, cloudJson, true)
        )
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("the finder was not asked", 1, scene.detectCalls)
        assertEquals("the cloud pick is kept as it was", cloudJson, dao.getSetById(bundle.setId)!!.aiPlateBoxJson)
        assertEquals(3, dao.getRepsForSet(bundle.setId).size)

        // 2. The same box as a pick made by hand stores it.
        val manualJson = PlateAnchorContract.encode(
            OfflinePlateSelector.buildManualAnchorBox(
                timestampMs = phonePick.timestampMs,
                centerXNorm = scene.centreX / scene.w,
                centerYNorm = scene.centreY[scene.firstTurnFrame] / scene.h,
                radiusYNorm = scene.radius / scene.h,
                aspectRatioWOverH = scene.w.toDouble() / scene.h.toDouble(),
                diameterCm = 45.0
            )
        )
        dao.updateSet(dao.getSetById(bundle.setId)!!.copy(aiPlateBoxJson = manualJson))
        assertFalse(
            "nothing to re-measure on a plate picked by hand",
            com.example.formcoach.ui.SetAnalysisNotices.offersPlateRemeasure("PLATE_TRACKED", true, false, manualJson, true)
        )
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("the finder was not asked", 1, scene.detectCalls)
        assertEquals("the hand-made pick is kept as it was", manualJson, dao.getSetById(bundle.setId)!!.aiPlateBoxJson)
        assertEquals(3, dao.getRepsForSet(bundle.setId).size)
    }

    @Test
    fun `PLT-15 verified visual ruler survives Room and a missed re-search without a cloud request`() = runBlocking {
        val scene = squatScene()
        val client = FakeGeminiClient()
        val pass = passFor(scene, client)
        scene.finderAnswer = { scale, reliable, th ->
            PlateFaceMatcher.applyCalibration(scene.plateAt(scene.firstTurnFrame, scale, reliable, th), th)
        }
        val id = plateMeasuredSquat(scene, pass, "visual_ruler.mp4").setId
        val pick = savedPick(id)
        assertEquals(PlateFaceMatcher.LABEL, pick.label)
        assertEquals(20.5, pick.estimatedDiameterCm!!, 0.0)
        val before = database.dao().getRepsForSet(id).map { it.romCm }
        scene.finderAnswer = { _, _, _ -> null }
        assertEquals(null, pass.trackPlateForExistingSet(id))
        assertEquals(pick, savedPick(id))
        assertEquals(before, database.dao().getRepsForSet(id).map { it.romCm })
        assertEquals(0, client.plateLocatorCallCount)
    }

    @Test
    fun `PLT-16 when the fresh search finds nothing the saved pick is used and the cloud locator is not asked`() = runBlocking {
        val scene = squatScene()
        val fakeGemini = FakeGeminiClient()
        val pass = passFor(scene, fakeGemini)
        val bundle = plateMeasuredSquat(scene, pass, "squat_search_finds_nothing.mp4")
        val dao = database.dao()
        val savedJson = dao.getSetById(bundle.setId)!!.aiPlateBoxJson
        val repsBefore = dao.getRepsForSet(bundle.setId)
        assertEquals("nothing was sent to the cloud at set end", 0, fakeGemini.plateLocatorCallCount)
        // The cloud locator is allowed by the settings and would answer; it must not be asked for a set that
        // already has a pick.
        val settings = settingsRepo.getAppSettings()
        assertNotEquals(UploadPolicy.NEVER, settings.uploadPolicy)
        assertEquals(PlateDetectionMode.OFFLINE_FIRST, settings.plateDetectionMode)
        fakeGemini.simulatedPlateAnchor = scene.plateAt(scene.firstTurnFrame, null, false, ThresholdConfig.DEFAULTS).copy(label = "45 lb bumper plate")
        scene.finderAnswer = { _, _, _ -> null }

        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))

        assertEquals("the finder was asked", 2, scene.detectCalls)
        assertEquals("the cloud locator was not", 0, fakeGemini.plateLocatorCallCount)
        assertEquals("the saved pick is kept as it was", savedJson, dao.getSetById(bundle.setId)!!.aiPlateBoxJson)
        val repsAfter = dao.getRepsForSet(bundle.setId)
        assertEquals(repsBefore.size, repsAfter.size)
        repsBefore.zip(repsAfter).forEach { (b, a) ->
            assertEquals(b.romCm, a.romCm, 1e-9)
            assertEquals(b.meanVelocityMpS, a.meanVelocityMpS, 1e-9)
        }
    }

    @Test
    fun `PLT-16 a new pick that cannot be followed leaves the set's numbers and its saved pick as they were`() = runBlocking {
        val scene = squatScene()
        val pass = passFor(scene)
        val bundle = plateMeasuredSquat(scene, pass, "squat_new_pick_fails.mp4")
        val dao = database.dao()
        val savedJson = dao.getSetById(bundle.setId)!!.aiPlateBoxJson
        val repsBefore = dao.getRepsForSet(bundle.setId)
        val flagsBefore = flagsOf(bundle.setId)
        scene.finderAnswer = { scale, reliable, thresholds -> scene.rackPlateAt(scene.firstTurnFrame, scale, reliable, thresholds) }

        val message = pass.trackPlateForExistingSet(bundle.setId)

        assertNotNull("the lifter is told the plate could not be followed", message)
        assertTrue(message!!, message.contains("Pick Plate Manually"))
        assertEquals(2, scene.detectCalls)
        val set = dao.getSetById(bundle.setId)!!
        assertEquals("the saved pick is the one the numbers were measured from", savedJson, set.aiPlateBoxJson)
        assertEquals("PLATE_TRACKED", set.analysisSource)
        assertEquals(repsBefore, dao.getRepsForSet(bundle.setId))
        assertEquals(flagsBefore, flagsOf(bundle.setId))
    }

    @Test
    fun `PLT-16 a set that had no pick keeps the pick of a failed attempt`() = runBlocking {
        // Kept from before M_PLT6: a pick the cloud locator was paid for is not asked for twice.
        val scene = squatScene().apply { finderAnswer = { _, _, _ -> null } }
        val pass = passFor(scene)
        val bundle = recordOffline(pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "squat_no_pick_yet.mp4")
        val dao = database.dao()
        val stored = dao.getSetById(bundle.setId)!!
        assertNotEquals("PLATE_TRACKED", stored.analysisSource)
        assertEquals(null, stored.aiPlateBoxJson)
        val repsBefore = dao.getRepsForSet(bundle.setId)
        scene.finderAnswer = { scale, reliable, thresholds -> scene.rackPlateAt(scene.firstTurnFrame, scale, reliable, thresholds) }

        assertNotNull(pass.trackPlateForExistingSet(bundle.setId))

        val after = dao.getSetById(bundle.setId)!!
        assertEquals(stored.analysisSource, after.analysisSource)
        assertEquals("the attempt's pick is stored", scene.timeOf(scene.firstTurnFrame), PlateAnchorContract.decode(after.aiPlateBoxJson)!!.timestampMs)
        assertEquals(repsBefore, dao.getRepsForSet(bundle.setId))
    }

    // ---------------------------------------------------------------------------------------------------------
    // PLT-16 (M_PLT6B): every plate search on the phone starts at the moments of most movement
    // ---------------------------------------------------------------------------------------------------------

    /** What an AI review returns for the set: one rep window around each of the plate's turning points (clip seconds). */
    private fun aiRepWindows(scene: PlateScene): List<IssueTimestampRangeDto> = scene.turnFrames.map { f ->
        IssueTimestampRangeDto(startSec = (scene.timeOf(f) - 1_200L) / 1000.0, endSec = (scene.timeOf(f) + 1_400L) / 1000.0)
    }

    /** The moment the AI review's first rep stands for in a plate search, from the rep times stored with the set. */
    private suspend fun aiFirstRepMoment(setId: Long, liftType: LiftType): Long {
        val stored = database.dao().getSetById(setId)!!.aiRepTimesJson
        assertNotNull("the AI review's rep times are stored with the set", stored)
        val firstRep = json.decodeFromString(ListSerializer(AiRepTime.serializer()), stored!!).first()
        return PlateAnchorContract.chooseAnchorTimestampRawMs(liftType, firstRep)
    }

    @Test
    fun `PLT-16 with early tracking off the set-end search still tries motion first then the AI moment`() = runBlocking {
        val scene = squatScene()
        assertEquals(3, scene.turnFrames.size)
        // The moment of most movement lies in the third rep; the AI review's first rep is the first rep.
        scene.motionFrame = scene.turnFrames[2] - 10
        scene.finderAnswer = { scale, reliable, thresholds -> scene.plateAt(scene.turnFrames[2], scale, reliable, thresholds) }
        val fakeGemini = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedRepTimes = aiRepWindows(scene)
        }
        val pass = passFor(scene, fakeGemini)

        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "squat_set_end_with_review.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("pltTrackBeforeDebrief", 0.0)
        )

        val dao = database.dao()
        assertTrue("the AI review ran at the end of the set", bundle.usedGemini)
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(3, dao.getRepsForSet(bundle.setId).size)
        val motionMoment = scene.timeOf(scene.motionFrame)
        val aiMoment = aiFirstRepMoment(bundle.setId, LiftType.BACK_SQUAT)
        assertTrue("the two moments are well apart", abs(motionMoment - aiMoment) > 800L)
        assertEquals("the plate was looked for once", 1, scene.detectCalls)
        assertEquals("the moment of most movement first, the AI review's first rep after it", listOf(motionMoment, aiMoment), scene.candidatesSeen.single())
        assertEquals("the pick comes from that search", scene.timeOf(scene.turnFrames[2]), savedPick(bundle.setId).timestampMs)
        assertEquals("the cloud locator was not asked", 0, fakeGemini.plateLocatorCallCount)
    }

    @Test
    fun `PLT-16 an AI re-analysis that has to look for the plate looks at the moment of most movement first too`() = runBlocking {
        // A set stored offline with no plate found: measured from body tracking, no saved pick, no AI review yet.
        val scene = squatScene().apply { finderAnswer = { _, _, _ -> null } }
        val fakeGemini = FakeGeminiClient()
        val pass = passFor(scene, fakeGemini)
        val bundle = recordOffline(pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "squat_reviewed_later.mp4")
        val dao = database.dao()
        val stored = dao.getSetById(bundle.setId)!!
        assertFalse("no AI review at the end of the set", bundle.usedGemini)
        assertEquals(null, stored.aiPlateBoxJson)
        assertNotEquals("PLATE_TRACKED", stored.analysisSource)
        assertEquals(1, scene.detectCalls)

        // The AI review runs later, as for a queued set. This time the plate can be found.
        scene.motionFrame = scene.turnFrames[2] - 10
        scene.finderAnswer = { scale, reliable, thresholds -> scene.plateAt(scene.turnFrames[2], scale, reliable, thresholds) }
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedRepTimes = aiRepWindows(scene)
        assertNotNull(pass.reanalyzeExistingSet(setId = bundle.setId, mode = DebriefMode.DEEP))

        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        val motionMoment = scene.timeOf(scene.motionFrame)
        val aiMoment = aiFirstRepMoment(bundle.setId, LiftType.BACK_SQUAT)
        assertTrue("the two moments are well apart", abs(motionMoment - aiMoment) > 800L)
        assertEquals("the plate was looked for again", 2, scene.detectCalls)
        assertEquals("the moment of most movement first, the AI review's first rep after it", listOf(motionMoment, aiMoment), scene.candidatesSeen[1])
        assertEquals("the pick comes from that search", scene.timeOf(scene.turnFrames[2]), savedPick(bundle.setId).timestampMs)
        assertEquals("the cloud locator was not asked", 0, fakeGemini.plateLocatorCallCount)
    }

    // M_PLT8: the plate moves through five squats. The pose tracker loses the lifter on reps 2 and 4,
    // leaving only a partial count (like Dec 18, 11:02 PM). The plate tracker sees every drawn frame.
    private fun occludedSquat(): Pair<PlateScene, List<PoseFrame>> {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 5, leadInSec = 4.0)
        )
        val scene = PlateScene(frames, ::shoulderY)
        val hidden = listOf(scene.turnFrames[1], scene.turnFrames[3])
        return scene to frames.mapIndexed { index, frame ->
            if (hidden.any { abs(index - it) <= 44 }) frame.copy(numPosesDetected = 0) else frame
        }
    }

    @Test
    fun `PLT-7 GEM-4 failed re-review preserves five plate reps through a landmark repair`() = runBlocking {
        // Dec 18 11:02 PM: the pose tracker counted three without measurements, the plate measured five.
        val (scene, frames) = occludedSquat()
        val client = FakeGeminiClient(FakeGeminiBehavior.ALWAYS_INVALID_SCHEMA_FALLBACK_RULES)
        val pass = passFor(scene, client)
        val id = recordOffline(pass, frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5,
            "live_set_occluded_plate_back_squat.mp4").setId
        val dao = database.dao()
        val saved = dao.getSetById(id)!!
        val rows = dao.getRepsForSet(id)
        assertEquals(5, rows.count { it.counted })
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, saved.analysisSource)
        assertNotNull(saved.aiPlateBoxJson)
        val spoken = mutableListOf<String>()
        val failed = pass.reanalyzeExistingSet(id, DebriefMode.DEEP, onStreamingSummary = { spoken += it })!!
        assertEquals(3, client.recordedRequests.single().countOnlyRepCount)
        assertEquals("rules_only", failed.mode)
        assertTrue(failed.schemaFailedRawOutput.orEmpty().contains("broken_schema"))
        assertEquals(saved, dao.getSetById(id))
        assertEquals(rows, dao.getRepsForSet(id))
        assertEquals(listOf(failed.summary), spoken)
        assertTrue(failed.summary, failed.summary.startsWith("Measured 5 back squat reps from the barbell plate."))
        assertTrue(failed.rawJson.contains(failed.summary))
        assertTrue(failed.cameraFeedback.orEmpty().contains("losing sight"))
        assertEquals(1, scene.trackCalls)
        assertEquals(0, client.plateLocatorCallCount)

        assertTrue(pass.repairSetSegmentationFromLandmarks(id, allowAiReanalysis = false))
        assertEquals(rows, dao.getRepsForSet(id))
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, dao.getSetById(id)!!.analysisSource)
        val repaired = dao.getLatestReportForSet(id)!!
        assertEquals(failed.summary, repaired.summary)
        assertEquals(failed.schemaFailedRawOutput, repaired.schemaFailedRawOutput)
        assertEquals(1, client.callCount)
    }

    @Test
    fun `PLT-7 GEM-4 timeout retains plate provenance without an anchor and preserves faults and cues`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6,
            injectedFaults = listOf(hipsShotUp))
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::wristY)
        val timeout = RealGeminiClient(
            apiKeyProvider = { "test-only" }, baseUrl = "https://example.invalid/v1beta",
            httpClient = OkHttpClient.Builder().addInterceptor { throw SocketTimeoutException("timeout") }.build()
        )
        val pass = passFor(scene, timeout)
        val id = recordOffline(pass, scene.poseFrames, spec.liftType, spec.variant, spec.scalePxPerCm,
            "deadlift_plate_timeout.mp4", liveCueLogs = liveCueLog(scene.timeOf(scene.firstTurnFrame))).setId
        val dao = database.dao()
        val set = dao.getSetById(id)!!.copy(aiPlateBoxJson = null)
        dao.updateSet(set)
        val reps = dao.getRepsForSet(id)
        val faults = dao.getFaultsForSet(id)
        val cues = dao.getCueLogsForSet(id)
        assertTrue(faults.any { it.cueSpoken })
        val spoken = mutableListOf<String>()
        val failed = pass.reanalyzeExistingSet(id, DebriefMode.DEEP, onStreamingSummary = { spoken += it })!!
        assertTrue(failed.schemaFailedRawOutput.orEmpty().contains("SocketTimeoutException"))
        assertEquals(listOf(failed.summary), spoken)
        assertTrue(failed.summary.startsWith("Measured 3"))
        assertEquals(set, dao.getSetById(id))
        assertEquals(reps, dao.getRepsForSet(id))
        assertEquals(faults, dao.getFaultsForSet(id))
        assertEquals(cues, dao.getCueLogsForSet(id))
        assertEquals(1, scene.trackCalls)
    }

    @Test
    fun `PLT-21 failed re-review does not promote a rejected pick or clear the disagreement`() = runBlocking {
        val (scene, windows) = squat4PlateCounts3Scene()
        val client = FakeGeminiClient(simulatedObservedRepCount = 4).apply { simulatedRepTimes = windows }
        val pass = passFor(scene, client)
        val id = recordOffline(pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5,
            "disagrees.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY).setId
        val dao = database.dao()
        val prior = dao.getSetById(id)!!
        assertNotNull(prior.aiPlateBoxJson)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, prior.analysisReason)
        val reps = dao.getRepsForSet(id)
        client.behavior = FakeGeminiBehavior.HTTP_500_FALLBACK_RULES
        val spoken = mutableListOf<String>()
        val failed = pass.reanalyzeExistingSet(id, DebriefMode.DEEP, onStreamingSummary = { spoken += it })!!
        assertEquals(prior, dao.getSetById(id))
        assertEquals(reps, dao.getRepsForSet(id))
        assertEquals(listOf(failed.summary), spoken)
        assertFalse(failed.summary.contains("from the barbell plate"))
        assertEquals(1, scene.trackCalls)
    }

    @Test
    fun `PLT-16 GEM-3 GEM-8 first review gets exact plate stills without invented body measurements`() = runBlocking {
        val (scene, frames) = occludedSquat()
        val client = FakeGeminiClient(simulatedObservedRepCount = 5)
        val callbacks = mutableListOf<String>()
        val bundle = recordOffline(
            passFor(scene, client), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "first_review.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("gemMaxPhaseStills", 5.0),
            onSummary = { callbacks += it }
        )
        val request = client.recordedRequests.single()
        assertTrue(bundle.usedGemini)
        assertEquals(listOf(bundle.coachReport.summary), callbacks)
        assertEquals(3, request.countOnlyRepCount)
        assertEquals(0, request.kinematicPayload.repCount)
        assertTrue(request.kinematicPayload.reps.isEmpty())
        assertEquals(20, request.phaseStills.size)
        assertTrue(request.phaseStills.all { it.retrieverOptionUsed == MediaMetadataRetriever.OPTION_CLOSEST })
        val rows = database.dao().getRepsForSet(bundle.setId).sortedBy { it.repIndex }
        assertEquals(5, rows.size)
        assertEquals(rows.map { json.decodeFromString(PhaseTimestamps.serializer(), it.phaseTimestampsJson).bottomMs },
            request.phaseStills.filter { it.phaseLabel == RepKeyframe.MID_POINT_OR_BOTTOM }.map { it.rawTimestampMs })
        assertEquals(5, bundle.costEstimate.keyframeCount)
        assertEquals(5 * request.keyframeMediaResolution.imageTokens, bundle.costEstimate.keyframeInputTokens)
        assertEquals(bundle.costEstimate.totalInputTokens, database.dao().getLatestReportForSet(bundle.setId)!!.requestTokenEstimate)
        assertEquals(1, scene.trackCalls)
        assertEquals(0, client.plateLocatorCallCount)
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, database.dao().getSetById(bundle.setId)!!.analysisSource)
    }

    @Test
    fun `PLT-16 GEM-4 offline queued and timed out reviews announce only the final plate count and keep camera feedback`() = runBlocking {
        val (scene, frames) = occludedSquat()
        val dao = database.dao()
        val fake = FakeGeminiClient()
        var httpCalls = 0
        // Exercise the real client's timeout and fallback callbacks without any network traffic.
        val timeout = RealGeminiClient(
            apiKeyProvider = { "test-only" }, baseUrl = "https://example.invalid/v1beta",
            httpClient = OkHttpClient.Builder().addInterceptor {
                httpCalls++
                throw SocketTimeoutException("timeout")
            }.build()
        )
        for (case in listOf("never", "queued", "timeout", "schema")) {
            val summaries = mutableListOf<String>()
            val client = when (case) {
                "timeout" -> timeout
                "schema" -> FakeGeminiClient(FakeGeminiBehavior.ALWAYS_INVALID_SCHEMA_FALLBACK_RULES)
                else -> fake
            }
            val bundle = recordOffline(
                passFor(scene, client), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plate_$case.mp4",
                uploadPolicy = if (case == "never") UploadPolicy.NEVER else UploadPolicy.WIFI_ONLY,
                queued = case == "queued", onSummary = { summaries += it }
            )
            assertFalse(bundle.usedGemini)
            val set = dao.getSetById(bundle.setId)!!
            assertEquals(if (case == "queued") "queued" else "rules_only", set.status)
            assertEquals(0, set.countOnlyReps)
            assertEquals(5, dao.getRepsForSet(set.id).count { it.counted })
            val saved = dao.getLatestReportForSet(set.id)!!
            assertEquals(case, listOf(saved.summary), summaries)
            assertTrue(saved.summary, saved.summary.startsWith("Measured 5 back squat reps from the barbell plate"))
            assertFalse(saved.summary.contains("Bar speed and form checks weren't possible"))
            assertEquals(saved.summary, bundle.coachReport.summary)
            assertTrue(saved.rawJson.contains(saved.summary))
            assertTrue(saved.cameraFeedback.orEmpty().contains("lost", ignoreCase = true) ||
                saved.cameraFeedback.orEmpty().contains("losing sight", ignoreCase = true))
            assertEquals(listOf("Bar speed was measured for 5 reps."), bundle.coachReport.positives)
            assertEquals(0.0, saved.actualCostUsd, 0.0)
            if (case == "timeout") assertTrue(saved.schemaFailedRawOutput.orEmpty().contains("SocketTimeoutException"))
            if (case == "schema") assertTrue(saved.schemaFailedRawOutput.orEmpty().contains("broken_schema"))
        }
        assertTrue(httpCalls > 0)
        assertEquals(0, fake.callCount)
        assertEquals(0, fake.plateLocatorCallCount)
        assertEquals(4, scene.trackCalls)
    }

    @Test
    fun `PLT-16 FB-4 wrong lift discards the early measurement and retains body reps for correction`() = runBlocking {
        val (scene, _) = squat4PlateCounts3Scene()
        val client = FakeGeminiClient().apply { simulatedDetectedLift = "DEADLIFT" }
        val bundle = recordOffline(passFor(scene, client), scene.poseFrames, LiftType.BACK_SQUAT,
            LiftVariant.HIGH_BAR, 3.5, "wrong_lift.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY)
        val set = database.dao().getSetById(bundle.setId)!!
        assertEquals("DEADLIFT", set.aiDetectedLift)
        assertEquals(1, scene.trackCalls)
        assertNull(set.aiPlateBoxJson)
        assertNotEquals(SetAnalysisSource.PLATE_TRACKED.name, set.analysisSource)
        assertEquals(4, database.dao().getRepsForSet(set.id).count { it.counted })
        assertEquals(0, client.plateLocatorCallCount)
    }

    @Test
    fun `PLT-16 an offline miss never asks the cloud or repeats the search and a disabled tracker does no work`() = runBlocking {
        for (enabled in listOf(true, false)) {
            val scene = squatScene().apply { finderAnswer = { _, _, _ -> null } }
            val client = FakeGeminiClient()
            val spoken = mutableListOf<String>()
            val thresholds = ThresholdConfig.DEFAULTS.withOverride("pltEnabled", if (enabled) 1.0 else 0.0)
            val result = recordOffline(passFor(scene, client), scene.poseFrames, LiftType.BACK_SQUAT,
                LiftVariant.HIGH_BAR, 3.5, "offline_$enabled.mp4", thresholds = thresholds, onSummary = { spoken += it })
            assertEquals(0, client.callCount)
            assertEquals(0, client.plateLocatorCallCount)
            assertEquals(if (enabled) 1 else 0, scene.motionScans)
            assertEquals(if (enabled) 1 else 0, scene.detectCalls)
            assertEquals(listOf(result.coachReport.summary), spoken)
            assertFalse(result.coachReport.summary.contains("barbell plate"))
            assertEquals(3, result.kinematicPayload.repCount)
        }
    }

    @Test
    fun `PLT-16 GEM-3 equal counts keep body times and a good track is not repeated for AI windows`() = runBlocking {
        val scene = squatScene()
        val client = FakeGeminiClient(simulatedObservedRepCount = 3).apply { simulatedRepTimes = aiRepWindows(scene) }
        val bundle = recordOffline(passFor(scene, client), scene.poseFrames, LiftType.BACK_SQUAT,
            LiftVariant.HIGH_BAR, 3.5, "tie.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY)
        val request = client.recordedRequests.single()
        val body = request.segmentedReps.filter { it.counted }.flatMap { it.phaseTimestamps.keyframes() }
        assertEquals(12, body.size)
        assertEquals(body.map { it.timestampMs }, request.phaseStills.map { it.rawTimestampMs })
        assertEquals(12, bundle.costEstimate.keyframeCount)
        assertEquals(1, scene.trackCalls)
        assertEquals(1, scene.motionScans)
        assertEquals(1, scene.detectCalls)
        assertEquals(0, client.plateLocatorCallCount)
    }

    @Test
    fun `PLT-16 a miss tries only the new AI moment and never repeats a motion scan`() = runBlocking {
        val scene = squatScene()
        scene.motionFrame = scene.turnFrames.last()
        val client = FakeGeminiClient(simulatedObservedRepCount = 3).apply { simulatedRepTimes = aiRepWindows(scene) }
        scene.finderAnswer = { scale, reliable, thresholds ->
            if (client.callCount == 0) null else scene.plateAt(scene.firstTurnFrame, scale, reliable, thresholds)
        }
        val bundle = recordOffline(passFor(scene, client), scene.poseFrames, LiftType.BACK_SQUAT,
            LiftVariant.HIGH_BAR, 3.5, "hint.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY, mode = PlateDetectionMode.OFFLINE_ONLY)
        assertEquals(listOf(listOf(scene.timeOf(scene.motionFrame)), listOf(aiFirstRepMoment(bundle.setId, LiftType.BACK_SQUAT))), scene.candidatesSeen)
        assertEquals(1, scene.motionScans)
        assertEquals(1, scene.trackCalls)
        assertEquals(0, client.plateLocatorCallCount)
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, database.dao().getSetById(bundle.setId)!!.analysisSource)
    }

    @Test
    fun `PLT-16 a miss can use cloud after review only and Gemini first bypasses the prepass`() = runBlocking {
        for (mode in PlateDetectionMode.entries) {
            val (scene, frames) = occludedSquat()
            val client = FakeGeminiClient(simulatedObservedRepCount = 5).apply {
                simulatedPlateAnchor = scene.plateAt(scene.motionFrame, null, false, ThresholdConfig.DEFAULTS)
            }
            scene.finderAnswer = { _, _, _ -> null }
            val bundle = recordOffline(passFor(scene, client), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR,
                3.5, "cloud_$mode.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY, mode = mode)
            assertTrue(client.recordedRequests.single().phaseStills.isEmpty())
            assertEquals(if (mode == PlateDetectionMode.GEMINI_FIRST) 0 else 1, scene.detectCalls)
            assertEquals(if (mode == PlateDetectionMode.OFFLINE_ONLY) 0 else 1, client.plateLocatorCallCount)
            assertEquals(1, scene.motionScans)
            if (mode != PlateDetectionMode.OFFLINE_ONLY) {
                assertEquals(SetAnalysisSource.PLATE_TRACKED.name, database.dao().getSetById(bundle.setId)!!.analysisSource)
            }
        }
    }

    @Test
    fun `PLT-21 vote uses the corrected count and keeps spoken marks on the retained body reps`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 4, leadOutSec = 0.6,
            injectedFaults = listOf(hipsShotUp))
        val scene = PlateScene(SyntheticLiftGenerator.generateRawFrames(spec), ::wristY)
        val client = FakeGeminiClient(simulatedObservedRepCount = 3, simulatedFalseRepIndices = listOf(4))
        val bundle = recordOffline(passFor(scene, client), scene.poseFrames, LiftType.DEADLIFT,
            LiftVariant.CONVENTIONAL, spec.scalePxPerCm, "vote.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY,
            liveCueLogs = liveCueLog(scene.timeOf(scene.firstTurnFrame) + 2_000L))
        val dao = database.dao()
        val saved = dao.getSetById(bundle.setId)!!
        assertEquals(4, client.recordedRequests.single().kinematicPayload.repCount)
        assertEquals(3, bundle.kinematicPayload.repCount)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, saved.analysisReason)
        assertEquals(3, dao.getRepsForSet(bundle.setId).count { it.counted })
        assertNotNull(saved.aiPlateBoxJson)
        assertEquals(2, dao.getCueLogsForSet(bundle.setId).size)
        assertCueMarkKept(flagsOf(bundle.setId), "after the plate vote")
    }

    @Test
    fun `PLT-21 after AI false rep removal uses reconciled body count without losing the plate result`() = runBlocking {
        val (scene, _) = squat4PlateCounts3Scene()
        val client = FakeGeminiClient(simulatedObservedRepCount = 3, simulatedFalseRepIndices = listOf(2))
        val bundle = recordOffline(passFor(scene, client), scene.poseFrames, LiftType.BACK_SQUAT,
            LiftVariant.HIGH_BAR, 3.5, "false_rep.mp4", uploadPolicy = UploadPolicy.WIFI_ONLY)
        assertEquals(3, bundle.kinematicPayload.repCount)
        assertEquals(1, scene.trackCalls)
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, database.dao().getSetById(bundle.setId)!!.analysisSource)
        assertEquals(3, database.dao().getRepsForSet(bundle.setId).count { it.counted })
    }

    // ---------------------------------------------------------------------------------------------------------
    // M_CNT1 (PLT-21, PLT-17, REP-AI-4): plate-count agreement and AI false-rep guard through OfflinePosePass
    // ---------------------------------------------------------------------------------------------------------

    /**
     * A four-rep back squat where body tracking counts all four reps cleanly, while the drawn barbell plate stays
     * still through the second rep (simulating an edge-on slip / merged rep) so the real [BarbellPlateTracker]
     * counts 3 reps instead of 4.
     */
    private fun squat4PlateCounts3Scene(
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE,
        injectedFaults: List<FaultInjection> = emptyList()
    ): Pair<PlateScene, List<IssueTimestampRangeDto>> {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            cameraViewAngle = cameraViewAngle,
            repCount = 4,
            leadOutSec = 0.6,
            injectedFaults = injectedFaults
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val fullScene = PlateScene(frames, ::shoulderY)
        assertEquals("all four body reps reach bottom", 4, fullScene.turnFrames.size)
        val standingY = shoulderY(frames.first { it.numPosesDetected >= 1 })
        val secondBottom = fullScene.turnFrames[1]
        val quietStartIdx = (secondBottom downTo 0).firstOrNull { abs(shoulderY(frames[it]) - standingY) < 0.005 } ?: 0
        val quietEndIdx = (secondBottom..frames.lastIndex).firstOrNull { abs(shoulderY(frames[it]) - standingY) < 0.005 } ?: frames.lastIndex
        val quietStartMs = frames[quietStartIdx].timestampMs
        val quietEndMs = frames[quietEndIdx].timestampMs
        val scene = PlateScene(frames) { f ->
            if (f.timestampMs in quietStartMs..quietEndMs) standingY else shoulderY(f)
        }
        assertEquals("the plate visits bottom three times", 3, scene.turnFrames.size)
        // Windows covering all four body reps (from the full scene's four bottoms).
        return scene to aiRepWindows(fullScene)
    }

    @Test
    fun `PLT-21 at set end a plate count that stands alone against body tracking and the AI review keeps the body reps and notes the difference`() = runBlocking {
        val (scene, fourAiWindows) = squat4PlateCounts3Scene()
        val fakeGemini = FakeGeminiClient().apply {
            simulatedObservedRepCount = 4
            simulatedRepTimes = fourAiWindows
        }
        val pass = passFor(scene, fakeGemini)

        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plt21_set_end_kept.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )

        val dao = database.dao()
        val set = dao.getSetById(bundle.setId)!!
        val counted = dao.getRepsForSet(bundle.setId).count { it.counted }
        assertTrue("AI review ran at set end", bundle.usedGemini)
        assertEquals(1, scene.trackCalls)
        assertEquals("no AI hint in the successful first pass", listOf(scene.timeOf(scene.motionFrame)), scene.candidatesSeen.single())
        assertEquals("body tracking's 4 reps are kept", 4, counted)
        assertEquals(SetAnalysisSource.MEASURED.name, set.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, set.analysisReason)
        assertNotNull("the plate pick is still kept with the set", set.aiPlateBoxJson)
        assertEquals(
            PlateCountAgreement.SET_NOTE,
            com.example.formcoach.ui.SetAnalysisNotices.plateCountNote(set.analysisSource, set.analysisReason, counted)
        )
        assertNull(
            "AI and body agreed on 4, so no AI-count-differs note is shown",
            com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote(set.analysisSource, counted, 4, null)
        )
    }

    @Test
    fun `PLT-21 at set end the plate count is taken when the AI agrees with it, when offline, or when the switch is off`() = runBlocking {
        // 1. AI agrees with the plate (3) while body counted 4 -> plate's 3 taken.
        run {
            val (scene, _) = squat4PlateCounts3Scene()
            val fakeGemini = FakeGeminiClient().apply {
                simulatedObservedRepCount = 3
                simulatedRepTimes = aiRepWindows(scene)
            }
            val bundle = recordOffline(
                passFor(scene, fakeGemini), scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plt21_ai_agrees_plate.mp4",
                uploadPolicy = UploadPolicy.WIFI_ONLY
            )
            val set = database.dao().getSetById(bundle.setId)!!
            assertEquals(SetAnalysisSource.PLATE_TRACKED.name, set.analysisSource)
            assertEquals(SetAnalysisReason.NONE.name, set.analysisReason)
            assertEquals(3, database.dao().getRepsForSet(bundle.setId).count { it.counted })
        }
        // 2. Offline (no AI review): plate's 3 taken as before.
        run {
            val (scene, _) = squat4PlateCounts3Scene()
            val bundle = recordOffline(
                passFor(scene), scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plt21_offline.mp4",
                uploadPolicy = UploadPolicy.NEVER
            )
            val set = database.dao().getSetById(bundle.setId)!!
            assertEquals(SetAnalysisSource.PLATE_TRACKED.name, set.analysisSource)
            assertEquals(SetAnalysisReason.NONE.name, set.analysisReason)
            assertEquals(3, database.dao().getRepsForSet(bundle.setId).count { it.counted })
        }
        // 3. Switch off in Settings: plate's 3 taken even when AI (4) and body (4) agree.
        run {
            val (scene, fourAiWindows) = squat4PlateCounts3Scene()
            val fakeGemini = FakeGeminiClient().apply {
                simulatedObservedRepCount = 4
                simulatedRepTimes = fourAiWindows
            }
            val switchOff = ThresholdConfig.DEFAULTS.withOverride("pltCountNeedsSecondCounter", 0.0)
            val bundle = recordOffline(
                passFor(scene, fakeGemini), scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plt21_switch_off.mp4",
                uploadPolicy = UploadPolicy.WIFI_ONLY,
                thresholds = switchOff
            )
            val set = database.dao().getSetById(bundle.setId)!!
            assertEquals(SetAnalysisSource.PLATE_TRACKED.name, set.analysisSource)
            assertEquals(SetAnalysisReason.NONE.name, set.analysisReason)
            assertEquals(3, database.dao().getRepsForSet(bundle.setId).count { it.counted })
        }
    }

    @Test
    fun `PLT-21 an AI re-analysis that agrees with body tracking replaces an earlier offline plate count that stood alone`() = runBlocking {
        val (scene, fourAiWindows) = squat4PlateCounts3Scene()
        val fakeGemini = FakeGeminiClient()
        val pass = passFor(scene, fakeGemini)
        // Recorded offline first: no AI review yet, so the plate's 3 reps were stored.
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plt21_reanalyze.mp4",
            uploadPolicy = UploadPolicy.NEVER
        )
        val dao = database.dao()
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(3, dao.getRepsForSet(bundle.setId).count { it.counted })

        // Later AI review agrees with body tracking (4): set moves to body tracking's 4 reps with PLATE_COUNT_DIFFERS.
        fakeGemini.simulatedObservedRepCount = 4
        fakeGemini.simulatedRepTimes = fourAiWindows
        assertNotNull(pass.reanalyzeExistingSet(setId = bundle.setId, mode = DebriefMode.DEEP))

        val set = dao.getSetById(bundle.setId)!!
        assertEquals(SetAnalysisSource.MEASURED.name, set.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, set.analysisReason)
        assertEquals(4, dao.getRepsForSet(bundle.setId).count { it.counted })
    }

    @Test
    fun `PLT-21 PLT-17 re-measuring an older plate set whose count stands alone switches to body reps, keeps cue marks, repair preserves reason, and a hand pick overrides`() = runBlocking {
        val (scene, fourAiWindows) = squat4PlateCounts3Scene(
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            injectedFaults = listOf(FaultInjection("SQ-8", 0.28, setOf(3)))
        )
        val fakeGemini = FakeGeminiClient().apply {
            simulatedObservedRepCount = 4
            simulatedRepTimes = fourAiWindows
        }
        val pass = passFor(scene, fakeGemini)
        // Simulate a set stored by an older build (before PLT-21): plate counted 3, AI said 4, body had 4 with SQ-8 on rep 3.
        val rep3CueLog = listOf(
            CueLogEntry(
                timestampMs = scene.timeOf(scene.turnFrames[1]) + 300L, // rep 3 in 4-rep set (turnFrames[1] of 3-plate scene is rep 3!)
                faultIdOrEvent = "SQ-8",
                text = "Push knees out",
                triggerValues = "measured=0.28, threshold=0.12",
                delivered = true,
                spoken = true
            )
        )
        val switchOff = ThresholdConfig.DEFAULTS.withOverride("pltCountNeedsSecondCounter", 0.0)
        val bundle = recordOffline(
            pass, scene.poseFrames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 3.5, "plt21_remeasure_flow.mp4",
            liveCueLogs = rep3CueLog,
            uploadPolicy = UploadPolicy.WIFI_ONLY,
            thresholds = switchOff
        )
        val dao = database.dao()
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(3, dao.getRepsForSet(bundle.setId).count { it.counted })

        // First re-measure under default Settings (switch on): switches from 3 plate reps to 4 body reps.
        val firstMessage = pass.trackPlateForExistingSet(bundle.setId)
        assertEquals(PlateCountAgreement.remeasureMessage(3, 4, setNowShowsBodyReps = true), firstMessage)
        val afterFirst = dao.getSetById(bundle.setId)!!
        assertEquals(SetAnalysisSource.MEASURED.name, afterFirst.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, afterFirst.analysisReason)
        assertEquals(4, dao.getRepsForSet(bundle.setId).count { it.counted })
        val flagsAfterFirst = flagsOf(bundle.setId)
        assertTrue("SQ-8 flag on rep 3 preserved: $flagsAfterFirst", "SQ-8" in flagsAfterFirst.reps[2].faults)
        assertTrue(
            "cue-spoken mark on rep 3 preserved: ${flagsAfterFirst.faultRows}",
            flagsAfterFirst.faultRows.any { it.repIndex == 3 && it.faultId == "SQ-8" && it.cueSpoken }
        )

        // Second re-measure on the now-MEASURED set: keeps its 4 reps and says so.
        val repsBeforeSecond = dao.getRepsForSet(bundle.setId)
        val secondMessage = pass.trackPlateForExistingSet(bundle.setId)
        assertEquals(PlateCountAgreement.remeasureMessage(3, 4, setNowShowsBodyReps = false), secondMessage)
        val afterSecond = dao.getSetById(bundle.setId)!!
        assertEquals(SetAnalysisSource.MEASURED.name, afterSecond.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, afterSecond.analysisReason)
        assertEquals(repsBeforeSecond, dao.getRepsForSet(bundle.setId))

        // Landmark repair without a new plate attempt keeps PLATE_COUNT_DIFFERS intact.
        assertTrue(pass.repairSetSegmentationFromLandmarks(bundle.setId, allowAiReanalysis = false))
        val afterRepair = dao.getSetById(bundle.setId)!!
        assertEquals(SetAnalysisSource.MEASURED.name, afterRepair.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS.name, afterRepair.analysisReason)
        assertEquals(4, dao.getRepsForSet(bundle.setId).count { it.counted })

        // PLT-17: Pick Barbell Plate Manually overrides PLT-21 and takes the hand-picked plate's 3 reps as given.
        val manualBox = OfflinePlateSelector.buildManualAnchorBox(
            timestampMs = scene.timeOf(scene.firstTurnFrame),
            centerXNorm = scene.centreX / scene.w,
            centerYNorm = scene.centreY[scene.firstTurnFrame] / scene.h,
            radiusYNorm = scene.radius / scene.h,
            aspectRatioWOverH = scene.w.toDouble() / scene.h.toDouble(),
            diameterCm = 45.0
        )
        assertNull("manual pick succeeds", pass.trackPlateWithManualAnchor(bundle.setId, manualBox))
        val afterManual = dao.getSetById(bundle.setId)!!
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, afterManual.analysisSource)
        assertEquals(SetAnalysisReason.NONE.name, afterManual.analysisReason)
        assertEquals(3, dao.getRepsForSet(bundle.setId).count { it.counted })
    }

    @Test
    fun `REP-AI-4 through the pipeline a rep the AI review both timed and called false is kept, and deleting it requires the switch off`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 4, leadOutSec = 0.6)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val noPlateScene = PlateScene(frames, ::shoulderY).apply { finderAnswer = { _, _, _ -> null } }
        val fourWindows = aiRepWindows(noPlateScene)
        val dao = database.dao()

        // 1. Set-138 shape: AI says 3 reps, gives 3 rep_times (one sitting on rep 2), and calls rep 2 false.
        val fakeGeminiMatched = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedFalseRepIndices = listOf(2)
            simulatedRepTimes = listOf(fourWindows[0], fourWindows[1], fourWindows[3])
        }
        val bundleKept = recordOffline(
            passFor(noPlateScene, fakeGeminiMatched), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "rep_ai4_kept.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        val keptSet = dao.getSetById(bundleKept.setId)!!
        val keptCount = dao.getRepsForSet(bundleKept.setId).count { it.counted }
        assertEquals("rep 2 was timed by the AI, so it is kept", 4, keptCount)
        assertEquals(SetAnalysisSource.MEASURED.name, keptSet.analysisSource)
        assertEquals(
            com.example.formcoach.ui.SetAnalysisNotices.aiCountDiffersNote(3, 4),
            com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote(keptSet.analysisSource, keptCount, 3, null)
        )

        // 2. Arithmetic-slip shape: AI says 3 reps, calls rep 2 false, yet outputs all 4 rep_times. Still kept!
        val fakeGeminiSlip = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedFalseRepIndices = listOf(2)
            simulatedRepTimes = fourWindows
        }
        val bundleSlip = recordOffline(
            passFor(noPlateScene, fakeGeminiSlip), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "rep_ai4_slip_kept.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals("rep 2 is still kept even when rep_times.size != observed_rep_count", 4, dao.getRepsForSet(bundleSlip.setId).count { it.counted })

        // 3. Switch off (gemAiKeepRepsItTimed = 0.0): the same AI reply drops rep 2, leaving 3 reps.
        val bundleDropped = recordOffline(
            passFor(noPlateScene, fakeGeminiMatched), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "rep_ai4_switch_off.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("gemAiKeepRepsItTimed", 0.0)
        )
        assertEquals(3, dao.getRepsForSet(bundleDropped.setId).count { it.counted })
    }

    @Test
    fun `PLT-22 edge-clipped plate drops unreliable rep rows and keeps count-only reps across pipeline`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 3, leadOutSec = 0.6)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val dao = database.dao()
        val scene = PlateScene(frames, ::shoulderY)
        val fakeAnchor = PlateAnchorBox(
            timestampMs = frames[frames.size / 2].timestampMs,
            left = 0.35, top = 0.25, right = 0.65, bottom = 0.45,
            isStandard45cm = true, label = "on-device 45cm plate",
            estimatedDiameterCm = 45.0, diameterConfidence = "HIGH"
        )
        scene.finderAnswer = { _, _, _ -> fakeAnchor }
        val dur = frames.last().timestampMs
        val mapping = com.example.formcoach.core.time.RecordingTimeMapping(
            0L, dur, com.example.formcoach.core.time.RestCompressionTable.identity(dur)
        )
        val clippedSamples = mutableListOf<com.example.formcoach.core.pose.PlateTrackSample>()
        val windows = mutableListOf<AiRepTime>()
        var t = 1000L
        for (rep in 0 until 3) {
            val s = t
            for (i in 0 until 50) {
                val up = 0.5 * (1.0 - kotlin.math.cos(2.0 * kotlin.math.PI * i / 49.0))
                val cy = if (rep == 1 && i in 20..28) 45.0 else 260.0 - up * 170.0
                clippedSamples += com.example.formcoach.core.pose.PlateTrackSample(t, 135.0, cy, 0.9, true)
                t += 33L
            }
            windows += AiRepTime(s, t - 33L)
            repeat(20) {
                clippedSamples += com.example.formcoach.core.pose.PlateTrackSample(t, 135.0, 260.0, 0.9, true)
                t += 33L
            }
        }
        val clippedRunner = object : PlateTrackRunner {
            override fun extractAnchorJpegBytes(videoFile: File, anchorTimestampRawMs: Long, clipOriginRawMs: Long) = null
            override fun trackPlate(
                videoFile: File, anchorBox: PlateAnchorBox, repWindowsRawMs: List<AiRepTime>, liftType: LiftType,
                clipOriginRawMs: Long, timeMapping: RecordingTimeMapping, thresholds: ThresholdConfig,
                poseScaleNormPerCm: Double?, poseSizeReliable: Boolean, preferWaveSegmentation: Boolean
            ): PlateTrackedSetResult = BarbellPlateTracker.extractReps(
                samples = clippedSamples, repWindowsRawMs = windows, liftType = liftType,
                plateHeightPx = 90, isStandard45cm = true, timeMapping = mapping, thresholds = thresholds,
                anchorBox = anchorBox, preferWaveSegmentation = false,
                frameWidthPx = 270, frameHeightPx = 480, plateWidthPx = 90
            )
        }
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = null,
            settingsRepository = settingsRepo,
            offlinePlateDetector = scene.finder,
            plateTrackRunner = clippedRunner
        )
        // 1. Offline set end: edge-clipped -> 0 stored RepEntity rows, countOnlyReps = 3, PLATE_EDGE_CLIPPED
        val bundle = recordOffline(
            pass, frames, LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, spec.scalePxPerCm,
            "plt22_clipped_ohp.mp4"
        )
        val saved = dao.getSetById(bundle.setId)!!
        assertEquals(0, dao.getRepsForSet(bundle.setId).size)
        assertEquals(3, saved.countOnlyReps)
        assertEquals(SetAnalysisSource.NOT_ANALYZED.name, saved.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_EDGE_CLIPPED.name, saved.analysisReason)
        assertTrue(com.example.formcoach.ui.SetAnalysisNotices.analysisSentence(saved).orEmpty().contains("edge of the frame"))
        assertTrue(bundle.coachReport.summary.contains("Counted 3 overhead press reps"))

        // 2. Manual re-measure also keeps count-only and returns plain-English notice
        val msg = pass.trackPlateWithManualAnchor(bundle.setId, fakeAnchor.copy(label = "manual 45cm plate"))
        assertNotNull(msg)
        assertTrue(msg!!.contains("Counted 3 reps"))
        assertEquals(0, dao.getRepsForSet(bundle.setId).size)
        assertEquals(3, dao.getSetById(bundle.setId)!!.countOnlyReps)

        // 3. Re-analysis with AI review (observedRepCount = 3) preserves NOT_ANALYZED + PLATE_EDGE_CLIPPED + countOnlyReps = 3
        val fakeAi = FakeGeminiClient().apply { simulatedObservedRepCount = 3 }
        val passAi = OfflinePosePass(
            context = context, database = database, geminiClient = fakeAi,
            settingsRepository = settingsRepo, offlinePlateDetector = scene.finder, plateTrackRunner = clippedRunner
        )
        passAi.reanalyzeExistingSet(bundle.setId, DebriefMode.DEEP)
        val afterAi = dao.getSetById(bundle.setId)!!
        assertEquals(0, dao.getRepsForSet(bundle.setId).size)
        assertEquals(3, afterAi.countOnlyReps)
        assertEquals(SetAnalysisSource.NOT_ANALYZED.name, afterAi.analysisSource)
        assertEquals(SetAnalysisReason.PLATE_EDGE_CLIPPED.name, afterAi.analysisReason)

        // 4. With switch off (pltEdgeClipMarginPx = 0.0), manual re-measure restores full 3 PLATE_TRACKED reps
        settingsRepo.updateThreshold("pltEdgeClipMarginPx", 0.0)
        assertNull(pass.trackPlateWithManualAnchor(bundle.setId, fakeAnchor.copy(label = "manual 45cm plate")))
        val afterOff = dao.getSetById(bundle.setId)!!
        assertEquals(3, dao.getRepsForSet(bundle.setId).size)
        assertEquals(0, afterOff.countOnlyReps)
        assertEquals(SetAnalysisSource.PLATE_TRACKED.name, afterOff.analysisSource)
        settingsRepo.updateThreshold("pltEdgeClipMarginPx", 1.5)
    }

    @Test
    fun `M_PSZ3 online sizing reuses early reps on 45cm, re-tracks once on non-45cm preserving box, logs usage, and skips re-query`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, leadOutSec = 0.6)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val dao = database.dao()

        // 1. Confirmed 45 cm bumper: zero re-tracking (trackCalls == 1), box preserved, label upgraded, no re-query.
        val scene45 = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val raw45 = scene45.plateAt(scene45.firstTurnFrame, null, false, ThresholdConfig.DEFAULTS)
        val fake45 = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeResult = PlateSizeResult(true, 45.0, "HIGH", "45 cm Olympic bumper plate")
        }
        val pass45 = passFor(scene45, fake45)
        val bundle45 = recordOffline(
            pass45, frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_45cm.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals("45 cm confirmation must reuse earlyPlate reps without re-tracking", 1, scene45.trackCalls)
        assertEquals(1, fake45.plateSizeCallCount)
        assertEquals("gemini-4-hydrogen", fake45.recordedPlateSizeRequests.single().modelId)
        val saved45Anchor = PlateAnchorContract.decode(dao.getSetById(bundle45.setId)!!.aiPlateBoxJson)!!
        assertEquals("cloud-sized 45cm plate (45 cm Olympic bumper plate)", saved45Anchor.label)
        assertTrue(saved45Anchor.isStandard45cm)
        assertEquals(45.0, saved45Anchor.estimatedDiameterCm!!, 1e-6)
        assertEquals(raw45.left, saved45Anchor.left, 0.0)
        assertEquals(raw45.top, saved45Anchor.top, 0.0)
        assertEquals(raw45.right, saved45Anchor.right, 0.0)
        assertEquals(raw45.bottom, saved45Anchor.bottom, 0.0)
        assertEquals(raw45.timestampMs, saved45Anchor.timestampMs)
        val reps45 = dao.getRepsForSet(bundle45.setId).filter { it.counted }
        assertEquals(3, reps45.size)

        // 2. Non-45 cm plate (22.5 cm HIGH): re-tracks once (trackCalls == 2), keeps exact box, halves ROM & speed, logs ledger.
        val sceneSmall = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val fakeSmall = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeResult = PlateSizeResult(false, 22.5, "HIGH", "10 lb white change plate")
        }
        val passSmall = passFor(sceneSmall, fakeSmall)
        val bundleSmall = recordOffline(
            passSmall, frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_225mm.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals("Non-45 cm discovery must re-track once after earlyPlate", 2, sceneSmall.trackCalls)
        assertEquals(1, fakeSmall.plateSizeCallCount)
        assertEquals(0, fakeSmall.plateLocatorCallCount)
        val savedSmallAnchor = PlateAnchorContract.decode(dao.getSetById(bundleSmall.setId)!!.aiPlateBoxJson)!!
        assertEquals("cloud-sized 23cm plate (10 lb white change plate)", savedSmallAnchor.label)
        assertFalse(savedSmallAnchor.isStandard45cm)
        assertEquals(22.5, savedSmallAnchor.estimatedDiameterCm!!, 1e-6)
        assertEquals(raw45.left, savedSmallAnchor.left, 0.0)
        assertEquals(raw45.top, savedSmallAnchor.top, 0.0)
        assertEquals(raw45.right, savedSmallAnchor.right, 0.0)
        assertEquals(raw45.bottom, savedSmallAnchor.bottom, 0.0)

        val repsSmall = dao.getRepsForSet(bundleSmall.setId).filter { it.counted }
        assertEquals(3, repsSmall.size)
        val meanRom45 = reps45.map { it.romCm }.average()
        val meanRomSmall = repsSmall.map { it.romCm }.average()
        val meanVel45 = reps45.map { it.meanVelocityMpS }.average()
        val meanVelSmall = repsSmall.map { it.meanVelocityMpS }.average()
        assertEquals("22.5 cm ROM should be half of 45 cm ROM", meanRom45 * 0.5, meanRomSmall, 1.5)
        assertEquals("22.5 cm velocity should be half of 45 cm velocity", meanVel45 * 0.5, meanVelSmall, 0.04)

        val ledger = settingsRepo.usageLedgerFlow.first()
        val sizerEntry = ledger.firstOrNull {
            it.setId == bundleSmall.setId && it.mode == "plate_sizer" && it.trigger == "plate_sizer"
        }
        assertNotNull("Expected plate_sizer usage ledger entry", sizerEntry)
        assertEquals("gemini-4-hydrogen", sizerEntry!!.modelId)
        assertEquals(1520, sizerEntry.promptTokens)

        // Subsequent re-measure on already cloud-sized anchor makes 0 additional sizeBarbellPlate calls.
        val remeasureMsg = passSmall.trackPlateForExistingSet(bundleSmall.setId)
        assertNull("Re-measure should succeed cleanly: $remeasureMsg", remeasureMsg)
        assertEquals("Already cloud-sized anchor must not be re-queried", 1, fakeSmall.plateSizeCallCount)
    }

    @Test
    fun `M_PSZ3 falls back Hydrogen to Helium skipping Flash and enforces offline, toggle, PlateFaceMatcher, LOW, and no_api_key guards`() = runBlocking {
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, leadOutSec = 0.6)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val dao = database.dao()

        // 1. Hydrogen 503 -> Helium succeeds, never tries Flash.
        val sceneFb = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val fakeFb = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeFailureByModel = mapOf("gemini-4-hydrogen" to "http_503")
            simulatedPlateSizeResult = PlateSizeResult(false, 22.5, "HIGH", "10 lb white change plate")
        }
        val bundleFb = recordOffline(
            passFor(sceneFb, fakeFb), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_fallback.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals(
            listOf("gemini-4-hydrogen", "gemini-helium"),
            fakeFb.recordedPlateSizeRequests.map { it.modelId }
        )
        assertFalse(fakeFb.recordedPlateSizeRequests.any { it.modelId.contains("flash") })
        assertEquals(
            "cloud-sized 23cm plate (10 lb white change plate)",
            PlateAnchorContract.decode(dao.getSetById(bundleFb.setId)!!.aiPlateBoxJson)!!.label
        )

        // 2. OFFLINE_ONLY -> 0 calls, offline anchor preserved.
        val sceneOff = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val fakeOff = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeResult = PlateSizeResult(false, 22.5, "HIGH", "10 lb")
        }
        val bundleOff = recordOffline(
            passFor(sceneOff, fakeOff), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_offline.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY,
            mode = PlateDetectionMode.OFFLINE_ONLY
        )
        assertEquals(0, fakeOff.plateSizeCallCount)
        assertEquals(OfflinePlateSelector.STANDARD_PLATE_LABEL, PlateAnchorContract.decode(dao.getSetById(bundleOff.setId)!!.aiPlateBoxJson)!!.label)

        // 3. pltCloudVisualSizingEnabled = 0.0 -> 0 calls, offline anchor preserved.
        val sceneDis = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val fakeDis = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeResult = PlateSizeResult(false, 22.5, "HIGH", "10 lb")
        }
        val bundleDis = recordOffline(
            passFor(sceneDis, fakeDis), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_disabled.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("pltCloudVisualSizingEnabled", 0.0)
        )
        assertEquals(0, fakeDis.plateSizeCallCount)
        assertEquals(OfflinePlateSelector.STANDARD_PLATE_LABEL, PlateAnchorContract.decode(dao.getSetById(bundleDis.setId)!!.aiPlateBoxJson)!!.label)

        // 4. PlateFaceMatcher-matched Kensui 5 lb -> 0 calls, matcher label preserved.
        val sceneKensui = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th ->
                PlateFaceMatcher.applyCalibration(plateAt(firstTurnFrame, null, false, th), th)
            }
        }
        val fakeKensui = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeResult = PlateSizeResult(false, 31.8, "HIGH", "wrong")
        }
        val bundleKensui = recordOffline(
            passFor(sceneKensui, fakeKensui), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_kensui.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals(0, fakeKensui.plateSizeCallCount)
        assertEquals(PlateFaceMatcher.LABEL, PlateAnchorContract.decode(dao.getSetById(bundleKensui.setId)!!.aiPlateBoxJson)!!.label)

        // 5. LOW confidence -> offline anchor kept untouched, zero re-tracking.
        val sceneLow = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val fakeLow = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeResult = PlateSizeResult(false, 22.5, "LOW", "blurry")
        }
        val bundleLow = recordOffline(
            passFor(sceneLow, fakeLow), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_low.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals(1, sceneLow.trackCalls)
        assertEquals(OfflinePlateSelector.STANDARD_PLATE_LABEL, PlateAnchorContract.decode(dao.getSetById(bundleLow.setId)!!.aiPlateBoxJson)!!.label)

        // 6. no_api_key -> breaks after first model without retrying fallback.
        val sceneNoKey = PlateScene(frames, ::shoulderY).apply {
            finderAnswer = { _, _, th -> plateAt(firstTurnFrame, null, false, th) }
        }
        val fakeNoKey = FakeGeminiClient().apply {
            simulatedObservedRepCount = 3
            simulatedPlateSizeFailureReason = "no_api_key"
        }
        recordOffline(
            passFor(sceneNoKey, fakeNoKey), frames, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, spec.scalePxPerCm,
            "psz3_nokey.mp4",
            uploadPolicy = UploadPolicy.WIFI_ONLY
        )
        assertEquals(1, fakeNoKey.plateSizeCallCount)
        assertEquals(1, sceneNoKey.trackCalls)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `M_PSZ3 drawPlateBoxOverlay draws cyan stroke outside anchor box without modifying interior center`() {
        val bg = Color.rgb(80, 90, 100)
        val src = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
        val box = PlateAnchorBox(1_000L, left = 0.25, top = 0.30, right = 0.75, bottom = 0.70, isStandard45cm = true)
        val annotated = AndroidVideoPlateTrackRunner.drawPlateBoxOverlay(src, box)
        try {
            assertEquals(200, annotated.width)
            assertEquals(300, annotated.height)
            assertEquals("Interior center pixel must stay unmodified", bg, annotated.getPixel(100, 150))
            assertEquals("Source bitmap must not be mutated", bg, src.getPixel(100, 88))
            val strip = (80..91).map { y -> y to Integer.toHexString(annotated.getPixel(100, y)) }
            val hasCyanOutsideTop = (80..91).any { y ->
                val p = annotated.getPixel(100, y)
                Color.red(p) < 50 && Color.green(p) > 200 && Color.blue(p) > 200
            }
            assertTrue("Expected bright cyan stroke just outside top edge of box; strip=$strip", hasCyanOutsideTop)
        } finally {
            annotated.recycle()
            src.recycle()
        }
    }
}

package com.example.formcoach

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.RecordedLandmarkFrame
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.overlay.hipShiftArrowEndpoints
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Owner feedback 2026-11-16 (squats filmed from behind through a rack): saved sets are re-checked once with
 * the sturdier rep detection, an unpicked safety-bar label that only came from the camera angle is dropped,
 * and the hip-shift drawing points the way the hips went.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class SquatRepairRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var fakeGemini: FakeGeminiClient
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "squat_repair_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "squat_repair_settings.preferences_pb") }
        )
        fakeGemini = FakeGeminiClient()
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = fakeGemini,
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_794_861_908_639L),
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    /** See CountOnlyBenchRobolectricTest: the first settings load finishes on the main looper. */
    private fun awaitSettingsLoaded() {
        val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
        dsScope.launch {
            settingsRepository.getAppSettings()
            loaded.set(true)
        }
        val deadline = System.currentTimeMillis() + 10_000L
        while (!loaded.get() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue("settings finished loading", loaded.get())
    }

    private val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, cameraViewAngle = CameraViewAngle.FRONT_REAR)

    /** Three straight-bar squats from an angled camera: the wide grip sits ~27 cm to the side of the shoulders. */
    private fun angledStraightBarSquat(): List<PoseFrame> {
        val wideGrip = 27.0 * spec.scalePxPerCm / spec.frameWidthPx
        return SyntheticLiftGenerator.generateRawFrames(spec).map { f ->
            val midShoulderX = (f.imageLandmark(LandmarkIndex.LEFT_SHOULDER).x + f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER).x) / 2.0
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                when (i) {
                    LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index -> lm.copy(x = midShoulderX + wideGrip, visibility = 0.95)
                    LandmarkIndex.RIGHT_ANKLE.index -> lm.copy(y = (lm.y + 0.06).coerceAtMost(0.95))
                    else -> lm
                }
            })
        }
    }

    private fun seedSavedSquat(epoch: Long, storedVariant: LiftVariant, pickedByLifter: Boolean): Long {
        val frames = angledStraightBarSquat()
        val smoother = PoseFrameSmoother()
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val video = File(setsDir, "live_set_${epoch}_back_squat_trimmed.mp4").apply { writeBytes(ByteArray(8_192) { 0x42 }) }
        val landmarks = File(setsDir, "live_set_${epoch}_back_squat_landmarks.json")
        landmarks.writeText(
            LandmarkStreamFile.toJsonString(
                LandmarkStreamFile(
                    liftType = LiftType.BACK_SQUAT,
                    variant = storedVariant,
                    nearSide = BodySide.LEFT,
                    scalePxPerCm = spec.scalePxPerCm,
                    profileHeightCm = 175.0,
                    recordingFps = 30,
                    frames = frames.map { raw ->
                        val smoothed = smoother.smooth(raw)
                        RecordedLandmarkFrame(raw, smoothed, FramingEvaluator.evaluate(smoothed, LiftType.BACK_SQUAT))
                    }
                )
            )
        )
        val dao = database.dao()
        val sessionId = runBlocking { dao.insertSession(SessionEntity(lifterId = 1L, startedAt = epoch, endedAt = epoch)) }
        return runBlocking {
            dao.insertSet(
                SetEntity(
                    sessionId = sessionId,
                    lift = LiftType.BACK_SQUAT.name,
                    variant = storedVariant.name,
                    load = 205.0,
                    units = "lb",
                    targetReps = null,
                    cueMode = "MODE_A",
                    cameraFacing = "REAR",
                    nearSide = "LEFT",
                    framingStatus = "AMBER",
                    scalePxPerCm = spec.scalePxPerCm,
                    videoUri = video.absolutePath,
                    landmarkFileUri = landmarks.absolutePath,
                    videoDurationMs = frames.last().timestampMs,
                    trimmedStartMs = 0L,
                    trimmedEndMs = frames.last().timestampMs,
                    recordingFps = 30,
                    poseFpsStatsJson = """{"mean_fps":30.0,"min_fps":27.0}""",
                    status = "rules_only",
                    createdAt = epoch,
                    variantUserSelected = pickedByLifter
                )
            )
        }
    }

    @Test
    fun `saved squats are re-checked once and an unpicked safety-bar guess from an angled camera becomes High Bar`() {
        val dao = database.dao()
        val guessedId = seedSavedSquat(1_794_861_908_639L, LiftVariant.SSB, pickedByLifter = false)
        val pickedId = seedSavedSquat(1_794_862_319_183L, LiftVariant.SSB, pickedByLifter = true)
        // Both sets were already repaired by the previous repair logic.
        val prefs = context.getSharedPreferences("formcoach_history_repair", Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("repair_logic_version_set_$guessedId", FormCoachController.HISTORY_REPAIR_LOGIC_VERSION - 1)
            .putInt("repair_logic_version_set_$pickedId", FormCoachController.HISTORY_REPAIR_LOGIC_VERSION - 1)
            .commit()

        awaitSettingsLoaded()
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }

        val guessed = runBlocking { dao.getSetById(guessedId) }!!
        assertEquals(LiftVariant.HIGH_BAR.name, guessed.variant)
        assertEquals(3, runBlocking { dao.getRepsForSet(guessedId) }.count { it.counted })
        // The lifter's own pick is never relabelled.
        assertEquals(LiftVariant.SSB.name, runBlocking { dao.getSetById(pickedId) }!!.variant)
        assertEquals("re-checking saved sets never calls the AI", 0, fakeGemini.callCount)
        assertEquals(FormCoachController.HISTORY_REPAIR_LOGIC_VERSION, prefs.getInt("repair_logic_version_set_$guessedId", 0))

        // Once per repair version: a later launch leaves the sets alone.
        runBlocking { dao.updateSet(guessed.copy(variant = LiftVariant.SSB.name)) }
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }
        assertEquals(LiftVariant.SSB.name, runBlocking { dao.getSetById(guessedId) }!!.variant)
    }

    private fun insertAiReview(setId: Long, detectedVariant: String) {
        val dto = com.example.formcoach.core.gemini.CoachReportDto(
            summary = "Three solid squats.",
            overallQuality = com.example.formcoach.core.gemini.OverallQuality.CLEAN,
            issues = emptyList(),
            positives = emptyList(),
            nextSetFocus = "Keep your chest up.",
            progressVsPrevious = null,
            disagreementWithMeasurements = null,
            cameraFeedback = null,
            safetyFlag = false,
            safetyReason = null,
            detectedVariant = detectedVariant
        )
        runBlocking {
            database.dao().insertCoachReport(
                com.example.formcoach.data.db.CoachReportEntity(
                    setId = setId,
                    model = "test-model",
                    mode = "deep",
                    requestTokenEstimate = 0,
                    latencyMs = 0L,
                    timeToSummaryMs = 0L,
                    rawJson = kotlinx.serialization.json.Json.encodeToString(
                        com.example.formcoach.core.gemini.CoachReportDto.serializer(), dto
                    ),
                    summary = dto.summary,
                    issuesJson = "[]",
                    positivesJson = "[]",
                    nextSetFocus = dto.nextSetFocus,
                    safetyFlag = false,
                    disagreementNotes = null,
                    cameraFeedback = null,
                    createdAt = 1L
                )
            )
        }
    }

    @Test
    fun `SQV-2 re-check drops a box label only the phone guessed and keeps one the AI review saw or the lifter picked`() {
        val dao = database.dao()
        // The recording is a free squat (no pause at the bottom); all three sets were stored as box squats.
        val guessedId = seedSavedSquat(1_794_861_908_639L, LiftVariant.BOX_BARBELL, pickedByLifter = false)
        val noReviewId = seedSavedSquat(1_794_862_019_183L, LiftVariant.BOX_BARBELL, pickedByLifter = false)
        val aiSawBoxId = seedSavedSquat(1_794_862_319_183L, LiftVariant.BOX_BARBELL, pickedByLifter = false)
        val pickedId = seedSavedSquat(1_794_862_919_183L, LiftVariant.BOX_BARBELL, pickedByLifter = true)
        insertAiReview(guessedId, "HIGH_BAR")
        insertAiReview(aiSawBoxId, "BOX_BARBELL")
        val prefs = context.getSharedPreferences("formcoach_history_repair", Context.MODE_PRIVATE)
        prefs.edit().apply {
            listOf(guessedId, noReviewId, aiSawBoxId, pickedId).forEach {
                putInt("repair_logic_version_set_$it", FormCoachController.HISTORY_REPAIR_LOGIC_VERSION - 1)
            }
        }.commit()

        awaitSettingsLoaded()
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }

        assertEquals(LiftVariant.HIGH_BAR.name, runBlocking { dao.getSetById(guessedId) }!!.variant)
        assertEquals(LiftVariant.HIGH_BAR.name, runBlocking { dao.getSetById(noReviewId) }!!.variant)
        assertEquals(LiftVariant.BOX_BARBELL.name, runBlocking { dao.getSetById(aiSawBoxId) }!!.variant)
        assertEquals(LiftVariant.BOX_BARBELL.name, runBlocking { dao.getSetById(pickedId) }!!.variant)
        assertEquals(3, runBlocking { dao.getRepsForSet(guessedId) }.count { it.counted })
        assertEquals("re-checking saved sets never calls the AI", 0, fakeGemini.callCount)
    }

    @Test
    fun `GEM-4 re-checking a saved set keeps the reason its AI review failed so the retry notice stays`() {
        val dao = database.dao()
        val setId = seedSavedSquat(1_794_861_908_639L, LiftVariant.HIGH_BAR, pickedByLifter = true)
        runBlocking {
            dao.insertCoachReport(
                com.example.formcoach.data.db.CoachReportEntity(
                    setId = setId,
                    model = "rules-only",
                    mode = "rules_only",
                    requestTokenEstimate = 0,
                    latencyMs = 0L,
                    timeToSummaryMs = 0L,
                    rawJson = "{}",
                    schemaFailedRawOutput = "SocketTimeoutException: timeout",
                    summary = "Counted 3 squats.",
                    issuesJson = "[]",
                    positivesJson = "[]",
                    nextSetFocus = "Keep your chest up.",
                    safetyFlag = false,
                    disagreementNotes = null,
                    cameraFeedback = null,
                    createdAt = 1L
                )
            )
        }
        val prefs = context.getSharedPreferences("formcoach_history_repair", Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("repair_logic_version_set_$setId", FormCoachController.HISTORY_REPAIR_LOGIC_VERSION - 1)
            .commit()

        awaitSettingsLoaded()
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }

        val reports = runBlocking { dao.observeAllCoachReports().first() }.filter { it.setId == setId }
        assertTrue("the re-check wrote a new report", reports.size >= 2)
        val newest = reports.maxByOrNull { it.id }!!
        assertEquals("rules_only", newest.mode)
        assertEquals("SocketTimeoutException: timeout", newest.schemaFailedRawOutput)
    }

    @Test
    fun `GEM-1 a second AI review of a set is ignored while one is running and usage records what started it`() {
        val setId = seedSavedSquat(1_794_861_908_639L, LiftVariant.HIGH_BAR, pickedByLifter = true)
        awaitSettingsLoaded()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = java.util.concurrent.atomic.AtomicInteger(0)
        val gated = object : com.example.formcoach.gemini.GeminiClient by fakeGemini {
            override suspend fun generateDebrief(
                request: com.example.formcoach.gemini.DebriefRequest,
                onSummaryReady: (String) -> Unit
            ): com.example.formcoach.gemini.GeminiDebriefResponse {
                entered.incrementAndGet()
                gate.await()
                return fakeGemini.generateDebrief(request, onSummaryReady)
            }
        }
        val pass = com.example.formcoach.pipeline.OfflinePosePass(
            context = context,
            database = database,
            geminiClient = gated,
            settingsRepository = settingsRepository,
            clock = FakeClock(1_794_861_908_639L)
        )
        fun review() = dsScope.async {
            pass.reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }
        fun <T> awaitDone(job: kotlinx.coroutines.Deferred<T>): T {
            val deadline = System.currentTimeMillis() + 20_000L
            while (!job.isCompleted && System.currentTimeMillis() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            assertTrue("review finished in time", job.isCompleted)
            return runBlocking { job.await() }
        }

        val first = review()
        val deadline = System.currentTimeMillis() + 20_000L
        while (entered.get() == 0 && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertEquals("the first review reached the AI", 1, entered.get())

        // A second request for the same set while the first is waiting: nothing is sent.
        assertEquals(null, awaitDone(review()))
        assertEquals(1, entered.get())

        gate.complete(Unit)
        assertTrue(awaitDone(first) != null)
        assertEquals(1, fakeGemini.callCount)

        // Once it has finished, the set can be reviewed again.
        assertTrue(awaitDone(review()) != null)
        assertEquals(2, fakeGemini.callCount)

        val ledger = runBlocking { settingsRepository.usageLedgerFlow.first() }.filter { it.setId == setId }
        assertEquals(2, ledger.size)
        assertTrue(ledger.all { it.trigger == "button" && it.attempts == 1 })
    }

    /** A saved set whose landmark stream holds [frames], stored in the app as [storedLift]. */
    private fun seedSavedSet(
        epoch: Long,
        frames: List<PoseFrame>,
        storedLift: LiftType,
        storedVariant: LiftVariant,
        scalePxPerCm: Double
    ): Long {
        val smoother = PoseFrameSmoother()
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val tag = storedLift.name.lowercase()
        val video = File(setsDir, "live_set_${epoch}_${tag}_trimmed.mp4").apply { writeBytes(ByteArray(8_192) { 0x42 }) }
        val landmarks = File(setsDir, "live_set_${epoch}_${tag}_landmarks.json")
        landmarks.writeText(
            LandmarkStreamFile.toJsonString(
                LandmarkStreamFile(
                    liftType = storedLift,
                    variant = storedVariant,
                    nearSide = BodySide.LEFT,
                    scalePxPerCm = scalePxPerCm,
                    profileHeightCm = 175.0,
                    recordingFps = 30,
                    frames = frames.map { raw ->
                        val smoothed = smoother.smooth(raw)
                        RecordedLandmarkFrame(raw, smoothed, FramingEvaluator.evaluate(smoothed, storedLift))
                    }
                )
            )
        )
        val dao = database.dao()
        val sessionId = runBlocking { dao.insertSession(SessionEntity(lifterId = 1L, startedAt = epoch, endedAt = epoch)) }
        return runBlocking {
            dao.insertSet(
                SetEntity(
                    sessionId = sessionId,
                    lift = storedLift.name,
                    variant = storedVariant.name,
                    load = 205.0,
                    units = "lb",
                    targetReps = null,
                    cueMode = "MODE_A",
                    cameraFacing = "REAR",
                    nearSide = "LEFT",
                    framingStatus = "GREEN",
                    scalePxPerCm = scalePxPerCm,
                    videoUri = video.absolutePath,
                    landmarkFileUri = landmarks.absolutePath,
                    videoDurationMs = frames.last().timestampMs,
                    trimmedStartMs = 0L,
                    trimmedEndMs = frames.last().timestampMs,
                    recordingFps = 30,
                    poseFpsStatsJson = """{"mean_fps":30.0,"min_fps":27.0}""",
                    status = "rules_only",
                    createdAt = epoch
                )
            )
        }
    }

    private fun <T> onIo(block: suspend () -> T): T {
        val job = dsScope.async { block() }
        val deadline = System.currentTimeMillis() + 30_000L
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue("finished in time", job.isCompleted)
        return runBlocking { job.await() }
    }

    private fun fallbackPass() = com.example.formcoach.pipeline.OfflinePosePass(
        context = context,
        database = database,
        geminiClient = fakeGemini,
        settingsRepository = settingsRepository,
        clock = FakeClock(1_794_861_908_639L)
    )

    @Test
    fun `FB-4 a deadlift filmed as a squat is relabelled re-run as a deadlift and reviewed again, and Undo sticks`() {
        val deadliftSpec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3)
        val setId = seedSavedSet(
            epoch = 1_795_315_264_282L,
            frames = SyntheticLiftGenerator.generateRawFrames(deadliftSpec),
            storedLift = LiftType.BACK_SQUAT,
            storedVariant = LiftVariant.HIGH_BAR,
            scalePxPerCm = deadliftSpec.scalePxPerCm
        )
        awaitSettingsLoaded()
        val dao = database.dao()
        fakeGemini.simulatedDetectedLift = "DEADLIFT"
        fakeGemini.simulatedObservedRepCount = 3
        val pass = fallbackPass()

        val report = onIo {
            pass.reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }
        assertTrue(report != null)

        val relabelled = runBlocking { dao.getSetById(setId) }!!
        assertEquals("DEADLIFT", relabelled.lift)
        assertEquals(LiftVariant.CONVENTIONAL.name, relabelled.variant)
        assertEquals("BACK_SQUAT", relabelled.filmedAsLift)
        assertEquals("the three pulls are measured as deadlifts", 3, runBlocking { dao.getRepsForSet(setId) }.count { it.counted })
        assertEquals("MEASURED", relabelled.analysisSource)
        assertEquals("NONE", relabelled.analysisReason)
        // One review as filmed, one for the corrected lift; no third.
        assertEquals(2, fakeGemini.callCount)
        assertEquals(listOf(LiftType.BACK_SQUAT, LiftType.DEADLIFT), fakeGemini.recordedRequests.map { it.liftType })
        val triggers = runBlocking { settingsRepository.usageLedgerFlow.first() }.filter { it.setId == setId }.map { it.trigger }.toSet()
        assertEquals(setOf("button", "lift_corrected"), triggers)

        // Undo: back to the lift it was filmed as, and a later review never relabels it again.
        assertTrue(onIo { pass.undoLiftRelabel(setId) })
        val undone = runBlocking { dao.getSetById(setId) }!!
        assertEquals("BACK_SQUAT", undone.lift)
        assertEquals(null, undone.filmedAsLift)
        assertTrue(undone.liftRelabelUndone)
        onIo {
            pass.reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }
        assertEquals(3, fakeGemini.callCount)
        val after = runBlocking { dao.getSetById(setId) }!!
        assertEquals("BACK_SQUAT", after.lift)
        assertEquals(null, after.filmedAsLift)
        assertTrue("nothing to undo a second time", !onIo { pass.undoLiftRelabel(setId) })
    }

    @Test
    fun `FB-4 a squat filmed as a bench press is relabelled re-measured as a squat and reviewed once more`() {
        // The Nov 30 9:18 PM case: Bench Press was selected, the lifter squatted.
        val squatSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 4)
        val setId = seedSavedSet(
            epoch = 1_796_102_300_000L,
            frames = SyntheticLiftGenerator.generateRawFrames(squatSpec),
            storedLift = LiftType.BENCH_PRESS,
            storedVariant = LiftVariant.FLAT_BENCH,
            scalePxPerCm = squatSpec.scalePxPerCm
        )
        awaitSettingsLoaded()
        val dao = database.dao()
        fakeGemini.simulatedDetectedLift = "BACK_SQUAT"
        fakeGemini.simulatedObservedRepCount = 4
        val pass = fallbackPass()

        val report = onIo {
            pass.reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }
        assertTrue(report != null)

        val relabelled = runBlocking { dao.getSetById(setId) }!!
        assertEquals("BACK_SQUAT", relabelled.lift)
        assertEquals("BENCH_PRESS", relabelled.filmedAsLift)
        assertEquals("the four squats are measured as squats", 4, runBlocking { dao.getRepsForSet(setId) }.count { it.counted })
        assertEquals("MEASURED", relabelled.analysisSource)
        // One review as filmed, one for the corrected lift; no third.
        assertEquals(2, fakeGemini.callCount)
        assertEquals(listOf(LiftType.BENCH_PRESS, LiftType.BACK_SQUAT), fakeGemini.recordedRequests.map { it.liftType })
        val triggers = runBlocking { settingsRepository.usageLedgerFlow.first() }.filter { it.setId == setId }.map { it.trigger }.toSet()
        assertEquals(setOf("button", "lift_corrected"), triggers)
    }

    @Test
    fun `FB-5 FB-7 FB-8 when the AI saw reps the phone missed the set is an AI estimate with its rep times in recording time`() {
        // Three squats, then the lifter stays in view for 14 s more.
        val squatSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, leadOutSec = 14.0)
        val setId = seedSavedSet(
            epoch = 1_794_861_908_639L,
            frames = SyntheticLiftGenerator.generateRawFrames(squatSpec),
            storedLift = LiftType.BACK_SQUAT,
            storedVariant = LiftVariant.HIGH_BAR,
            scalePxPerCm = squatSpec.scalePxPerCm
        )
        awaitSettingsLoaded()
        val dao = database.dao()
        // Trim starts 1.5 s into the recording, so clip second 16.0 is recording time 17.5 s.
        runBlocking { dao.updateSet(dao.getSetById(setId)!!.copy(trimmedStartMs = 1_500L)) }
        fakeGemini.simulatedDetectedLift = "BACK_SQUAT"
        fakeGemini.simulatedObservedRepCount = 5
        // The AI places all five reps after the stretch the phone's three reps cover.
        fakeGemini.simulatedRepTimes = (0 until 5).map {
            com.example.formcoach.core.gemini.IssueTimestampRangeDto(16.0 + it * 1.5, 17.0 + it * 1.5)
        }
        fakeGemini.simulatedLifterBox = com.example.formcoach.core.gemini.LifterBoxDto(0.25, 0.05, 0.75, 0.98)

        onIo {
            fallbackPass().reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }

        val set = runBlocking { dao.getSetById(setId) }!!
        assertEquals("BACK_SQUAT", set.lift)
        assertEquals(null, set.filmedAsLift)
        assertEquals(5, set.countOnlyReps)
        assertEquals(0, runBlocking { dao.getRepsForSet(setId) }.count { it.counted })
        assertEquals("AI_ESTIMATE", set.analysisSource)
        assertEquals("AI_COUNT_DIFFERS", set.analysisReason)
        assertEquals("BACK_SQUAT", set.aiDetectedLift)
        val times = kotlinx.serialization.json.Json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(com.example.formcoach.core.gemini.AiRepTime.serializer()),
            set.aiRepTimesJson!!
        )
        assertEquals(5, times.size)
        assertEquals(com.example.formcoach.core.gemini.AiRepTime(17_500L, 18_500L), times.first())
        assertTrue(set.aiLifterBoxJson!!.contains("0.25"))
        assertEquals(1, fakeGemini.callCount)
    }

    @Test
    fun `REP-AI-2 FB-7 when the AI just counts more the phone's measured reps are kept and the set stays measured`() {
        val setId = seedSavedSquat(1_794_861_908_639L, LiftVariant.HIGH_BAR, pickedByLifter = true)
        awaitSettingsLoaded()
        val dao = database.dao()
        fakeGemini.simulatedDetectedLift = "BACK_SQUAT"
        // The AI says 4 where the phone measured 3, and gives no usable rep times.
        fakeGemini.simulatedObservedRepCount = 4
        onIo {
            fallbackPass().reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }
        val set = runBlocking { dao.getSetById(setId) }!!
        assertEquals(3, runBlocking { dao.getRepsForSet(setId) }.count { it.counted })
        assertEquals(0, set.countOnlyReps)
        assertEquals("MEASURED", set.analysisSource)
        assertEquals("NONE", set.analysisReason)
    }

    @Test
    fun `FB-7 a set measured on the phone that the AI agrees with stays measured`() {
        val setId = seedSavedSquat(1_794_861_908_639L, LiftVariant.HIGH_BAR, pickedByLifter = true)
        awaitSettingsLoaded()
        fakeGemini.simulatedDetectedLift = "BACK_SQUAT"
        fakeGemini.simulatedObservedRepCount = 3
        onIo {
            fallbackPass().reanalyzeExistingSet(
                setId = setId,
                mode = com.example.formcoach.gemini.DebriefMode.DEEP,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.BUTTON
            )
        }
        val set = runBlocking { database.dao().getSetById(setId) }!!
        assertEquals("MEASURED", set.analysisSource)
        assertEquals("NONE", set.analysisReason)
        assertEquals(3, runBlocking { database.dao().getRepsForSet(setId) }.count { it.counted })
        assertEquals(1, fakeGemini.callCount)
    }

    @Test
    fun `Room MIGRATION_7_8 adds how a set was analyzed and keeps existing sets`() {
        val dbFile = File(tempDir, "migration_v7_to_v8.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(7) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lift` TEXT NOT NULL, " +
                            "`count_only_reps` INTEGER NOT NULL DEFAULT 0, `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `sets` VALUES (41, 'DEADLIFT', 0, 1795316764919)")
                    db.execSQL("INSERT INTO `sets` VALUES (45, 'BACK_SQUAT', 8, 1795319194840)")
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_7_8.migrate(db)
        // Running it twice is harmless
        com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_7_8.migrate(db)

        db.query(
            "SELECT id, lift, count_only_reps, analysis_source, analysis_reason, filmed_as_lift, lift_relabel_undone, " +
                "ai_detected_lift, ai_rep_times_json, ai_lifter_box_json FROM sets ORDER BY id"
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(41, c.getInt(0))
            assertEquals("DEADLIFT", c.getString(1))
            assertEquals("MEASURED", c.getString(3))
            assertEquals("NONE", c.getString(4))
            assertTrue(c.isNull(5))
            assertEquals(0, c.getInt(6))
            assertTrue(c.isNull(7) && c.isNull(8) && c.isNull(9))
            assertTrue(c.moveToNext())
            assertEquals(45, c.getInt(0))
            assertEquals(8, c.getInt(2))
            assertTrue(!c.moveToNext())
        }
        assertTrue(com.example.formcoach.data.db.FormCoachDatabase.ALL_MIGRATIONS.contains(com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_7_8))
        helper.close()
    }

    @Test
    fun `Room MIGRATION_8_9 adds the follow score column and keeps existing sets`() {
        val dbFile = File(tempDir, "migration_v8_to_v9.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lift` TEXT NOT NULL, " +
                            "`analysis_source` TEXT NOT NULL DEFAULT 'MEASURED', `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `sets` VALUES (47, 'BENCH_PRESS', 'MEASURED', 1795400000000)")
                    db.execSQL("INSERT INTO `sets` VALUES (51, 'BENCH_PRESS', 'AI_ESTIMATE', 1795400900000)")
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_8_9.migrate(db)
        // Running it twice is harmless
        com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_8_9.migrate(db)

        db.query("SELECT id, lift, analysis_source, follow_score_json FROM sets ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(47, c.getInt(0))
            assertEquals("MEASURED", c.getString(2))
            assertTrue(c.isNull(3))
            assertTrue(c.moveToNext())
            assertEquals(51, c.getInt(0))
            assertEquals("AI_ESTIMATE", c.getString(2))
            assertTrue(c.isNull(3))
            assertTrue(!c.moveToNext())
        }
        val migrations = com.example.formcoach.data.db.FormCoachDatabase.ALL_MIGRATIONS
        assertEquals(com.example.formcoach.data.db.FormCoachDatabase.SCHEMA_VERSION, migrations.last().endVersion)
        assertTrue(migrations.contains(com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_8_9))
        assertTrue(migrations.contains(com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_9_10))
        helper.close()
    }

    @Test
    fun `PLT-1 Room MIGRATION_9_10 adds ai_plate_box_json and keeps existing sets`() {
        val dbFile = File(tempDir, "migration_v9_to_v10.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(9) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lift` TEXT NOT NULL, " +
                            "`analysis_source` TEXT NOT NULL DEFAULT 'MEASURED', `follow_score_json` TEXT, `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `sets` VALUES (56, 'BACK_SQUAT', 'AI_ESTIMATE', NULL, 1795400000000)")
                    db.execSQL("INSERT INTO `sets` VALUES (62, 'DEADLIFT', 'AI_ESTIMATE', NULL, 1795400900000)")
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_9_10.migrate(db)
        // Idempotent if called twice
        com.example.formcoach.data.db.FormCoachDatabase.MIGRATION_9_10.migrate(db)

        db.query("SELECT id, lift, analysis_source, ai_plate_box_json FROM sets ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(56, c.getInt(0))
            assertEquals("AI_ESTIMATE", c.getString(2))
            assertTrue(c.isNull(3))
            assertTrue(c.moveToNext())
            assertEquals(62, c.getInt(0))
            assertTrue(c.isNull(3))
            assertTrue(!c.moveToNext())
        }
        helper.close()
    }

    @Test
    fun `squat set the camera kept losing is saved as count-only, says so, and starts the AI review`() {
        // Five squats; the lifter is lost for 1.2 s on the way up in every rep (a rack post in the way).
        val squatSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 5, concentricSec = 1.8, interRepPauseSec = 2.0)
        val clean = SyntheticLiftGenerator.generateRawFrames(squatSpec)
        val hipY = clean.map { it.imageLandmark(LandmarkIndex.LEFT_HIP).y }
        val level = hipY.max() - 0.15 * (hipY.max() - hipY.min())
        val lostFrom = (1 until clean.size).filter { hipY[it - 1] > level && hipY[it] <= level }
        assertEquals(5, lostFrom.size)
        val frames = clean.mapIndexed { i, f ->
            if (lostFrom.any { i in it until it + 36 }) {
                f.copy(
                    numPosesDetected = 0,
                    imageLandmarks = f.imageLandmarks.map { it.copy(visibility = 0.0) },
                    worldLandmarks = f.worldLandmarks.map { it.copy(visibility = 0.0) }
                )
            } else {
                f
            }
        }
        val videoFile = File(File(context.filesDir, "sets").apply { mkdirs() }, "set_1794862319183_back_squat.mp4")
        com.example.formcoach.pipeline.VideoProcessor.writeSyntheticTestMp4IfNeeded(videoFile)
        val setId = runBlocking {
            controller.executeSetAnalysisFromFrames(
                rawFrames = frames,
                rawVideoFile = videoFile,
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                overrideScalePxPerCm = squatSpec.scalePxPerCm
            )
        }.setId

        val dao = database.dao()
        val set = runBlocking { dao.getSetById(setId) }!!
        assertEquals(5, set.countOnlyReps)
        // Nothing measured is stored: no speeds, no form flags.
        assertTrue(runBlocking { dao.getRepsForSet(setId) }.isEmpty())
        // Count-only sets start the AI video review (owner decision 2026-11-16), which is told the count.
        assertEquals(1, fakeGemini.callCount)
        val request = fakeGemini.recordedRequests.single()
        assertEquals(5, request.countOnlyRepCount)
        assertTrue(request.countOnlyLostTrackingFraction!! > 0.10)
        assertTrue(request.segmentedReps.isEmpty())

        // The on-device report for such a set says what happened and how to film the next one.
        val report = com.example.formcoach.gemini.RulesOnlyReportBuilder.buildCountOnlyReport(
            liftType = LiftType.BACK_SQUAT,
            countOnlyRepCount = 6,
            lostTrackingFraction = 0.47
        )
        assertEquals(
            "Counted 6 back squat reps, but the camera lost sight of you for about 47% of the set, so some reps may be missing. " +
                "Bar speed and form checks weren't possible.",
            report.summary
        )
        assertTrue(report.issues.isEmpty() && report.positives.isEmpty())
        assertEquals(com.example.formcoach.gemini.RulesOnlyReportBuilder.COUNT_ONLY_LOST_LIFTER_CAMERA_FEEDBACK, report.cameraFeedback)
        assertTrue(report.nextSetFocus.contains("hip height", ignoreCase = true))
        assertTrue(com.example.formcoach.ui.CountOnlyLabels.whatHappened(LiftType.BACK_SQUAT).contains("Some reps may be missing"))
        assertTrue(com.example.formcoach.ui.CountOnlyLabels.whatHappened(LiftType.BENCH_PRESS).contains("your arm"))
    }

    @Test
    fun `hip-shift arrow runs from the stance centre line to the pelvis`() {
        // Pelvis to the right of the centre line: the arrow points right, the way the hips went.
        val (startRight, endRight) = hipShiftArrowEndpoints(pelvisCenter = Offset(120f, 50f), stanceCenterX = 100f)
        assertEquals(Offset(100f, 50f), startRight)
        assertEquals(Offset(120f, 50f), endRight)
        assertTrue(endRight.x > startRight.x)
        // Pelvis to the left: the arrow points left.
        val (startLeft, endLeft) = hipShiftArrowEndpoints(pelvisCenter = Offset(80f, 50f), stanceCenterX = 100f)
        assertTrue(endLeft.x < startLeft.x)
    }
}

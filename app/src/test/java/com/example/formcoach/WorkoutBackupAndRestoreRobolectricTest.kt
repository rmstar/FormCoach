package com.example.formcoach

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.audio.FakeQuestionDictation
import com.example.formcoach.audio.FakeSummarySpeaker
import com.example.formcoach.audio.FakeVoiceCommandSource
import com.example.formcoach.core.backup.BackupMediaEntry
import com.example.formcoach.core.backup.WorkoutBackupFormat
import com.example.formcoach.core.backup.WorkoutBackupManifest
import com.example.formcoach.core.backup.WorkoutBackupPayload
import com.example.formcoach.core.backup.WorkoutBackupValidator
import com.example.formcoach.core.backup.WorkoutCsvCodec
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.data.WorkoutBackupException
import com.example.formcoach.data.WorkoutBackupRepository
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.FeedbackEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
import com.example.formcoach.data.db.IssueQuestionEntity
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.db.SetEvalRatingEntity
import com.example.formcoach.data.db.SnippetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.NetworkStatusSnapshot
import com.example.formcoach.pipeline.FakeThermalMonitor
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.WorkoutDataSection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * M_BACKUP1 (`DATA-1`–`DATA-3`, ADR 20):
 * End-to-end Robolectric verification of CSV export, portable backup archive creation, non-destructive
 * merge restore (empty + populated DBs), trend-input equivalence, ID remapping, duplicate idempotency,
 * API-key/path exclusion, invalid/corrupt/low-space rejection, rollback/cancellation cleanup, zero
 * network/Gemini side effects, and Settings UI confirmation & accessibility flows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutBackupAndRestoreRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private companion object {
        const val API_KEY_CANARY = "AIzaSyBackupTestSecretCanaryKey987654321"
        const val NOW_MS = 1_798_400_000_000L
        val UTC: ZoneId = ZoneId.of("UTC")
    }

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var setsDir: File
    private val openDbs = mutableListOf<FormCoachDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "backup_test_${System.nanoTime()}").apply { mkdirs() }
        setsDir = File(context.filesDir, "sets").apply {
            deleteRecursively()
            mkdirs()
        }
        clearStagingDirs()
    }

    @After
    fun tearDown() {
        openScopes.forEach { it.cancel() }
        openScopes.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        openDbs.forEach { it.close() }
        openDbs.clear()
        tempDir.deleteRecursively()
        setsDir.deleteRecursively()
        clearStagingDirs()
    }

    private fun clearStagingDirs() {
        context.cacheDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name.startsWith("backup_staging_")) {
                child.deleteRecursively()
            }
        }
    }

    private fun countStagingDirs(): Int =
        context.cacheDir.listFiles()?.count { it.isDirectory && it.name.startsWith("backup_staging_") } ?: 0

    private fun newDb(): FormCoachDatabase = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor { it.run() }
        .setTransactionExecutor { it.run() }
        .build()
        .also { openDbs += it }

    private fun newRepo(
        db: FormCoachDatabase,
        freeBytesProvider: (() -> Long)? = { 512L * 1024L * 1024L },
        onBeforeCommit: (() -> Unit)? = null
    ) = WorkoutBackupRepository(
        context = context,
        database = db,
        clock = FakeClock(NOW_MS),
        activeApiKeyProvider = { API_KEY_CANARY },
        freeBytesProvider = freeBytesProvider,
        onBeforeCommit = onBeforeCommit
    )

    private fun seedRichWorkoutDb(db: FormCoachDatabase, createMediaFiles: Boolean = true): Triple<File, File, File> = runBlocking {
        val sharedVideo = File(setsDir, "live_set_shared_trimmed.mp4")
        val landmarkFile = File(setsDir, "live_set_shared_landmarks.json")
        val snippetFile = File(setsDir, "live_set_shared_snippet_0.mp4")
        if (createMediaFiles) {
            sharedVideo.writeBytes(ByteArray(4096) { (it * 31).toByte() })
            landmarkFile.writeText("""{"frames":[{"t":1000}]}""")
            snippetFile.writeBytes(ByteArray(1024) { (it * 17 + 3).toByte() })
        }
        val missingVideoPath = File(setsDir, "expired_deleted_trimmed.mp4").absolutePath

        val dao = db.dao()
        val profileId = dao.upsertLifterProfile(
            LifterProfileEntity(heightCm = 181.5, units = "lb", experienceLevel = "ADVANCED", coachNotes = "tight hips", createdAt = 100L)
        )
        val s1Sess = dao.insertSession(SessionEntity(lifterId = profileId, startedAt = NOW_MS - 3_600_000L, endedAt = NOW_MS - 3_000_000L, notes = "Day 1"))
        val s2Sess = dao.insertSession(SessionEntity(lifterId = profileId, startedAt = NOW_MS - 1_200_000L, endedAt = NOW_MS - 600_000L, notes = "Day 1B"))

        val set1Id = dao.insertSet(
            SetEntity(
                sessionId = s1Sess, lift = "DEADLIFT", variant = "CONVENTIONAL",
                load = 315.0, units = "lb", targetReps = 3, cueMode = "MODE_A",
                cameraFacing = "BACK", nearSide = "LEFT", framingStatus = "READY", scalePxPerCm = 4.5,
                videoUri = sharedVideo.absolutePath, proxyVideoUri = "/data/local/tmp/proxy_should_not_export.mp4",
                landmarkFileUri = landmarkFile.absolutePath,
                videoDurationMs = 20_000L, trimmedStartMs = 1_000L, trimmedEndMs = 18_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", notes = "Top set, =safe",
                createdAt = NOW_MS - 3_500_000L, userRpe = 8.0, variantUserSelected = true,
                analysisSource = "PLATE_TRACKED", analysisReason = "NONE"
            )
        )
        val set2Id = dao.insertSet(
            SetEntity(
                sessionId = s1Sess, lift = "DEADLIFT", variant = "CONVENTIONAL",
                load = 315.0, units = "lb", targetReps = 2, cueMode = "MODE_A",
                cameraFacing = "BACK", nearSide = "LEFT", framingStatus = "READY", scalePxPerCm = 4.5,
                videoUri = sharedVideo.absolutePath, // shares video with set1
                landmarkFileUri = null,
                videoDurationMs = 15_000L, trimmedStartMs = 500L, trimmedEndMs = 14_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", notes = "Back-off",
                createdAt = NOW_MS - 3_100_000L, userRpe = 8.5, variantUserSelected = true,
                analysisSource = "PLATE_TRACKED", analysisReason = "NONE"
            )
        )
        // Disputed squat with expired/missing video and queued status
        dao.insertSet(
            SetEntity(
                sessionId = s2Sess, lift = "BACK_SQUAT", variant = "HIGH_BAR",
                load = 120.0, units = "kg", targetReps = 5, cueMode = "MODE_A",
                cameraFacing = "BACK", nearSide = "RIGHT", framingStatus = "READY", scalePxPerCm = 4.0,
                videoUri = missingVideoPath, landmarkFileUri = null,
                videoDurationMs = 12_000L, trimmedStartMs = 0L, trimmedEndMs = 12_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "queued", notes = "Disputed",
                createdAt = NOW_MS - 1_100_000L, userRpe = 7.5, variantUserSelected = false,
                aiSuggestedVariant = "BOX_SSB", analysisSource = "AI_ESTIMATE",
                analysisReason = "LIFTER_LOST", countOnlyReps = 4
            )
        )
        // Unknown variant preserved verbatim
        dao.insertSet(
            SetEntity(
                sessionId = s2Sess, lift = "BACK_SQUAT", variant = "ZERCHER_FUTURE",
                load = null, units = "lb", targetReps = null, cueMode = "MODE_C",
                cameraFacing = "FRONT", nearSide = "LEFT", framingStatus = "READY", scalePxPerCm = 3.5,
                videoUri = null, landmarkFileUri = null,
                videoDurationMs = 8_000L, trimmedStartMs = 0L, trimmedEndMs = 8_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "rules_only", notes = "",
                createdAt = NOW_MS - 900_000L, userRpe = null, variantUserSelected = false,
                analysisSource = "NOT_ANALYZED", analysisReason = "NO_REPS_FOUND"
            )
        )

        val rep1 = dao.insertRep(
            RepEntity(
                setId = set1Id, repIndex = 1, counted = true, phaseTimestampsJson = "{\"start\":1200}",
                durationsJson = "{\"ecc\":1.0,\"dwell\":0.0,\"conc\":0.9}", romCm = 54.0,
                barPathJson = "[[0,0],[1,10]]", maxBarDeviationCm = 2.5, peakVelocityMpS = 0.72,
                meanVelocityMpS = 0.58, anglesAtKeyInstantsJson = "{}", hipShoulderRiseRatio = 1.1,
                faultsSummaryJson = "[]", notEvaluatedJson = "[]", isReference = false
            )
        )
        val rep2 = dao.insertRep(
            RepEntity(
                setId = set1Id, repIndex = 2, counted = true, phaseTimestampsJson = "{\"start\":4200}",
                durationsJson = "{\"ecc\":1.1,\"dwell\":0.0,\"conc\":1.0}", romCm = 53.5,
                barPathJson = "[[0,0],[2,10]]", maxBarDeviationCm = 3.5, peakVelocityMpS = 0.68,
                meanVelocityMpS = 0.50, anglesAtKeyInstantsJson = "{}", hipShoulderRiseRatio = 1.6,
                faultsSummaryJson = "[\"DL-7\"]", notEvaluatedJson = "[]", isReference = true
            )
        )
        dao.insertRep(
            RepEntity(
                setId = set2Id, repIndex = 1, counted = true, phaseTimestampsJson = "{}",
                durationsJson = "{}", romCm = 53.0, barPathJson = "[]", maxBarDeviationCm = 2.0,
                peakVelocityMpS = 0.65, meanVelocityMpS = 0.54, anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = 1.0, faultsSummaryJson = "[]", notEvaluatedJson = "[]", isReference = true
            )
        )
        dao.insertFaults(
            listOf(
                FaultEntity(
                    repId = rep2, faultId = "DL-7", severity = 2, confidence = 0.88,
                    phase = "CONCENTRIC", frameRangeJson = "[120,145]", measuredValue = 1.6,
                    thresholdUsed = 1.3, cueSpoken = true, cueText = "Push the floor away.",
                    momentMs = 4500L, metricUnit = "ratio"
                )
            )
        )
        dao.insertCueLogs(
            listOf(
                CueLogEntity(
                    setId = set1Id, timestampMs = 4500L, faultIdOrEvent = "DL-7",
                    text = "Push the floor away.", triggerValues = "{}", delivered = true,
                    suppressedReason = null, spoken = true
                )
            )
        )
        val report1Id = dao.insertCoachReport(
            CoachReportEntity(
                setId = set1Id, model = "gemini-helium", mode = "deep", requestTokenEstimate = 4000,
                promptTokenCount = 4100, candidatesTokenCount = 300, thoughtsTokenCount = 50,
                cachedTokenCount = 1000, actualCostUsd = 0.01, latencyMs = 5000L, timeToSummaryMs = 2000L,
                rawJson = """{"summary":"Good","debug":"$API_KEY_CANARY"}""",
                schemaFailedRawOutput = "key=$API_KEY_CANARY",
                summary = "Strong bracing", issuesJson = "[]", positivesJson = "[\"Neutral back\"]",
                nextSetFocus = "Push the floor away.", safetyFlag = false,
                disagreementNotes = null, cameraFeedback = "Good side angle",
                createdAt = NOW_MS - 3_490_000L, comparedWithSetId = null
            )
        )
        dao.insertCoachReport(
            CoachReportEntity(
                setId = set2Id, model = "gemini-helium", mode = "deep", requestTokenEstimate = 4000,
                latencyMs = 4500L, rawJson = "{}", summary = "Steady second set",
                issuesJson = "[]", positivesJson = "[]", nextSetFocus = "Keep legs driving",
                safetyFlag = false, disagreementNotes = null, cameraFeedback = null,
                createdAt = NOW_MS - 3_090_000L, comparedWithSetId = set1Id
            )
        )
        dao.insertSnippets(
            listOf(
                SnippetEntity(
                    reportId = report1Id, issueFaultId = "DL-7", repIndicesJson = "[2]",
                    startTsRawMs = 3000L, endTsRawMs = 6000L, fileUri = snippetFile.absolutePath,
                    overlayConfigJson = "{\"show\":false}"
                )
            )
        )
        dao.insertFeedback(FeedbackEntity(reportIssueId = report1Id, reportId = report1Id, issueIndex = 0, issueFaultId = "DL-7", thumbs = "up", note = "accurate"))
        dao.upsertGroundTruthRepLabel(GroundTruthRepLabelEntity(setId = set1Id, repNumber = 2, faultIdsJson = "[\"DL-7\"]", maxSeverity = 2, primaryFaultClipSec = 3.5, isDeliberateExaggeratedFault = false, freeTextNote = "checked", labeledBeforeReportViewed = true, updatedAt = NOW_MS - 100L))
        dao.insertSetEvalRating(SetEvalRatingEntity(setId = set1Id, reportId = report1Id, variantTag = "helium", issueRatingsJson = "[]", actionabilityScore = 5, createdAt = NOW_MS - 50L))
        dao.insertIssueQuestion(IssueQuestionEntity(setId = set1Id, issueKey = "DL-7", question = "Why rep 2?", answer = "Fatigue", askedByVoice = false, usedVideo = false, model = "gemini-3.8-flash", promptTokenCount = 50, candidatesTokenCount = 20, thoughtsTokenCount = 0, cachedTokenCount = 0, costUsd = 0.0005, latencyMs = 400L, createdAt = NOW_MS - 25L))
        dao.insertBaseline(
            BaselineEntity(
                lifterId = profileId, lift = "DEADLIFT", variant = "CONVENTIONAL",
                startAnglesJson = "{\"back\":38}", romCm = 53.75, referenceRepId = rep2,
                normalizedLandmarkSequenceJson = "[]", createdAt = NOW_MS - 200L
            )
        )
        assertTrue(rep1 > 0L)
        Triple(sharedVideo, landmarkFile, snippetFile)
    }

    private suspend fun buildTrendReport(db: FormCoachDatabase) = LongitudinalTrendsCalculator.buildReport(
        sets = db.dao().getAllSets().mapNotNull { se ->
            val lt = runCatching { LiftType.valueOf(se.lift) }.getOrNull() ?: return@mapNotNull null
            val lv = runCatching { LiftVariant.valueOf(se.variant) }.getOrNull() ?: return@mapNotNull null
            val reps = db.dao().getRepsForSet(se.id).map { r ->
                TrendRepInput(
                    repIndex = r.repIndex, counted = r.counted, isReference = r.isReference,
                    meanVelocityMpS = r.meanVelocityMpS, peakVelocityMpS = r.peakVelocityMpS,
                    romCm = r.romCm, maxBarDeviationCm = r.maxBarDeviationCm,
                    faultIdsWithSeverities = db.dao().getFaultsForRep(r.id).map { it.faultId to it.severity }
                )
            }
            TrendSetInput(
                setId = se.id, sessionId = se.sessionId, createdAtMs = se.createdAt,
                liftType = lt, variant = lv, load = se.load,
                units = if (se.units == "lb") LoadUnits.LB else LoadUnits.KG,
                reps = reps, userRpe = se.userRpe
            )
        },
        nowMs = NOW_MS,
        liftFilter = LiftType.DEADLIFT,
        variantFilter = LiftVariant.CONVENTIONAL,
        dateRange = TrendDateRange.ALL_TIME,
        thresholds = ThresholdConfig.DEFAULTS
    )

    @Test
    fun exportAndRestoreToEmptyDatabasePreservesAll13TablesLinksMediaAndTrends() = runBlocking {
        val srcDb = newDb()
        val (origVideo, origLandmark, origSnippet) = seedRichWorkoutDb(srcDb, createMediaFiles = true)
        val srcRepo = newRepo(srcDb)
        val srcTrend = buildTrendReport(srcDb)

        val estimate = srcRepo.estimateExport()
        assertEquals(4, estimate.counts.sets)
        assertEquals(1, estimate.videoCount) // deduplicated shared video; expired video skipped
        assertEquals(1, estimate.snippetCount)
        assertEquals(1, estimate.landmarkCount)
        assertEquals(1, estimate.missingMediaCount)

        // CSV contains all 4 sets and no API key or file paths
        val csvOut = ByteArrayOutputStream()
        assertEquals(4, srcRepo.exportCsv(csvOut, UTC))
        val csvText = csvOut.toString(Charsets.UTF_8.name())
        assertFalse(csvText.contains(API_KEY_CANARY))
        assertFalse(csvText.contains(context.filesDir.absolutePath))
        assertEquals(5, WorkoutCsvCodec.parseRows(csvText).size)

        // Export WITHOUT media
        val noMediaZip = ByteArrayOutputStream()
        val noMediaManifest = srcRepo.exportBackupArchive(noMediaZip, includeMedia = false, zoneId = UTC)
        assertFalse(noMediaManifest.includesMedia)
        assertTrue(noMediaManifest.media.isEmpty())

        // Export WITH media
        val withMediaZip = ByteArrayOutputStream()
        val withMediaManifest = srcRepo.exportBackupArchive(withMediaZip, includeMedia = true, zoneId = UTC)
        assertTrue(withMediaManifest.includesMedia)
        assertEquals(3, withMediaManifest.media.size) // shared video stored once + landmark + snippet

        // Inspect ZIP bytes for zero key/path leakage
        val zipEntryNames = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(withMediaZip.toByteArray())).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                zipEntryNames += e.name
                if (e.name.endsWith(".json") && !e.name.startsWith("media/")) {
                    val body = zis.readBytes().toString(Charsets.UTF_8)
                    assertFalse("API key leaked in ${e.name}", body.contains(API_KEY_CANARY))
                    assertFalse("Device path leaked in ${e.name}", body.contains(context.filesDir.absolutePath))
                    assertFalse("Proxy path leaked in ${e.name}", body.contains("proxy_should_not_export"))
                }
            }
        }
        assertTrue(zipEntryNames.all { WorkoutBackupValidator.isAllowedArchiveEntry(it) })

        // 1. Restore NO-MEDIA backup into fresh empty DB
        val dstNoMediaDb = newDb()
        val dstNoMediaRepo = newRepo(dstNoMediaDb)
        val staged1 = dstNoMediaRepo.inspectAndStageBackup(ByteArrayInputStream(noMediaZip.toByteArray()), UTC)
        assertEquals(4, staged1.plan.preview.newSetCount)
        assertEquals(0, staged1.plan.preview.mediaFilesToRestore)
        val res1 = dstNoMediaRepo.commitRestore(staged1, UTC)
        assertEquals(4, res1.setsAdded)
        assertEquals(3, res1.repsAdded)
        assertEquals(2, res1.reportsAdded)
        assertEquals(1, res1.baselinesAdded)
        assertEquals(0, res1.mediaFilesRestored)
        assertTrue(res1.profileImported)
        assertEquals(0, countStagingDirs())

        val dstSets = dstNoMediaDb.dao().getAllSets().sortedBy { it.createdAt }
        assertEquals(4, dstSets.size)
        assertNull(dstSets[0].videoUri)
        assertNull(dstSets[0].landmarkFileUri)
        assertNull(dstSets[0].proxyVideoUri)
        assertEquals("rules_only", dstSets[2].status) // queued normalized -> never auto-uploads
        assertEquals("BOX_SSB", dstSets[2].aiSuggestedVariant) // disputed preserved
        assertEquals("kg", dstSets[2].units)
        assertEquals(4, dstSets[2].countOnlyReps)
        assertEquals("ZERCHER_FUTURE", dstSets[3].variant) // unknown preserved
        assertNull(dstSets[3].load)

        // Verify remapped comparedWithSetId, baseline.referenceRepId, and feedback
        val dstReport2 = dstNoMediaDb.dao().getLatestReportForSet(dstSets[1].id)!!
        assertEquals(dstSets[0].id, dstReport2.comparedWithSetId)
        val dstBaseline = dstNoMediaDb.dao().getAllBaselines().single()
        val dstRefRep = dstNoMediaDb.dao().getRepsForSet(dstSets[0].id).single { it.isReference }
        assertEquals(dstRefRep.id, dstBaseline.referenceRepId)
        assertEquals(1, dstNoMediaDb.dao().getAllFeedback().size)
        assertEquals(1, dstNoMediaDb.dao().getAllGroundTruthRepLabels().size)
        assertEquals(1, dstNoMediaDb.dao().getAllSetEvalRatings().size)
        assertEquals(1, dstNoMediaDb.dao().getAllIssueQuestions().size)
        assertEquals(1, dstNoMediaDb.dao().getAllCueLogs().size)
        assertEquals(1, dstNoMediaDb.dao().getAllFaults().size)

        // Verify Trends output matches identically before & after restore
        val dstTrend = buildTrendReport(dstNoMediaDb)
        assertEquals(srcTrend.chronologicalSets.size, dstTrend.chronologicalSets.size)
        assertEquals(srcTrend.overallCleanRepRatePct, dstTrend.overallCleanRepRatePct, 1e-6)
        assertEquals(srcTrend.meanBestVelocityMpS, dstTrend.meanBestVelocityMpS, 1e-6)
        assertEquals(srcTrend.meanVelocityLossPct, dstTrend.meanVelocityLossPct, 1e-6)
        assertEquals(srcTrend.meanBarDriftCm, dstTrend.meanBarDriftCm, 1e-6)
        assertEquals(srcTrend.topRecurringFaults, dstTrend.topRecurringFaults)
        for (i in srcTrend.chronologicalSets.indices) {
            assertEquals(srcTrend.chronologicalSets[i].bestRepVelocityMpS, dstTrend.chronologicalSets[i].bestRepVelocityMpS, 1e-6)
            assertEquals(srcTrend.chronologicalSets[i].velocityLossPct, dstTrend.chronologicalSets[i].velocityLossPct, 1e-6)
            assertEquals(srcTrend.chronologicalSets[i].meanBarDeviationCm, dstTrend.chronologicalSets[i].meanBarDeviationCm, 1e-6)
        }

        // Repeated restore into same DB produces ZERO duplicates and ZERO conflicts
        val stagedRepeat = dstNoMediaRepo.inspectAndStageBackup(ByteArrayInputStream(noMediaZip.toByteArray()), UTC)
        assertFalse(stagedRepeat.plan.preview.hasChangesToApply)
        assertEquals(4, stagedRepeat.plan.preview.duplicateSetCount)
        assertEquals(0, stagedRepeat.plan.preview.conflictSetCount)
        val resRepeat = dstNoMediaRepo.commitRestore(stagedRepeat, UTC)
        assertEquals(0, resRepeat.setsAdded)
        assertEquals(4, dstNoMediaDb.dao().getAllSets().size)

        // 2. Restore WITH-MEDIA backup into fresh empty DB
        val dstMediaDb = newDb()
        val dstMediaRepo = newRepo(dstMediaDb)
        val stagedMedia = dstMediaRepo.inspectAndStageBackup(ByteArrayInputStream(withMediaZip.toByteArray()), UTC)
        assertEquals(3, stagedMedia.plan.preview.mediaFilesToRestore)
        val resMedia = dstMediaRepo.commitRestore(stagedMedia, UTC)
        assertEquals(3, resMedia.mediaFilesRestored)
        assertEquals(0, countStagingDirs())

        val mediaSets = dstMediaDb.dao().getAllSets().sortedBy { it.createdAt }
        val restoredVideo1 = File(mediaSets[0].videoUri!!)
        val restoredVideo2 = File(mediaSets[1].videoUri!!)
        assertEquals(restoredVideo1.absolutePath, restoredVideo2.absolutePath) // shared video stays shared
        assertTrue(restoredVideo1.name.startsWith("restored_"))
        assertNotEquals(origVideo.absolutePath, restoredVideo1.absolutePath)
        assertArrayEquals(origVideo.readBytes(), restoredVideo1.readBytes())
        assertArrayEquals(origLandmark.readBytes(), File(mediaSets[0].landmarkFileUri!!).readBytes())
        val restoredSnippet = dstMediaDb.dao().getAllSnippets().single()
        assertArrayEquals(origSnippet.readBytes(), File(restoredSnippet.fileUri!!).readBytes())
        assertNull(mediaSets[2].videoUri) // expired media stays null
    }

    @Test
    fun restoreIntoPopulatedDatabaseHandlesIdCollisionsAndKeepsExistingOnConflict() = runBlocking {
        val srcDb = newDb()
        seedRichWorkoutDb(srcDb, createMediaFiles = false)
        val zipBytes = ByteArrayOutputStream().also {
            newRepo(srcDb).exportBackupArchive(it, includeMedia = false, zoneId = UTC)
        }.toByteArray()

        val dstDb = newDb()
        val dao = dstDb.dao()
        val pId = dao.upsertLifterProfile(LifterProfileEntity(id = 1L, heightCm = 170.0, units = "kg", experienceLevel = "BEGINNER", coachNotes = "keep me", createdAt = 50L))
        val sessId = dao.insertSession(SessionEntity(id = 1L, lifterId = pId, startedAt = NOW_MS - 9_000_000L, endedAt = null, notes = "Existing"))
        // Collides on primary key id = 1, but is a completely different workout set!
        dao.insertSet(
            SetEntity(
                id = 1L, sessionId = sessId, lift = "OVERHEAD_PRESS", variant = "STRICT_PRESS",
                load = 135.0, units = "lb", targetReps = 5, cueMode = "MODE_A",
                cameraFacing = "BACK", nearSide = "LEFT", framingStatus = "READY", scalePxPerCm = 4.0,
                videoUri = null, videoDurationMs = 10_000L, trimmedStartMs = 0L, trimmedEndMs = 10_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", notes = "Pre-existing ID 1",
                createdAt = NOW_MS - 9_000_000L
            )
        )
        // Same natural identity as srcDb's set1, but edited load & notes -> CONFLICT (keep existing!)
        dao.insertSet(
            SetEntity(
                id = 2L, sessionId = sessId, lift = "DEADLIFT", variant = "CONVENTIONAL",
                load = 345.0, units = "lb", targetReps = 3, cueMode = "MODE_A",
                cameraFacing = "BACK", nearSide = "LEFT", framingStatus = "READY", scalePxPerCm = 4.5,
                videoUri = null, videoDurationMs = 20_000L, trimmedStartMs = 1_000L, trimmedEndMs = 18_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", notes = "User edited after backup",
                createdAt = NOW_MS - 3_500_000L, userRpe = 9.0, variantUserSelected = true,
                analysisSource = "PLATE_TRACKED"
            )
        )
        // Conflicting baseline for (DEADLIFT, CONVENTIONAL)
        dao.insertBaseline(BaselineEntity(lifterId = pId, lift = "DEADLIFT", variant = "CONVENTIONAL", startAnglesJson = "{}", romCm = 49.0, referenceRepId = null, normalizedLandmarkSequenceJson = "[]", createdAt = NOW_MS))

        val dstRepo = newRepo(dstDb)
        val staged = dstRepo.inspectAndStageBackup(ByteArrayInputStream(zipBytes), UTC)
        assertEquals(3, staged.plan.preview.newSetCount) // set2, set3, set4 inserted; set1 conflicted
        assertEquals(1, staged.plan.preview.conflictSetCount)
        assertEquals(1, staged.plan.preview.conflictBaselineCount)
        assertTrue(staged.plan.preview.profileConflict)

        val result = dstRepo.commitRestore(staged, UTC)
        assertEquals(3, result.setsAdded)
        assertEquals(0, result.baselinesAdded)
        assertFalse(result.profileImported)
        assertEquals(3, result.conflictsSkipped) // profile + set1 + baseline

        assertEquals(5, dao.getAllSets().size)
        assertEquals("Pre-existing ID 1", dao.getSetById(1L)!!.notes)
        assertEquals(345.0, dao.getSetById(2L)!!.load!!, 1e-6)
        assertEquals("User edited after backup", dao.getSetById(2L)!!.notes)
        assertEquals(170.0, dao.getPrimaryLifterProfile()!!.heightCm, 1e-6)
        assertEquals(49.0, dao.getAllBaselines().single().romCm, 1e-6)
        // Newly restored set2's comparedWithSetId points at existing set id=2 (matched conflict)
        val restoredSet2 = dao.getAllSets().single { it.notes == "Back-off" }
        assertEquals(2L, dao.getLatestReportForSet(restoredSet2.id)!!.comparedWithSetId)
    }

    @Test
    fun restoreRejectsInvalidCorruptTraversalAndLowSpaceArchivesCleanly() = runBlocking {
        val db = newDb()
        val repo = newRepo(db)

        fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { z ->
                for ((name, bytes) in entries) {
                    z.putNextEntry(ZipEntry(name))
                    z.write(bytes)
                    z.closeEntry()
                }
            }
            return out.toByteArray()
        }

        val emptyPayloadBytes = WorkoutBackupFormat.json.encodeToString(WorkoutBackupPayload()).toByteArray()
        val validManifest = WorkoutBackupManifest(
            exportedAtEpochMs = NOW_MS, timeZoneId = "UTC", appVersionName = "1.0",
            includesMedia = false, dataSha256 = WorkoutBackupValidator.sha256Hex(emptyPayloadBytes),
            dataBytes = emptyPayloadBytes.size.toLong(), counts = WorkoutBackupPayload().counts()
        )
        val validManifestBytes = WorkoutBackupFormat.json.encodeToString(validManifest).toByteArray()
        val mediaBytes = "hello".toByteArray()
        val manifestWithMedia = validManifest.copy(
            includesMedia = true,
            media = listOf(BackupMediaEntry("media/m_00001_video.mp4", "video", WorkoutBackupValidator.sha256Hex(mediaBytes), mediaBytes.size.toLong()))
        )
        val manifestWithMediaBytes = WorkoutBackupFormat.json.encodeToString(manifestWithMedia).toByteArray()

        val badArchives = listOf(
            "not a zip".toByteArray(),
            buildZip(listOf("manifest.json" to validManifestBytes)), // missing data
            buildZip(listOf("data.json" to emptyPayloadBytes)), // missing manifest
            buildZip(listOf("manifest.json" to "{bad".toByteArray(), "data.json" to emptyPayloadBytes)),
            buildZip(listOf("manifest.json" to validManifestBytes, "data.json" to "{bad".toByteArray())), // bad sha
            buildZip(listOf("manifest.json" to WorkoutBackupFormat.json.encodeToString(validManifest.copy(version = 99)).toByteArray(), "data.json" to emptyPayloadBytes)),
            buildZip(listOf("manifest.json" to WorkoutBackupFormat.json.encodeToString(validManifest.copy(schemaVersion = 99)).toByteArray(), "data.json" to emptyPayloadBytes)),
            buildZip(listOf("manifest.json" to validManifestBytes, "data.json" to emptyPayloadBytes, "../evil.txt" to "x".toByteArray())),
            buildZip(listOf("manifest.json" to validManifestBytes, "data.json" to emptyPayloadBytes, "unexpected.txt" to "x".toByteArray())),
            buildZip(listOf("manifest.json" to manifestWithMediaBytes, "data.json" to emptyPayloadBytes)), // missing listed media
            buildZip(listOf("manifest.json" to manifestWithMediaBytes, "data.json" to emptyPayloadBytes, "media/m_00001_video.mp4" to "TAMPERED".toByteArray()))
        )
        for ((idx, bytes) in badArchives.withIndex()) {
            try {
                repo.inspectAndStageBackup(ByteArrayInputStream(bytes), UTC)
                fail("Expected bad archive #$idx to fail validation")
            } catch (_: WorkoutBackupException) {
                // expected
            }
            assertEquals("Leaked staging dir on bad archive #$idx", 0, countStagingDirs())
            assertTrue(db.dao().getAllSets().isEmpty())
        }

        // Low free space rejected before committing anything
        val lowSpaceRepo = newRepo(db, freeBytesProvider = { 1024L })
        val goodZip = buildZip(listOf("manifest.json" to manifestWithMediaBytes, "data.json" to emptyPayloadBytes, "media/m_00001_video.mp4" to mediaBytes))
        try {
            lowSpaceRepo.inspectAndStageBackup(ByteArrayInputStream(goodZip), UTC)
            fail("Expected low-space archive inspection to fail")
        } catch (err: WorkoutBackupException) {
            assertTrue(err.message!!.contains("storage space", ignoreCase = true))
        }
        assertEquals(0, countStagingDirs())
    }

    @Test
    fun restoreRollbackAndCancellationCleanUpDatabaseAndFiles() = runBlocking {
        val srcDb = newDb()
        seedRichWorkoutDb(srcDb, createMediaFiles = true)
        val zipBytes = ByteArrayOutputStream().also {
            newRepo(srcDb).exportBackupArchive(it, includeMedia = true, zoneId = UTC)
        }.toByteArray()

        // 1. Failure inside transaction -> full DB rollback & zero restored/staged files left
        val dstDb1 = newDb()
        val failingRepo = newRepo(dstDb1, onBeforeCommit = { throw IllegalStateException("boom") })
        val staged1 = failingRepo.inspectAndStageBackup(ByteArrayInputStream(zipBytes), UTC)
        assertEquals(1, countStagingDirs())
        try {
            failingRepo.commitRestore(staged1, UTC)
            fail("Expected failure")
        } catch (_: WorkoutBackupException) {
            // expected
        }
        assertTrue(dstDb1.dao().getAllSets().isEmpty())
        assertTrue(dstDb1.dao().getAllSessions().isEmpty())
        assertTrue(dstDb1.dao().getAllLifterProfiles().isEmpty())
        assertEquals(0, countStagingDirs())
        assertEquals(0, setsDir.listFiles()?.count { it.name.startsWith("restored_") } ?: 0)

        // 2. Cancellation inside transaction -> full rollback & cleanup
        val dstDb2 = newDb()
        val cancellingRepo = newRepo(dstDb2, onBeforeCommit = { throw CancellationException("user cancelled") })
        val staged2 = cancellingRepo.inspectAndStageBackup(ByteArrayInputStream(zipBytes), UTC)
        try {
            cancellingRepo.commitRestore(staged2, UTC)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
        assertTrue(dstDb2.dao().getAllSets().isEmpty())
        assertEquals(0, countStagingDirs())
        assertEquals(0, setsDir.listFiles()?.count { it.name.startsWith("restored_") } ?: 0)

        // 3. Discarding staged preview cleans staging directory
        val staged3 = newRepo(dstDb2).inspectAndStageBackup(ByteArrayInputStream(zipBytes), UTC)
        assertEquals(1, countStagingDirs())
        staged3.discard()
        assertEquals(0, countStagingDirs())
    }

    @Test
    fun settingsUiWorkoutDataFlowAccessibilityAndZeroNetworkSideEffects() {
        val db = newDb()
        seedRichWorkoutDb(db, createMediaFiles = true)

        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) {
            File(tempDir, "settings_${System.nanoTime()}.preferences_pb")
        }
        val settingsRepo = SettingsRepository(dataStore, InMemoryApiKeyStore(API_KEY_CANARY))
        val initialSettings = runBlocking { settingsRepo.getAppSettings() }
        val gemini = FakeGeminiClient()
        val network = FakeNetworkStatusProvider(NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = true))
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { openScopes += it }
        val controller = FormCoachController(
            context = context,
            database = db,
            settingsRepository = settingsRepo,
            geminiClient = gemini,
            networkStatusProvider = network,
            summarySpeaker = FakeSummarySpeaker(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            thermalMonitor = FakeThermalMonitor(),
            voiceCommandSource = FakeVoiceCommandSource(),
            questionDictation = FakeQuestionDictation(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = controllerScope
        )

        val csvFile = File(tempDir, "out.csv")
        val backupFile = File(tempDir, "out.zip")
        val geminiCallsBefore = gemini.callCount

        composeRule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by controller.workoutDataUiState.collectAsState()
                WorkoutDataSection(
                    state = state,
                    onRequestExportCsv = { controller.requestExportCsvDialog() },
                    onRequestCreateBackup = { controller.requestCreateBackupDialog() },
                    onExportCsvUri = { controller.exportWorkoutCsvToUri(it) },
                    onExportBackupUri = { uri, media -> controller.exportWorkoutBackupToUri(uri, media) },
                    onInspectRestoreUri = { controller.inspectBackupUri(it) },
                    onConfirmRestore = { controller.confirmPendingRestore() },
                    onCancelOrDismiss = { controller.cancelOrDismissWorkoutData() },
                    onDismissStatus = { controller.clearWorkoutDataStatus() },
                    onLaunchCreateCsvPicker = { _, cb -> cb(Uri.fromFile(csvFile)) },
                    onLaunchCreateBackupPicker = { _, cb -> cb(Uri.fromFile(backupFile)) },
                    onLaunchOpenBackupPicker = { cb -> cb(Uri.fromFile(backupFile)) }
                )
            }
        }

        // Accessibility: headings, descriptions, and >= 48 dp touch targets
        composeRule.onNodeWithTag("card_workout_data").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_export_csv").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_create_backup").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_restore_backup").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Export all workout history to CSV").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Create a FormCoach backup archive").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Restore workout history from a FormCoach backup archive").assertIsDisplayed()

        // 1. Export CSV confirmation flow
        composeRule.onNodeWithTag("btn_export_csv").performClick()
        waitUntilTag("dialog_export_csv")
        composeRule.onNodeWithTag("btn_confirm_export_csv").performClick()
        waitUntilTag("txt_workout_data_status")
        assertTrue(csvFile.exists() && csvFile.length() > 0L)
        assertFalse(csvFile.readText().contains(API_KEY_CANARY))

        // 2. Create backup dialog: media switch OFF by default, size updates when toggled ON
        composeRule.onNodeWithTag("btn_create_backup").performClick()
        waitUntilTag("dialog_create_backup")
        composeRule.onNodeWithTag("switch_backup_include_media").assertIsOff()
        composeRule.onNodeWithTag("switch_backup_include_media").performScrollTo().performClick()
        composeRule.onNodeWithTag("switch_backup_include_media").assertIsOn()
        composeRule.onNodeWithTag("txt_backup_estimated_size").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_confirm_create_backup").performClick()
        waitUntil { backupFile.exists() && backupFile.length() > 0L && !controller.workoutDataUiState.value.isBusy }

        // 3. Clear DB (simulating fresh phone) and restore via preview dialog
        runBlocking { db.clearAllUserTables() }
        composeRule.onNodeWithTag("btn_restore_backup").performClick()
        waitUntilTag("dialog_restore_preview")
        composeRule.onNodeWithTag("txt_restore_date_range").assertIsDisplayed()
        composeRule.onNodeWithTag("txt_restore_counts").assertIsDisplayed()
        composeRule.onNodeWithTag("txt_restore_media").assertIsDisplayed()

        // Cancel preview -> staging dir discarded & DB still empty
        composeRule.onNodeWithTag("btn_cancel_restore").performClick()
        waitUntil { countStagingDirs() == 0 && controller.workoutDataUiState.value.pendingRestorePreview == null }
        assertTrue(runBlocking { db.dao().getAllSets().isEmpty() })

        // Re-open & confirm restore
        composeRule.onNodeWithTag("btn_restore_backup").performClick()
        waitUntilTag("dialog_restore_preview")
        composeRule.onNodeWithTag("btn_confirm_restore").performClick()
        waitUntil { runBlocking { db.dao().getAllSets().size == 4 } && !controller.workoutDataUiState.value.isBusy }

        // Zero network/Gemini side effects (including explicit queue drain on Wi-Fi) & settings/API key unchanged
        assertEquals(0, runBlocking { controller.drainQueuedSetsIfEligible() })
        assertEquals(geminiCallsBefore, gemini.callCount)
        assertEquals(initialSettings, runBlocking { settingsRepo.getAppSettings() })
        assertEquals(API_KEY_CANARY, settingsRepo.apiKeyStore.getApiKey())

        // Dismiss status banner
        composeRule.onNodeWithTag("btn_dismiss_workout_data_status").performClick()
        composeRule.onAllNodesWithTag("txt_workout_data_status").assertCountEquals(0)
    }

    private fun waitUntilTag(tag: String) {
        waitUntil {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            if (predicate()) return
            runBlocking { delay(25L) }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        assertTrue("Timed out waiting for condition (state=${controllerStateHint()})", predicate())
    }

    private fun controllerStateHint(): String = "staging=${countStagingDirs()}"
}

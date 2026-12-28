package com.example.formcoach.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FormCoachDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLifterProfile(profile: LifterProfileEntity): Long

    @Query("SELECT * FROM lifter_profiles ORDER BY id ASC LIMIT 1")
    suspend fun getPrimaryLifterProfile(): LifterProfileEntity?

    @Query("SELECT * FROM lifter_profiles ORDER BY id ASC")
    suspend fun getAllLifterProfiles(): List<LifterProfileEntity>

    @Query("SELECT * FROM lifter_profiles ORDER BY id ASC LIMIT 1")
    fun observePrimaryLifterProfile(): Flow<LifterProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBaseline(baseline: BaselineEntity): Long

    @Query("SELECT * FROM baselines WHERE lift = :lift ORDER BY created_at DESC LIMIT 1")
    suspend fun getLatestBaselineForLift(lift: String): BaselineEntity?

    @Query("SELECT * FROM baselines WHERE lift = :lift AND variant = :variant ORDER BY created_at DESC LIMIT 1")
    suspend fun getLatestBaselineForLiftAndVariant(lift: String, variant: String): BaselineEntity?

    @Query("SELECT * FROM baselines ORDER BY created_at DESC")
    fun observeAllBaselines(): Flow<List<BaselineEntity>>

    @Query("SELECT * FROM baselines ORDER BY created_at DESC")
    suspend fun getAllBaselines(): List<BaselineEntity>

    @Query("DELETE FROM baselines WHERE id = :baselineId")
    suspend fun deleteBaselineById(baselineId: Long)

    @Query("DELETE FROM baselines WHERE lift = :lift AND variant = :variant")
    suspend fun deleteBaselinesForLiftAndVariant(lift: String, variant: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: SessionEntity): Long

    @Query("SELECT * FROM sessions ORDER BY started_at DESC")
    suspend fun getAllSessions(): List<SessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSet(set: SetEntity): Long

    @Update
    suspend fun updateSet(set: SetEntity)

    @Query("UPDATE sets SET notes = :notes WHERE id = :setId")
    suspend fun updateSetNotes(setId: Long, notes: String)

    @Query("UPDATE sets SET variant = :variant WHERE id = :setId")
    suspend fun updateSetVariant(setId: Long, variant: String)

    @Query("UPDATE sets SET load = :load, units = :units WHERE id = :setId")
    suspend fun updateSetLoad(setId: Long, load: Double?, units: String)

    @Query("UPDATE sets SET user_rpe = :rpe WHERE id = :setId")
    suspend fun updateSetRpe(setId: Long, rpe: Double?)

    @Query("UPDATE sets SET variant = :variant, variant_user_selected = :userSelected, ai_suggested_variant = NULL WHERE id = :setId")
    suspend fun updateSetVariant(setId: Long, variant: String, userSelected: Boolean)

    @Query("UPDATE sets SET variant = :variant, variant_user_selected = :userSelected, ai_suggested_variant = :suggestedVariant WHERE id = :setId")
    suspend fun updateSetVariantAndSuggestion(
        setId: Long,
        variant: String,
        userSelected: Boolean,
        suggestedVariant: String?
    )

    @Query("UPDATE sets SET video_uri = NULL, proxy_video_uri = NULL WHERE id = :setId")
    suspend fun clearSetVideoKeepMetrics(setId: Long)

    @Query("SELECT * FROM sets WHERE id = :setId")
    suspend fun getSetById(setId: Long): SetEntity?

    @Query("SELECT * FROM sets WHERE id = :setId")
    fun observeSetById(setId: Long): Flow<SetEntity?>

    @Query("SELECT * FROM sets ORDER BY created_at DESC")
    fun observeAllSets(): Flow<List<SetEntity>>

    @Query("SELECT * FROM sets ORDER BY created_at DESC")
    suspend fun getAllSets(): List<SetEntity>

    @Query("DELETE FROM sets WHERE id = :setId")
    suspend fun deleteSetById(setId: Long)

    @Query("SELECT * FROM sets WHERE status = 'queued' ORDER BY created_at ASC")
    suspend fun getQueuedSets(): List<SetEntity>

    @Query("SELECT * FROM sets WHERE lift = :lift ORDER BY created_at DESC")
    fun observeSetsByLift(lift: String): Flow<List<SetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRep(rep: RepEntity): Long

    @Query("SELECT * FROM reps WHERE set_id = :setId ORDER BY `index` ASC")
    suspend fun getRepsForSet(setId: Long): List<RepEntity>

    /**
     * PLT-19: the bar travel of every counted rep of the plate-measured sets of one lift and variation. The
     * bar-travel check compares a set with the lifter's other sets in this list.
     */
    @Query(
        """
        SELECT reps.set_id AS set_id, reps.rom_cm AS rom_cm
        FROM reps INNER JOIN sets ON sets.id = reps.set_id
        WHERE sets.lift = :lift AND sets.variant = :variant
          AND sets.analysis_source = 'PLATE_TRACKED' AND reps.counted = 1
        """
    )
    suspend fun getPlateMeasuredRepTravels(lift: String, variant: String): List<PlateSetRepTravel>

    @Query("DELETE FROM reps WHERE set_id = :setId")
    suspend fun deleteRepsForSet(setId: Long)

    @Query("SELECT * FROM reps ORDER BY set_id DESC, `index` ASC")
    fun observeAllReps(): Flow<List<RepEntity>>

    @Query("SELECT * FROM reps ORDER BY set_id ASC, `index` ASC, id ASC")
    suspend fun getAllReps(): List<RepEntity>

    @Query("SELECT * FROM reps WHERE set_id = :setId ORDER BY `index` ASC")
    fun observeRepsForSet(setId: Long): Flow<List<RepEntity>>

    @Query("UPDATE reps SET is_reference = CASE WHEN id = :repId THEN 1 ELSE 0 END WHERE set_id = :setId")
    suspend fun setReferenceRepForSet(setId: Long, repId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFaults(faults: List<FaultEntity>): List<Long>

    @Query("SELECT * FROM faults WHERE rep_id = :repId")
    suspend fun getFaultsForRep(repId: Long): List<FaultEntity>

    @Query("SELECT faults.* FROM faults INNER JOIN reps ON faults.rep_id = reps.id WHERE reps.set_id = :setId")
    suspend fun getFaultsForSet(setId: Long): List<FaultEntity>

    @Query("SELECT * FROM faults")
    fun observeAllFaults(): Flow<List<FaultEntity>>

    @Query("SELECT * FROM faults ORDER BY rep_id ASC, id ASC")
    suspend fun getAllFaults(): List<FaultEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCueLogs(logs: List<CueLogEntity>): List<Long>

    @Query("SELECT * FROM cue_logs WHERE set_id = :setId ORDER BY timestamp ASC")
    suspend fun getCueLogsForSet(setId: Long): List<CueLogEntity>

    @Query("SELECT * FROM cue_logs WHERE set_id = :setId ORDER BY timestamp ASC")
    fun observeCueLogsForSet(setId: Long): Flow<List<CueLogEntity>>

    @Query("SELECT * FROM cue_logs ORDER BY set_id ASC, timestamp ASC, id ASC")
    suspend fun getAllCueLogs(): List<CueLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCoachReport(report: CoachReportEntity): Long

    @Query("SELECT * FROM coach_reports WHERE set_id = :setId ORDER BY created_at DESC, id DESC LIMIT 1")
    suspend fun getLatestReportForSet(setId: Long): CoachReportEntity?

    /** FB-1: the most recent review of this set that the AI actually produced; null when there is none. */
    @Query("SELECT * FROM coach_reports WHERE set_id = :setId AND mode != 'rules_only' ORDER BY id DESC LIMIT 1")
    suspend fun getLatestAiReportForSet(setId: Long): CoachReportEntity?

    /**
     * GEM-4: why the most recent AI review of this set failed, when no AI review has succeeded since.
     * Null when the set never had a failed AI review or a later one succeeded.
     */
    @Query(
        """
        SELECT schema_failed_raw_output FROM coach_reports
        WHERE set_id = :setId
          AND schema_failed_raw_output IS NOT NULL AND schema_failed_raw_output != ''
          AND id > COALESCE((SELECT MAX(id) FROM coach_reports WHERE set_id = :setId AND mode != 'rules_only'), 0)
        ORDER BY id DESC LIMIT 1
        """
    )
    suspend fun getUnresolvedAiReviewFailureForSet(setId: Long): String?

    @Query("SELECT * FROM coach_reports WHERE set_id = :setId ORDER BY created_at DESC, id DESC LIMIT 1")
    fun observeLatestReportForSet(setId: Long): Flow<CoachReportEntity?>

    @Query("SELECT * FROM coach_reports ORDER BY created_at DESC, id DESC")
    fun observeAllCoachReports(): Flow<List<CoachReportEntity>>

    @Query("SELECT * FROM coach_reports ORDER BY set_id ASC, created_at ASC, id ASC")
    suspend fun getAllCoachReports(): List<CoachReportEntity>

    /** S2S-1: every set stored under this lift; the previous-set rule picks from them. */
    @Query("SELECT * FROM sets WHERE lift = :lift")
    suspend fun getSetsForLift(lift: String): List<SetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnippets(snippets: List<SnippetEntity>): List<Long>

    @Query("SELECT * FROM snippets WHERE report_issue_id = :reportId ORDER BY start_ts ASC")
    suspend fun getSnippetsForReport(reportId: Long): List<SnippetEntity>

    @Query("SELECT * FROM snippets WHERE report_issue_id = :reportId ORDER BY start_ts ASC")
    fun observeSnippetsForReport(reportId: Long): Flow<List<SnippetEntity>>

    @Query("SELECT * FROM snippets ORDER BY report_issue_id ASC, start_ts ASC, id ASC")
    suspend fun getAllSnippets(): List<SnippetEntity>

    /** REC-6 (M_DEL1): the snippet clips cut for every review of this set, not only for the latest one. */
    @Query(
        """
        SELECT s.file_uri FROM snippets s
        JOIN coach_reports r ON s.report_issue_id = r.id
        WHERE r.set_id = :setId AND s.file_uri IS NOT NULL AND s.file_uri != ''
        """
    )
    suspend fun getSnippetFileUrisForSet(setId: Long): List<String>

    /** REC-6 (M_DEL1): the snippet clips of every other set, so a clip two sets share is kept when one set is deleted. */
    @Query(
        """
        SELECT s.file_uri FROM snippets s
        JOIN coach_reports r ON s.report_issue_id = r.id
        WHERE r.set_id != :setId AND s.file_uri IS NOT NULL AND s.file_uri != ''
        """
    )
    suspend fun getSnippetFileUrisOfOtherSets(setId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFeedback(feedback: FeedbackEntity): Long

    @Query("DELETE FROM feedback WHERE report_id = :reportId AND issue_index = :issueIndex")
    suspend fun deleteFeedbackForReportIssue(reportId: Long, issueIndex: Int)

    @Query("SELECT * FROM feedback WHERE report_issue_id = :reportIssueId")
    suspend fun getFeedbackForIssue(reportIssueId: Long): List<FeedbackEntity>

    @Query("SELECT * FROM feedback WHERE report_id = :reportId ORDER BY issue_index ASC")
    fun observeFeedbackForReport(reportId: Long): Flow<List<FeedbackEntity>>

    @Query("SELECT * FROM feedback ORDER BY report_id ASC, issue_index ASC, id ASC")
    suspend fun getAllFeedback(): List<FeedbackEntity>

    @Query(
        """
        SELECT s.lift AS lift, f.issue_fault_id AS issue_fault_id, f.thumbs AS thumbs, r.created_at AS created_at
        FROM feedback f
        INNER JOIN coach_reports r ON r.id = f.report_id
        INNER JOIN sets s ON s.id = r.set_id
        WHERE f.issue_fault_id != '' AND f.issue_fault_id != 'OVERALL_REPORT'
        ORDER BY r.created_at ASC, f.id ASC
        """
    )
    fun observeAllIssueFeedbackWithLift(): Flow<List<FeedbackWithLiftRow>>

    @Query(
        """
        SELECT s.lift AS lift, f.issue_fault_id AS issue_fault_id, f.thumbs AS thumbs, r.created_at AS created_at
        FROM feedback f
        INNER JOIN coach_reports r ON r.id = f.report_id
        INNER JOIN sets s ON s.id = r.set_id
        WHERE f.issue_fault_id != '' AND f.issue_fault_id != 'OVERALL_REPORT'
        ORDER BY r.created_at ASC, f.id ASC
        """
    )
    suspend fun getAllIssueFeedbackWithLift(): List<FeedbackWithLiftRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroundTruthRepLabel(label: GroundTruthRepLabelEntity): Long

    @Query("SELECT * FROM ground_truth_rep_labels WHERE set_id = :setId ORDER BY rep_number ASC")
    suspend fun getGroundTruthLabelsForSet(setId: Long): List<GroundTruthRepLabelEntity>

    @Query("SELECT * FROM ground_truth_rep_labels WHERE set_id = :setId ORDER BY rep_number ASC")
    fun observeGroundTruthLabelsForSet(setId: Long): Flow<List<GroundTruthRepLabelEntity>>

    @Query("SELECT * FROM ground_truth_rep_labels ORDER BY set_id ASC, rep_number ASC, id ASC")
    suspend fun getAllGroundTruthRepLabels(): List<GroundTruthRepLabelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSetEvalRating(rating: SetEvalRatingEntity): Long

    @Query("SELECT * FROM set_eval_ratings WHERE set_id = :setId ORDER BY created_at DESC")
    suspend fun getEvalRatingsForSet(setId: Long): List<SetEvalRatingEntity>

    @Query("SELECT * FROM set_eval_ratings WHERE set_id = :setId ORDER BY created_at DESC")
    fun observeEvalRatingsForSet(setId: Long): Flow<List<SetEvalRatingEntity>>

    @Query("SELECT * FROM set_eval_ratings ORDER BY set_id ASC, created_at ASC, id ASC")
    suspend fun getAllSetEvalRatings(): List<SetEvalRatingEntity>

    // ASK-6: follow-up questions on feedback cards (deleted with their set by the foreign key)
    @Insert
    suspend fun insertIssueQuestion(question: IssueQuestionEntity): Long

    @Query("SELECT * FROM issue_questions WHERE set_id = :setId ORDER BY created_at ASC, id ASC")
    suspend fun getIssueQuestionsForSet(setId: Long): List<IssueQuestionEntity>

    @Query("SELECT * FROM issue_questions WHERE set_id = :setId ORDER BY created_at ASC, id ASC")
    fun observeIssueQuestionsForSet(setId: Long): Flow<List<IssueQuestionEntity>>

    @Query("SELECT COUNT(*) FROM issue_questions")
    suspend fun countIssueQuestions(): Int

    @Query("SELECT * FROM issue_questions ORDER BY set_id ASC, created_at ASC, id ASC")
    suspend fun getAllIssueQuestions(): List<IssueQuestionEntity>

    @Query("DELETE FROM set_eval_ratings")
    suspend fun deleteAllEvalRatings()

    @Query("DELETE FROM ground_truth_rep_labels")
    suspend fun deleteAllGroundTruthLabels()

    @Query("DELETE FROM feedback")
    suspend fun deleteAllFeedback()

    @Query("DELETE FROM baselines")
    suspend fun deleteAllBaselines()

    @Query("DELETE FROM sessions")
    suspend fun deleteAllSessions()

    @Query("DELETE FROM lifter_profiles")
    suspend fun deleteAllProfiles()
}

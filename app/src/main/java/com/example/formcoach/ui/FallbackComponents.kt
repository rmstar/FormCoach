package com.example.formcoach.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.PlateCountAgreement
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.ui.theme.LocalFormCoachColors
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** FB-5, FB-7: the words the lifter reads about how a set was analyzed. Plain text, no model names. */
/** DPT-2 / M_CUE2: what the rep card says for squat checks the phone did not measure. */
object RepCardDepthTexts {
    const val DEPTH_NOT_MEASURED = "Depth: not measured"
    /** DPT-6 / M_CUE3 (Option 3A): side/oblique rep after a real AI review that did not flag `SQ-1` (never praises depth). */
    const val DEPTH_NO_AI_FLAG = "Depth: not measured on phone · no AI flag"
    /** DPT-6 (M_DEPTH3): shown on a side/oblique squat rep card when the AI video review flagged shallow depth (`SQ-1`). */
    const val DEPTH_HIGH_AI_REVIEW = "Depth: high (AI review)"
    /** DPT-6 (M_DEPTH3): shown on a front/rear squat review screen where depth cannot be judged visually. */
    const val REAR_VIEW_DEPTH_NOTE = "Depth can't be judged from this camera angle — film from the side for a depth check."
    const val HEELS_NOT_MEASURED = "Heels: not measured"
    const val LOCKOUT_NOT_MEASURED = "Stand tall: not measured"
    const val HEELS_AND_LOCKOUT_NOT_MEASURED = "Heels & stand tall: not measured"
    /** M_CUE3 (Option 3A): side/oblique rep after a real AI review that did not flag `SQ-4` / `SQ-6`. */
    const val HEELS_NO_AI_FLAG = "Heels: not measured on phone · no AI flag"
    const val LOCKOUT_NO_AI_FLAG = "Stand tall: not measured on phone · no AI flag"
    const val HEELS_AND_LOCKOUT_NO_AI_FLAG = "Heels & stand tall: not measured on phone · no AI flag"

    /** In place of "Clean rep": nothing was flagged, but one or more squat checks were not measured. */
    const val NO_FLAGS = "No flags"

    /** True when a real cloud/AI video review completed (never empty or `rules_only`). */
    fun hasRealAiReview(reportMode: String?): Boolean =
        !reportMode.isNullOrBlank() && reportMode != "rules_only"

    fun heelsAndLockoutLine(
        heelsNotMeasured: Boolean,
        lockoutNotMeasured: Boolean,
        repIndex: Int = -1,
        hasRealAiReview: Boolean = false,
        isFrontOrRearView: Boolean = false,
        aiHeelsFlaggedReps: Set<Int> = emptySet(),
        aiLockoutFlaggedReps: Set<Int> = emptySet()
    ): String? {
        val showNoAiFlag = hasRealAiReview && !isFrontOrRearView &&
            (!heelsNotMeasured || repIndex !in aiHeelsFlaggedReps) &&
            (!lockoutNotMeasured || repIndex !in aiLockoutFlaggedReps)
        return when {
            heelsNotMeasured && lockoutNotMeasured -> if (showNoAiFlag) HEELS_AND_LOCKOUT_NO_AI_FLAG else HEELS_AND_LOCKOUT_NOT_MEASURED
            heelsNotMeasured -> if (showNoAiFlag) HEELS_NO_AI_FLAG else HEELS_NOT_MEASURED
            lockoutNotMeasured -> if (showNoAiFlag) LOCKOUT_NO_AI_FLAG else LOCKOUT_NOT_MEASURED
            else -> null
        }
    }

    /**
     * Extracts 1-based rep indices where a real AI video review (never `rules_only` and never legacy
     * `source = MEASURED` echoes) reported [faultId].
     */
    fun aiFlaggedRepIndices(reportMode: String?, issues: List<CoachReportIssueDto>, faultId: String): Set<Int> {
        if (!hasRealAiReview(reportMode)) return emptySet()
        return issues
            .filter { it.id.equals(faultId, ignoreCase = true) && it.source != IssueSource.MEASURED }
            .flatMap { it.reps }
            .toSet()
    }

    /**
     * DPT-6 (M_DEPTH3): extracts 1-based rep indices where a real AI video review (never rules-only) reported
     * `SQ-1`. Legacy `source = MEASURED` issues that only echoed old phone depth numbers are ignored.
     */
    fun aiHighDepthRepIndices(reportMode: String?, issues: List<CoachReportIssueDto>): Set<Int> =
        aiFlaggedRepIndices(reportMode, issues, "SQ-1")

    /**
     * DPT-6 (M_DEPTH3 / M_CUE3): rep-card depth line when the phone did not measure squat depth. On side/oblique views
     * where the AI review flagged `SQ-1` on [repIndex], surfaces [DEPTH_HIGH_AI_REVIEW]; when a real AI review ran on a
     * side/oblique view without flagging `SQ-1`, surfaces [DEPTH_NO_AI_FLAG] (neutral, never praises depth); otherwise
     * stays [DEPTH_NOT_MEASURED].
     */
    fun depthLineForRep(
        depthNotMeasuredOnPhone: Boolean,
        repIndex: Int,
        aiDepthHighRepIndices: Set<Int>,
        isFrontOrRearView: Boolean,
        hasRealAiReview: Boolean = false
    ): String? {
        if (!depthNotMeasuredOnPhone) return null
        return when {
            !isFrontOrRearView && repIndex in aiDepthHighRepIndices -> DEPTH_HIGH_AI_REVIEW
            !isFrontOrRearView && hasRealAiReview -> DEPTH_NO_AI_FLAG
            else -> DEPTH_NOT_MEASURED
        }
    }

    /**
     * DPT-6 (M_DEPTH3): plain-English camera-angle note for Back Squat sets filmed from the front or behind,
     * where neither the phone nor the AI review can reliably judge depth.
     */
    fun rearViewDepthNote(
        liftType: LiftType,
        cameraViewAngle: CameraViewAngle?,
        phoneMeasuresDepth: Boolean
    ): String? = if (
        liftType == LiftType.BACK_SQUAT &&
        !phoneMeasuresDepth &&
        cameraViewAngle == CameraViewAngle.FRONT_REAR
    ) {
        REAR_VIEW_DEPTH_NOTE
    } else {
        null
    }
}

object SetAnalysisNotices {
    private val json = Json { ignoreUnknownKeys = true }

    /** OPS-5 */
    const val SIZE_UNKNOWN_WHY = "The camera could not judge your size in the picture, so speeds and distances would be wrong"

    /** PLT-22 */
    const val PLATE_EDGE_CLIPPED_WHY = "The barbell plate reached the edge of the frame during the set, so bar speed and travel would be wrong"

    fun decodeRepTimes(raw: String?): List<AiRepTime> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(AiRepTime.serializer()), raw) }.getOrDefault(emptyList())
    }

    fun liftName(raw: String?): String =
        raw?.let { runCatching { LiftType.valueOf(it).displayName }.getOrNull() } ?: "another lift"

    /** "Filmed as Back Squat, analyzed as Deadlift. ..." when the app relabelled the set; null otherwise. */
    fun relabelSentence(set: SetEntity): String? {
        val filmedAs = set.filmedAsLift ?: return null
        val analyzedAs = liftName(set.lift)
        return "Filmed as ${liftName(filmedAs)}, analyzed as $analyzedAs. The AI review saw a $analyzedAs in the video."
    }

    /** One sentence on why the set was not measured on the phone; null when it was. */
    fun analysisSentence(set: SetEntity): String? {
        val source = runCatching { SetAnalysisSource.valueOf(set.analysisSource) }.getOrDefault(SetAnalysisSource.MEASURED)
        val reason = runCatching { SetAnalysisReason.valueOf(set.analysisReason) }.getOrDefault(SetAnalysisReason.NONE)
        if (source == SetAnalysisSource.MEASURED || source == SetAnalysisSource.PLATE_TRACKED) return null
        if (reason == SetAnalysisReason.PLATE_EDGE_CLIPPED) {
            return "Count only. $PLATE_EDGE_CLIPPED_WHY, so only the rep count is kept."
        }
        val why = when (reason) {
            SetAnalysisReason.NO_REPS_FOUND -> "The phone could not find your reps in this recording"
            SetAnalysisReason.LIFTER_LOST -> "The camera lost sight of you during the set"
            SetAnalysisReason.SIZE_UNKNOWN -> SIZE_UNKNOWN_WHY
            SetAnalysisReason.AI_COUNT_DIFFERS -> "The AI review counted a different number of reps than the phone measured"
            SetAnalysisReason.DIFFERENT_LIFT -> "The AI review saw a different lift in this video"
            // PLATE_COUNT_DIFFERS and PLATE_EDGE_CLIPPED are handled above; named here for exhaustiveness.
            SetAnalysisReason.NONE, SetAnalysisReason.PLATE_COUNT_DIFFERS, SetAnalysisReason.PLATE_EDGE_CLIPPED ->
                "The phone could not measure this set"
        }
        return if (source == SetAnalysisSource.AI_ESTIMATE) {
            "AI estimate. $why, so the rep count comes from the AI review of the video and nothing was measured."
        } else {
            "Not measured. $why, and no AI review of the video has finished yet."
        }
    }

    /**
     * PLT-21: the line a set shows while its reps come from body tracking although the plate was followed: the
     * plate's rep count stood alone against body tracking and the AI review, which agreed. Null for any other set.
     */
    fun plateCountNote(analysisSource: String?, analysisReason: String?, countedReps: Int): String? =
        PlateCountAgreement.SET_NOTE.takeIf {
            countedReps > 0 &&
                analysisSource == SetAnalysisSource.MEASURED.name &&
                analysisReason == SetAnalysisReason.PLATE_COUNT_DIFFERS.name
        }

    /** REP-AI-2: shown with a measured set when the AI review counted a different number of reps. */
    fun aiCountDiffersNote(aiReps: Int, measuredReps: Int): String =
        "The AI review counted $aiReps ${if (aiReps == 1) "rep" else "reps"}; the phone measured $measuredReps. " +
            "The phone's measurements are shown."

    /** REP-AI-2: true when a measured set and the AI review disagree on the number of reps. */
    fun aiCountDiffers(countedReps: Int, aiObservedReps: Int?): Boolean =
        countedReps > 0 && aiObservedReps != null && aiObservedReps != countedReps

    /**
     * REP-AI-2 / REP-AI-3: the line about the AI review's rep count that goes with a set.
     * - The counts differ: the sentence naming both, whether the phone measured from the body or from the plate.
     * - They agree on a plate-measured set: nothing. The AI wrote its own note about the body-tracking numbers it
     *   was shown, and those were replaced by the plate's.
     * - Otherwise: the AI's own note.
     */
    fun aiRepCountNote(analysisSource: String, countedReps: Int, aiObservedReps: Int?, aiOwnNote: String?): String? = when {
        aiCountDiffers(countedReps, aiObservedReps) -> aiCountDiffersNote(aiObservedReps ?: 0, countedReps)
        analysisSource == SetAnalysisSource.PLATE_TRACKED.name && countedReps > 0 -> null
        else -> aiOwnNote
    }

    /**
     * PLT-16: true when the set was measured from a plate that the phone found by itself (not the cloud locator,
     * not a pick made by hand). Such a pick is looked for afresh when the set is measured again. A set that an
     * older build measured with the lifter's standing height instead of the plate (PLT-15) is one of these.
     */
    fun plateMeasuredFromPhonesOwnPick(analysisSource: String?, plateAnchorJson: String?): Boolean =
        analysisSource == SetAnalysisSource.PLATE_TRACKED.name &&
            com.example.formcoach.core.gemini.PlateAnchorContract.decode(plateAnchorJson)
                ?.let { com.example.formcoach.core.pose.OfflinePlateSelector.isOnDeviceAnchor(it) } == true

    /**
     * PLT-11 / PLT-16: whether "Re-measure from Barbell Plate" is offered for a set that has its video.
     * A set not yet measured from the plate always gets it. A plate-measured set gets it when the phone had found
     * the plate by itself (measuring again looks for the plate afresh, so a pick an older build chose badly can
     * be put right; this includes a set measured with the lifter's standing height), or when the AI review
     * counted differently. A plate picked by hand or by the cloud locator has nothing to re-measure.
     */
    fun offersPlateRemeasure(
        analysisSource: String?,
        hasVideo: Boolean,
        aiCountDiffers: Boolean,
        plateAnchorJson: String?,
        plateTrackingEnabled: Boolean
    ): Boolean = hasVideo && plateTrackingEnabled && (
        analysisSource != SetAnalysisSource.PLATE_TRACKED.name ||
            aiCountDiffers ||
            plateMeasuredFromPhonesOwnPick(analysisSource, plateAnchorJson)
        )

    /** PLT-19: the bar-travel warning of a set: the sentence shown, and the numbers behind it. */
    data class PlateTravelNotice(val sentence: String, val verdict: com.example.formcoach.core.pose.PlateTravelVerdict)

    /**
     * PLT-19: the warning shown on a plate-measured set whose bar travel is far from the lifter's other
     * plate-measured sets of the same lift and variation. Null when there is nothing to say: the set is not
     * measured from the plate, there are too few other sets, or the travel is within the limit.
     * The warning changes no number; it tells the lifter that the plate may have been picked wrongly (CUE-7).
     *
     * @param repTravelsCm the bar travel of each counted rep of the set
     * @param otherPlateSetsTravelCm the typical travel of each other plate-measured set of the lift and variation
     */
    fun plateTravelNotice(
        analysisSource: String?,
        lift: String?,
        variant: String?,
        repTravelsCm: List<Double>,
        otherPlateSetsTravelCm: List<Double>,
        thresholds: com.example.formcoach.core.config.ThresholdConfig
    ): PlateTravelNotice? {
        if (analysisSource != SetAnalysisSource.PLATE_TRACKED.name) return null
        val verdict = com.example.formcoach.core.pose.PlateTravelCheck.check(repTravelsCm, otherPlateSetsTravelCm, thresholds)
            ?: return null
        if (!verdict.farFromUsual) return null
        val exercise = runCatching { com.example.formcoach.core.config.LiftVariant.valueOf(variant.orEmpty()).fullName }.getOrNull()
            ?: runCatching { LiftType.valueOf(lift.orEmpty()).displayName }.getOrNull()
        val otherSets = if (exercise != null) "Your other $exercise sets" else "Your other sets of this lift"
        return PlateTravelNotice(
            sentence = String.format(
                java.util.Locale.US,
                "Bar travel reads %.0f cm here. %s read about %.0f cm. The plate may have been picked wrongly.",
                verdict.setTravelCm,
                otherSets,
                verdict.usualTravelCm
            ),
            verdict = verdict
        )
    }

    /**
     * PLT-19: the bar-travel warning of the set a review screen shows: the set's counted reps against the other
     * plate-measured sets the review was loaded with. Null when there is no set or nothing to say.
     */
    fun plateTravelNotice(
        reviewState: SetReviewDetailState,
        thresholds: com.example.formcoach.core.config.ThresholdConfig
    ): PlateTravelNotice? {
        val set = reviewState.setEntity ?: return null
        return plateTravelNotice(
            analysisSource = set.analysisSource,
            lift = set.lift,
            variant = set.variant,
            repTravelsCm = reviewState.reps.filter { it.counted }.map { it.romCm },
            otherPlateSetsTravelCm = reviewState.otherPlateSetsTravelCm,
            thresholds = thresholds
        )
    }

    /** S2S-3: the line under the Coach Summary in which the AI review compares the set with the one before it. */
    data class ComparisonLine(val label: String, val sentence: String)

    const val COMPARED_WITH_EARLIER_SETS = "Compared with earlier sets"
    const val COMPARED_WITH_THE_SET_BEFORE = "Compared with the set before this one"

    /** "Compared with your 8:06 PM set": the set is named by the time shown for it in History. */
    fun comparedWithSetLabel(recordedAtMs: Long): String =
        "Compared with your ${java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(recordedAtMs))} set"

    /**
     * S2S-3: what to show for the review's comparison, or null when it has none (a rules-only report, a review
     * of a set with no previous set, or a review whose comparison sentence is empty).
     * - A review that names the set it was compared with: that set's time.
     * - That set has since been deleted: "the set before this one".
     * - A review made before 2026-12-11 (it names no set): "earlier sets". Those were compared with up to three
     *   earlier reviews of the same lift from any day.
     */
    fun comparisonLine(report: CoachReportEntity?, comparedWithSetRecordedAtMs: Long?): ComparisonLine? {
        if (report == null || report.mode == "rules_only") return null
        val sentence = com.example.formcoach.core.gemini.PreviousSetComparison.sentenceOf(report.rawJson) ?: return null
        val label = when {
            report.comparedWithSetId == null -> COMPARED_WITH_EARLIER_SETS
            comparedWithSetRecordedAtMs != null -> comparedWithSetLabel(comparedWithSetRecordedAtMs)
            else -> COMPARED_WITH_THE_SET_BEFORE
        }
        return ComparisonLine(label, FaultDisplayNames.sanitizeUserText(sentence))
    }

    fun notMeasuredSentence(what: String): String =
        "$what is not shown for this set: nothing was measured on the phone, and it is never estimated."

    /** Position in the stored clip as m:ss. */
    fun clipTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) + 500L) / 1000L
        return "${totalSec / 60}:${(totalSec % 60).toString().padStart(2, '0')}"
    }

    fun historyRepLabel(set: SetEntity, countOnlyReps: Int): String? =
        if (countOnlyReps > 0 && set.analysisSource == SetAnalysisSource.AI_ESTIMATE.name) {
            "$countOnlyReps ${if (countOnlyReps == 1) "rep" else "reps"} (AI estimate)"
        } else {
            null
        }

    /** VAR-3 (M_VAR1): one-tap variation suggestion shown when a single AI review saw a different squat variation. */
    data class VariantSuggestionNotice(
        val currentVariant: LiftVariant,
        val suggestedVariant: LiftVariant,
        val sentence: String,
        val acceptLabel: String,
        val keepLabel: String
    )

    fun variantSuggestionNotice(set: SetEntity?): VariantSuggestionNotice? {
        if (set == null || set.variantUserSelected) return null
        val raw = set.aiSuggestedVariant?.takeIf { it.isNotBlank() } ?: return null
        val lift = runCatching { LiftType.valueOf(set.lift) }.getOrNull() ?: return null
        if (lift != LiftType.BACK_SQUAT) return null
        val current = runCatching { LiftVariant.valueOf(set.variant) }.getOrNull() ?: return null
        val suggested = runCatching { LiftVariant.valueOf(raw) }.getOrNull() ?: return null
        if (suggested.liftType != lift || suggested == current || suggested == LiftVariant.LOW_BAR) return null
        return VariantSuggestionNotice(
            currentVariant = current,
            suggestedVariant = suggested,
            sentence = "The AI review saw ${suggested.fullName}.",
            acceptLabel = "Switch to ${suggested.fullName}",
            keepLabel = "Keep ${current.fullName}"
        )
    }
}

/**
 * PLT-19: the bar-travel warning of a plate-measured set, shown under the speed tiles, with the way to put the
 * measurement right. The button is left out when the set has no video to pick the plate in.
 */
@Composable
fun PlateTravelNoticeCard(
    notice: SetAnalysisNotices.PlateTravelNotice,
    canPickManually: Boolean,
    pickEnabled: Boolean,
    onPickManually: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.warningContainer,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth().testTag("card_plate_travel_notice")
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = notice.sentence,
                color = colors.ink,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.testTag("review_plate_travel_notice")
            )
            if (canPickManually) {
                OutlinedButton(
                    onClick = onPickManually,
                    enabled = pickEnabled,
                    modifier = Modifier.testTag("btn_plate_travel_pick_manually")
                ) {
                    Text("Pick Barbell Plate Manually", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** FB-4, FB-7: says how the set was analyzed when it was not simply measured on the phone, with Undo for a relabel. */
@Composable
fun SetAnalysisNoticeCard(
    set: SetEntity,
    onUndoRelabel: () -> Unit,
    modifier: Modifier = Modifier,
    /** False when the count card above already carries the sentence, so it is not said twice. */
    showAnalysisSentence: Boolean = true
) {
    val relabel = SetAnalysisNotices.relabelSentence(set)
    val analysis = if (showAnalysisSentence) SetAnalysisNotices.analysisSentence(set) else null
    if (relabel == null && analysis == null) return
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.cardSubtle,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("card_set_analysis_notice")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (relabel != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = relabel,
                        color = colors.ink,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f).testTag("text_lift_relabel")
                    )
                    OutlinedButton(onClick = onUndoRelabel, modifier = Modifier.testTag("btn_undo_lift_relabel")) {
                        Text("Undo", maxLines = 1, softWrap = false)
                    }
                }
            }
            if (analysis != null) {
                Text(text = analysis, color = colors.mutedInk, fontSize = 13.sp, modifier = Modifier.testTag("text_set_analysis"))
            }
        }
    }
}

/** FB-5: one rep the AI review counted, with where it is in the clip. Tapping it plays that rep. */
@Composable
fun AiEstimatedRepRow(
    number: Int,
    startInClipMs: Long,
    endInClipMs: Long,
    onWatch: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onWatch).testTag("ai_rep_row_$number")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Rep $number", color = colors.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    text = "${SetAnalysisNotices.clipTime(startInClipMs)} – ${SetAnalysisNotices.clipTime(endInClipMs)} · AI estimate",
                    color = colors.mutedInk,
                    fontSize = 12.sp
                )
            }
            Text("▶ Watch", color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** FB-5: says why a measurement view is empty instead of leaving it blank. */
@Composable
fun NotMeasuredNote(what: String, modifier: Modifier = Modifier) {
    val colors = LocalFormCoachColors.current
    Text(
        text = SetAnalysisNotices.notMeasuredSentence(what),
        color = colors.mutedInk,
        fontSize = 13.sp,
        modifier = modifier.fillMaxWidth().padding(12.dp).testTag("text_not_measured_${what.lowercase().replace(' ', '_')}")
    )
}

/** PLT-1..PLT-4, PLT-14..PLT-17: one-tap bar speed & path measurement directly on-device (plus optional manual plate pick). */
@Composable
fun MeasureBarSpeedCard(
    isMeasuring: Boolean,
    notice: String?,
    onMeasure: () -> Unit,
    onPickManually: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("card_measure_plate_speed")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = "Measure bar speed & path",
                        color = colors.ink,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = "Tracks the barbell plate directly on your phone — works offline with any plate size.",
                        color = colors.mutedInk,
                        fontSize = 12.sp
                    )
                }
                Button(
                    onClick = onMeasure,
                    enabled = !isMeasuring,
                    modifier = Modifier.testTag("btn_measure_plate_speed")
                ) {
                    Text(
                        text = if (isMeasuring) "Measuring…" else "Measure",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            if (onPickManually != null) {
                OutlinedButton(
                    onClick = onPickManually,
                    enabled = !isMeasuring,
                    modifier = Modifier.fillMaxWidth().testTag("btn_pick_plate_manually")
                ) {
                    Text("Pick Plate Manually (Offline)", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }
            if (!notice.isNullOrBlank()) {
                Text(
                    text = notice,
                    color = colors.warning,
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("text_measure_plate_notice")
                )
            }
        }
    }
}

/**
 * VAR-3 (M_VAR1): one-tap variation suggestion shown on the Review screen when a single unconfirmed AI review
 * saw a different squat variation. Switching updates and pins the variation; keeping pins the current variation
 * so future re-analyses never re-suggest or override it.
 */
@Composable
fun VariantSuggestionCard(
    notice: SetAnalysisNotices.VariantSuggestionNotice,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.warningContainer,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth().testTag("review_variant_suggestion_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = notice.sentence,
                color = colors.ink,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.testTag("text_variant_suggestion_sentence")
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onAccept,
                    modifier = Modifier.weight(1f).testTag("btn_accept_variant_suggestion")
                ) {
                    Text(notice.acceptLabel, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("btn_dismiss_variant_suggestion")
                ) {
                    Text(notice.keepLabel, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

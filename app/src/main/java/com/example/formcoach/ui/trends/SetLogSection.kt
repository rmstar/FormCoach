package com.example.formcoach.ui.trends

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.trends.LoadBucket
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.VbtPlainLanguage
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.ui.ChangeVariationSheet
import com.example.formcoach.ui.CountOnlyLabels
import com.example.formcoach.ui.SetAnalysisNotices
import com.example.formcoach.ui.formatWorkoutTimestamp
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale

/**
 * Editorial Minimal Set Log (`M_UX3`, ADR 21/22):
 * - Clean hairline rows (`Date · Weight × reps`, plain-language effort/count-only status).
 * - Zero `Plate tracked` / `Body tracked` technical badges.
 * - Inline `Confirm variation` callouts with `Keep …` / `Switch to …` (or `Choose variation` when
 *   stored variant is unparseable) so disputed sets excluded from Trends can be confirmed in place.
 * - Preserves existing test tags (`history_set_item_*`, `history_timestamp_*`, `history_reps_*`,
 *   `history_speeds_*`, `btn_history_watch_video_*`, `btn_history_delete_*`, delete dialog tags).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetLogSection(
    sets: List<SetEntity>,
    repCountsBySetId: Map<Long, Int>,
    setSummariesBySetId: Map<Long, SetVbtAndTechniqueSummary>,
    aiRetryNeededSetIds: Set<Long>,
    displayUnits: LoadUnits,
    thresholds: ThresholdConfig,
    onSelectSet: (Long) -> Unit,
    onWatchSetVideo: (Long) -> Unit,
    onOpenTrendsForVariant: (LiftVariant) -> Unit,
    onResolveVariant: (setId: Long, chosenVariant: LiftVariant, rerunChecks: Boolean) -> Unit,
    onDeleteSet: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    var liftFilter by rememberSaveable { mutableStateOf("ALL") }
    var pendingDeleteSet by remember { mutableStateOf<SetEntity?>(null) }
    var choosingVariantForSet by remember { mutableStateOf<SetEntity?>(null) }

    val availableLifts = remember(sets) {
        sets.mapNotNull { runCatching { LiftType.valueOf(it.lift) }.getOrNull() }.distinct()
    }
    val filteredSets = remember(sets, liftFilter) {
        if (liftFilter == "ALL") sets
        else sets.filter { it.lift.equals(liftFilter, ignoreCase = true) }
    }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (availableLifts.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = liftFilter == "ALL",
                    onClick = { liftFilter = "ALL" },
                    label = { Text("All lifts", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accent,
                        containerColor = colors.card,
                        labelColor = colors.mutedInk
                    ),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("chip_history_lift_all")
                )
                for (lt in availableLifts) {
                    FilterChip(
                        selected = liftFilter == lt.name,
                        onClick = { liftFilter = lt.name },
                        label = { Text(lt.displayName, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                            containerColor = colors.card,
                            labelColor = colors.mutedInk
                        ),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("chip_history_lift_${lt.name.lowercase(Locale.US)}")
                    )
                }
            }
        }

        if (filteredSets.isEmpty()) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "No recorded sets yet. Tap Record below to film your first set.",
                    color = colors.mutedInk,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().weight(1f)
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(filteredSets, key = { _, s -> s.id }) { idx, set ->
                        val liftType = runCatching { LiftType.valueOf(set.lift) }.getOrNull()
                        val parsedVariant = runCatching { LiftVariant.valueOf(set.variant) }.getOrNull()
                        val title = parsedVariant?.fullName ?: liftType?.displayName ?: set.lift
                        val timestampLabel = formatWorkoutTimestamp(set.createdAt)
                        val repCount = repCountsBySetId[set.id] ?: 0
                        val countOnlyReps = if (repCount == 0) set.countOnlyReps else 0
                        val isAiEstimate = set.analysisSource == SetAnalysisSource.AI_ESTIMATE.name
                        val repText = when {
                            countOnlyReps > 0 && isAiEstimate -> "$countOnlyReps ${if (countOnlyReps == 1) "rep" else "reps"} · Estimated rep count"
                            countOnlyReps > 0 -> CountOnlyLabels.repLabel(countOnlyReps)
                            else -> "$repCount ${if (repCount == 1) "rep" else "reps"}"
                        }
                        val loadText = set.load?.takeIf { it > 0.0 }?.let { raw ->
                            val srcUnits = if (set.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
                            val disp = LoadBucket.displayLoad(
                                listOf(raw to srcUnits),
                                displayUnits,
                                LoadBucket.key(raw, srcUnits, thresholds.vbtLoadBucketStepKg),
                                thresholds.vbtLoadBucketStepKg
                            )
                            LoadBucket.formatLoad(disp, displayUnits)
                        }
                        val headlineMetrics = when {
                            loadText != null && (repCount > 0 || countOnlyReps > 0) && countOnlyReps == 0 -> "$loadText × $repCount"
                            loadText != null -> "$loadText · $repText"
                            else -> repText
                        }
                        val summary = setSummariesBySetId[set.id]
                        val isMeasured = summary != null && summary.isMeasuredSpeed && summary.countedRepCount > 0
                        val effortText = set.userRpe?.let { formatRirCell(it) }?.takeIf { it != "–" }
                        val aiRetryNeeded = set.id in aiRetryNeededSetIds && set.status != "analyzed"
                        val statusTag: Pair<String, Color>? = when {
                            set.status == "queued" -> "Waiting for Wi-Fi" to colors.warning
                            aiRetryNeeded -> "AI Retry Needed" to colors.warning
                            countOnlyReps > 0 -> CountOnlyLabels.statusLabel(hasAiReview = set.status == "analyzed") to colors.mutedInk
                            repCount == 0 -> "No reps detected" to colors.warning
                            else -> null
                        }
                        val isPendingVariant = !set.aiSuggestedVariant.isNullOrBlank() || parsedVariant == null

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { onSelectSet(set.id) }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .testTag("history_set_item_${set.id}"),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = title,
                                    color = colors.ink,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                if (timestampLabel.isNotBlank()) {
                                    Text(
                                        text = timestampLabel,
                                        color = colors.mutedInk,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        modifier = Modifier.testTag("history_timestamp_${set.id}")
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = buildString {
                                        append(headlineMetrics)
                                        if (effortText != null) append(" · $effortText")
                                    },
                                    color = colors.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f).testTag("history_reps_${set.id}")
                                )
                                statusTag?.let { (label, tint) ->
                                    Text(
                                        text = label,
                                        color = tint,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }

                            if (countOnlyReps > 0) {
                                Text(
                                    text = "Speed unavailable",
                                    color = colors.mutedInk,
                                    fontSize = 11.sp
                                )
                            } else if (isMeasured) {
                                val speedLine = if (summary.countedRepCount >= 2) {
                                    String.format(
                                        Locale.US,
                                        "Avg %.2f m/s · Best %.2f · Last %.2f",
                                        summary.meanSetVelocityMpS,
                                        summary.bestRepVelocityMpS,
                                        summary.lastRepVelocityMpS
                                    )
                                } else {
                                    String.format(Locale.US, "Bar speed %.2f m/s", summary.meanSetVelocityMpS)
                                }
                                Text(
                                    text = speedLine,
                                    color = colors.mutedInk,
                                    fontSize = 12.sp,
                                    modifier = Modifier.testTag("history_speeds_${set.id}")
                                )
                                if (summary.countedRepCount >= 2 && summary.velocityLossPctOrNull != null) {
                                    Text(
                                        text = VbtPlainLanguage.slowdownVsFastestSentence(summary),
                                        color = colors.mutedInk,
                                        fontSize = 11.sp,
                                        modifier = Modifier.testTag("history_slowdown_${set.id}")
                                    )
                                }
                            }

                            if (set.notes.isNotBlank()) {
                                Text(
                                    text = set.notes,
                                    color = colors.mutedInk,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (isPendingVariant) {
                                PendingVariationCallout(
                                    set = set,
                                    parsedVariant = parsedVariant,
                                    liftType = liftType,
                                    onKeep = { v -> onResolveVariant(set.id, v, false) },
                                    onSwitch = { v -> onResolveVariant(set.id, v, true) },
                                    onChoose = { choosingVariantForSet = set }
                                )
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                TextButton(
                                    onClick = { onWatchSetVideo(set.id) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_history_watch_video_${set.id}")
                                ) {
                                    Text("Watch video", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                                if (parsedVariant != null && !isPendingVariant) {
                                    TextButton(
                                        onClick = { onOpenTrendsForVariant(parsedVariant) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("btn_set_log_trends_${set.id}")
                                            .semantics { contentDescription = "Open Trends for ${parsedVariant.fullName}" }
                                    ) {
                                        Text("Trends", color = colors.mutedInk, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                                TextButton(
                                    onClick = { pendingDeleteSet = set },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_history_delete_${set.id}")
                                ) {
                                    Text("Delete", color = colors.danger, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        if (idx < filteredSets.lastIndex) {
                            HorizontalDivider(color = colors.hairline)
                        }
                    }
                }
            }
        }
    }

    pendingDeleteSet?.let { target ->
        val targetLiftLabel = runCatching { LiftVariant.valueOf(target.variant).fullName }
            .getOrElse { runCatching { LiftType.valueOf(target.lift).displayName }.getOrDefault(target.lift) }
        val targetTime = formatWorkoutTimestamp(target.createdAt)
        val detailsLine = if (targetTime.isNotBlank()) "$targetLiftLabel ($targetTime)" else targetLiftLabel
        AlertDialog(
            onDismissRequest = { pendingDeleteSet = null },
            modifier = Modifier.testTag("dialog_confirm_delete_set"),
            title = { Text("Delete this set?") },
            text = {
                Text("This permanently removes $detailsLine along with its video and analysis from this device.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteSet = null
                        onDeleteSet(target.id)
                    },
                    modifier = Modifier.testTag("btn_confirm_delete_set")
                ) {
                    Text("Delete", color = colors.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteSet = null },
                    modifier = Modifier.testTag("btn_cancel_delete_set")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    choosingVariantForSet?.let { target ->
        val lt = runCatching { LiftType.valueOf(target.lift) }.getOrDefault(LiftType.DEADLIFT)
        ChangeVariationSheet(
            liftType = lt,
            currentVariant = runCatching { LiftVariant.valueOf(target.variant) }.getOrNull(),
            onPick = { picked ->
                choosingVariantForSet = null
                onResolveVariant(target.id, picked, true)
            },
            onDismiss = { choosingVariantForSet = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingVariationCallout(
    set: SetEntity,
    parsedVariant: LiftVariant?,
    liftType: LiftType?,
    onKeep: (LiftVariant) -> Unit,
    onSwitch: (LiftVariant) -> Unit,
    onChoose: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    val notice = SetAnalysisNotices.variantSuggestionNotice(set)
    val suggested = notice?.suggestedVariant
        ?: set.aiSuggestedVariant?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { LiftVariant.valueOf(raw) }.getOrNull()
                ?.takeIf { liftType == null || it.liftType == liftType }
        }
    val current = notice?.currentVariant ?: parsedVariant

    Surface(
        color = colors.warningContainer,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag("set_log_pending_card_${set.id}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Confirm variation",
                color = colors.warning,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = when {
                    notice != null -> "${notice.sentence} Excluded from Trends until confirmed."
                    suggested != null -> "Saved as ${current?.fullName ?: "unknown"}, review saw ${suggested.fullName}. Excluded from Trends until confirmed."
                    else -> "Stored variation isn't recognized. Pick a variation to include this set in Trends."
                },
                color = colors.ink,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (suggested != null) {
                    Button(
                        onClick = { onSwitch(suggested) },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("btn_set_log_switch_variant_${set.id}")
                    ) {
                        Text("Switch to ${suggested.fullName}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (current != null) {
                    OutlinedButton(
                        onClick = { onKeep(current) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("btn_set_log_keep_variant_${set.id}")
                    ) {
                        Text("Keep ${current.fullName}", color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (current == null || suggested == null) {
                    OutlinedButton(
                        onClick = onChoose,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("btn_set_log_choose_variant_${set.id}")
                    ) {
                        Text("Choose variation", color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

package com.example.formcoach.dev

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.eval.GroundTruthRepLabel
import com.example.formcoach.core.eval.IssueEvaluationRating
import com.example.formcoach.core.eval.IssueJudgeVerdict
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.gemini.GeminiInspectorSnapshot
import com.example.formcoach.ui.theme.LocalFormCoachColors
import kotlin.math.roundToInt
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * PRD Section 15.1 (DEV-5):
 * Developer Request Inspector screen displaying the most recent redacted Gemini request & response
 * (model, explicit fps, mediaResolution, thinkingLevel, keyframes, dynamic prompt text, raw response,
 * schema failure diagnostics) plus a Section 19 variant selector and editable prompt addendum to re-send.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RequestInspectorScreen(
    snapshot: GeminiInspectorSnapshot?,
    activeSetId: Long?,
    onResendVariant: (Section19VariantConfig, String?) -> Unit,
    onBack: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    var selectedVariantIdx by rememberSaveable { mutableIntStateOf(0) }
    var promptAddendum by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("screen_request_inspector"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Gemini Request Inspector (DEV-5)",
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = colors.ink,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            OutlinedButton(onClick = onBack, modifier = Modifier.testTag("btn_inspector_back")) {
                Text("Back")
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = colors.card),
            border = BorderStroke(1.dp, colors.hairline)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Section 19 Variant Re-Send (Target Set: ${activeSetId ?: snapshot?.setId ?: "None"})",
                    color = colors.accent,
                    fontWeight = FontWeight.Bold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CorpusBundleExporter.SECTION_19_VARIANTS.forEachIndexed { idx, v ->
                        FilterChip(
                            selected = selectedVariantIdx == idx,
                            onClick = { selectedVariantIdx = idx },
                            label = { Text(v.variantTag, fontSize = 12.sp) },
                            modifier = Modifier.testTag("chip_variant_${v.variantTag}")
                        )
                    }
                }
                OutlinedTextField(
                    value = promptAddendum,
                    onValueChange = { promptAddendum = it },
                    label = { Text("Optional Prompt Addendum (DEV-5 iteration)") },
                    modifier = Modifier.fillMaxWidth().testTag("input_inspector_addendum")
                )
                Button(
                    onClick = {
                        val variant = CorpusBundleExporter.SECTION_19_VARIANTS[selectedVariantIdx]
                        onResendVariant(variant, promptAddendum.takeIf { it.isNotBlank() })
                    },
                    enabled = (activeSetId ?: snapshot?.setId) != null,
                    modifier = Modifier.fillMaxWidth().testTag("btn_inspector_resend")
                ) {
                    Text("Re-Send Selected Variant")
                }
            }
        }

        if (snapshot == null) {
            Text(
                text = "No Gemini request recorded in this session yet.",
                color = colors.mutedInk
            )
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(1.dp, colors.hairline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Set #${snapshot.setId} • Model: ${snapshot.modelId} • FPS: ${snapshot.samplingFps} • Res: ${snapshot.videoMediaResolution} • Thinking: ${snapshot.thinkingLevel} • Agentic: ${snapshot.agenticVideoMode}",
                        color = colors.success,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("inspector_metadata_line")
                    )
                    Text(
                        text = "TTFS: ${snapshot.timeToSummaryMs} ms • Total: ${snapshot.totalLatencyMs} ms • Tokens(in/out/thought/cached): ${snapshot.usageMetadata.promptTokenCount}/${snapshot.usageMetadata.candidatesTokenCount}/${snapshot.usageMetadata.thoughtsTokenCount}/${snapshot.usageMetadata.cachedContentTokenCount}",
                        color = colors.mutedInk,
                        fontSize = 12.sp
                    )
                    Text(
                        text = "Keyframes (${snapshot.keyframeSummaries.size}): ${snapshot.keyframeSummaries.joinToString(", ")}",
                        color = colors.info,
                        fontSize = 12.sp
                    )
                    HorizontalDivider(color = colors.hairline)
                    Text("Dynamic User Context Text:", color = colors.warning, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(
                        text = snapshot.dynamicPromptText,
                        color = colors.ink,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    HorizontalDivider(color = colors.hairline)
                    Text("Redacted Request JSON Preview:", color = colors.warning, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(
                        text = snapshot.redactedRequestPreviewJson.take(2400),
                        color = colors.ink,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.testTag("inspector_redacted_request")
                    )
                    HorizontalDivider(color = colors.hairline)
                    Text("Raw Model Response:", color = colors.accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(
                        text = snapshot.rawResponseText.take(2400),
                        color = colors.ink,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.testTag("inspector_raw_response")
                    )
                    if (!snapshot.schemaFailedRawOutput.isNullOrBlank()) {
                        Text("Schema Failure Output (GEM-4):", color = colors.danger, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text(
                            text = snapshot.schemaFailedRawOutput,
                            color = colors.danger,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

/**
 * PRD Section 15.1 (DEV-8) & Section 19:
 * Blind Ground-Truth Labeling & Post-Reveal Evaluation Screen.
 * Hides the model report until per-rep ground-truth labels are saved to eliminate anchoring bias,
 * then unlocks per-issue RIGHT / PARTIALLY_RIGHT / WRONG rating, 1–5 actionability, and DEV-7 bundle export.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroundTruthLabelScreen(
    setEntity: SetEntity?,
    reps: List<RepEntity>,
    report: CoachReportEntity?,
    existingLabels: List<GroundTruthRepLabelEntity>,
    exportedBundlePath: String?,
    onSaveRepLabel: (GroundTruthRepLabel) -> Unit,
    onSaveEvalRating: (String, List<IssueEvaluationRating>, Int) -> Unit,
    onExportCorpusBundle: () -> Unit,
    onBack: () -> Unit
) {
    val json = remember { Json { ignoreUnknownKeys = true } }
    var selectedRepNum by rememberSaveable(reps.size) {
        mutableIntStateOf(reps.firstOrNull()?.repIndex ?: 1)
    }
    var selectedFaults by remember(selectedRepNum, existingLabels) {
        val existing = existingLabels.firstOrNull { it.repNumber == selectedRepNum }
        val parsed = existing?.faultIdsJson?.let {
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull()
        }.orEmpty().toSet()
        mutableStateOf(parsed)
    }
    var severitySlider by remember(selectedRepNum, existingLabels) {
        val existing = existingLabels.firstOrNull { it.repNumber == selectedRepNum }
        mutableFloatStateOf((existing?.maxSeverity ?: 0).toFloat())
    }
    var clipSecText by remember(selectedRepNum, existingLabels) {
        val existing = existingLabels.firstOrNull { it.repNumber == selectedRepNum }
        mutableStateOf(existing?.primaryFaultClipSec?.toString() ?: "")
    }
    var isDeliberate by remember(selectedRepNum, existingLabels) {
        val existing = existingLabels.firstOrNull { it.repNumber == selectedRepNum }
        mutableStateOf(existing?.isDeliberateExaggeratedFault ?: false)
    }
    var noteText by remember(selectedRepNum, existingLabels) {
        val existing = existingLabels.firstOrNull { it.repNumber == selectedRepNum }
        mutableStateOf(existing?.freeTextNote ?: "")
    }

    var blindLockReleased by rememberSaveable(existingLabels.size) {
        mutableStateOf(existingLabels.isNotEmpty())
    }

    val liftPrefix = when (setEntity?.lift) {
        "DEADLIFT" -> "DL-"
        "BACK_SQUAT" -> "SQ-"
        "BENCH_PRESS" -> "BP-"
        "OVERHEAD_PRESS" -> "OP-"
        else -> "DL-"
    }
    val candidateFaultIds = remember(liftPrefix) {
        (FaultEvidenceCalculator.MEASURED_CATALOG_IDS + RulesEngine.VISUAL_ONLY_FAULT_IDS)
            .filter { it.startsWith(liftPrefix) }
            .sorted()
    }

    val modelIssues: List<CoachReportIssueDto> = remember(report?.issuesJson) {
        val raw = report?.issuesJson
        if (raw.isNullOrBlank()) emptyList() else {
            runCatching {
                json.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), raw)
            }.getOrDefault(emptyList())
        }
    }

    val colors = LocalFormCoachColors.current
    val verdicts = remember(report?.id) { mutableStateMapOf<Int, IssueJudgeVerdict>() }
    var actionabilitySlider by rememberSaveable { mutableFloatStateOf(4f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("screen_ground_truth_label"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Blind Ground-Truth Labeler (DEV-8)",
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = colors.ink,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            OutlinedButton(onClick = onBack, modifier = Modifier.testTag("btn_gt_back")) {
                Text("Back")
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = colors.card),
            border = BorderStroke(1.dp, colors.hairline)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Step 1: Blind Per-Rep Labeling (Model Report Hidden Until Saved)",
                    color = colors.warning,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val repNums = if (reps.isNotEmpty()) reps.map { it.repIndex } else listOf(1, 2, 3)
                    for (rNum in repNums) {
                        val isSaved = existingLabels.any { it.repNumber == rNum }
                        FilterChip(
                            selected = selectedRepNum == rNum,
                            onClick = { selectedRepNum = rNum },
                            label = { Text("Rep #$rNum ${if (isSaved) "✓" else ""}") },
                            modifier = Modifier.testTag("chip_gt_rep_$rNum")
                        )
                    }
                }

                Text("Faults Present on Rep #$selectedRepNum (empty = clean rep):", color = colors.ink, fontSize = 13.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (fId in candidateFaultIds) {
                        val active = fId in selectedFaults
                        FilterChip(
                            selected = active,
                            onClick = {
                                selectedFaults = if (active) selectedFaults - fId else selectedFaults + fId
                            },
                            label = { Text(fId, fontSize = 12.sp) },
                            modifier = Modifier.testTag("chip_gt_fault_$fId")
                        )
                    }
                }

                Text(
                    text = "Max Severity (0=Clean .. 3=Severe): ${severitySlider.roundToInt()}",
                    color = colors.ink,
                    fontSize = 13.sp
                )
                Slider(
                    value = severitySlider,
                    onValueChange = { severitySlider = it },
                    valueRange = 0f..3f,
                    steps = 2,
                    modifier = Modifier.testTag("slider_gt_severity")
                )

                OutlinedTextField(
                    value = clipSecText,
                    onValueChange = { clipSecText = it },
                    label = { Text("Optional Fault Instant in Clip Seconds (t_clip)") },
                    modifier = Modifier.fillMaxWidth().testTag("input_gt_clip_sec")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Deliberate Exaggerated Fault Set (Section 19d)", color = colors.ink, fontSize = 13.sp)
                    Switch(
                        checked = isDeliberate,
                        onCheckedChange = { isDeliberate = it },
                        modifier = Modifier.testTag("switch_gt_deliberate")
                    )
                }

                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("Owner Ground-Truth Note") },
                    modifier = Modifier.fillMaxWidth().testTag("input_gt_note")
                )

                Button(
                    onClick = {
                        onSaveRepLabel(
                            GroundTruthRepLabel(
                                repNumber = selectedRepNum,
                                faultIds = selectedFaults.toList().sorted(),
                                maxSeverity = if (selectedFaults.isEmpty()) 0 else severitySlider.roundToInt().coerceAtLeast(1),
                                primaryFaultClipSec = clipSecText.toDoubleOrNull(),
                                isDeliberateExaggeratedFault = isDeliberate,
                                freeTextNote = noteText
                            )
                        )
                        blindLockReleased = true
                    },
                    modifier = Modifier.fillMaxWidth().testTag("btn_save_gt_rep")
                ) {
                    Text("Save Rep #$selectedRepNum Ground Truth & Unlock Model Rating")
                }
            }
        }

        if (!blindLockReleased) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(1.dp, colors.hairline)
            ) {
                Text(
                    text = "Model debrief is hidden until at least one rep's blind ground-truth label is saved (DEV-8 anti-anchoring).",
                    color = colors.mutedInk,
                    modifier = Modifier.padding(14.dp).testTag("txt_blind_locked")
                )
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(1.dp, colors.hairline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Step 2: Post-Reveal Model Issue Verdict & Actionability (Section 19 c, g)",
                        color = colors.success,
                        fontWeight = FontWeight.Bold
                    )
                    if (modelIssues.isEmpty()) {
                        Text("Model reported 0 issues on this set.", color = colors.ink)
                    } else {
                        modelIssues.forEachIndexed { idx, issue ->
                            val chosen = verdicts[idx] ?: IssueJudgeVerdict.RIGHT
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Issue #${idx + 1}: ${issue.id} — ${issue.title} (Reps ${issue.reps})",
                                    color = colors.ink,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (v in IssueJudgeVerdict.entries) {
                                        FilterChip(
                                            selected = chosen == v,
                                            onClick = { verdicts[idx] = v },
                                            label = { Text(v.name, fontSize = 11.sp) },
                                            modifier = Modifier.testTag("chip_verdict_${idx}_${v.name.lowercase()}")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = "Actionability Rating (1–5): ${actionabilitySlider.roundToInt()}",
                        color = colors.ink,
                        fontSize = 13.sp
                    )
                    Slider(
                        value = actionabilitySlider,
                        onValueChange = { actionabilitySlider = it },
                        valueRange = 1f..5f,
                        steps = 3,
                        modifier = Modifier.testTag("slider_eval_actionability")
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val ratings = modelIssues.mapIndexed { idx, issue ->
                                    IssueEvaluationRating(
                                        issueIndex = idx,
                                        reportedFaultId = issue.id,
                                        verdict = verdicts[idx] ?: IssueJudgeVerdict.RIGHT
                                    )
                                }
                                onSaveEvalRating(
                                    report?.mode ?: "static_8fps_low",
                                    ratings,
                                    actionabilitySlider.roundToInt()
                                )
                            },
                            modifier = Modifier.weight(1f).testTag("btn_save_eval_rating")
                        ) {
                            Text("Save Verdict")
                        }
                        Button(
                            onClick = onExportCorpusBundle,
                            modifier = Modifier.weight(1f).testTag("btn_export_corpus_bundle")
                        ) {
                            Text("Export DEV-7 Bundle")
                        }
                    }

                    if (!exportedBundlePath.isNullOrBlank()) {
                        Text(
                            text = "Exported Corpus Bundle: $exportedBundlePath",
                            color = colors.info,
                            fontSize = 12.sp,
                            modifier = Modifier.testTag("txt_exported_corpus_bundle")
                        )
                    }
                }
            }
        }
    }
}

package com.example.formcoach.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.backup.BackupExportEstimate
import com.example.formcoach.core.backup.RestoreSkipKind
import com.example.formcoach.core.backup.RestoreSkippedItem
import com.example.formcoach.core.backup.WorkoutRestorePreview
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class WorkoutDataBusyKind {
    ESTIMATING,
    EXPORTING_CSV,
    EXPORTING_BACKUP,
    INSPECTING_BACKUP,
    RESTORING_BACKUP
}

data class WorkoutDataUiState(
    val busyKind: WorkoutDataBusyKind? = null,
    val busyMessage: String = "",
    val exportEstimate: BackupExportEstimate? = null,
    val showExportCsvDialog: Boolean = false,
    val showCreateBackupDialog: Boolean = false,
    val pendingRestorePreview: WorkoutRestorePreview? = null,
    val statusMessage: String? = null,
    val statusIsError: Boolean = false,
    val lastSkippedItems: List<RestoreSkippedItem> = emptyList()
) {
    val isBusy: Boolean get() = busyKind != null
}

private val BACKUP_FILE_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
private val PREVIEW_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

internal fun formatWorkoutDataBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "$safe B"
        safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
        safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
    }
}

private fun formatPreviewDateRange(oldestMs: Long?, newestMs: Long?, zoneId: ZoneId): String {
    if (oldestMs == null || newestMs == null) return "No sets"
    val first = Instant.ofEpochMilli(oldestMs).atZone(zoneId).format(PREVIEW_DATE_FMT)
    val last = Instant.ofEpochMilli(newestMs).atZone(zoneId).format(PREVIEW_DATE_FMT)
    return if (first == last) first else "$first – $last"
}

/**
 * PRD Section 12 (`DATA-1`–`DATA-3`, ADR 20):
 * Settings → Workout data card and confirmation dialogs for CSV export, portable backup creation,
 * and validated, non-destructive merge restore. Styled with semantic FormCoach theme tokens (`M_UX1`).
 */
@Composable
fun WorkoutDataSection(
    state: WorkoutDataUiState,
    onRequestExportCsv: () -> Unit,
    onRequestCreateBackup: () -> Unit,
    onExportCsvUri: (Uri) -> Unit,
    onExportBackupUri: (Uri, Boolean) -> Unit,
    onInspectRestoreUri: (Uri) -> Unit,
    onConfirmRestore: () -> Unit,
    onCancelOrDismiss: () -> Unit,
    onDismissStatus: () -> Unit,
    onLaunchCreateCsvPicker: ((suggestedFileName: String, onPicked: (Uri?) -> Unit) -> Unit)? = null,
    onLaunchCreateBackupPicker: ((suggestedFileName: String, onPicked: (Uri?) -> Unit) -> Unit)? = null,
    onLaunchOpenBackupPicker: ((onPicked: (Uri?) -> Unit) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var includeMedia by rememberSaveable { mutableStateOf(false) }
    var showSkippedDetails by rememberSaveable { mutableStateOf(false) }
    var pendingBackupIncludeMedia by rememberSaveable { mutableStateOf(false) }

    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) onExportCsvUri(uri) else onCancelOrDismiss()
    }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) onExportBackupUri(uri, pendingBackupIncludeMedia) else onCancelOrDismiss()
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onInspectRestoreUri(uri)
    }

    val colors = LocalFormCoachColors.current
    val todayStamp = LocalDate.now().format(BACKUP_FILE_DATE_FMT)

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("card_workout_data")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Workout data",
                style = MaterialTheme.typography.titleMedium,
                color = colors.ink,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Your workout history, metrics and coaching reports stay on this device even when old videos are removed. Export a CSV for spreadsheets or save a backup archive to restore on another device.",
                color = colors.mutedInk,
                fontSize = 12.sp
            )

            OutlinedButton(
                onClick = onRequestExportCsv,
                enabled = !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("btn_export_csv")
                    .semantics { contentDescription = "Export all workout history to CSV" }
            ) {
                Text("Export CSV", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = {
                    includeMedia = false
                    onRequestCreateBackup()
                },
                enabled = !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("btn_create_backup")
                    .semantics { contentDescription = "Create a FormCoach backup archive" }
            ) {
                Text("Create backup", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = {
                    showSkippedDetails = false
                    if (onLaunchOpenBackupPicker != null) {
                        onLaunchOpenBackupPicker { uri -> if (uri != null) onInspectRestoreUri(uri) }
                    } else {
                        restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    }
                },
                enabled = !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("btn_restore_backup")
                    .semantics { contentDescription = "Restore workout history from a FormCoach backup archive" }
            ) {
                Text("Restore backup", fontWeight = FontWeight.SemiBold)
            }

            Text(
                text = "CSV is for spreadsheet analysis only. Restore uses the archive created by Create backup.",
                color = colors.mutedInk,
                fontSize = 11.sp
            )

            if (state.isBusy) {
                HorizontalDivider(color = colors.hairline)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("box_workout_data_busy")) {
                    Text(
                        text = state.busyMessage.ifBlank { "Working…" },
                        color = colors.ink,
                        fontSize = 13.sp
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    TextButton(
                        onClick = onCancelOrDismiss,
                        modifier = Modifier
                            .align(Alignment.End)
                            .heightIn(min = 48.dp)
                            .testTag("btn_cancel_workout_data")
                    ) {
                        Text("Cancel")
                    }
                }
            }

            state.statusMessage?.let { msg ->
                HorizontalDivider(color = colors.hairline)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = msg,
                        color = if (state.statusIsError) colors.danger else colors.success,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("txt_workout_data_status")
                    )
                    if (state.lastSkippedItems.isNotEmpty()) {
                        TextButton(
                            onClick = { showSkippedDetails = !showSkippedDetails },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("btn_toggle_skipped_items")
                        ) {
                            Text(
                                if (showSkippedDetails) "Hide skipped items"
                                else "Show skipped items (${state.lastSkippedItems.size})"
                            )
                        }
                        if (showSkippedDetails) {
                            SkippedItemsList(state.lastSkippedItems)
                        }
                    }
                    TextButton(
                        onClick = onDismissStatus,
                        modifier = Modifier
                            .align(Alignment.End)
                            .heightIn(min = 48.dp)
                            .testTag("btn_dismiss_workout_data_status")
                    ) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }

    if (state.showExportCsvDialog) {
        val setCount = state.exportEstimate?.counts?.sets ?: 0
        AlertDialog(
            onDismissRequest = onCancelOrDismiss,
            modifier = Modifier.testTag("dialog_export_csv"),
            title = { Text("Export CSV") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Exports all $setCount recorded ${if (setCount == 1) "set" else "sets"} (not just the active filter), one row per set, including timestamps, lift and variation, confirmation status, weight, reps, effort, available speed and loss metrics, measurement status and notes."
                    )
                    Text(
                        "Privacy notice: Exported CSV files contain private workout data. Your API key and settings are not included.",
                        fontSize = 12.sp,
                        color = colors.mutedInk
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val fileName = "formcoach-workouts-$todayStamp.csv"
                        if (onLaunchCreateCsvPicker != null) {
                            onLaunchCreateCsvPicker(fileName) { uri ->
                                if (uri != null) onExportCsvUri(uri) else onCancelOrDismiss()
                            }
                        } else {
                            csvLauncher.launch(fileName)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_confirm_export_csv")
                ) {
                    Text("Choose file")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelOrDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_cancel_export_csv")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (state.showCreateBackupDialog) {
        val est = state.exportEstimate
        AlertDialog(
            onDismissRequest = onCancelOrDismiss,
            modifier = Modifier.testTag("dialog_create_backup"),
            title = { Text("Create backup") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    if (est != null) {
                        val c = est.counts
                        val annotationsCount = c.groundTruthRepLabels + c.setEvalRatings
                        Text("Included in this archive:", fontWeight = FontWeight.SemiBold)
                        Text(
                            "• ${c.lifterProfiles} lifter profile, ${c.baselines} personal baselines\n" +
                                "• ${c.sessions} workouts, ${c.sets} sets, ${c.reps} reps\n" +
                                "• ${c.faults} technique findings, $annotationsCount annotations\n" +
                                "• ${c.cueLogs} cue logs, ${c.coachReports} coaching reports\n" +
                                "• ${c.snippets} snippet records, ${c.issueQuestions} follow-ups, ${c.feedback} feedback items",
                            fontSize = 13.sp
                        )
                        HorizontalDivider(color = colors.hairline)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Include available videos and snippets", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                val mediaDetail = buildString {
                                    append("${est.videoCount} videos, ${est.snippetCount} snippets, ${est.landmarkCount} tracking files")
                                    if (est.missingMediaCount > 0) {
                                        append(" (${est.missingMediaCount} no longer on device)")
                                    }
                                }
                                Text(mediaDetail, fontSize = 12.sp, color = colors.mutedInk)
                            }
                            Switch(
                                checked = includeMedia,
                                onCheckedChange = { includeMedia = it },
                                modifier = Modifier
                                    .testTag("switch_backup_include_media")
                                    .semantics { contentDescription = "Include available videos and snippets" }
                            )
                        }
                        Text(
                            text = "Approximate size: ${formatWorkoutDataBytes(est.totalEstimatedBytes(includeMedia))}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("txt_backup_estimated_size")
                        )
                    } else {
                        Text("Calculating backup size…")
                    }
                    Text(
                        text = "Privacy notice: Backup files contain private workout data (and videos if enabled). Keep them in a trusted place. Your API key, settings, diagnostics and device paths are never included.",
                        fontSize = 12.sp,
                        color = colors.mutedInk
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingBackupIncludeMedia = includeMedia
                        val fileName = "formcoach-backup-$todayStamp.zip"
                        if (onLaunchCreateBackupPicker != null) {
                            onLaunchCreateBackupPicker(fileName) { uri ->
                                if (uri != null) onExportBackupUri(uri, includeMedia) else onCancelOrDismiss()
                            }
                        } else {
                            backupLauncher.launch(fileName)
                        }
                    },
                    enabled = est != null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_confirm_create_backup")
                ) {
                    Text("Save backup")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelOrDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_cancel_create_backup")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    state.pendingRestorePreview?.let { preview ->
        val zone = runCatching { ZoneId.of(preview.timeZoneId) }.getOrDefault(ZoneId.systemDefault())
        AlertDialog(
            onDismissRequest = onCancelOrDismiss,
            modifier = Modifier.testTag("dialog_restore_preview"),
            title = { Text("Restore backup") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    val exportedDate = Instant.ofEpochMilli(preview.exportedAtEpochMs).atZone(zone).format(PREVIEW_DATE_FMT)
                    Text("Backup created: $exportedDate", fontSize = 13.sp)
                    Text(
                        "Date range: ${formatPreviewDateRange(preview.oldestSetEpochMs, preview.newestSetEpochMs, zone)}",
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("txt_restore_date_range")
                    )
                    HorizontalDivider(color = colors.hairline)
                    Text(
                        "• New sets to add: ${preview.newSetCount}\n" +
                            "• Already on device (skipped): ${preview.duplicateSetCount}\n" +
                            "• Conflicts (kept existing): ${preview.conflictSetCount}\n" +
                            "• New personal baselines: ${preview.newBaselineCount}" +
                            if (preview.willImportProfile) "\n• Lifter profile: will be imported"
                            else if (preview.profileConflict) "\n• Lifter profile: kept existing"
                            else "",
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("txt_restore_counts")
                    )
                    val mediaLine = if (preview.mediaFilesToRestore > 0) {
                        "Media to restore: ${preview.mediaFilesToRestore} files (${formatWorkoutDataBytes(preview.mediaBytesToRestore)})"
                    } else if (preview.includesMedia) {
                        "Media to restore: none needed (matching sets already on device)"
                    } else {
                        "Media to restore: none (archive contains history only)"
                    }
                    Text(mediaLine, fontSize = 13.sp, modifier = Modifier.testTag("txt_restore_media"))

                    for (warning in preview.warnings) {
                        Text(warning, fontSize = 12.sp, color = colors.warning)
                    }
                    if (preview.skippedItems.isNotEmpty()) {
                        HorizontalDivider(color = colors.hairline)
                        Text("Skipped items (${preview.skippedItems.size}):", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        SkippedItemsList(preview.skippedItems)
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "Existing workout data will never be erased or overwritten. Current settings and your API key are not changed, and no paid AI analysis will start.",
                        fontSize = 12.sp,
                        color = colors.mutedInk
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmRestore,
                    enabled = preview.hasChangesToApply,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_confirm_restore")
                ) {
                    Text(if (preview.hasChangesToApply) "Restore" else "Nothing new")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelOrDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_cancel_restore")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SkippedItemsList(items: List<RestoreSkippedItem>, maxShown: Int = 15) {
    val colors = LocalFormCoachColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (item in items.take(maxShown)) {
            val tag = if (item.kind == RestoreSkipKind.CONFLICT) "Conflict" else "Duplicate"
            Text(
                text = "[$tag] ${item.label} — ${item.reason}",
                fontSize = 12.sp,
                color = if (item.kind == RestoreSkipKind.CONFLICT) colors.warning else colors.mutedInk
            )
        }
        if (items.size > maxShown) {
            Text(
                text = "…and ${items.size - maxShown} more skipped.",
                fontSize = 12.sp,
                color = colors.mutedInk
            )
        }
    }
}

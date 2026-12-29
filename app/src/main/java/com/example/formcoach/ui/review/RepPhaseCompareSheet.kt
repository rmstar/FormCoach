package com.example.formcoach.ui.review

import android.media.MediaMetadataRetriever
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.overlay.RepPhaseComparisonPlan
import com.example.formcoach.ui.overlay.VideoFrameBitmapCache
import com.example.formcoach.ui.theme.LocalFormCoachColors
import com.example.formcoach.ui.trends.EditorialSegmentedControl
import java.io.File

/**
 * Side-by-side phase-aligned rep comparison (`M_UX4`, ADR 23, Stitch `4665ddf06ba74ee4b2b21f3cf15214d8`):
 * - Uses exact `MediaMetadataRetriever.OPTION_CLOSEST` stills via [VideoFrameBitmapCache] (zero extra
 *   `ExoPlayer` decoders).
 * - Displays two equal, uncropped (`ContentScale.Fit`) frames side by side with captions strictly
 *   **outside** (below) both frames and a dark-navy active phase segmented pill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepPhaseCompareSheet(
    plan: RepPhaseComparisonPlan,
    initialPhaseKey: String,
    videoFile: File?,
    onDismiss: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activePhaseKey by rememberSaveable(plan.targetRepIndex, plan.comparisonRepIndex, initialPhaseKey) {
        mutableStateOf(plan.pairs.firstOrNull { it.key == initialPhaseKey }?.key ?: plan.pairs.first().key)
    }
    val activePair = plan.pairs.firstOrNull { it.key == activePhaseKey } ?: plan.pairs.first()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(24.dp),
        containerColor = colors.card
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .testTag("sheet_rep_phase_compare"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Compare reps",
                        color = colors.ink,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    val compSuffix = if (plan.comparisonIsReference) " (best)" else ""
                    Text(
                        text = "Rep ${plan.targetRepIndex} vs Rep ${plan.comparisonRepIndex}$compSuffix · ${activePair.label}",
                        color = colors.mutedInk,
                        fontSize = 13.sp
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_close_compare_reps")
                ) {
                    Text("Close", color = colors.accent)
                }
            }

            EditorialSegmentedControl(
                options = plan.pairs.map { p -> Triple(p.key, p.label, "seg_compare_phase_${p.key}") },
                selectedKey = activePair.key,
                onSelect = { activePhaseKey = it }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PhaseStillColumn(
                    videoFile = videoFile,
                    clipMs = activePair.targetClipMs,
                    captionTitle = "Rep ${plan.targetRepIndex}",
                    captionTime = formatClipTimeWithTenth(activePair.targetClipMs),
                    phaseLabel = activePair.label,
                    frameTag = "compare_frame_target",
                    captionTag = "compare_caption_target",
                    modifier = Modifier.weight(1f)
                )
                PhaseStillColumn(
                    videoFile = videoFile,
                    clipMs = activePair.comparisonClipMs,
                    captionTitle = if (plan.comparisonIsReference) "Rep ${plan.comparisonRepIndex} · Best" else "Rep ${plan.comparisonRepIndex}",
                    captionTime = formatClipTimeWithTenth(activePair.comparisonClipMs),
                    phaseLabel = activePair.label,
                    frameTag = "compare_frame_reference",
                    captionTag = "compare_caption_reference",
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "Exact frame stills aligned to each rep's detected ${activePair.label.lowercase()} phase.",
                color = colors.mutedInk,
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PhaseStillColumn(
    videoFile: File?,
    clipMs: Long,
    captionTitle: String,
    captionTime: String,
    phaseLabel: String,
    frameTag: String,
    captionTag: String,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    val isInspection = LocalInspectionMode.current
    val isRobolectric = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    var bitmap by remember(videoFile?.absolutePath, clipMs) {
        mutableStateOf(
            if (isInspection || isRobolectric) null
            else VideoFrameBitmapCache.getCached(videoFile, clipMs, MediaMetadataRetriever.OPTION_CLOSEST, maxDimPx = 640)
        )
    }
    LaunchedEffect(videoFile?.absolutePath, clipMs) {
        if (!isInspection && !isRobolectric && videoFile != null && bitmap == null) {
            bitmap = VideoFrameBitmapCache.decodeAsync(videoFile, clipMs, MediaMetadataRetriever.OPTION_CLOSEST, maxDimPx = 640)
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Equal uncropped frame container (zero captions drawn over the image pixels)
        Surface(
            color = Color(0xFF0A0E14),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.hairline),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(12.dp))
                .testTag(frameTag)
                .semantics { contentDescription = "$captionTitle at $phaseLabel, $captionTime" }
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0A0E14)), contentAlignment = Alignment.Center) {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = if (isRobolectric || isInspection) phaseLabel else "Loading…",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
            }
        }
        // Caption strictly outside the frame
        Column(modifier = Modifier.fillMaxWidth().testTag(captionTag)) {
            Text(
                text = captionTitle,
                color = colors.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = captionTime,
                color = colors.mutedInk,
                fontSize = 12.sp
            )
        }
    }
}

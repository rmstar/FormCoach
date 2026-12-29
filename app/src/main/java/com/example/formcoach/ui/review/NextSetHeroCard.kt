package com.example.formcoach.ui.review

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.rules.NextSetFocusItem
import com.example.formcoach.core.trends.E1rmEstimate
import com.example.formcoach.core.trends.E1rmUnlockGuidance
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale

/**
 * Editorial Minimal **Next set** hero cue card on the Coach tab (`M_UX4`, Stitch `9f8bc5babb2f4d72a6201a8685815db5`):
 * Elevates the #1 action cue in a high-contrast cobalt card with a direct `See rep N · m:ss.s` jump
 * to the Video tab (no redundant embedded video player), keeps any secondary focus items cleanly
 * below, and preserves `card_next_set_focus` / `focus_item_N` / `btn_focus_watch_N` test tags.
 */
@Composable
fun NextSetFocusHeroSection(
    focusItems: List<NextSetFocusItem>,
    cameraTipText: String?,
    watchLabelFor: (NextSetFocusItem) -> String?,
    onWatchItem: (NextSetFocusItem) -> Unit,
    askAiSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    val primary = focusItems.firstOrNull()
    val secondary = if (focusItems.size > 1) focusItems.drop(1) else emptyList()

    Column(
        modifier = modifier.fillMaxWidth().testTag("card_next_set_focus"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (primary != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.accentFill),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().testTag("focus_item_1")
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "NEXT SET",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = primary.action,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 25.sp
                    )
                    primary.context?.takeIf { it.isNotBlank() }?.let { ctx ->
                        Text(
                            text = ctx,
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                    }
                    val watchLabel = watchLabelFor(primary)
                    if (watchLabel != null) {
                        Button(
                            onClick = { onWatchItem(primary) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = colors.accent),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("btn_focus_watch_1")
                        ) {
                            Text(watchLabel, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        if (secondary.isNotEmpty() || cameraTipText != null) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    secondary.forEachIndexed { idx, item ->
                        val itemNum = idx + 2
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("focus_item_$itemNum"),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "$itemNum. ${item.action}",
                                    color = colors.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 19.sp
                                )
                                item.context?.takeIf { it.isNotBlank() }?.let { ctx ->
                                    Text(text = ctx, color = colors.mutedInk, fontSize = 12.sp)
                                }
                            }
                            val wl = watchLabelFor(item)
                            if (wl != null) {
                                TextButton(
                                    onClick = { onWatchItem(item) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_focus_watch_$itemNum")
                                ) {
                                    Text(wl, color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (idx < secondary.lastIndex || cameraTipText != null) {
                            HorizontalDivider(color = colors.hairline)
                        }
                    }
                    if (cameraTipText != null) {
                        Text(
                            text = "Camera tip: $cameraTipText",
                            color = colors.mutedInk,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.testTag("focus_camera_tip")
                        )
                    }
                }
            }
        }

        askAiSlot()
    }
}

/** Honest unavailable-video state on the Video tab when the clip was deleted, expired, or never saved. */
@Composable
fun VideoUnavailableCard(modifier: Modifier = Modifier) {
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.cardSubtle,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("video_unavailable_card")
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Video unavailable",
                color = colors.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "This set's video was removed or expired from the phone. Your rep metrics, trends, and coaching notes remain saved.",
                color = colors.mutedInk,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }
    }
}

/** Compact contextual Estimated 1RM range or unlock guidance card for the Coach tab (`M_UX4`). */
@Composable
fun ReviewE1rmSummaryCard(
    estimate: E1rmEstimate?,
    guidance: E1rmUnlockGuidance?,
    onOpenEffort: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (estimate == null && guidance == null) return
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("review_e1rm_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (estimate != null) {
                    Text("Estimated 1RM", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = StrengthEstimator.formatRange(estimate),
                        color = colors.ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Rough range from ${estimate.basis.replaceFirstChar { it.lowercase(Locale.US) }}",
                        color = colors.mutedInk,
                        fontSize = 12.sp
                    )
                } else {
                    val g = checkNotNull(guidance)
                    Text("Estimated 1RM · ${g.title}", color = colors.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text(g.detail, color = colors.mutedInk, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            TextButton(
                onClick = onOpenEffort,
                modifier = Modifier.heightIn(min = 48.dp).testTag("btn_review_e1rm_details")
            ) {
                Text("Details", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

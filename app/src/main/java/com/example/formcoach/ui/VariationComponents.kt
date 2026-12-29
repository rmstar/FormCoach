package com.example.formcoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale

/**
 * "Which variation was this?" — lets the lifter correct an auto-detected label (e.g. Low Bar vs High Bar, which the
 * camera can't tell apart). The pick is stored as final; repairs and AI reviews never relabel it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangeVariationSheet(
    liftType: LiftType,
    currentVariant: LiftVariant?,
    onPick: (LiftVariant) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val options = LiftVariant.entries.filter { it.liftType == liftType }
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
                .testTag("sheet_change_variation"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Which variation was this?",
                    color = colors.ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("btn_close_change_variation")) {
                    Text("Cancel", color = colors.accent)
                }
            }
            Text(
                "Your pick sticks — FormCoach won't change it, and the form checks re-run for it.",
                color = colors.mutedInk,
                fontSize = 12.sp
            )
            if (liftType == LiftType.BACK_SQUAT) {
                Text(
                    "High bar and low bar look the same on video, so pick Low Bar here if that's how you squat.",
                    color = colors.mutedInk,
                    fontSize = 12.sp
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            for (v in options) {
                val isCurrent = v == currentVariant
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isCurrent) colors.accentSoft else colors.cardSubtle)
                        .clickable(role = Role.RadioButton) { onPick(v) }
                        .semantics { selected = isCurrent }
                        .padding(horizontal = 14.dp)
                        .testTag("option_variant_${v.name.lowercase(Locale.US)}"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isCurrent) "●" else "○",
                        color = if (isCurrent) colors.accent else colors.mutedInk,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                    Text(
                        text = v.fullName,
                        color = if (isCurrent) colors.accent else colors.ink,
                        fontSize = 15.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

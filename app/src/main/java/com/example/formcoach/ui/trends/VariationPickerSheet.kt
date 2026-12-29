package com.example.formcoach.ui.trends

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.trends.PerformedVariantSummary
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale

/**
 * Recorded-only variation picker for Trends & VBT (`M_UX3`, ADR 22):
 * Lists strictly variations that have at least one confirmed set across all saved dates, sorted by
 * most recently performed first. Unperformed variations never appear here (the full 14-variant
 * catalog remains strictly in recording and variation-correction flows).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VariationPickerSheet(
    performed: List<PerformedVariantSummary>,
    activeVariant: LiftVariant?,
    onSelect: (LiftVariant) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    val showSearch = performed.size >= 5
    val filtered = remember(performed, query) {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) performed
        else performed.filter {
            it.variant.fullName.lowercase(Locale.US).contains(q) ||
                it.liftType.displayName.lowercase(Locale.US).contains(q)
        }
    }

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
                .testTag("sheet_variation_picker"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Choose lift",
                    color = colors.ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_close_variation_picker")
                ) {
                    Text("Close", color = colors.accent)
                }
            }
            Text(
                text = "Only lifts with at least one confirmed set appear here. Each variation is tracked separately.",
                color = colors.mutedInk,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )

            if (showSearch) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search recorded lifts") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth().testTag("input_variation_search")
                )
            }

            if (filtered.isEmpty()) {
                Text(
                    text = "No matching recorded lifts.",
                    color = colors.mutedInk,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    filtered.forEachIndexed { idx, item ->
                        val isSelected = item.variant == activeVariant
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) colors.accentSoft else colors.card)
                                .clickable(role = Role.RadioButton) { onSelect(item.variant) }
                                .semantics { selected = isSelected }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("option_trends_variant_${item.variant.name.lowercase(Locale.US)}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = item.variant.fullName,
                                    color = if (isSelected) colors.accent else colors.ink,
                                    fontSize = 15.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val dateStr = StrengthEstimator.shortDate(item.lastPerformedMs)
                                val setsWord = if (item.setCount == 1) "set" else "sets"
                                Text(
                                    text = if (dateStr.isNotBlank()) {
                                        "Last $dateStr · ${item.setCount} $setsWord"
                                    } else {
                                        "${item.setCount} $setsWord"
                                    },
                                    color = colors.mutedInk,
                                    fontSize = 12.sp
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                    tint = colors.accent
                                )
                            }
                        }
                        if (idx < filtered.lastIndex) {
                            HorizontalDivider(color = colors.hairline)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

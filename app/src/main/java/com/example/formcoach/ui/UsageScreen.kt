package com.example.formcoach.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.data.settings.UsageLedgerEntry
import com.example.formcoach.data.settings.UsageSummary
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale

/**
 * PRD Section 9.5 (GEM-8) & Appendix E:
 * Dedicated Usage & Cost Ledger Screen showing:
 * - All-time & session token counts, implicit cache hit rate %, and USD cost
 * - Post-call calibrated pre-send token multiplier
 * - Per-set Gemini usage ledger (`timeToSummaryMs`, `latencyMs`, prompt/output/thought/cached tokens, USD cost)
 */
@Composable
fun UsageScreen(
    usageSummary: UsageSummary,
    ledgerEntries: List<UsageLedgerEntry>,
    appSettings: ModelAndAppSettings,
    onBack: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    val latestSessionId = ledgerEntries.firstOrNull()?.sessionId
    val sessionEntries = if (latestSessionId != null) {
        ledgerEntries.filter { it.sessionId == latestSessionId }
    } else {
        emptyList()
    }
    val sessionCostUsd = sessionEntries.sumOf { it.costUsd }
    val sessionInputTokens = sessionEntries.sumOf { it.promptTokens }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
            .testTag("screen_usage"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "AI Usage & Cost History",
                style = MaterialTheme.typography.headlineSmall,
                color = colors.ink,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            OutlinedButton(onClick = onBack, modifier = Modifier.testTag("btn_usage_back")) {
                Text("Back")
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = colors.card),
            border = BorderStroke(1.dp, colors.hairline),
            modifier = Modifier.fillMaxWidth().testTag("usage_totals_card")
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = String.format(
                        Locale.US,
                        "All-Time: %d calls • %,d in / %,d out tok • $%.4f USD",
                        usageSummary.requestCount,
                        usageSummary.totalInputTokens,
                        usageSummary.totalOutputTokens,
                        usageSummary.totalEstimatedCostUsd
                    ),
                    color = colors.accent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Implicit Context Cache Hit Rate: %.1f%% (%,d cached tok)",
                        usageSummary.cacheHitRatePercent,
                        usageSummary.totalCachedTokens
                    ),
                    color = colors.info,
                    fontSize = 13.sp
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Current Session: %d calls • %,d prompt tok • $%.4f USD • Pre-Send Calibration: %.3fx",
                        sessionEntries.size,
                        sessionInputTokens,
                        sessionCostUsd,
                        appSettings.tokenCalibrationMultiplier
                    ),
                    color = colors.ink,
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("usage_calibration_text")
                )
            }
        }

        if (ledgerEntries.isEmpty()) {
            Text(
                text = "No Gemini debrief calls recorded yet.",
                color = colors.mutedInk,
                fontSize = 14.sp
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(ledgerEntries) { entry ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.hairline),
                        modifier = Modifier.fillMaxWidth().testTag("usage_entry_set_${entry.setId}")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val entryLabel = if (entry.setId > 0L) "Set #${entry.setId}" else "Pre-set"
                                Text(
                                    text = "$entryLabel • ${entry.modelId} (${entry.mode})",
                                    color = colors.ink,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = String.format(Locale.US, "$%.4f", entry.costUsd),
                                    color = colors.accent,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "Prompt: %,d (est %,d) • Out: %,d • Thought: %,d • Cached: %,d",
                                    entry.promptTokens,
                                    entry.estimatedInputTokens,
                                    entry.candidatesTokens,
                                    entry.thoughtsTokens,
                                    entry.cachedTokens
                                ),
                                color = colors.mutedInk,
                                fontSize = 12.sp
                            )
                            Text(
                                text = "TTFS (Summary): ${entry.timeToSummaryMs} ms • Total Latency: ${entry.latencyMs} ms",
                                color = colors.info,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

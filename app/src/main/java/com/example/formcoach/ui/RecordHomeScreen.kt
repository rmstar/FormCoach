package com.example.formcoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.data.StorageStatusSummary
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale

internal fun cameraPlacementHintFor(lift: LiftType): String = when (lift) {
    LiftType.DEADLIFT -> "Direct side view at hip-to-knee height (2.5–4 m away)"
    LiftType.BACK_SQUAT -> "Side or 45° front view at hip height (2.5–4 m away)"
    LiftType.BENCH_PRESS -> "45° to one side of your feet at bench height"
    LiftType.OVERHEAD_PRESS -> "Side or front view with room above lockout"
}

/**
 * PRD Section 11 `Home` (`M_UX1`, ADR 21):
 * Compact 4-lift Field Guide for minimal gym-floor friction — one tap opens the camera directly.
 * No recent sets, set counts, height, or analytics live here; those belong in History and Settings.
 * Only surfaces the `NFR-5` low-storage warning banner when free space drops below 2 GB.
 */
@Composable
fun RecordHomeScreen(
    storageStatus: StorageStatusSummary = StorageStatusSummary(),
    onStartLift: (LiftType) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 24.dp, bottom = 20.dp)
            .testTag("screen_home")
    ) {
        Text(
            text = "Record a Set",
            style = MaterialTheme.typography.displaySmall,
            color = colors.ink,
            modifier = Modifier.semantics { heading() }
        )

        Spacer(modifier = Modifier.height(16.dp))

        if (storageStatus.isLowStorageWarning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.warningContainer),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
                    .testTag("banner_low_storage")
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "Low phone storage (%.2f GB free). Free up space or delete old set videos in History so recordings don't stop early.",
                        storageStatus.freeStorageGb
                    ),
                    color = colors.warning,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        LiftType.entries.forEach { lift ->
            val hint = cameraPlacementHintFor(lift)
            LiftFieldGuideRow(
                lift = lift,
                cameraHint = hint,
                onStart = { onStartLift(lift) }
            )
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
        }
    }
}

@Composable
private fun LiftFieldGuideRow(
    lift: LiftType,
    cameraHint: String,
    onStart: () -> Unit
) {
    val colors = LocalFormCoachColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = "Record ${lift.displayName}",
                onClick = onStart
            )
            .padding(vertical = 16.dp)
            .testTag("row_lift_${lift.name.lowercase()}")
            .semantics {
                contentDescription = "${lift.displayName}. Camera: $cameraHint. Record."
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .background(colors.accentSoft, RoundedCornerShape(12.dp))
        ) {
            LiftSilhouetteGlyph(
                lift = lift,
                color = colors.accent,
                modifier = Modifier.size(28.dp)
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = lift.displayName,
                style = MaterialTheme.typography.titleLarge,
                color = colors.ink
            )
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.ink)) {
                        append("Camera: ")
                    }
                    append(cameraHint)
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = colors.mutedInk
            )
        }

        Button(
            onClick = onStart,
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentFill,
                contentColor = Color.White
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("btn_start_${lift.name.lowercase()}")
        ) {
            VideoCameraGlyph(color = Color.White, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Record",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1
            )
        }
    }
}

/**
 * Minimal geometric barbell-lift glyphs drawn directly on Canvas (no bitmap/asset dependencies).
 */
@Composable
private fun LiftSilhouetteGlyph(
    lift: LiftType,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.085f
        val plateStroke = w * 0.11f

        when (lift) {
            LiftType.DEADLIFT -> {
                // Hinge setup over a floor barbell
                drawCircle(color, radius = w * 0.10f, center = Offset(w * 0.34f, h * 0.27f))
                drawLine(color, Offset(w * 0.40f, h * 0.34f), Offset(w * 0.66f, h * 0.52f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.66f, h * 0.52f), Offset(w * 0.52f, h * 0.70f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.52f, h * 0.70f), Offset(w * 0.58f, h * 0.88f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.42f, h * 0.38f), Offset(w * 0.36f, h * 0.76f), stroke, StrokeCap.Round)
                drawCircle(color, radius = w * 0.11f, center = Offset(w * 0.36f, h * 0.79f))
                drawLine(color, Offset(w * 0.14f, h * 0.90f), Offset(w * 0.84f, h * 0.90f), stroke * 0.75f, StrokeCap.Round)
            }
            LiftType.BACK_SQUAT -> {
                // Side-view deep squat with bar on upper back
                drawCircle(color, radius = w * 0.10f, center = Offset(w * 0.38f, h * 0.26f))
                drawLine(color, Offset(w * 0.43f, h * 0.35f), Offset(w * 0.64f, h * 0.62f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.64f, h * 0.62f), Offset(w * 0.34f, h * 0.66f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.34f, h * 0.66f), Offset(w * 0.44f, h * 0.88f), stroke, StrokeCap.Round)
                drawCircle(color, radius = w * 0.11f, center = Offset(w * 0.51f, h * 0.33f))
                drawLine(color, Offset(w * 0.14f, h * 0.90f), Offset(w * 0.84f, h * 0.90f), stroke * 0.75f, StrokeCap.Round)
            }
            LiftType.BENCH_PRESS -> {
                // Horizontal bench + lifter pressing barbell upward
                drawLine(color, Offset(w * 0.16f, h * 0.68f), Offset(w * 0.76f, h * 0.68f), stroke * 1.1f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.24f, h * 0.68f), Offset(w * 0.24f, h * 0.86f), stroke * 0.9f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.64f, h * 0.68f), Offset(w * 0.64f, h * 0.86f), stroke * 0.9f, StrokeCap.Round)
                drawCircle(color, radius = w * 0.09f, center = Offset(w * 0.26f, h * 0.55f))
                drawLine(color, Offset(w * 0.35f, h * 0.58f), Offset(w * 0.68f, h * 0.58f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.68f, h * 0.58f), Offset(w * 0.80f, h * 0.84f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.42f, h * 0.56f), Offset(w * 0.42f, h * 0.24f), stroke, StrokeCap.Round)
                drawCircle(color, radius = w * 0.11f, center = Offset(w * 0.42f, h * 0.22f))
            }
            LiftType.OVERHEAD_PRESS -> {
                // Standing front press at overhead lockout
                drawLine(color, Offset(w * 0.12f, h * 0.18f), Offset(w * 0.88f, h * 0.18f), stroke * 0.85f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.18f, h * 0.09f), Offset(w * 0.18f, h * 0.27f), plateStroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.82f, h * 0.09f), Offset(w * 0.82f, h * 0.27f), plateStroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.32f, h * 0.18f), Offset(w * 0.38f, h * 0.46f), stroke * 0.9f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.68f, h * 0.18f), Offset(w * 0.62f, h * 0.46f), stroke * 0.9f, StrokeCap.Round)
                drawCircle(color, radius = w * 0.09f, center = Offset(w * 0.50f, h * 0.36f))
                drawLine(color, Offset(w * 0.50f, h * 0.46f), Offset(w * 0.50f, h * 0.68f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.38f, h * 0.46f), Offset(w * 0.62f, h * 0.46f), stroke * 0.9f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.50f, h * 0.68f), Offset(w * 0.38f, h * 0.89f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.50f, h * 0.68f), Offset(w * 0.62f, h * 0.89f), stroke, StrokeCap.Round)
            }
        }
    }
}

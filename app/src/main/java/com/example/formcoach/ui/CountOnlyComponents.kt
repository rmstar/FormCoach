package com.example.formcoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.gemini.RulesOnlyReportBuilder

/**
 * SEG-2 count-only fallback: wording for a set whose reps were counted but not measured
 * (the camera could not follow the arms through each rep).
 */
object CountOnlyLabels {
    fun repLabel(repCount: Int): String = "$repCount ${if (repCount == 1) "rep" else "reps"} (count only)"

    fun statusLabel(hasAiReview: Boolean): String = if (hasAiReview) "AI Video + Rep Count" else "Rep Count Only"

    const val WHAT_HAPPENED: String =
        "No bar speed or form checks for this set. The camera lost sight of your arm during the reps, so only the reps could be counted."

    fun howToFix(liftType: LiftType): String {
        val guide = FramingEvaluator.cameraSetupGuideFor(liftType)
        return "Film from the side at ${guide.heightRecommendation.replaceFirstChar { it.lowercase() }}, " +
            "${guide.distanceRecommendation}. Keep plates and rack posts out of the line between the camera and your shoulder."
    }

    /** Same sentence the rules-only report stores as camera feedback, so the review and the report agree. */
    const val CAMERA_FEEDBACK: String = RulesOnlyReportBuilder.COUNT_ONLY_CAMERA_FEEDBACK
}

/** Replaces the speed tiles on the review screen when a set has a rep count but no measurements. */
@Composable
fun CountOnlyRepsCard(
    repCount: Int,
    liftType: LiftType,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color(0xFF16202C),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().testTag("review_count_only_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "$repCount",
                    color = Color.White,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.testTag("review_count_only_reps")
                )
                Text(
                    text = if (repCount == 1) "rep counted" else "reps counted",
                    color = Color(0xFFCBD5E1),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            Text(
                text = CountOnlyLabels.WHAT_HAPPENED,
                color = Color(0xFFFFCA28),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.testTag("review_count_only_reason")
            )
            Text(
                text = "For your next set",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = CountOnlyLabels.howToFix(liftType),
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.testTag("review_count_only_fix")
            )
        }
    }
}

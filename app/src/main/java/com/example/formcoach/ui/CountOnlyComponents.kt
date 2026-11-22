package com.example.formcoach.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.clickable
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.overlay.FilmingCue
import com.example.formcoach.core.overlay.FilmingCueKind
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.ui.overlay.VideoFrameBitmapCache
import java.io.File
import java.util.Locale

/**
 * SEG-2 count-only fallback: wording for a set whose reps were counted but not measured
 * (the camera could not follow the arms through each rep).
 */
object CountOnlyLabels {
    fun repLabel(repCount: Int): String = "$repCount ${if (repCount == 1) "rep" else "reps"} (count only)"

    fun statusLabel(hasAiReview: Boolean): String = if (hasAiReview) "AI Video + Rep Count" else "Rep Count Only"

    /** Bench: the arm was hidden through each rep. Other lifts: the camera kept losing the lifter. */
    fun whatHappened(liftType: LiftType): String = if (liftType == LiftType.BENCH_PRESS) {
        "No bar speed or form checks for this set. The camera lost sight of your arm during the reps, so only the reps could be counted."
    } else {
        "No bar speed or form checks for this set. The camera kept losing sight of you, so only the reps it saw could be counted. Some reps may be missing."
    }

    fun howToFix(liftType: LiftType): String {
        val guide = FramingEvaluator.cameraSetupGuideFor(liftType)
        if (liftType == LiftType.BENCH_PRESS) {
            return "Place the camera at a 35°–55° angle from the foot end at ${guide.heightRecommendation.replaceFirstChar { it.lowercase() }}, " +
                "${guide.distanceRecommendation}. Avoid filming straight-on from the foot end (knees block your torso) or pure side (plates hide your wrists and elbows)."
        }
        return "Film from the side at ${guide.heightRecommendation.replaceFirstChar { it.lowercase() }}, " +
            "${guide.distanceRecommendation}. Keep plates and rack posts out of the line between the camera and your body."
    }
}

/** Replaces the speed tiles on the review screen when a set has a rep count but no measurements. */
@Composable
fun CountOnlyRepsCard(
    repCount: Int,
    liftType: LiftType,
    aiRepCountNote: String? = null,
    cameraFeedback: String? = null,
    modifier: Modifier = Modifier,
    /** FB-7: one sentence on why nothing was measured; replaces the generic sentence when given. */
    analysisSentence: String? = null,
    /** Collapsed, the card is one line (count and how it was counted); tapping it shows the rest. */
    initiallyExpanded: Boolean = false
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    Surface(
        color = Color(0xFF16202C),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().clickable { expanded = !expanded }.testTag("review_count_only_card")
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
                if (!aiRepCountNote.isNullOrBlank()) {
                    Surface(
                        color = Color(0xFF0E3A4A),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.padding(bottom = 3.dp)
                    ) {
                        Text(
                            text = "AI video count",
                            color = Color(0xFF7DD3FC),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (expanded) "Hide ▴" else "Why ▾",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 4.dp).testTag("review_count_only_toggle")
                )
            }
            if (!expanded) return@Column
            if (!aiRepCountNote.isNullOrBlank()) {
                Text(
                    text = aiRepCountNote,
                    color = Color(0xFFBAE6FD),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.testTag("review_ai_rep_count_note")
                )
                Text(
                    text = analysisSentence
                        ?: "Bar speed and per-rep pose metrics are hidden because the camera did not track every rep.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("review_count_only_reason")
                )
            } else {
                Text(
                    text = analysisSentence ?: CountOnlyLabels.whatHappened(liftType),
                    color = Color(0xFFFFCA28),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.testTag("review_count_only_reason")
                )
            }
            Text(
                text = "For your next set",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = cameraFeedback?.takeIf { it.isNotBlank() } ?: CountOnlyLabels.howToFix(liftType),
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.testTag("review_count_only_fix")
            )
        }
    }
}

/**
 * SEG-2 filming cue wording. Times are shown as the lifter sees them in the saved clip (clip time), not raw
 * recording time. The text says where the lifter was last seen, never what blocked the view.
 */
object FilmingCueLabels {
    const val TITLE = "What the camera saw"
    const val NO_PICTURE = "The video for this set is no longer on the phone, so the picture can't be shown."

    fun clipTime(rawMs: Long, clipStartRawMs: Long): String {
        val totalSec = ((rawMs - clipStartRawMs).coerceAtLeast(0L) / 1000L).toInt()
        return String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
    }

    fun caption(cue: FilmingCue, clipStartRawMs: Long): String {
        val at = clipTime(cue.momentMs, clipStartRawMs)
        val hiddenSec = String.format(Locale.US, "%.1f", cue.hiddenDurationMs / 1000.0)
        val repNumber = cue.repNumber
        return when {
            cue.kind == FilmingCueKind.LIFTER_LOST ->
                "At $at the camera lost you for $hiddenSec seconds. The dashed box is where it last saw you. " +
                    "Look at what sits between the camera and that spot, and move the camera so nothing does."
            repNumber != null ->
                "At $at, during rep $repNumber, the camera could not follow your arm. The dashed box is where it last " +
                    "saw your arm clearly, at the top of the rep. Look at what sits between the camera and your head, " +
                    "shoulder and arm."
            else ->
                "At $at the camera lost sight of your arm for $hiddenSec seconds. The dashed box is where it last saw " +
                    "your arm. Look at what sits between the camera and that spot."
        }
    }
}

/**
 * SEG-2 filming cue: the video still from the moment the camera lost the lifter, with the place they were last
 * seen marked by a dashed box. Shown on count-only sets, like a form cue but about the filming.
 */
@Composable
fun FilmingCueCard(
    cue: FilmingCue,
    videoFile: File?,
    /** Raw recording time of the saved clip's first frame (the set's trim start). */
    videoStartOffsetRawMs: Long,
    modifier: Modifier = Modifier
) {
    val isInspection = LocalInspectionMode.current
    val isRobolectric = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    val relMs = (cue.momentMs - videoStartOffsetRawMs).coerceAtLeast(0L)
    val videoAvailable = videoFile != null && videoFile.exists()
    // AGENTS.md: stills are decoded at the exact frame, never the nearest sync frame.
    var still by remember(videoFile?.absolutePath, relMs) {
        mutableStateOf(
            if (isInspection || isRobolectric) {
                null
            } else {
                VideoFrameBitmapCache.getCached(videoFile, relMs, MediaMetadataRetriever.OPTION_CLOSEST)
            }
        )
    }
    LaunchedEffect(videoFile?.absolutePath, relMs) {
        if (!isInspection && !isRobolectric && videoAvailable && still == null) {
            still = VideoFrameBitmapCache.decodeAsync(videoFile, relMs, MediaMetadataRetriever.OPTION_CLOSEST)
        }
    }

    Surface(
        color = Color(0xFF16202C),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().testTag("filming_cue_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = FilmingCueLabels.TITLE,
                color = Color(0xFFFFCA28),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("filming_cue_title")
            )
            val picture = still
            if (picture != null) {
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .aspectRatio(picture.width.toFloat() / picture.height.toFloat().coerceAtLeast(1f))
                            .clip(RoundedCornerShape(8.dp))
                            .testTag("filming_cue_still")
                            .semantics { contentDescription = "Video still with a dashed box where the camera last saw you" }
                    ) {
                        Image(
                            bitmap = picture,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val box = cue.lastSeenBox
                            drawRect(
                                color = Color(0xFFFFCA28),
                                topLeft = Offset((box.left * size.width).toFloat(), (box.top * size.height).toFloat()),
                                size = Size((box.width * size.width).toFloat(), (box.height * size.height).toFloat()),
                                style = Stroke(
                                    width = 3.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 7.dp.toPx()))
                                )
                            )
                        }
                    }
                }
            } else if (!videoAvailable) {
                Text(
                    text = FilmingCueLabels.NO_PICTURE,
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("filming_cue_no_picture")
                )
            }
            Text(
                text = FilmingCueLabels.caption(cue, videoStartOffsetRawMs),
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.testTag("filming_cue_caption")
            )
        }
    }
}

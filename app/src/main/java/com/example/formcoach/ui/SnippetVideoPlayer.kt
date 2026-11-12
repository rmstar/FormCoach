package com.example.formcoach.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SetState
import com.example.formcoach.ui.overlay.DebugOverlayCard
import com.example.formcoach.ui.overlay.FaultEvidenceOverlay
import com.example.formcoach.ui.overlay.SkeletonOverlay
import java.io.File
import kotlinx.coroutines.delay

/**
 * PRD Section 9.5 (GEM-5) & Section 10 (OVL-2, OVL-7):
 * Renders Media3 ExoPlayer video playback (full trimmed set or 3–6 s issue snippet) underneath
 * the synchronized OVL-2 SkeletonOverlay and toggleable OVL-7 FaultEvidenceOverlay.
 * Gracefully degrades to the stick-figure canvas when running against synthetic landmark-only fixtures
 * or Robolectric JVM unit tests.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SnippetVideoPlayer(
    videoFile: File?,
    currentFrame: PoseFrame?,
    recentFramesForTrail: List<PoseFrame>,
    referenceFrame: PoseFrame?,
    liftType: LiftType,
    nearSide: BodySide,
    scalePxPerCm: Double,
    countedRepCount: Int,
    currentPhase: RepPhase,
    activeOverlaySpec: FaultEvidenceOverlaySpec?,
    availableOverlaySpecs: List<FaultEvidenceOverlaySpec>,
    selectedOverlayIndex: Int,
    onSelectOverlayIndex: (Int) -> Unit,
    isPlaying: Boolean,
    loopEnabled: Boolean,
    playbackSpeed: Float,
    debugOverlayEnabled: Boolean,
    thresholds: ThresholdConfig,
    snippetStartRawMs: Long = 0L,
    clipStartOffsetMs: Long? = null,
    clipEndOffsetMs: Long? = null,
    playerTestTag: String = "snippet_video_player",
    onPlaybackPositionRawMs: ((Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isInspection = LocalInspectionMode.current
    var showEvidenceOverlay by rememberSaveable { mutableStateOf(true) }

    val hasRealPlayableMedia = remember(videoFile?.absolutePath, videoFile?.length()) {
        !isInspection &&
            videoFile != null &&
            videoFile.exists() &&
            videoFile.length() > 1024L &&
            !isRunningUnderRobolectric()
    }

    val exoPlayer: ExoPlayer? = remember(hasRealPlayableMedia, videoFile?.absolutePath) {
        if (!hasRealPlayableMedia || videoFile == null) {
            null
        } else {
            runCatching {
                ExoPlayer.Builder(context).build().apply {
                    repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                }
            }.getOrNull()
        }
    }

    LaunchedEffect(exoPlayer, videoFile?.absolutePath, clipStartOffsetMs, clipEndOffsetMs) {
        val player = exoPlayer ?: return@LaunchedEffect
        val vf = videoFile ?: return@LaunchedEffect
        runCatching {
            val builder = MediaItem.Builder().setUri(Uri.fromFile(vf))
            if (clipStartOffsetMs != null && clipEndOffsetMs != null && clipEndOffsetMs > clipStartOffsetMs) {
                builder.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clipStartOffsetMs.coerceAtLeast(0L))
                        .setEndPositionMs(clipEndOffsetMs)
                        .build()
                )
            }
            player.setMediaItem(builder.build())
            player.prepare()
            if (isPlaying) player.play()
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer?.release()
        }
    }

    LaunchedEffect(exoPlayer, isPlaying, loopEnabled, playbackSpeed) {
        exoPlayer?.let { player ->
            player.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.playbackParameters = PlaybackParameters(playbackSpeed.coerceIn(0.25f, 2.0f))
            if (isPlaying) player.play() else player.pause()
        }
    }

    // Keep skeleton & form-guide overlay locked to ExoPlayer's exact video timestamp during real playback
    LaunchedEffect(exoPlayer, isPlaying, snippetStartRawMs, clipStartOffsetMs) {
        if (exoPlayer != null && isPlaying && onPlaybackPositionRawMs != null) {
            while (isPlaying) {
                val baseMs = snippetStartRawMs + (clipStartOffsetMs ?: 0L)
                onPlaybackPositionRawMs(baseMs + exoPlayer.currentPosition.coerceAtLeast(0L))
                delay(33L)
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth().testTag(playerTestTag)) {
        if (availableOverlaySpecs.isNotEmpty()) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = showEvidenceOverlay,
                    onClick = { showEvidenceOverlay = !showEvidenceOverlay },
                    label = { Text("Form Guide") },
                    modifier = Modifier.testTag("chip_toggle_ovl7")
                )
                availableOverlaySpecs.forEachIndexed { idx, spec ->
                    FilterChip(
                        selected = selectedOverlayIndex == idx,
                        onClick = { onSelectOverlayIndex(idx) },
                        label = {
                            Text(
                                text = FaultDisplayNames.titleFor(spec.faultId, spec.title),
                                fontSize = 12.sp
                            )
                        },
                        modifier = Modifier.testTag("chip_ovl7_issue_${idx + 1}")
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0A0E14))
        ) {
            if (exoPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            player = exoPlayer
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    modifier = Modifier.fillMaxSize().testTag("media3_player_view")
                )
            }

            SkeletonOverlay(
                frame = currentFrame,
                recentFramesForTrail = recentFramesForTrail,
                liftType = liftType,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                repCount = countedRepCount,
                currentPhase = currentPhase,
                lastCueText = null,
                lowConfidence = false,
                isRecording = false,
                thresholds = thresholds,
                modifier = Modifier.fillMaxSize()
            )

            if (showEvidenceOverlay && activeOverlaySpec != null) {
                FaultEvidenceOverlay(
                    spec = activeOverlaySpec,
                    referenceFrame = referenceFrame,
                    nearSide = nearSide,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (debugOverlayEnabled) {
                DebugOverlayCard(
                    frame = currentFrame,
                    nearSide = nearSide,
                    state = SetState.REP,
                    subPhase = currentPhase,
                    framingStatus = null,
                    poseFps = 30.0,
                    thermalStatus = "NONE",
                    thresholds = thresholds,
                    modifier = Modifier.align(Alignment.BottomStart)
                )
            }
        }
    }
}

private fun isRunningUnderRobolectric(): Boolean {
    return android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}

package com.example.formcoach.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.overlay.RepAnnotation
import com.example.formcoach.core.overlay.ReferenceRepGhostSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.ui.overlay.RepAnnotationOverlay
import com.example.formcoach.ui.overlay.SkeletonOverlay
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * PRD Section 9.5 (GEM-5) & Section 10 (OVL-2, OVL-7):
 * Renders unobstructed Media3 ExoPlayer video playback via TextureView (avoiding SurfaceView
 * scroll/canvas Z-order freezes), aspect-ratio matched to the skeleton & optional geometric
 * form guide, with zero floating text cards occluding the video.
 */
@Composable
fun SnippetVideoPlayer(
    videoFile: File?,
    currentFrame: PoseFrame?,
    recentFramesForTrail: List<PoseFrame>,
    liftType: LiftType,
    nearSide: BodySide,
    scalePxPerCm: Double,
    countedRepCount: Int,
    currentPhase: RepPhase,
    isPlaying: Boolean,
    loopEnabled: Boolean,
    playbackSpeed: Float,
    debugOverlayEnabled: Boolean,
    thresholds: ThresholdConfig,
    snippetStartRawMs: Long = 0L,
    clipStartOffsetMs: Long? = null,
    clipEndOffsetMs: Long? = null,
    selectionNonce: Int = 0,
    externalSeekOffsetMs: Long? = null,
    externalSeekNonce: Int = 0,
    issueChips: List<VideoIssueChip> = emptyList(),
    selectedIssueKey: String? = null,
    onSelectIssue: (String) -> Unit = {},
    issueRepOptions: List<Int> = emptyList(),
    selectedIssueRep: Int? = null,
    onSelectIssueRep: (Int) -> Unit = {},
    annotation: RepAnnotation? = null,
    liftVariant: LiftVariant? = null,
    squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
    referenceGhostSpec: ReferenceRepGhostSpec? = null,
    hasReferenceGhostAvailable: Boolean = referenceGhostSpec != null,
    showReferenceGhostInitially: Boolean = false,
    onTogglePlayPause: (() -> Unit)? = null,
    playerTestTag: String = "snippet_video_player",
    videoHeight: Dp = 360.dp,
    onPlaybackPositionRawMs: ((Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isInspection = LocalInspectionMode.current
    var showSkeletonOverlay by rememberSaveable { mutableStateOf(true) }
    var showReferenceGhost by rememberSaveable(showReferenceGhostInitially) {
        mutableStateOf(showReferenceGhostInitially)
    }

    val hasRealPlayableMedia = remember(videoFile?.absolutePath, videoFile?.length()) {
        !isInspection &&
            videoFile != null &&
            videoFile.exists() &&
            videoFile.length() > 1024L &&
            !isRunningUnderRobolectric()
    }

    var actualVideoDurationMs by remember(videoFile?.absolutePath) { mutableLongStateOf(0L) }
    var videoAspectRatio by remember(videoFile?.absolutePath) {
        val fw = currentFrame?.frameWidthPx ?: 720
        val fh = currentFrame?.frameHeightPx ?: 1280
        mutableFloatStateOf((fw.toFloat() / fh.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.2f))
    }

    LaunchedEffect(hasRealPlayableMedia, videoFile?.absolutePath) {
        if (hasRealPlayableMedia && videoFile != null) {
            withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(videoFile.absolutePath)
                    val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val dispW = if (rot == 90 || rot == 270) h else w
                    val dispH = if (rot == 90 || rot == 270) w else h
                    withContext(Dispatchers.Main) {
                        if (dur > 0L) actualVideoDurationMs = dur
                        if (dispW > 0 && dispH > 0) {
                            videoAspectRatio = (dispW.toFloat() / dispH.toFloat()).coerceIn(0.45f, 2.2f)
                        }
                    }
                } catch (_: Throwable) {
                    // Fallback to ExoPlayer metadata once prepared
                } finally {
                    runCatching { retriever.release() }
                }
            }
        }
    }

    // Compute safe [effectiveStartMs, effectiveEndMs] clamped to actual file duration so ExoPlayer never stalls at EOF
    val effectiveWindow: Pair<Long, Long?> = remember(
        clipStartOffsetMs,
        clipEndOffsetMs,
        actualVideoDurationMs
    ) {
        val reqStart = clipStartOffsetMs
        val reqEnd = clipEndOffsetMs
        if (reqStart == null && reqEnd == null) {
            0L to null
        } else if (actualVideoDurationMs > 400L) {
            val s = (reqStart ?: 0L).coerceAtLeast(0L)
            if (s >= actualVideoDurationMs - 250L) {
                // Legacy truncated clip shorter than requested rep offset -> play available clip from 0
                0L to actualVideoDurationMs
            } else {
                val e = (reqEnd ?: actualVideoDurationMs).coerceIn(s + 250L, actualVideoDurationMs)
                s to e
            }
        } else {
            (reqStart ?: 0L).coerceAtLeast(0L) to reqEnd
        }
    }
    val effectiveStartMs = effectiveWindow.first
    val effectiveEndMs = effectiveWindow.second
    val clipWasTruncatedFallback = clipStartOffsetMs != null &&
        actualVideoDurationMs in 401L..(clipStartOffsetMs + 250L)

    val exoPlayer: ExoPlayer? = remember(hasRealPlayableMedia, videoFile?.absolutePath) {
        if (!hasRealPlayableMedia || videoFile == null) {
            null
        } else {
            runCatching {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                    repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                    playbackParameters = PlaybackParameters(playbackSpeed.coerceIn(0.25f, 2.0f))
                    playWhenReady = isPlaying
                    prepare()
                }
            }.getOrNull()
        }
    }

    DisposableEffect(exoPlayer) {
        if (exoPlayer == null) return@DisposableEffect onDispose {}
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                    videoAspectRatio = ratio.coerceIn(0.45f, 2.2f)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = exoPlayer.duration
                if (dur != C.TIME_UNSET && dur > 0L) {
                    actualVideoDurationMs = dur
                }
                if (playbackState == Player.STATE_ENDED && loopEnabled) {
                    exoPlayer.seekTo(effectiveStartMs)
                    if (isPlaying) exoPlayer.play()
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    // Seek immediately when user switches rep clip (`selectionNonce` / `effectiveStartMs`)
    LaunchedEffect(exoPlayer, effectiveStartMs, effectiveEndMs, selectionNonce) {
        val player = exoPlayer ?: return@LaunchedEffect
        player.seekTo(effectiveStartMs)
        player.playWhenReady = isPlaying
        if (isPlaying && player.playbackState == Player.STATE_ENDED) {
            player.play()
        }
    }

    // Handle explicit scrub slider or frame-step seeks from PlaybackOverlayControls
    LaunchedEffect(exoPlayer, externalSeekNonce) {
        val player = exoPlayer ?: return@LaunchedEffect
        val targetOffset = externalSeekOffsetMs ?: return@LaunchedEffect
        if (externalSeekNonce > 0) {
            val clamped = if (actualVideoDurationMs > 0L) {
                targetOffset.coerceIn(0L, actualVideoDurationMs)
            } else {
                targetOffset.coerceAtLeast(0L)
            }
            player.seekTo(clamped)
        }
    }

    LaunchedEffect(exoPlayer, isPlaying, loopEnabled, playbackSpeed) {
        exoPlayer?.let { player ->
            player.repeatMode = if (loopEnabled && effectiveEndMs == null) {
                Player.REPEAT_MODE_ONE
            } else {
                Player.REPEAT_MODE_OFF
            }
            player.playbackParameters = PlaybackParameters(playbackSpeed.coerceIn(0.25f, 2.0f))
            player.playWhenReady = isPlaying
            if (isPlaying) {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(effectiveStartMs)
                player.play()
            } else {
                player.pause()
            }
        }
    }

    // Loop within [effectiveStartMs, effectiveEndMs] and synchronize skeleton to exact ExoPlayer frame position
    LaunchedEffect(exoPlayer, isPlaying, loopEnabled, snippetStartRawMs, effectiveStartMs, effectiveEndMs) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (isPlaying) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (effectiveEndMs != null && pos >= effectiveEndMs) {
                if (loopEnabled) {
                    player.seekTo(effectiveStartMs)
                    player.play()
                } else {
                    player.pause()
                    onTogglePlayPause?.invoke()
                }
            }
            onPlaybackPositionRawMs?.invoke(snippetStartRawMs + pos)
            delay(33L)
        }
    }

    Column(modifier = modifier.fillMaxWidth().testTag(playerTestTag)) {
        // Compact single-row overlay toggles OUTSIDE the video frame so nothing shrinks or covers the video
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = showSkeletonOverlay,
                onClick = { showSkeletonOverlay = !showSkeletonOverlay },
                label = { Text("Skeleton", fontSize = 12.sp) },
                modifier = Modifier.testTag("chip_toggle_skeleton")
            )
            if (hasReferenceGhostAvailable) {
                FilterChip(
                    selected = showReferenceGhost,
                    onClick = { showReferenceGhost = !showReferenceGhost },
                    label = { Text("Compare to best rep", fontSize = 12.sp) },
                    modifier = Modifier.testTag("chip_toggle_reference_ghost")
                )
            }
        }

        // Issues: one chip per detected form issue. Tap -> jump to the rep in slow motion and pause at the exact moment.
        if (issueChips.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp)
                    .testTag("row_video_issues"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Issues", color = Color(0xFF94A3B8), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                issueChips.forEachIndexed { idx, chip ->
                    FilterChip(
                        selected = selectedIssueKey == chip.key,
                        onClick = { onSelectIssue(chip.key) },
                        label = {
                            Text(
                                text = if (chip.repsLabel.isBlank()) chip.title else "${chip.title} • ${chip.repsLabel}",
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        modifier = Modifier.testTag("chip_video_issue_${idx + 1}")
                    )
                }
            }
            if (selectedIssueKey != null && issueRepOptions.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (repNum in issueRepOptions) {
                        FilterChip(
                            selected = selectedIssueRep == repNum,
                            onClick = { onSelectIssueRep(repNum) },
                            label = { Text("Rep $repNum", fontSize = 11.sp) },
                            modifier = Modifier.testTag("chip_video_issue_rep_$repNum")
                        )
                    }
                }
            }
        }

        // One plain-English line per active overlay so lifters know what they're looking at
        val issueDrawingShown = selectedIssueKey != null && annotation?.hasDrawing == true
        val overlayExplainers = buildList {
            if (showSkeletonOverlay) {
                add(
                    buildString {
                        append("Skeleton: your joints")
                        if (issueDrawingShown) append(" (dimmed so the issue drawing stands out)")
                        append(", bar path (yellow trail) and balance line (dashed blue)")
                        if (liftType == LiftType.BACK_SQUAT && !issueDrawingShown) {
                            append(". Dashed depth line: amber until your hip gets low enough, then green")
                        }
                        append(".")
                    }
                )
            }
            if (hasReferenceGhostAvailable && showReferenceGhost) {
                add("Compare to best rep: the dashed outline is your best rep in this set at the same point. Orange/red joints = noticeably different angle. It's your own rep, not a perfect-form model.")
            }
            if (selectedIssueKey != null && annotation != null) {
                when {
                    annotation.hasDrawing ->
                        add("Issue view: ${annotation.legend ?: "red = what you did."} The video pauses at the moment it happened.")
                    annotation.hiddenReason == null ->
                        add("Issue view: no drawing for this issue — the video pauses at the moment it happened; the cue below says what to fix.")
                }
            }
        }
        if (overlayExplainers.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("video_overlay_explainers"),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                overlayExplainers.forEach { line ->
                    Text(text = line, color = Color(0xFF94A3B8), fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        }

        // Unobstructed Video Viewport using TextureView + aspect-ratio matched overlay box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(videoHeight)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF0A0E14))
                .pointerInput(onTogglePlayPause) {
                    if (onTogglePlayPause != null) {
                        detectTapGestures(onTap = { onTogglePlayPause() })
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .aspectRatio(videoAspectRatio)
            ) {
                if (exoPlayer != null) {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).also { tv ->
                                exoPlayer.setVideoTextureView(tv)
                            }
                        },
                        update = { tv ->
                            exoPlayer.setVideoTextureView(tv)
                        },
                        modifier = Modifier.fillMaxSize().testTag("media3_player_view")
                    )
                }

                if (showSkeletonOverlay || (showReferenceGhost && referenceGhostSpec != null)) {
                    SkeletonOverlay(
                        frame = currentFrame,
                        recentFramesForTrail = if (showSkeletonOverlay) recentFramesForTrail else emptyList(),
                        liftType = liftType,
                        nearSide = nearSide,
                        scalePxPerCm = scalePxPerCm,
                        repCount = countedRepCount,
                        currentPhase = currentPhase,
                        lastCueText = null,
                        lowConfidence = false,
                        isRecording = false,
                        referenceGhostSpec = if (showReferenceGhost) referenceGhostSpec else null,
                        mutedForIssue = issueDrawingShown,
                        liftVariant = liftVariant,
                        squatDepthMode = squatDepthMode,
                        showHudBadges = false,
                        thresholds = thresholds,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (selectedIssueKey != null && annotation != null) {
                    RepAnnotationOverlay(annotation = annotation, modifier = Modifier.fillMaxSize())
                }
            }

            // Subtle tap-to-play indicator ONLY when paused
            if (!isPlaying && exoPlayer != null) {
                Surface(
                    color = Color(0x99000000),
                    shape = CircleShape
                ) {
                    Text(
                        text = "▶",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // Clean caption BELOW the video (never occluding the video): issue title, the rule's numbers, and the cue
        if (selectedIssueKey != null && annotation != null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("video_issue_caption"),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(annotation.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                annotation.metricsText?.let {
                    Text(it, color = Color(0xFFFFCDD2), fontSize = 12.sp, modifier = Modifier.testTag("video_issue_metrics"))
                }
                annotation.hiddenReason?.let {
                    Text(it, color = Color(0xFFFFCA28), fontSize = 12.sp, modifier = Modifier.testTag("video_issue_hidden_reason"))
                }
                if (annotation.isVisualOnly) {
                    Text(
                        text = if (annotation.hasDrawing) {
                            "Spotted by the AI video review. The drawing and numbers show what your joints did — the on-device check didn't flag it."
                        } else {
                            "Spotted by the AI video review (not measured from your joints)."
                        },
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        modifier = Modifier.testTag("video_issue_ai_note")
                    )
                }
                annotation.cue?.let {
                    Text("Cue: \"$it\"", color = Color(0xFF69F0AE), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (showReferenceGhost && referenceGhostSpec != null) {
            Text(
                text = "Compare to best rep • Orange/red joints differ by more than ${thresholds.ghostAngleDiffMarginDeg.toInt()}° (largest gap ${referenceGhostSpec.maxAngleDiffDeg.toInt()}°)",
                color = Color(0xFF93C5FD),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        if (clipWasTruncatedFallback) {
            Text(
                text = "Note: This earlier recording only saved a short video clip on disk; playing available video.",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/** One chip in the Video tab Issues row. */
data class VideoIssueChip(val key: String, val title: String, val repsLabel: String)

private fun isRunningUnderRobolectric(): Boolean {
    return android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}

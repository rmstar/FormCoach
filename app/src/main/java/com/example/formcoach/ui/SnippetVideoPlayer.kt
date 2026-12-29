package com.example.formcoach.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.formcoach.ui.overlay.squatDepthLineShown
import com.example.formcoach.ui.theme.LocalFormCoachColors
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
@OptIn(ExperimentalLayoutApi::class)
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
    videoHeight: Dp = 320.dp,
    onPlaybackPositionRawMs: ((Long) -> Unit)? = null,
    playerControlsSlot: @Composable () -> Unit = {},
    repClipsSlot: @Composable () -> Unit = {},
    compareRepsSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isInspection = LocalInspectionMode.current
    val colors = LocalFormCoachColors.current
    // ADR 23 (M_UX4): playback starts clean and unobstructed; both skeleton and issue drawings are opt-in.
    var showSkeletonOverlay by rememberSaveable { mutableStateOf(false) }
    var showIssueOverlays by rememberSaveable { mutableStateOf(false) }
    var showReferenceGhost by rememberSaveable(showReferenceGhostInitially) {
        mutableStateOf(showReferenceGhostInitially)
    }
    var overlaysExpanded by rememberSaveable { mutableStateOf(false) }
    var showOverlayLegend by rememberSaveable { mutableStateOf(false) }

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

    val issueDrawingShown = showIssueOverlays && selectedIssueKey != null && annotation?.hasDrawing == true

    Column(
        modifier = modifier.fillMaxWidth().testTag(playerTestTag),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. HERO VIDEO VIEWPORT FIRST — clean, unobstructed cinema frame with zero clutter above it
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(videoHeight)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0A0E14))
                .border(1.dp, Color(0xFF233042), RoundedCornerShape(16.dp))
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

                if (showIssueOverlays && selectedIssueKey != null && annotation != null) {
                    RepAnnotationOverlay(annotation = annotation, modifier = Modifier.fillMaxSize())
                }
            }

            // Subtle tap-to-play indicator ONLY when paused
            if (!isPlaying && exoPlayer != null) {
                Surface(
                    color = Color(0xAA000000),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f))
                ) {
                    Text(
                        text = "▶",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp)
                    )
                }
            }
        }

        if (clipWasTruncatedFallback) {
            Text(
                text = "Note: This earlier recording only saved a short video clip on disk; playing available video.",
                color = colors.mutedInk,
                fontSize = 11.sp
            )
        }

        // 2. INTEGRATED PLAYER CONTROL CARD (scrub bar, issue pins, clean 2-row transport & speed)
        playerControlsSlot()

        // 3. FORM CHECKS EVIDENCE INDEX (ADR 23: observation, rep, timestamp/phase & viewing prompt — no duplicated green cues)
        if (issueChips.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().testTag("card_video_form_checks")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Form checks",
                            color = colors.ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Tap to jump to moment",
                            color = colors.mutedInk,
                            fontSize = 11.sp
                        )
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("row_video_issues"),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        issueChips.forEachIndexed { idx, chip ->
                            val isSelected = selectedIssueKey == chip.key
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) colors.accentSoft else Color.Transparent)
                                    .clickable(role = Role.Button) { onSelectIssue(chip.key) }
                                    .semantics { selected = isSelected }
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                                    .testTag("chip_video_issue_${idx + 1}"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = if (chip.repsLabel.isBlank()) chip.title else "${chip.title} · ${chip.repsLabel}",
                                        color = if (isSelected) colors.accent else colors.ink,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (chip.viewingPrompt.isNotBlank()) {
                                        Text(
                                            text = chip.viewingPrompt,
                                            color = colors.mutedInk,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (chip.momentLabel.isNotBlank()) {
                                    Text(
                                        text = chip.momentLabel,
                                        color = if (isSelected) colors.accent else colors.mutedInk,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                            if (idx < issueChips.lastIndex) {
                                HorizontalDivider(color = colors.hairline)
                            }
                        }
                    }

                    if (selectedIssueKey != null && annotation != null) {
                        Surface(
                            color = colors.cardSubtle,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, colors.hairline),
                            modifier = Modifier.fillMaxWidth().testTag("video_issue_caption")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = annotation.title,
                                        color = colors.ink,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    )
                                    val badgeText = if (annotation.isVisualOnly) "Visual check" else "Measured"
                                    val badgeBg = if (annotation.isVisualOnly) colors.warningContainer else colors.accentSoft
                                    val badgeFg = if (annotation.isVisualOnly) colors.warning else colors.accent
                                    Surface(color = badgeBg, shape = RoundedCornerShape(8.dp)) {
                                        Text(
                                            text = badgeText,
                                            color = badgeFg,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }

                                if (issueRepOptions.size > 1) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Jump to:",
                                            color = colors.mutedInk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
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

                                annotation.metricsText?.let { metrics ->
                                    Surface(
                                        color = colors.dangerContainer,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = metrics,
                                            color = colors.danger,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                                .testTag("video_issue_metrics")
                                        )
                                    }
                                }

                                annotation.hiddenReason?.let { reason ->
                                    Surface(
                                        color = colors.warningContainer,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = reason,
                                            color = colors.warning,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            modifier = Modifier
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                                .testTag("video_issue_hidden_reason")
                                        )
                                    }
                                }

                                if (annotation.isVisualOnly) {
                                    Text(
                                        text = if (annotation.hasDrawing) {
                                            "Spotted in the video review. Turn on Issue drawings in Overlays to view measured joint lines."
                                        } else {
                                            "Spotted in the video review (visual observation, not measured from joints)."
                                        },
                                        color = colors.mutedInk,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        modifier = Modifier.testTag("video_issue_ai_note")
                                    )
                                }

                                if (annotation.hasDrawing) {
                                    Text(
                                        text = if (showIssueOverlays) {
                                            annotation.legend ?: "Red = what you did."
                                        } else {
                                            "Overlays are off for clear viewing. Open Overlays below to show issue drawings."
                                        },
                                        color = colors.mutedInk,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. CLIPS & REPS CARD (Full Set | Rep 1 | Rep 2 • ...) + optional side-by-side compare trigger
        repClipsSlot()
        compareRepsSlot()

        // 5. COLLAPSED OPT-IN OVERLAYS CARD (ADR 23: all overlays off by default)
        val activeOverlayLabels = buildList {
            if (showSkeletonOverlay) add("Skeleton")
            if (showIssueOverlays) add("Issue drawings")
            if (showReferenceGhost && hasReferenceGhostAvailable) add("Best rep")
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = colors.card),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.hairline),
            modifier = Modifier.fillMaxWidth().testTag("card_video_overlays")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { overlaysExpanded = !overlaysExpanded }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("btn_toggle_overlays"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Overlays",
                            color = colors.ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (activeOverlayLabels.isEmpty()) "Off (clear video)" else activeOverlayLabels.joinToString(" · "),
                            color = colors.mutedInk,
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        text = if (overlaysExpanded) "Hide ▴" else "Show ▾",
                        color = colors.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (overlaysExpanded) {
                    HorizontalDivider(color = colors.hairline)
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val chipColors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                            containerColor = colors.cardSubtle,
                            labelColor = colors.mutedInk
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FlowRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = showSkeletonOverlay,
                                    onClick = { showSkeletonOverlay = !showSkeletonOverlay },
                                    label = { Text("Skeleton", fontSize = 12.sp, maxLines = 1, softWrap = false) },
                                    colors = chipColors,
                                    modifier = Modifier.testTag("chip_toggle_skeleton")
                                )
                                if (issueChips.isNotEmpty()) {
                                    FilterChip(
                                        selected = showIssueOverlays,
                                        onClick = { showIssueOverlays = !showIssueOverlays },
                                        label = { Text("Issue drawings", fontSize = 12.sp, maxLines = 1, softWrap = false) },
                                        colors = chipColors,
                                        modifier = Modifier.testTag("chip_toggle_issue_overlays")
                                    )
                                }
                                if (hasReferenceGhostAvailable) {
                                    FilterChip(
                                        selected = showReferenceGhost,
                                        onClick = { showReferenceGhost = !showReferenceGhost },
                                        label = { Text("Compare to best rep", fontSize = 12.sp, maxLines = 1, softWrap = false) },
                                        colors = chipColors,
                                        modifier = Modifier.testTag("chip_toggle_reference_ghost")
                                    )
                                }
                            }

                            Surface(
                                color = if (showOverlayLegend) colors.accentSoft else colors.cardSubtle,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showOverlayLegend = !showOverlayLegend }
                                    .testTag("btn_toggle_overlay_legend")
                            ) {
                                Text(
                                    text = if (showOverlayLegend) "Legend ▴" else "Legend ▾",
                                    color = if (showOverlayLegend) colors.accent else colors.mutedInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                )
                            }
                        }

                        if (showReferenceGhost && referenceGhostSpec != null) {
                            Surface(
                                color = colors.accentSoft,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Best-rep comparison • Orange/red joints differ >${thresholds.ghostAngleDiffMarginDeg.toInt()}° (largest gap ${referenceGhostSpec.maxAngleDiffDeg.toInt()}°)",
                                    color = colors.accent,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }

                        if (showOverlayLegend) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.cardSubtle)
                                    .padding(10.dp)
                                    .testTag("video_overlay_explainers"),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                OverlayLegendRow(
                                    dotColor = Color(0xFFD97706),
                                    text = "Yellow trail: bar path through the rep"
                                )
                                OverlayLegendRow(
                                    dotColor = colors.accentFill,
                                    text = "Dashed blue line: vertical balance line over mid-foot"
                                )
                                // DPT-4: the depth line is listed only when it is drawn (the phone's depth reading switched on)
                                if (squatDepthLineShown(liftType, mutedForIssue = false, thresholds = thresholds)) {
                                    OverlayLegendRow(
                                        dotColor = colors.success,
                                        text = SQUAT_DEPTH_LINE_LEGEND
                                    )
                                }
                                if (hasReferenceGhostAvailable) {
                                    OverlayLegendRow(
                                        dotColor = Color(0xFFFF7043),
                                        text = "Best-rep outline: dashed silhouette of your best rep in this set (orange/red = angle difference)"
                                    )
                                }
                                if (issueChips.isNotEmpty()) {
                                    OverlayLegendRow(
                                        dotColor = colors.danger,
                                        text = "Form-check overlay: red shows what happened, dashed green shows your starting position"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** OVL-1: the legend's line for the squat's knee-height depth line. */
internal const val SQUAT_DEPTH_LINE_LEGEND = "Squat depth line: turns green once hip passes knee height"

@Composable
private fun OverlayLegendRow(
    dotColor: Color,
    text: String
) {
    val colors = LocalFormCoachColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = text,
            color = colors.ink,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
    }
}

/** One entry in the Video tab Form checks evidence index (`M_UX4`, ADR 23). */
data class VideoIssueChip(
    val key: String,
    val title: String,
    val repsLabel: String,
    val momentLabel: String = "",
    val viewingPrompt: String = ""
)

private fun isRunningUnderRobolectric(): Boolean {
    return android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}

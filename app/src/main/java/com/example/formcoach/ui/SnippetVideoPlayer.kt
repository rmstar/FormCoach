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
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.ReferenceRepGhostSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.ui.overlay.FaultEvidenceOverlay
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
    selectionNonce: Int = 0,
    externalSeekOffsetMs: Long? = null,
    externalSeekNonce: Int = 0,
    showFormGuideInitially: Boolean = false,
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
    var showEvidenceOverlay by rememberSaveable(selectionNonce, showFormGuideInitially) {
        mutableStateOf(showFormGuideInitially)
    }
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
                    label = { Text("Ghost Rep", fontSize = 12.sp) },
                    modifier = Modifier.testTag("chip_toggle_reference_ghost")
                )
            }
            if (availableOverlaySpecs.isNotEmpty()) {
                FilterChip(
                    selected = showEvidenceOverlay,
                    onClick = { showEvidenceOverlay = !showEvidenceOverlay },
                    label = { Text("Form Guide", fontSize = 12.sp) },
                    modifier = Modifier.testTag("chip_toggle_ovl7")
                )
                if (showEvidenceOverlay) {
                    availableOverlaySpecs.forEachIndexed { idx, spec ->
                        FilterChip(
                            selected = selectedOverlayIndex == idx,
                            onClick = { onSelectOverlayIndex(idx) },
                            label = {
                                Text(
                                    text = FaultDisplayNames.titleFor(spec.faultId, spec.title),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier.testTag("chip_ovl7_issue_${idx + 1}")
                        )
                    }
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
                        liftVariant = liftVariant,
                        squatDepthMode = squatDepthMode,
                        showHudBadges = false,
                        thresholds = thresholds,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (showEvidenceOverlay && activeOverlaySpec != null) {
                    FaultEvidenceOverlay(
                        spec = activeOverlaySpec,
                        referenceFrame = referenceFrame,
                        nearSide = nearSide,
                        showFloatingTextCards = false,
                        modifier = Modifier.fillMaxSize()
                    )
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

        // Clean caption BELOW the video (never occluding the video!)
        if (showEvidenceOverlay && activeOverlaySpec != null) {
            val detailParts = buildList {
                add(FaultDisplayNames.titleFor(activeOverlaySpec.faultId, activeOverlaySpec.title))
                activeOverlaySpec.labels.firstOrNull()?.text?.takeIf { it.isNotBlank() }?.let { add(it) }
                activeOverlaySpec.arcs.firstOrNull()?.labelText?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            Text(
                text = detailParts.joinToString(" • "),
                color = Color(0xFFB0BEC5),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        if (showReferenceGhost && referenceGhostSpec != null) {
            Text(
                text = "Ghost Rep (Best Rep) • Cyan = aligned, Orange/Red = >${thresholds.ghostAngleDiffMarginDeg.toInt()}° joint angle difference (max Δ ${referenceGhostSpec.maxAngleDiffDeg.toInt()}°)",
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

private fun isRunningUnderRobolectric(): Boolean {
    return android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}

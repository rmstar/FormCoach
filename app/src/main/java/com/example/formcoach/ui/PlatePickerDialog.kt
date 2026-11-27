package com.example.formcoach.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.pipeline.AndroidVideoPlateTrackRunner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class PlateSizePreset(val label: String, val diameterCm: Double, val tag: String)

private val PLATE_SIZE_PRESETS = listOf(
    PlateSizePreset("45 cm (45 lb / bumper)", 45.0, "plate_preset_45"),
    PlateSizePreset("36 cm (35 lb)", 36.0, "plate_preset_36"),
    PlateSizePreset("30 cm (25 lb)", 30.0, "plate_preset_30"),
    PlateSizePreset("23 cm (10 lb)", 23.0, "plate_preset_23"),
    PlateSizePreset("20.5 cm (5 lb)", 20.5, "plate_preset_20")
)

/**
 * PLT-17: 100% offline 1-tap barbell plate picker. Shows an upright `OPTION_CLOSEST` mid-rep frame from the set's
 * video so the lifter can tap the plate center, match the rim ring, and pick any plate diameter (45 cm down to 5 lb).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlatePickerDialog(
    videoPath: String?,
    clipOriginRawMs: Long,
    clipDurationMs: Long,
    thresholds: ThresholdConfig,
    onDismiss: () -> Unit,
    onConfirm: (PlateAnchorBox) -> Unit
) {
    var frameBitmap by remember(videoPath) { mutableStateOf<Bitmap?>(null) }
    var anchorTimestampRawMs by remember(videoPath) {
        mutableLongStateOf(clipOriginRawMs + (clipDurationMs / 2L).coerceAtLeast(500L))
    }
    var centerXNorm by remember(videoPath) { mutableFloatStateOf(0.50f) }
    var centerYNorm by remember(videoPath) { mutableFloatStateOf(0.50f) }
    var radiusYNorm by remember(videoPath) { mutableFloatStateOf(0.075f) }
    var selectedDiameterCm by remember(videoPath) {
        mutableDoubleStateOf(
            thresholds.pltOfflineDefaultPlateDiameterCm.takeIf { it >= 10.0 } ?: thresholds.pltStandardPlateDiameterCm
        )
    }

    LaunchedEffect(videoPath, clipOriginRawMs, clipDurationMs) {
        val file = videoPath?.let(::File)?.takeIf { it.exists() && it.length() >= 1024L } ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val peakTs = AndroidVideoPlateTrackRunner.findPeakMotionAnchorRawMs(file, clipOriginRawMs)?.second
                ?: (clipOriginRawMs + (clipDurationMs / 2L).coerceAtLeast(500L))
            val bmp = AndroidVideoPlateTrackRunner.extractAnchorBitmap(file, peakTs, clipOriginRawMs)
            peakTs to bmp
        }
        anchorTimestampRawMs = loaded.first
        frameBitmap = loaded.second
    }

    DisposableEffect(videoPath) {
        onDispose {
            frameBitmap?.recycle()
            frameBitmap = null
        }
    }

    val aspectRatio = remember(frameBitmap) {
        val bmp = frameBitmap
        if (bmp != null && bmp.height > 0) {
            (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.45f, 1.8f)
        } else {
            9f / 16f
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = Color(0xFF101824),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 12.dp)
                .testTag("dialog_manual_plate_picker")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Tap the barbell plate",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
                Text(
                    text = "Tap the center of the nearest weight plate, adjust the ring to its outer rim, and pick its size. Works 100% offline.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF090E16)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .aspectRatio(aspectRatio)
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures { offset ->
                                    if (size.width > 0 && size.height > 0) {
                                        centerXNorm = (offset.x / size.width.toFloat()).coerceIn(0.05f, 0.95f)
                                        centerYNorm = (offset.y / size.height.toFloat()).coerceIn(0.05f, 0.95f)
                                    }
                                }
                            }
                            .testTag("canvas_manual_plate_frame")
                    ) {
                        val bmp = frameBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Mid-rep video frame for plate selection",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Tap to place plate ring",
                                    color = Color(0xFF64748B),
                                    fontSize = 12.sp
                                )
                            }
                        }

                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cx = centerXNorm * size.width
                            val cy = centerYNorm * size.height
                            val ry = radiusYNorm * size.height
                            drawCircle(
                                color = Color(0x3300E5FF),
                                radius = ry,
                                center = Offset(cx, cy)
                            )
                            drawCircle(
                                color = Color(0xFF00E5FF),
                                radius = ry,
                                center = Offset(cx, cy),
                                style = Stroke(width = 3.dp.toPx())
                            )
                            drawLine(
                                color = Color(0xFF00E5FF),
                                start = Offset(cx - 10.dp.toPx(), cy),
                                end = Offset(cx + 10.dp.toPx(), cy),
                                strokeWidth = 2.dp.toPx()
                            )
                            drawLine(
                                color = Color(0xFF00E5FF),
                                start = Offset(cx, cy - 10.dp.toPx()),
                                end = Offset(cx, cy + 10.dp.toPx()),
                                strokeWidth = 2.dp.toPx()
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Ring size (${(radiusYNorm * 200f).toInt()}% of frame height)",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                    Slider(
                        value = radiusYNorm,
                        onValueChange = { radiusYNorm = it },
                        valueRange = 0.025f..0.18f,
                        modifier = Modifier.testTag("slider_manual_plate_radius")
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Plate diameter",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (preset in PLATE_SIZE_PRESETS) {
                            FilterChip(
                                selected = kotlin.math.abs(selectedDiameterCm - preset.diameterCm) < 0.5,
                                onClick = { selectedDiameterCm = preset.diameterCm },
                                label = { Text(preset.label, fontSize = 12.sp) },
                                modifier = Modifier.testTag(preset.tag)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).testTag("btn_cancel_manual_plate")
                    ) {
                        Text("Cancel", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = {
                            val box = OfflinePlateSelector.buildManualAnchorBox(
                                timestampMs = anchorTimestampRawMs,
                                centerXNorm = centerXNorm.toDouble(),
                                centerYNorm = centerYNorm.toDouble(),
                                radiusYNorm = radiusYNorm.toDouble(),
                                aspectRatioWOverH = aspectRatio.toDouble(),
                                diameterCm = selectedDiameterCm,
                                thresholds = thresholds
                            )
                            onConfirm(box)
                        },
                        modifier = Modifier.weight(1f).testTag("btn_confirm_manual_plate")
                    ) {
                        Text("Measure Plate", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

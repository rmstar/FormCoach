package com.example.formcoach.core.dev

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingStatus
import com.example.formcoach.core.pose.PoseFrame
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * DEV-1: Landmark recorder file format.
 * Stores the raw and smoothed landmark stream (image + world + visibility),
 * frame timestamps, framing status, and scale to a JSON file alongside the video.
 */
@Serializable
data class RecordedLandmarkFrame(
    val rawFrame: PoseFrame,
    val smoothedFrame: PoseFrame,
    val framingStatus: FramingStatus
)

@Serializable
data class LandmarkStreamFile(
    val formatVersion: Int = 1,
    val setId: Long? = null,
    val liftType: LiftType,
    val variant: LiftVariant,
    val nearSide: BodySide,
    val scalePxPerCm: Double,
    val profileHeightCm: Double = 175.0,
    val recordingFps: Int = 30,
    val frames: List<RecordedLandmarkFrame>,
    val expectedFaultIds: List<String> = emptyList()
) {
    fun rawFrames(): List<PoseFrame> = frames.map { it.rawFrame }
    fun smoothedFrames(): List<PoseFrame> = frames.map { it.smoothedFrame }

    companion object {
        private val json = Json {
            prettyPrint = false
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun toJsonString(streamFile: LandmarkStreamFile): String =
            json.encodeToString(serializer(), streamFile)

        fun fromJsonString(jsonText: String): LandmarkStreamFile =
            json.decodeFromString(serializer(), jsonText)
    }
}

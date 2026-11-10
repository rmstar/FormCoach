# Third-Party Notices (`OSS-3`)

FormCoach uses open-source libraries strictly under **Apache-2.0**, **MIT**, or **BSD** licenses.
A Gradle verification task (`:app:checkNoAgplDependencies`) fails the build if any `AGPL` or `GPL` artifact enters the resolved runtime classpath.

## Dependencies

| Library / Artifact | License | Source / Publisher |
|---|---|---|
| Kotlin Standard Library & Coroutines (`org.jetbrains.kotlin:*`, `org.jetbrains.kotlinx:*`) | Apache-2.0 | JetBrains s.r.o. |
| kotlinx-serialization-json (`org.jetbrains.kotlinx:kotlinx-serialization-json`) | Apache-2.0 | JetBrains s.r.o. |
| AndroidX Core, Lifecycle, Activity, Compose, Material 3 (`androidx.*`) | Apache-2.0 | Google LLC / AOSP |
| AndroidX CameraX (`androidx.camera:camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-video`, `camera-view`) | Apache-2.0 | Google LLC / AOSP |
| AndroidX Media3 (`androidx.media3:media3-exoplayer`, `media3-transformer`, `media3-common`) | Apache-2.0 | Google LLC / AOSP |
| AndroidX Room (`androidx.room:room-runtime`, `room-ktx`) | Apache-2.0 | Google LLC / AOSP |
| AndroidX DataStore (`androidx.datastore:datastore-preferences`) | Apache-2.0 | Google LLC / AOSP |
| AndroidX Security Crypto (`androidx.security:security-crypto`) | Apache-2.0 | Google LLC / AOSP |
| Google MediaPipe Tasks Vision (`com.google.mediapipe:tasks-vision`) | Apache-2.0 | Google LLC |
| Square OkHttp (`com.squareup.okhttp3:okhttp`) | Apache-2.0 | Block, Inc. |
| JUnit 4 (`junit:junit` — test only) | EPL-1.0 | JUnit Team |
| Robolectric (`org.robolectric:robolectric` — test only) | MIT | Robolectric Contributors |

## Pose Landmarker Model Weights Notice
Google MediaPipe Pose Landmarker `.task` bundles (`pose_landmarker_full.task` / `pose_landmarker_heavy.task`) are distributed by Google under Apache-2.0. To run live on-device MediaPipe camera inference on physical hardware, place `pose_landmarker_full.task` in `app/src/main/assets/`. When absent (e.g., fresh clone or headless CI), FormCoach gracefully runs deterministic synthetic/recorded landmark streams (`FileFrameSource`) and local biomechanical rules without crashing (`NFR-8`, `OSS-1`).

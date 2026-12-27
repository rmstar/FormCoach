/* ==========================================================================
   FormCoach System Design — Plain-English Ground-Truth Data Model
   High-level sections use plain English with zero assumed Android or CV
   background; formulas, prompts, schemas, and clickable GitHub source links
   live inside collapsible panels.
   ========================================================================== */

window.FC_DATA = (function () {
  const GH_BASE = "https://github.com/rmstar/FormCoach/blob/main/";
  function gh(path, label) {
    const text = label || path.split("/").pop();
    return `<a href="${GH_BASE}${path}" target="_blank" rel="noopener"><code>${text}</code></a>`;
  }
  function extLink(url, label) {
    return `<a href="${url}" target="_blank" rel="noopener">${label} ↗</a>`;
  }

  /* Evergreen design metrics — no volatile test, set, or schema counts */
  const METRICS = [
    { value: "≥ 90%", label: "Core coverage gate", sub: "Enforced across pure-Kotlin unit & replay tests" },
    { value: "< 20 ms", label: "Live voice cue delay", sub: "Pre-cached clips on Pixel 9 speaker (300 ms budget)" },
    { value: "$0.07–$0.10", label: "Cloud review cost", sub: "Per set on default gemini-helium (-59% vs Carbon)", cite: 12 },
    { value: "18.8 MB/min", label: "Compact video size", sub: "4.8× smaller than default camera (9.99 MB median set)", cite: 11 },
    { value: "≤ 0.04 m/s", label: "Plate speed consistency", sub: "Offline 30 fps plate tracker vs. frame-by-frame video recheck" },
    { value: "100% offline", label: "Live coaching & DB", sub: "Zero network required while lifting; local SQLite" }
  ];

  const GLOSSARY = [
    { term: "CameraX", kind: "Android library", meaning: "Google's official Android camera library. It coordinates live screen preview, video recording, and sending frames to vision models without phone-specific camera bugs." },
    { term: "MediaPipe / BlazePose GHUM", kind: "On-device vision", meaning: `Google's Apache-2.0 neural network (${extLink("https://arxiv.org/abs/2006.10204", "paper")}) that runs locally on a phone to locate 33 body landmarks (including heels and toes) in 2D and 3D.` },
    { term: "One-Euro Filter", kind: "Signal processing", meaning: `A speed-adaptive smoothing filter (${extLink("https://doi.org/10.1145/2207676.2208639", "Casiez et al., CHI 2012")}). It heavily smooths shaky camera noise when you stand still, then opens up immediately when the barbell accelerates so fast lifts do not lag behind.` },
    { term: "PoseGlitchFilter", kind: "Tracking guard", meaning: `A 5-frame rolling-median guard in ${gh("core/src/main/kotlin/com/example/formcoach/core/pose/PoseGlitchFilter.kt")} that discards impossible one-frame skeleton jumps (like shoulders swapping below hips or wrists teleporting off the bar).` },
    { term: "D-FINE", kind: "Object detector", meaning: `An Apache-2.0 neural network (${extLink("https://arxiv.org/abs/2410.13842", "ICLR 2025")}) trained to locate round barbell weight plates in a video frame and draw a tight box around them.` },
    { term: "ONNX & ONNX Runtime", kind: "ML runtime", meaning: "ONNX is a portable file format for neural networks; ONNX Runtime is an MIT-licensed engine that executes those models directly on the phone CPU offline." },
    { term: "CIE-Lab & NCC", kind: "2D visual tracking", meaning: "Two classic computer-vision techniques written directly in pure Kotlin (no C++ OpenCV needed): CIE-Lab separates brightness from color so gym shadows don't confuse plate colors, and Normalized Cross-Correlation (NCC) slides a cropped patch of the plate's interior across a 2D search window to lock onto the exact X and Y plate center every frame." },
    { term: "Full-range BT.709 vs. TV range", kind: "Video color math", meaning: "Old broadcast TV reserved brightness values 0–15 and 236–255 as guard bands ('limited/TV range'). Modern phones record 'full-range BT.709' using the entire 0–255 scale. Decoding full-range video with TV-range math clamps dark grays 0–15 straight to pure black ('crushing blacks'), erasing the contrast between a matte-black bumper plate and a dark gym floor." },
    { term: "Room (SQLite)", kind: "Local database", meaning: "Room is Google's type-safe Android wrapper over SQLite—an embedded relational database file stored directly on the phone with no external server." },
    { term: "Robolectric", kind: "Android testing tool", meaning: "An open-source test framework that simulates Android APIs inside a standard laptop JVM so UI flows, databases, and lifecycle rules can be tested in seconds without booting a slow phone emulator." },
    { term: "SoundPool & TTS", kind: "Android audio", meaning: "On first launch, FormCoach generates short coaching voice clips once via Android's built-in Text-to-Speech (synthesizeToFile) into local WAV files and preloads them in SoundPool so playback starts in under 20 ms." },
    { term: "SSE (Server-Sent Events)", kind: "Streaming protocol", meaning: "A standard HTTP text stream that sends JSON tokens as Gemini writes them, allowing the phone to speak the opening 2-sentence summary ~9–14 s (up to 25+ s on long replies) before the full JSON finishes." },
    { term: "Keyframe vs. Exact Frame", kind: "Video decoding", meaning: "Compressed MP4 video stores full standalone pictures ('keyframes' / I-frames) roughly once per second and only pixel differences in between. Trimming on a keyframe is instant (< 1 s), whereas capturing a squat bottom still must decode forward frame-by-frame to the exact timestamp." },
    { term: "16 KB Memory Alignment", kind: "Android 15+ rule", meaning: `Modern Android devices (Android 15+) use 16 KB virtual memory pages instead of 4 KB for faster app launch and lower battery use. Native C/C++ libraries (.so files) bundled inside an app must align their segments on 16 KB boundaries or Android refuses to load them (${extLink("https://developer.android.com/guide/practices/page-sizes", "Android guide")}).` },
    { term: "Concentric vs. Eccentric", kind: "Lifting phases", meaning: "Concentric is lifting the bar against gravity as muscles shorten (standing up in a squat, pressing up, pulling off the floor). Eccentric is lowering the bar under control as muscles lengthen." },
    { term: "VBT, RPE & RIR", kind: "Training metrics", meaning: "Velocity-Based Training (VBT) measures bar speed to track fatigue. RPE (1–10 perceived effort) and RIR (Reps in Reserve) measure closeness to failure. Velocity-to-RPE curves are specific to each lifter and lift, and assume maximal lifting intent on every concentric rep." },
    { term: "LiteRT", kind: "Mobile ML runtime", meaning: `Google's lightweight on-device ML runtime (${extLink("https://ai.google.dev/edge/litert", "formerly TensorFlow Lite")}) for running compact distilled neural networks offline on phone CPUs and NPUs.` },
    { term: "Firebase AI Logic & App Check", kind: "Production auth", meaning: `Google's mobile SDK plus hardware device attestation (${extLink("https://firebase.google.com/docs/ai-logic", "docs")}) that lets public Play Store apps call Gemini without shipping raw API keys inside the APK; token usage bills the app developer's linked Cloud Blaze account.` }
  ];

  const LOOP_NODES = {
    camera: {
      title: "Camera Capture",
      loop: "Loop 1 · Live on phone",
      summary: "Films the workout from a tripod 2.5 to 4 meters away while feeding frames straight into live tracking and saving a compact silent video file for post-set review.",
      latency: "Captures 30 frames per second. Encodes directly at 2.5 Mbps (~18.8 MB/min) instead of the phone camera's ~12–16 Mbps default (~90–120 MB/min), shrinking post-set Wi-Fi upload from ~1–2 minutes down to ~8–15 seconds.",
      inputs: "Phone camera sensor (front or rear lens on a tripod).",
      outputs: "1) Live screen preview (dimmed during active lifting to save OLED battery), 2) real-time frames for body tracking, and 3) a compact, silent 720p MP4 file.",
      adrs: "ADR 2, ADR 3",
      implDetails: `Uses Android's CameraX library with three concurrent streams (Preview, ImageAnalysis YUV frames, and 720p30 H.264 MP4 VideoCapture). Overrides Android's default camera encoder bitrate (~12 Mbps at 720p / ~16 Mbps at 1080p → <code>60 s × 12 Mbps / 8 = 90 MB/min</code>) via ${extLink("https://developer.android.com/reference/androidx/camera/video/Recorder.Builder", "setTargetVideoEncodingBitRate(2_500_000)")} (<code>60 s × 2.5 Mbps / 8 = 18.75 MB/min</code>) with audio disabled. Upload time at 10–20 Mbps gym Wi-Fi: <code>(60 s × 2.5 Mbps) / 10–20 Mbps = 7.5–15 s</code> (typical 34 s median clip = ~10 MB → 4–8 s). Under Android thermal pressure (<code>PowerManager.THERMAL_STATUS_SEVERE</code>), automatically steps analysis down to 960×540 + lite pose model; at <code>CRITICAL</code>, pauses video recording while keeping live voice coaching active. Source: ${gh("app/src/main/java/com/example/formcoach/pipeline/FrameSource.kt")}, ${gh("app/src/main/java/com/example/formcoach/pipeline/ThermalMonitor.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/time/RecordingClockAligner.kt")}.`
    },
    pose: {
      title: "Body Pose Tracker",
      loop: "Loop 1 · Live on phone",
      summary: "Finds 33 body joints (including heels and toes) on live frames, filters out single-frame skeleton glitches, and smooths away shaky standing wobble without lagging fast lifts.",
      latency: "CameraX supplies 30 fps, but concurrent H.264 recording + preview + GPU pose inference takes ~55 ms/frame on Pixel 9, so CameraX's drop-oldest backpressure naturally runs live pose at ~18 fps (vs. the original 25 fps / 40 ms design target). Post-set offline replay still runs at full 30 fps.",
      inputs: "Live camera frames during the lift (or decoded frames during post-set offline replay).",
      outputs: "Smooth 2D and 3D joint positions, paired with per-joint visibility confidence scores (0–1) and with impossible one-frame skeleton jumps removed.",
      adrs: "ADR 5",
      implDetails: `Runs Google's ${extLink("https://ai.google.dev/edge/mediapipe/solutions/vision/pose_landmarker", "MediaPipe Pose Landmarker")} (${extLink("https://arxiv.org/abs/2006.10204", "33-point BlazePose GHUM")}: 9.0 MB full model by default, automatically switching to the faster 5.5 MB lite model if Android reports <code>THERMAL_STATUS_SEVERE</code>). Emits per-joint visibility scores (used downstream to block live cues whenever a rep drops below 80% visibility and to flag hidden body parts). Applies Casiez's speed-adaptive ${extLink("https://doi.org/10.1145/2207676.2208639", "One-Euro filter")} (${gh("core/src/main/kotlin/com/example/formcoach/core/pose/Smoothing.kt")}) plus a 5-frame rolling-median ${gh("core/src/main/kotlin/com/example/formcoach/core/pose/PoseGlitchFilter.kt")} that rejects impossible single-frame jumps (such as a head/hip swap or a wrist suddenly jumping more than 30% of torso length in 1 frame). Source: ${gh("app/src/main/java/com/example/formcoach/pipeline/MediaPipePoseDetector.kt")}.`
    },
    liveCoach: {
      title: "Live Voice Coach",
      loop: "Loop 1 · Live on phone",
      summary: "Counts reps aloud and speaks brief external coaching cues during rest pauses, working 100% offline with hard silence while you are actively pushing or pulling.",
      latency: "Under 20 ms from decision to speaker audio on Pixel 9—well inside the 300 ms live budget (derived from ~200–250 ms human audio reaction time so cues never bleed into a ~0.8 s lift). Uses voice clips synthesized once via Android TTS into WAV files preloaded in SoundPool.",
      inputs: "Smoothed body joint tracks, framing check results, and thumbs-down cue mutes stored in the local SQLite feedback table.",
      outputs: "Spoken rep count aloud and at most one brief external coaching cue during the pause between reps.",
      adrs: "ADR 1, ADR 13",
      implDetails: `Pre-synthesizes short cue phrases on first launch via Android <code>TextToSpeech.synthesizeToFile()</code> into cached WAV files loaded in <code>SoundPool</code> (${gh("app/src/main/java/com/example/formcoach/audio/CueAudioEngine.kt")}, &lt; 20 ms dispatch). Pressing Start arms live coaching immediately (in a replay of 53 gym sets, live coaching started on 49/53 sets versus only 9/52 on-phone sets before wiring Start directly). Between-rep cues wait until bar speed drops below <strong>8 cm/s</strong> (empirically above standing BlazePose wobble of 2–6 cm/s, lifting recognized rest pauses from 32/173 to 128/173) and require <strong>≥ 80%</strong> per-rep pose visibility (suppressing 20 noisy occluded cues across 9 side-view squats). Repeated thumbs-down ratings persisted in SQLite <code>feedback</code> mute that cue locally. Source: ${gh("core/src/main/kotlin/com/example/formcoach/core/live/LiveCoachingSession.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/state/LiftStateMachine.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/rules/RulesEngine.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/cues/CueArbiter.kt")}.`
    },
    postRep: {
      title: "Optional Post-Rep Cloud Check",
      loop: "Loop 2 · Optional (off by default)",
      summary: "An experimental between-rep cloud check triggered by rep completion (not raw pose). Sends 3–5 exact keyframes from that single rep plus its measured metrics to Gemini Flash. Kept off by default because network replies are slower than a normal rest pause.",
      latency: "Measured 2.3 s when the connection/model is already warm, 6.9 s on a cold first call, and up to 37.7 s on squat-depth checks—longer than a typical ~1.5–3 s pause between reps.",
      inputs: "Rep-completion event from the Live State Machine, 3–5 exact keyframes from that rep (setup, bottom, ascent, lockout), and that rep's measured metrics JSON.",
      outputs: "A short spoken cue ONLY if the reply arrives within 4.0 s while the lifter is STILL resting in PAUSE; if the next rep has already started, spoken audio is automatically suppressed and attached silently to the rep card.",
      adrs: "ADR 1, ADR 13",
      implDetails: `Implemented in ${gh("core/src/main/kotlin/com/example/formcoach/core/live/PostRepEnrichmentCoordinator.kt")} and ${gh("core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt")} (<code>PostRepEnrichmentContract</code>). Automatically disables itself for the rest of a set if an observed inter-rep pause is &lt; 3.0 s (touch-and-go sets), and always suppresses audio if latency &gt; 4.0 s or if <code>lifterStillInPause == false</code>. Off by default because multi-second mobile network round-trips rarely beat a 1.5–3 s rest pause, and a few keyframes still miss full-set trends.`
    },
    plate: {
      title: "Barbell Plate Tracker",
      loop: "Loop 3 · Post-set on phone (runs BEFORE cloud AI)",
      summary: "Finds the round barbell weight plate on the saved video and tracks its 2D (X and Y) motion 30 times per second to measure true bar speed, bar path, rep counts, and exact rep bottom timestamps—even when plates hide the lifter's arms.",
      latency: "On Pixel 9, D-FINE-Small FP32 session load takes 614 ms (pinning +320.8 MiB native heap in cachedSession). Each warm 3-candidate pass (4.86–5.04 s total, 1.62–1.68 s/cand) splits into 51.3–55.0% OPTION_CLOSEST decode (2.49–2.77 s: 0.59–0.83 s curr + 1.79–2.05 s ±350 ms neighbors) and 42.1–45.4% ONNX session.run() (2.12–2.20 s, 707–734 ms/cand), plus ~2% tensor/post-process. Full-clip 2D tracking on 37–42 s clips improved from 65.6–92.6 s to 27.1–47.4 s (2.22× faster across 3 clips, even 100% in Dozing mode) after M_PLT10 cut yuvImageToUprightRgb 8.68× (174.9 → 20.2 s) via bulk plane copies, cached separable 1D index tables, and 256-entry LUTs. Live Pass-2 chunk pooling caps RGB frames at 17.1 MiB (46 frames at 270×480×3, inside the < 35 MB bound); peak Java delta dropped from +66.6–86.2 MiB to +39.8–61.7 MiB (remaining churn is from per-frame FloatArrays inside BarbellPlateTracker.stepFrame; zero leak, returns to 2.4 MiB after GC).",
      inputs: "The saved workout clip (trimmed to remove long walk-in and walk-out padding before/after lifting).",
      outputs: "2D bar path, vertical bar speed (within ≤ 0.04 m/s of an independent frame-by-frame video plate-detector recheck; no physical linear transducer tested yet), rep count, and exact rep bottom timestamps staged for Loop 3's cloud photos.",
      adrs: "ADR 9 → ADR 10, ADR 18",
      implDetails: `Runs BEFORE Cloud AI Review so plate-timed rep bottoms can be decoded into crisp bottom photos for the initial Gemini call. Uses an open-source object detector (D-FINE-Small, 39.5 MiB / 41.38 MB FP32 ONNX via ONNX Runtime) on peak-motion frames first to ignore stationary rack plates (${gh("core/src/main/kotlin/com/example/formcoach/core/pose/OfflinePlateSelector.kt")}, ${gh("app/src/main/java/com/example/formcoach/pipeline/OnDevicePlateDetector.kt")}). Checks calibrated color rings for known small plates (${gh("core/src/main/kotlin/com/example/formcoach/core/pose/PlateFaceMatcher.kt")}), decodes frames using their declared full-range BT.709 color profile (${gh("core/src/main/kotlin/com/example/formcoach/core/pose/YuvToRgb.kt")}), and runs a custom 2D pure-Kotlin tracker (${gh("core/src/main/kotlin/com/example/formcoach/core/pose/BarbellPlateTracker.kt")}, ${gh("app/src/main/java/com/example/formcoach/pipeline/VideoPlateTrackRunner.kt")}) combining CIE-Lab color scoring with RGB Normalized Cross-Correlation (NCC) across a 2D search window. Once the debrief is permitted online, unrecognized on-device plates also get one box-guided Gemini visual diameter check (<strong>ADR 18</strong>, ${gh("core/src/main/kotlin/com/example/formcoach/core/gemini/PlateAnchorContract.kt")}): it never blocks pre-debrief staging, reuses early reps with zero re-tracking when the diameter matches within 2%, and re-tracks once if a non-45 cm plate is discovered. Drops speed whenever the plate clips any screen edge.`
    },
    cloudReview: {
      title: "Cloud AI Video Debrief",
      loop: "Loop 3 · Post-set cloud (25–45 s)",
      summary: "Uploads the trimmed silent video (which Gemini samples at our explicit 8 or 5 fps rate), up to 24 exact-frame photos of key moments (setup, ascent, bottom, lockout), and the phone's metrics so Gemini can catch visual-only form faults while you rest.",
      latency: "Lossless trim in < 1 s (copies compressed video packets between keyframes without re-encoding), ~4–15 s Wi-Fi upload, and ~12–20 s warm inference (median 30.6 s end-to-end across all logged phone runs) until the streamed summary starts speaking—about 9–14 s sooner (p50–p90) than waiting for full JSON.",
      inputs: "Trimmed 720p silent clip (Gemini samples at 8 fps ≤ 60 s or 5 fps for 60–90 s), up to 24 exact-frame 768 px photos selected by PhaseStillSelector, and the phone's measured rep JSON.",
      outputs: "Spoken 2-sentence summary streamed first, followed by up to 3 ranked form issues, drills, positive reinforcement, lift/variation check, and rep timestamps.",
      adrs: "ADR 6, ADR 7 → ADR 12",
      implDetails: `Calls Gemini's REST API directly via OkHttp (${gh("app/src/main/java/com/example/formcoach/gemini/GeminiClient.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt")}). Passes the full trimmed MP4 clip with ${extLink("https://ai.google.dev/gemini-api/docs/video-understanding", "videoMetadata.fps")} set explicitly to <code>8</code> (for clips ≤ 60 s) or <code>5</code> (for 60–90 s) so Gemini's server samples smoothly instead of defaulting to 1 fps. Extracts up to 24 exact-frame 768 px stills (matching Gemini's native 768×768 medium tile = 560 tokens) via <code>PhaseStillSelector</code> + <code>MediaMetadataRetriever.OPTION_CLOSEST</code>. Sends a single-copy 8,985-token system prompt with <code>cacheControl: {"mode": "OFF"}</code> to opt out of Gemini 4's 1.25× implicit cache-write surcharge, and streams summary-first Server-Sent Events (SSE).`
    },
    reconcile: {
      title: "Rep-Count Merger & Local Storage",
      loop: "Loop 3 · Post-set trust & storage",
      summary: "Merges Body, Plate, and Cloud AI rep counts with transparent priority rules so bad numbers never corrupt workout trends, then writes the finished set to the phone's local SQLite database.",
      latency: "Under 1 ms for reconciliation and local database writes. (Measured on Pixel 9: the entire offline localization + state machine + rules pass over 1,243 frames took 43 ms = 0.035 ms/frame.)",
      inputs: "Body-tracked reps, plate-tracked reps, and the cloud AI's rep count, timestamps, and lift/variation verdict.",
      outputs: "A clear trust label (Measured by Plate, Measured by Body, AI Count-Only Estimate, or Not Analyzed) saved permanently on-device with videos, joint tracks, reps, faults, cues, and AI reviews.",
      adrs: "ADR 8, ADR 11, ADR 14",
      implDetails: `Implemented in ${gh("core/src/main/kotlin/com/example/formcoach/core/gemini/RepCountReconciler.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/gemini/PlateCountAgreement.kt")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/gemini/SetTrustCheck.kt")}, and ${gh("app/src/main/java/com/example/formcoach/data/db/FormCoachDatabase.kt")}. See Section 7's expandable "Complete Merge Rules Reference" for the exact step-by-step decision tree and Section 10 for the 13-table ER diagram and per-set saved data breakdown.`
    }
  };

  const ADRS = [
    {
      num: 1,
      title: "Split Live On-Device Coaching from Post-Set Cloud Review",
      domain: "Architecture",
      status: "Accepted",
      date: "2026-11-08",
      file: "../adr/0001-hybrid-on-device-live-and-cloud-post-set-architecture.md",
      summary: "Run fast offline rules on the phone while you lift (< 300 ms budget, zero hallucinations), and run deep cloud video analysis asynchronously during the rest break.",
      context: "During a heavy lift, pushing the bar up takes 0.8 to 3 seconds. Voice guidance must arrive within 300 ms, work in basement gyms with no cell signal, and never invent advice under load. Yet MediaPipe only tracks 33 stick-figure joint dots—it has no spine landmarks along the lower back (so it cannot see lumbar rounding) and from a side camera the near leg hides the far knee (so it cannot see knees caving inward).",
      decision: "Separate the app into two independent tiers: an offline, deterministic on-device loop for live rep counting and brief voice cues, paired with an asynchronous post-set Gemini video review that catches visual-only faults while never fabricating speed or angle numbers.",
      alternatives: [
        { option: "Stream live video to Gemini Live API", reason: `Gemini Live API caps video at ~1 frame per second at 768×768 (${extLink("https://ai.google.dev/gemini-api/docs/live", "official docs")}), so a 0.8 s lift appears in 0 or 1 frame, sessions drop after ~10 minutes, and it fails completely offline.`, cite: 6 },
        { option: "Run a vision-language model directly on the phone", reason: `Current mobile multimodal models such as Gemma 4 E2B/E4B (${extLink("https://ai.google.dev/gemma/docs/gemma-4", "Google AI Edge specs")}) require ~2.5–3.7 GB of storage and ~0.7–1.7+ GB of RAM on top of camera recording, take multiple seconds per multi-image prompt (too slow live), overheat alongside 720p encoding, and have not been validated on subtle barbell faults.` },
        { option: "On-device deterministic rules only (no cloud AI)", reason: "A 33-point stick figure has no lower-back spine joints (missing lumbar rounding), cannot see side-view knee cave, and cannot write plain-English coaching summaries comparing this set against your earlier set in the same workout." }
      ],
      pros: [
        "Live cues dispatch in under 20 ms, work in airplane mode, cost $0 per frame, and cannot hallucinate during a heavy rep.",
        "Post-set cloud review finishes in ~25–45 s (warm TTFS ~12–20 s + ~5–15 s upload; median 40 s across all logged phone runs)—comfortably inside a normal 60 to 180 second rest break.",
        "Builds a clean local archive of videos, joint tracks, and AI reviews on the phone (detailed in Section 10) for future on-device ML training (ADR 15)."
      ],
      cons: [
        "Running two pipelines requires explicit merge rules when local counters and cloud AI disagree (ADR 8).",
        "Cloud reviews cost $0.14–$0.22 per set on Carbon (math: ~31k–46k input tokens × $4/1M = $0.12–$0.18, plus ~1k–2k output tokens × $20/1M = $0.02–$0.04; falls back to free rules-only summaries offline)."
      ],
      cites: [6, 12, 19]
    },
    {
      num: 2,
      title: "Pure-Kotlin Core Logic Separated from Android Hardware",
      domain: "Architecture",
      status: "Accepted",
      date: "2026-11-08",
      file: "../adr/0002-pure-kotlin-core-and-test-seam-abstractions.md",
      summary: "Keep all math, tracking rules, pricing, and merge logic in a pure-Kotlin library with ≥ 90% enforced coverage behind three clean test interfaces.",
      context: "Rep segmentation, pause timers, and multi-counter reconciliation have subtle timing edge cases. Testing them directly against live phone cameras, real system clocks, and paid cloud APIs would be slow, expensive, and flaky.",
      decision: `Isolate all geometry, smoothing, state machines, plate-tracking math, VBT analytics, and API contracts inside a zero-Android Kotlin module (<code>:core</code>, enforcing ≥ 90% line coverage). Wrap camera frames, clocks, and Gemini network calls behind three clean interfaces: ${gh("app/src/main/java/com/example/formcoach/pipeline/FrameSource.kt", "FrameSource")}, ${gh("core/src/main/kotlin/com/example/formcoach/core/time/Clock.kt", "Clock")}, and ${gh("app/src/main/java/com/example/formcoach/gemini/GeminiClient.kt", "GeminiClient")}.`,
      alternatives: [
        { option: "Put all logic in one Android module with mocks", reason: "Slows down every math test via Android emulators or Robolectric (a JVM simulator of Android APIs) and encourages mocking away the very pipeline under test." },
        { option: "Write the math core in C++ (Android NDK)", reason: "Adds JNI glue code and native packaging risk for algorithms already measured at 43 ms for 1,243 frames (~0.035 ms/frame on Pixel 9) in pure Kotlin.", cite: 10 }
      ],
      pros: [
        "Hundreds of pure-Kotlin unit tests run in seconds on a laptop JVM without booting an Android emulator.",
        "A growing corpus of real gym recordings replays deterministically through production logic as an automated regression gate.",
        "Moving to Firebase AI Logic later (removing user-managed API keys and adding Play Integrity device attestation for public Play Store security) requires editing only one class behind GeminiClient."
      ],
      cons: [
        "Hardware behaviors (camera streams, GPU shaders, Bluetooth audio) still need automated Android emulator/device instrumentation tests (2 E2E suites in androidTest) plus physical Pixel hardware checks.",
        "Image math receives plain byte/int arrays rather than Android Bitmaps, requiring thin adapters."
      ],
      cites: []
    },
    {
      num: 3,
      title: "Single Raw-Recording Clock, Upload-Sized Recording & Instant Trim",
      domain: "Video & Time",
      status: "Accepted",
      date: "2026-11-08",
      file: "../adr/0003-canonical-raw-time-base-and-upload-format-recording.md",
      summary: "Save every timestamp relative to the original video's start, film directly at compact 720p (4.8× smaller files), trim instantly without re-encoding, and keep a 24-hour untrimmed safety copy.",
      context: "A solo lifter walks 5 to 90 seconds to and from the tripod. If timestamps are saved relative to a trimmed clip, re-trimming breaks every stored rep, cue, and freeze-frame. Meanwhile, phone cameras default to ~12–16 Mbps video (at 12–16 Mbps, 60 s = 60 × 12–16 / 8 = 90–120 MB/min), creating over a minute of upload wait unless shrunk afterward on the phone (+6–30 s extra re-encoding delay: 1,800 frames / 60–300 fps mobile encoder throughput).",
      decision: "Step 1: subtract Android's ~0.24 s camera startup lag so live pose timestamps match video frame 0. Step 2: store EVERY timestamp in the database in original raw-recording time (0 s = start of recording), converting to trimmed-clip time only at the moment we send JSON to Gemini or extract a highlight still. Step 3: record directly at 720p30 / 2.5 Mbps with audio off, trim losslessly on keyframes (< 1 s), and keep the full untrimmed original file for 24 hours.",
      alternatives: [
        { option: "Store timestamps relative to the trimmed clip", reason: "Re-trimming or recovering a cut-off rep invalidates every stored timestamp, overlay, and cue log." },
        { option: "Upload default 1080p (~16 Mbps) directly", reason: "120 MB/min takes 48–192 s to upload on 5–20 Mbps gym Wi-Fi with zero quality gain at Gemini's low-resolution video tier.", cite: 8 },
        { option: "Record 1080p and shrink on-device afterward", reason: "Re-encoding 1,800 frames (60 s × 30 fps) at typical mobile Media3 hardware speeds (~60–300 fps) adds 6–30 s of extra delay and phone heat right before upload starts.", cite: 11 }
      ],
      pros: [
        "Walk-ins of 0 s, 15 s, or 90 s produce identical rep timestamps and freeze-frames.",
        "Compact file math: (60 s × 2.5 Mbps) / 8 = 18.75 MB (median real set is 34 s = ~10 MB), uploading in ~8–15 s on 10–20 Mbps gym Wi-Fi (150 Mb / 10–20 Mbps = 7.5–15 s).",
        "When an early bug accidentally trimmed off the final rep of a paused deadlift, keeping the full untrimmed recording for 24 hours let us recover and re-measure all 3 reps cleanly without refilming."
      ],
      cons: [
        "Lossless trimming can only cut on full video keyframes (~every 1 s), so the saved clip may include up to 1 extra second before the requested start; downstream readers simply subtract the saved trim offset.",
        "During the first 24 hours, storing BOTH the trimmed clip (~18.8 MB/min) AND the full untrimmed backup (~18.8 MB/min) side-by-side uses ~37.5–38 MB/min until the backup auto-deletes, and required deleting both files together so deleted sets never resurrect."
      ],
      cites: [8, 11]
    },
    {
      num: 4,
      title: "Local-Only Prototype Storage & Encrypted User API Key",
      domain: "Storage & Roadmap",
      status: "Accepted",
      date: "2026-11-08",
      file: "../adr/0004-local-only-v1-storage-and-user-supplied-api-key.md",
      summary: "No backend server, accounts, or analytics in v1; all data stays on the phone with the user's Gemini key encrypted in Android Keystore.",
      context: "Gym videos are private, basement gyms have spotty reception, and building user accounts and cloud servers slows early prototyping before coaching accuracy is proven.",
      decision: "Keep v1 strictly local-only (SQLite database, local preferences, app-private videos, zero telemetry SDKs). Store the user's Gemini key in Android Keystore-backed EncryptedSharedPreferences, strip audio before upload, honor Wi-Fi upload rules, and document Firebase AI Logic + App Check for public Play Store release.",
      alternatives: [
        { option: "Build a custom cloud backend with user accounts", reason: "Adds auth, video egress, privacy compliance, and server ops before validating core coaching accuracy." },
        { option: "Embed a shared API key in the app build", reason: "Easily extracted from the app binary and violates open-source security practices." }
      ],
      pros: [
        "Anyone can clone, build, and run the entire automated test suite with zero secrets or cloud setup.",
        "Complete privacy and full local ownership of videos, joint tracks, and feedback labels."
      ],
      cons: [
        "Public Play Store release requires migrating GeminiClient to Firebase AI Logic + App Check (using Play Integrity hardware checks so only genuine app installs call Gemini, billed to the developer's Firebase Blaze account and funded via subscriptions or usage quotas).",
        "Single-device storage makes safe database migrations (ADR 11) essential."
      ],
      cites: [20]
    },
    {
      num: 5,
      title: "MediaPipe BlazePose (33 Joints) as the On-Device Pose Engine",
      domain: "On-Device Vision",
      status: "Accepted",
      date: "2026-11-08",
      file: "../adr/0005-mediapipe-pose-landmarker-as-on-device-pose-backend.md",
      summary: "Apache-2.0 33-joint mobile pose model chosen because it tracks heels and toes, outputs 2D + 3D coordinates, and swaps cleanly to a lighter model when the phone heats up.",
      context: "Checking balance over midfoot and heel lift requires knowing where the lifter's heels and toes are, not just their ankles. The pose engine must also run smoothly on mobile GPUs under permissive open-source licenses.",
      decision: "Use Google's MediaPipe Pose Landmarker (33-point BlazePose model) with a lighter fallback model under severe heat, protected downstream by One-Euro smoothing and single-frame glitch filtering.",
      alternatives: [
        { option: "YOLO11-pose", reason: "Tracks only 17 joints (no heels or toes), 2D only, and uses a copyleft AGPL-3.0 license blocked by our license gate." },
        { option: "MoveNet (Lightning / Thunder)", reason: "Faster on phones (> 30 fps), but tracks only 17 joints—omitting heels, toes, and fingers—and outputs 2D only." },
        { option: "RTMPose", reason: "Strong 2D accuracy, but lacks a first-party Android SDK and native 3D coordinates." },
        { option: "ViTPose / Sapiens", reason: "Massive server-grade models (0.3B to 5B parameters) far too heavy for a smartphone." }
      ],
      pros: [
        "Permissive Apache-2.0 Android SDK with GPU acceleration, 33 joints including feet, and Android 15+ 16 KB memory page alignment (required so modern Android devices can load native .so binaries).",
        "One shared joint format works for both live camera streams and post-set offline replay."
      ],
      cons: [
        "Averages ~18 fps live on Pixel 9 under full triple-stream load versus the 25 fps design target (40 ms period chosen for smooth fast-rep tracking; at ~18 fps / 55 ms, live counting remains reliable and post-set replay still runs at full 30 fps).",
        "Plates hiding wrists and hips from a side camera is a physical occlusion problem shared by ALL pose models (MoveNet, YOLO, RTMPose too). Additionally, BlazePose tends to place its hip dot on the shorts waistband—7 to 19 cm higher than the real hip crease—making deep squats look shallow (driving ADR 10 & ADR 13)."
      ],
      cites: [1, 7, 10]
    },
    {
      num: 6,
      title: "Explicit Video Frame Rate (8/5 fps) & Exact-Frame Phase Photos",
      domain: "Cloud AI & Cost",
      status: "Accepted",
      date: "2026-11-09",
      file: "../adr/0006-explicit-video-fps-and-exact-frame-phase-stills-via-rest.md",
      summary: "Send the trimmed video directly to Gemini's REST API with an explicit 8 or 5 fps sampling rate, attach up to 24 sharp exact-frame photos of key moments, and stream the spoken summary first.",
      context: `Gemini silently samples uploaded video at just 1 frame per second unless told otherwise (${extLink("https://ai.google.dev/gemini-api/docs/video-understanding", "official video docs")}), missing 150–400 ms barbell faults. Meanwhile, high-resolution video costs 4× as many tokens: at 8 fps for 60 s, <code>480 frames × 280 tok = 134,400 video tokens</code> ($0.54 input alone on Carbon at $4/1M) versus <code>480 × 70 = 33,600 tokens</code> ($0.13) at low resolution. Also, cheap nearest-keyframe snapshots snap backward to the nearest 1-second video keyframe (up to ±500 ms early), often capturing the lifter mid-descent instead of at the bottom.`,
      decision: "Call Gemini's REST endpoint directly: upload the trimmed MP4 clip and pass videoMetadata.fps explicitly so Gemini's servers sample at 8 fps (clips ≤ 60 s) or 5 fps (60–90 s) at low resolution; attach up to 24 crisp 768 px photos decoded at exact moments (4 per rep for a 6-rep set: setup, early ascent, bottom, lockout—always prioritizing rep bottoms first); and stream the summary field first via SSE. (Note: across 134 measured gym sets, 0 active rep spans exceeded 60 s [max 55.7 s] and only 8/149 trimmed clips exceeded 60 s due to setup padding—so almost every set gets 8 fps.)",
      alternatives: [
        { option: "Standard client SDK with default 1 fps", reason: "Silently drops to 1 fps (missing bounce and early hip rise) and lags REST support for new fields like cacheControl.", cite: 5 },
        { option: "High-resolution video without separate still photos", reason: "Math: 480 frames × 280 tok = 134,400 video tokens = $0.54 input on Carbon (~3× pricier than 33,600 low-res video tokens [$0.13] + 24 medium stills [13,440 tok = $0.054] = $0.188 total).", cite: [5, 12] },
        { option: "Fast keyframe snapshots (OPTION_CLOSEST_SYNC)", reason: "Jumps directly to the nearest 1-second I-frame without decoding frames in between—fast, but up to ±500 ms off the true squat bottom.", cite: 9 }
      ],
      pros: [
        "Input token math stays lean at 31k–55k tokens: e.g. a 35–45 s clip at 8 fps (20k–25k video tok) + 12–24 stills at 560 tok (6.7k–13.4k) + 9k system prompt + 2.4k set JSON ≈ 38k–50k tokens.",
        "Streaming the summary first starts speaking ~9–14 s sooner (p50–p90 across 156 logged Carbon reviews; up to 25+ s on detailed multi-issue JSON replies) than waiting for the complete JSON.",
        "Exact bottom photos (768 px matches Gemini's native 768×768 medium tile = 560 tokens) caught 5/5 clearly-high side squats with 0/24 false alarms on parallel sets."
      ],
      cons: [
        "Direct REST JSON builders and stream parsers require strict contract tests.",
        "20–24 medium stills cost 11,200–13,440 tokens × $4/1M = $0.045–$0.054 per Carbon review, and exact-frame decoding reads forward from the previous keyframe (tens of ms per photo instead of instant jump).",
        "Even on a crisp bottom photo, on-device BlazePose still suffers waistband hip bias—which is why Gemini judges visual depth until Stage 4 trains a dedicated on-device classifier."
      ],
      cites: [5, 9, 12]
    },
    {
      num: 7,
      title: "Duplicated Prompt Prefix for Implicit Context Caching",
      domain: "Cloud AI & Cost",
      status: "Superseded",
      supersededBy: 12,
      date: "2026-11-10",
      file: "../adr/0007-duplicated-static-coaching-prefix-for-implicit-caching.md",
      summary: "Early design that repeated coaching rules twice and padded 18 copies of a worked example (~29.3k tokens) trying to trigger automatic cache discounts; replaced by ADR 12 after production logs proved it wasted tokens.",
      context: `Early pricing estimates assumed Gemini's automatic implicit caching (${extLink("https://ai.google.dev/gemini-api/docs/caching", "up to 95% read discount")} on repeated prefixes above 6,144 tokens) would fire across sets in a workout.`,
      decision: "Pad the coaching instructions with 18 identical copies of a worked example (mistakenly trying to clear the 6,144-token cache floor—even though the single copy was already ~8,985 tokens) and place that entire block in both systemInstruction and the opening user turn.",
      alternatives: [
        { option: `Explicit Context Caching API (${extLink("https://ai.google.dev/gemini-api/docs/caching", "docs")})`, reason: "Requires server-side cache lifecycle management (create/refresh/TTL) plus hourly cache storage fees.", cite: 21 }
      ],
      pros: [
        "Confirmed cache discounts only during identical back-to-back test retries (2 of 5 identical probes)."
      ],
      cons: [
        "Disproved in real workouts: only 2 of 107 live reviews (both exact retries) and 0 of 173 distinct study calls received a cached token—because every real set appends a different video and JSON payload, and Gemini's implicit cache did not reuse prefixes across varying video requests (0/5 varied probes).",
        "Wasted ~20,400 input tokens per review (14,538 tokens from duplicating the coaching text in two places + 5,755 tokens from the 17 redundant example copies ≈ $0.082 wasted per Carbon review).",
        "Exposed every unique video set to Gemini 4's 1.25× implicit cache-write surcharge (a 25% input-token fee charged whenever Google writes a new uncached prefix into its automatic cache)."
      ],
      cites: [12, 21]
    },
    {
      num: 8,
      title: "Three-Counter Rep Reconciliation & Precision-over-Recall Gate",
      domain: "Coaching & Trust",
      status: "Accepted",
      date: "2026-11-22",
      file: "../adr/0008-three-counter-rep-reconciliation-and-precision-over-recall-gate.md",
      summary: "Transparent priority rules merging Body Pose (joints/live counts), Plate Tracking (true 2D bar path/speed/occlusion-proof counts), and Cloud AI (visual faults/count verification), refusing to publish bad speeds.",
      context: "Each of our three data sources measures different things and fails differently: (1) Body Pose measures 33 joints and counts live reps, but fails when plates hide the lifter; (2) Plate Tracking measures true 2D bar path, bar speed, and counts even behind occlusion, but can miscount when filmed straight from behind; (3) Cloud AI checks visual-only form faults, lift type, and counts reps from video, but occasionally miscounts fast touch-and-go reps. Naive early rules let a lone AI or plate mistake erase clean sets.",
      decision: "Apply 5 ordered rules (see Section 7 for the full interactive rule list): (1) Wrong lift overrides everything and triggers re-analysis; (2) Protect any phone rep overlapped by AI's own rep timestamps (only remove walk-outs/empty stand-ups the AI explicitly excludes); (3) Fall back from Body to count-only AI only when ≥ 2 AI reps fall outside the phone's tracked time span; (4) Accept Plate Tracking as primary speed/count sensor UNLESS an automatic plate count stands alone against agreeing Body + AI (manual hand-picked plates always win); (5) Suppress speed/ROM whenever visibility fails or the plate clips a frame edge.",
      alternatives: [
        { option: "Always trust the cloud AI rep count", reason: "AI occasionally miscounts fast sets and once returned 0 on an 8-rep bench set, erasing valid measured speeds." },
        { option: "Always trust automatic plate tracking over body tracking", reason: "When filming straight from behind, an edge-on plate glitch (4 vs 6 reps) overwrote agreeing Body + AI counts." },
        { option: "Show partial bar speeds from occluded reps", reason: "Pollutes long-term speed and fatigue charts with inaccurate outliers.", cite: [14, 15] }
      ],
      pros: [
        "Lifted combined rep accuracy on a 71-set confirmed real-gym benchmark from 60/71 to 65/71 with zero regressions (and 66/71 after fixing mid-descent false failed-rep detection and rear-view squat trim islands in M_TRIM3).",
        "Cleanly drops trailing walk-outs and empty-handed stand-ups while keeping velocity trends trustworthy.",
        "Tags every set with its exact measurement source (Plate, Body, AI Count-Only, or Not Analyzed)."
      ],
      cons: [
        "Stateful across re-analysis and re-measurement, requiring guards so failed cloud retries never overwrite valid local plate tracks.",
        "Open architectural caveat: because the v1 AI prompt includes the phone's summary JSON to anchor timestamps, Body and AI counts are not fully independent (testing blind vs. measurement-guided prompts is a planned follow-up once Stage 1 human labels are done)."
      ],
      cites: []
    },
    {
      num: 9,
      title: "Cloud-Anchored Barbell Plate Tracking for Bar Speed",
      domain: "On-Device Vision",
      status: "Superseded",
      supersededBy: 10,
      date: "2026-11-23",
      file: "../adr/0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md",
      summary: "Proved tracking the barbell plate directly beats wrist-based bar speed (≤ 0.04 m/s consistency vs -30% to +61% body error), using the plate for speed, 2D bar path, and occluded rep counts; superseded by offline detection in ADR 10.",
      context: "Body tracking estimates bar speed from the lifter's wrists, which failed badly across 38 real gym sets (-30% to +61% error; 23/38 sets > 15% off) for two simple reasons: (1) wrists bend, rotate, and hide behind plates instead of moving rigidly with the bar, and (2) the camera sees the closer barbell plate bigger than the lifter's body behind it, so calibrating distance from the lifter's height distorts bar speed. By contrast, a barbell weight plate is rigid, fixed directly to the bar, and has a known physical diameter (45 cm for standard Olympic bumpers, or calibrated smaller diameters—handled in ADR 10). Plate tracking serves three roles that complement Body Pose: accurate bar speed, true 2D bar path (horizontal + vertical), and occlusion-proof rep counting.",
      decision: "Initially (before ADR 10's offline neural detector), send one still frame to Gemini Flash to draw a starting box around the moving plate, then run our own 2D computer-vision tracker written from scratch in pure Kotlin (CIE-Lab color likelihood + Normalized Cross-Correlation template matching across a 2D X/Y search window, streaming one frame at a time with an analytical ~35 MB RAM buffer cap—no C++ OpenCV needed) using the plate's diameter as the physical ruler.",
      alternatives: [
        { option: "Native C++ OpenCV visual tracker", reason: "Adds 30–60 MB of native C++ binaries and packaging risk for 2D template/color tracking that our pure-Kotlin CV tracker handles cleanly at 30 fps.", cite: 10 },
        { option: "Keep estimating bar speed from body wrists", reason: "23 of 38 sets exceeded 15% speed error—too inaccurate for Velocity-Based Training.", cite: [14, 15] }
      ],
      pros: [
        "Matched an independent frame-by-frame video plate-detector recheck within ≤ 0.04 m/s across black, red, yellow, blue, and green plates (plate diameter—not color—governs scale accuracy, once dark-plate video decoding was fixed in ADR 10; physical linear-transducer validation remains a follow-up).",
        "Provided 2D horizontal/vertical bar paths and recovered rep counts on heavily occluded sets where body pose saw 0 reps."
      ],
      cons: [
        "Required internet access and a cloud API call just to locate the initial plate box (replaced by offline D-FINE detection in ADR 10).",
        "Could not run ahead of the first AI debrief to supply accurate plate-timed bottom photos."
      ],
      cites: [14, 15]
    },
    {
      num: 10,
      title: "Offline-First D-FINE ONNX Plate Tracking, Visual Sizing & Safety Guards",
      domain: "On-Device Vision",
      status: "Accepted",
      date: "2026-11-25",
      file: "../adr/0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md",
      summary: "Replaces cloud plate detection with an offline on-phone D-FINE detector, calibrated small-plate matching, proper full-range video color decoding, edge-clip guards, and local bar-travel sanity warnings.",
      context: `Gym use surfaced six hard edge cases:<ol style="margin:6px 0 0;padding-left:18px;"><li>Needing 100% offline bar speed before any cloud upload.</li><li>Ignoring stationary spare plates sitting on the squat rack.</li><li>Sizing smaller non-45 cm plates without forcing manual input on every set.</li><li>Stopping dark black plates from 'crushing' into pure black (losing all contrast against dark gym mats due to mismatched TV-range vs. full-range video color math).</li><li>Catching overhead-press plates leaving the top of the video frame.</li><li>Spotting bad plate picks locally without asking Gemini—because sending the phone's bad bar-travel numbers inside the prompt biased Gemini into simply echoing those wrong numbers on 3 of 10 test sets.</li></ol>`,
      decision: "Run an Apache-2.0 D-FINE-Small detector offline via ONNX Runtime on peak-motion frames first (D-FINE generalizes to ANY round barbell plate regardless of brand, color, or diameter). Assume 45 cm Olympic plates by default, visually recognize calibrated small plates (currently 20.5 cm blue 5 lb and 17.0 cm green 2.5 lb; other unknown small diameters fall back to 45 cm + a 1-tap manual diameter picker—generalizable small-plate sizing is an open follow-up). Decode video using its declared full-range BT.709 color space; hide speed if the plate touches within 1.5 px of a screen edge for 3+ frames; and warn locally if bar travel differs > 25% from the median of ≥ 3 prior sets of the same lift (empirically, all 40 valid sets stayed within 14.7%, so 25% caught 5/7 historical errors with 0 false alarms while ≥ 3 prior sets prevents one outlier from skewing the median).",
      alternatives: [
        { option: "Compressed INT8 D-FINE model (11.9 MB)", reason: "Benchmarked on Mac CPU via ONNX Runtime and rejected: detection confidence collapsed from 0.47 to 0.25 and per-frame inference time actually slowed down from 58 ms to 88 ms per frame.", cite: 3 },
        { option: "Infer plate size from the lifter's standing height", reason: "Camera perspective made 45 cm plates read anywhere from 34 to 84 cm and 20.5 cm plates read 21 to 30 cm." },
        { option: "Use the 5 cm Olympic bar sleeve as a visual ruler", reason: "Only 2 of 13 test sets landed within 10% of true plate size due to motion blur and angled camera views." },
        { option: "Ask the lifter to type plate diameter before every set", reason: "Too much friction between gym sets; kept only as an optional 1-tap post-set repair picker." },
        { option: "Ask cloud AI to double-check suspicious bar travel", reason: "Because the prompt carried the phone's measurements, Gemini echoed the phone's wrong travel numbers on 3 of 10 test sets." }
      ],
      pros: [
        "100% offline detection on Pixel 9 (614 ms cold session load; warm 1.29–1.68 s/candidate across 2026-12-25/26 runs, splitting 51–55% OPTION_CLOSEST decode and 42–45% ONNX session.run() at 707–734 ms/cand), staging plate-timed bottom photos before the first cloud review.",
        "Fixing dark-video color decoding restored black-plate deadlift tracking (4→6 counted reps at 100% lock), and raising the close-up plate width limit from 34% to 38% rescued 10/10 close-up bumper sets.",
        "Matched 8/10 calibrated blue 5 lb plates with 0 false positives across 1,000+ negative boxes; caught 3/3 edge-clipped overhead presses with 0/30 false alarms."
      ],
      cons: [
        "Adds 39.5 MiB (41.38 MB) of model weights plus ONNX Runtime to the app package, and caching the ALL_OPT FP32 session pins ~328 MiB native heap (+320.8 MiB above idle; +221.5 MiB PSS) for the process lifetime.",
        "Automatic small-plate diameter recognition currently covers only calibrated blue 20.5 cm / green 17.0 cm plates (unknown small cast-iron or other diameters still track cleanly in pixels, but need 1-tap manual diameter entry for exact cm/s speed).",
        "The automatic detector sometimes draws its box 2–14% wider than the plate's true painted rim, which shrinks the pixel-to-cm scale slightly and makes automatic speeds read ~5–6% lower than a tight hand-picked rim."
      ],
      cites: [3, 4]
    },
    {
      num: 11,
      title: "Safe Non-Destructive Database Upgrades Locked Against Downgrades",
      domain: "Storage & Roadmap",
      status: "Accepted",
      date: "2026-12-11",
      file: "../adr/0011-non-destructive-room-migrations-locked-to-version-code.md",
      summary: "Never wipe local workout history on schema updates: write explicit idempotent SQL migrations and block accidental installation of older app builds over newer data.",
      context: "All real workout sets, rep measurements, AI reviews, and human labels live solely on the phone inside Android Room (Google's type-safe database library over SQLite). Early prototype builds allowed Room to wipe and recreate the database on version mismatch, risking total loss of months of history on an accidental older APK install.",
      decision: "Remove all destructive database fallbacks so schema mismatches fail loudly; maintain explicit idempotent SQL migrations tested on real DB backups; and keep Android's integer app version (versionCode) at or above the database schema version so Android blocks accidental downgrades.",
      alternatives: [
        { option: "Allow automatic wipe-and-recreate during development", reason: "One accidental older APK sideload silently erases months of training history and evaluation data." }
      ],
      pros: [
        "Zero silent history loss across all schema upgrades to date.",
        "Every sequential migration step is explicit and verified by automated Robolectric migration tests."
      ],
      cons: [
        "Every schema addition requires writing a tested SQL migration and bumping the app version code together."
      ],
      cites: []
    },
    {
      num: 12,
      title: "Single-Copy System Prompt & Cache-Write Opt-Out",
      domain: "Cloud AI & Cost",
      status: "Accepted",
      date: "2026-12-12",
      file: "../adr/0012-single-copy-system-prompt-and-cache-write-opt-out.md",
      summary: "Replaces ADR 7: sends coaching rules once (8,985 vs 29,300 tokens, cutting ~30% of input cost), opts out of Gemini 4's 1.25× implicit cache-write surcharge, and keeps pricing aligned with Google's latest rates.",
      context: "Live logs proved ADR 7's 29.3k duplicated prompt almost never hit the cache (2/107 live reviews). Meanwhile, Google doubled Carbon's standard pricing ($2→$4 per 1M input tokens) and introduced a 1.25× input surcharge on implicit cache writes for Gemini 4 models unless requests opt out.",
      decision: "Send the full coaching specification and a single worked example once in systemInstruction, pass cacheControl: {mode: 'OFF'} on every request, attach at most one same-day prior set (giving the AI concise continuity—whether you fixed the cue from your last set—without bloating tokens across the whole workout), and update the cost estimator to match Google's latest rates.",
      alternatives: [
        { option: "Keep ADR 7's duplicated prompt", reason: "Guaranteed ~$0.082 wasted per Carbon review plus an extra 25% implicit cache-write surcharge on every unique video set.", cite: 21 },
        { option: "Switch default reviews immediately to untuned Flash", reason: "Untuned Flash failed occluded rep counting (2/8) and mixed up fault IDs across lifts; newer mid-tier models like Gemini Helium ($1.50/$7.50) are queued for live benchmarking as a follow-up." }
      ],
      pros: [
        "Cuts ~20,400 input tokens per review (~$0.08 saved per Carbon set, dropping real reviews to $0.14–$0.20) without deleting a single coaching rule.",
        "Verified live on Gemini's endpoint (HTTP 200 accepted; HTTP 400 on invalid mode), avoiding the 1.25× cache-write surcharge.",
        "Updated cost estimator fixed ledger under-reporting after Google's rate hike (legacy pre-hike price entries stored on-device can be simplified to latest-only in a follow-up)."
      ],
      cons: [
        "Model pricing rates are compiled into the app and must be refreshed whenever Google changes API pricing."
      ],
      cites: [12, 21]
    },
    {
      num: 13,
      title: "Turn Off Noisy On-Device Squat Depth, Heel & Lockout Rules",
      domain: "Coaching & Trust",
      status: "Accepted",
      date: "2026-12-17",
      file: "../adr/0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md",
      summary: "Deliberate stopgap preferring silence over false alarms: turn off three false-positive on-device squat rules by default ('not measured'), delegate depth visually to side-view AI, and require 80% pose visibility before speaking live cues.",
      context: "In real gym tests, BlazePose placed the hip dot on the shorts waistband (7–19 cm too high), flagging 37 of 41 good squats as shallow—and passing those bad numbers in the AI prompt biased Gemini into echoing false criticism (highlighting a broader architectural risk: AI reviews should stay independent of untrusted phone measurements). Foot joints drifted onto shins (17/162 false rest alarms) and knee lockout angles falsely triggered on 43/171 reps.",
      decision: "As a deliberate stopgap until Stage 4 trains an image-based on-device classifier (ADR 15), turn off on-device squat depth, heel-lift, and soft-lockout rules by default via Settings switches (showing 'not measured'), withhold phone depth/heel/lockout judgments from Gemini while attaching exact bottom photos, require ≥ 80% per-rep pose visibility for live cues, and auto-mute cues a lifter repeatedly thumbs-down.",
      alternatives: [
        { option: "Subtract a fixed centimeter offset from the estimated hip", reason: "The waistband offset ranged from 7 to 19 cm across shorts, camera height, and stance—no constant is safe." },
        { option: "Run BlazePose on the crisp exact bottom photo", reason: "Even on a sharp bottom photo, BlazePose still places its hip landmark on the shorts waistband (+7–19 cm high); a true on-device fix needs a dedicated keyframe classifier trained on labelled bottom photos (Stage 4)." },
        { option: "Run a fast cloud photo check for depth between reps", reason: "Measured 2.7 to 37.7 s round-trips (too slow for the 1.5 s pause) and fell short on accuracy." },
        { option: "Compare standing knee angle relative to rep 1 (≥ 8°)", reason: "Missed both deliberate bent-knee squats filmed from behind (+0.21°, -2.29°)." }
      ],
      pros: [
        "Eliminated 100% of false spoken 'Sit deeper', 'Heels down', and 'Stand tall' cues.",
        "Withholding bad phone depth numbers let unbiased side-view AI catch 5/5 clearly high reps with 0/24 false highs on parallel squats.",
        "Per-rep 80% visibility gate cut noisy side-squat live cues from 72 down to 47."
      ],
      cons: [
        "This is a stopgap, not a permanent on-device fix: there is no live spoken depth cue during squats and no automated depth verdict when filming straight from behind until Stage 4.",
        "Borderline slightly-high reps still prefer silence at default LOW thinking (1/6 caught vs 6/6 at MEDIUM thinking)."
      ],
      cites: []
    },
    {
      num: 14,
      title: "Require Two Matching AI Sets Before Switching Squat Variation",
      domain: "Coaching & Trust",
      status: "Accepted",
      date: "2026-12-18",
      file: "../adr/0014-two-set-ai-confirmation-for-squat-variation-tagging.md",
      summary: "Let Gemini identify your squat variation automatically unless you manually picked one—but wait for 2 consecutive matching sets before auto-switching so a one-off AI mistake never corrupts your trend history.",
      context: "History and bar-speed trends group strictly by lift variation so a normal High Bar squat is never mixed with a Safety Squat Bar (SSB) or Box Squat. On-device guessing scored 0/9 on box squats and 1/9 (+2 false alarms) on SSB—and sending a false SSB guess primed Gemini to hallucinate specialty-bar faults on a straight bar.",
      decision: "Simple rule: if you manually pick a squat variation, we honor it. Otherwise, we turn off on-device guessing and ask Gemini to identify the variation from video—automatically switching your workout (and updating set 1) only after TWO consecutive squat sets within 60 minutes get the same AI verdict. If you only do a single set of a specialty squat, we show a 1-tap 'Switch to Box Squat / SSB' card on the Review screen instead of auto-switching.",
      alternatives: [
        { option: "Switch variation immediately on a single AI verdict", reason: "Gemini occasionally mistakes a nearby rack/bench for a squat box (1/3) or swaps High Bar and Low Bar (8/9 on one view); auto-switching on 1 set silently splits a single High Bar workout across different trend buckets." },
        { option: "Force the lifter to pick variation manually before every set", reason: "Adds repetitive gym setup friction during multi-set workouts." }
      ],
      pros: [
        "Replaying 47 saved squats gave 0 false auto-switches and confirmed/backfilled 8/8 multi-set Box SSB workouts.",
        "Stopped priming-induced specialty-bar hallucinations in AI debriefs."
      ],
      cons: [
        "If you perform only 1 standalone set of a specialty squat without selecting it first, you need one tap on the Review card to retag it—an intentional safeguard against occasional single-set AI mix-ups."
      ],
      cites: []
    },
    {
      num: 15,
      title: "Four-Stage Roadmap from Cloud Flagship to On-Device AI Review",
      domain: "Storage & Roadmap",
      status: "Accepted",
      date: "2026-11-29",
      file: "../adr/0015-four-stage-roadmap-to-distilled-on-device-form-review.md",
      summary: "Move off expensive cloud reviews only with human-checked proof: (1) label 14 benchmark sets, (2) harden offline tracking, (3) fine-tune a cheaper model at ~300 sets, (4) distill tiny on-device LiteRT models.",
      context: "Flagship cloud reviews (Carbon) cost $0.14–$0.22 per set and require internet access. We also tested Neon (100% rep counts on 26/26 runs, 14% cheaper than Carbon, but slower and hit 'busy' rejections on 13/36 calls), and newer fast tiers like Gemini Helium ($1.50/$7.50) are queued for live testing—see Section 4 for the full model comparison. Switching early without human-verified fault labels risks baking model mistakes into the product.",
      decision: "Follow four strictly gated stages: (1) collect blind human per-rep fault labels on 14 benchmark sets; (2) finish hardening offline counting, plate tracking, and clean data capture; (3) once ~300 labelled sets accumulate (matching Google's supervised fine-tuning guidance of 'start at ~100, expect hundreds to thousands', giving ~75 sets per lift across 4 lifts), fine-tune a fast Flash/Helium-class video model and compare against Carbon; (4) distill compact LiteRT models directly onto the phone, promoting each fault detector only when held-out precision beats deterministic rules.",
      alternatives: [
        { option: "Switch immediately to untuned Flash", reason: "Missed occluded rep counts (2/8) and emitted wrong-lift fault codes on the 14-set benchmark." },
        { option: "Switch defaults to Neon today", reason: "26/26 on rep counts, but 10–20 s slower than Carbon and 10 of 36 test calls failed after 3 'busy' retries; Helium ($1.50/$7.50) is a stronger next candidate to benchmark." },
        { option: "Ship an on-device vision-language model today", reason: "Heavy memory/thermal footprint alongside 720p recording and lacks human-verified precision on barbell faults." }
      ],
      pros: [
        "Protects coaching trustworthiness while building a clear, data-driven path to $0/set offline form review.",
        "Explains why raw videos, joint tracks, AI reports, and thumbs-down feedback are preserved locally."
      ],
      cons: [
        "Cloud spend continues until manual Stage 1 labelling is finished and cheaper models (Helium / tuned Flash) pass the human-labelled benchmark."
      ],
      cites: [19]
    },
    {
      num: 16,
      title: "Promote gemini-helium as Default Post-Set Debrief Model",
      domain: "Cloud AI & Cost",
      status: "Accepted",
      date: "2026-12-25",
      file: "../adr/0016-promote-gemini-helium-as-default-debrief-model.md",
      summary: "Switch the default post-set debrief model from gemini-4-carbon ($0.186/set) to gemini-helium ($0.077/set, -59% cost) after Helium beat Carbon on every metric across the 14 human-labelled benchmark sets.",
      context: "Carbon's Standard-tier rates doubled in Dec 2026 to $4.00/$20.00 per 1M tokens (~$0.186/set on the single-copy 40.8k-token prompt). Once Stage 1 blind per-rep human fault annotations were completed on all 14 benchmark sets (18 scorable catalog positives, 4 clean sets), we scored every saved model run head-to-head across Carbon, Neon, Flash, Helium, and Hydrogen.",
      decision: "Set gemini-helium (LOW thinking) as the default post-set debrief model and auto-migrate existing installs that stored Carbon implicitly (without an explicit user edit in Settings), while keeping Carbon and MEDIUM thinking selectable in Settings.",
      alternatives: [
        { option: "Stay on gemini-4-carbon (LOW)", reason: "2.4× more expensive ($0.186 vs $0.077/set), worse occluded rep count (10/14 vs 14/14), lower human-labelled fault F1 (36.0% vs 40.0%), and slower median completion (28.2 s vs 21.4 s)." },
        { option: "Switch to gemini-4-hydrogen", reason: "Same $1.50/$7.50 rate, but failed 28/28 benchmark calls (84/84 HTTP 503 high-demand errors).", cite: 12 },
        { option: "Switch to gemini-helium (MEDIUM) as default", reason: "Tighter tail latency (93 s max vs one 143 s outlier on LOW) and 0 retries, but cost 19% more ($0.092 vs $0.077) with slightly lower baseline F1 (36.0% vs 40.0%); kept as a 1-tap Settings switch." }
      ],
      pros: [
        "Cuts default cloud coaching spend by ~59% ($0.186 → $0.077/set) with zero observed 503 capacity rejections.",
        "Improves rep counting on occluded sets (14/14 vs 10/14), fault F1 (40.0% vs 36.0%), and median total latency (21.4 s vs 28.2 s).",
        "Existing installs upgrade automatically without clobbering deliberate custom model choices."
      ],
      cons: [
        "One long latency outlier (143 s on a single 3-rep deadlift set) was observed at LOW thinking, and lift-variation accuracy was 12/14 vs Carbon's 13/14.",
        "Stage 1 scoring also showed 78–86% of false positives across all models were echoed from noisy phone fault flags—addressed immediately in ADR 17."
      ],
      cites: [12]
    },
    {
      num: 17,
      title: "Calibrated hybrid debrief prompt and allowlisted candidate flags",
      domain: "Cloud AI & Cost",
      status: "Accepted",
      date: "2026-12-25",
      file: "../adr/0017-calibrated-hybrid-debrief-prompt-and-candidate-flags.md",
      summary: "Compact the Gemini debrief JSON (omitting bar_path_cm and raw key_angles), forward only 100%-precision allowlisted candidate_flags (BP-6, SQ-3, DL-7), soften GROUND TRUTH RULE to visual verification (allowing issues: [] on clean sets), and guard SSB box squats against false SQ-12 calls.",
      context: "Across all 22 human-labelled sets (14 fault-bearing test sets + 8 clean holdout sets), on-device heuristic rules had 16.7% precision (20.0% after ADR 13); only BP-6, SQ-3, and DL-7 stayed 100% precise while DL-10 fell to 20% on clean holdout deadlifts. Echoing phone flags under GROUND TRUTH RULE caused 70–86% of cloud false positives, and the SSB SQ-12 wording triggered 3/3 visual FPs on clean SSB box squats.",
      decision: "Keep full KinematicSetPayload for Room persistence/overlays, add a compact Gemini wire serializer (gemCalibratedHybridPromptEnabled = 1.0 in Settings) with allowlisted candidate_flags, replace GROUND TRUTH RULE with VISUAL VERIFICATION RULE (0–3 issues), and add the SSB box-squat SQ-12 visual guard.",
      alternatives: [
        { option: "Keep full authoritative phone JSON (PROD_CURRENT LOW)", reason: "28 false positives across 22 sets (24.3% precision, 32.7% F1), only 1/11 clean sets kept clean, 1 mid-stream 150 s timeout at 69k tokens, 18.4 s median total, $0.094/set." },
        { option: "Pure blind video-only prompt (BLIND_VIDEO)", reason: "75.0% precision on Part 1, but recall fell to 16.7% because low-res video missed fine bent-wrist faults (BP-6: 0/4 blind vs 3/3 hinted)." },
        { option: "Calibrated Hybrid at MEDIUM thinking", reason: "Caught 1 extra fault and 22/22 reps (41.4% F1), but added 3 FPs (54.5% precision, 8/12 clean sets), ran 58% slower (20.5 s), and cost 18% more ($0.098/set)." }
      ],
      pros: [
        "Cuts cloud false positives by 93% (28 → 2), nearly triples precision (24.3% → 71.4%), raises combined 22-set F1 (32.7% → 40.0%), and keeps 11/12 (92%) clean sets clean (8/8 on Part 2 holdout, 0/5 SSB SQ-12 FPs).",
        "Trims ~5.8k input tokens/set, speeding up median total latency by 29% (18.4 s → 13.0 s; TTFS 11.2 s) and cutting cost 12% ($0.094 → $0.083/set).",
        "Leaves Room persistence, bar-path overlays, and Trends untouched; reversible via 1-tap Settings toggle."
      ],
      cons: [
        "Fault recall on subtle visual errors drops from 50.0% to 27.8%—an intentional CUE-7 trade-off favoring silence and trust over false alarms until Stage 3/4 expands labelled training data."
      ],
      cites: [12]
    },
    {
      num: 18,
      title: "Online Gemini Visual Plate Sizing on On-Device D-FINE Boxes",
      domain: "On-Device Vision",
      status: "Accepted",
      date: "2026-12-25",
      file: "../adr/0018-online-gemini-visual-plate-sizing-on-dfine-box.md",
      summary: "Extends ADR 10 (without replacing it): keep the phone's motion-verified plate box, highlight it with a cyan outline on one sharp frame, and ask Gemini only for the plate's diameter (cm) so arbitrary non-45 cm plates are calibrated automatically without jumping to rack plates or asking the lifter.",
      context: "Plate tracking converts pixel movement into real bar speed (m/s) using the plate's outer diameter as a ruler. Standard Olympic bumpers are always 45.0 cm, but compact cast-iron, rubber-grip, and change plates range from 13 to 40 cm. Offline color-ring matching (ADR 10) deliberately covers only uniquely colored single-size plates so it never guesses wrong on look-alike families (such as solid white 10 lb vs. 1.25 lb change plates or multi-weight black/red rubber-grip lines). Meanwhile, asking a cloud model to re-locate the plate from scratch on a single still frame cannot see motion and risks jumping to a spare plate on the rack or the far end of the bar.",
      decision: "Keep D-FINE's motion-verified bounding box intact. After debrief upload permission is granted (never during the pre-debrief offline pass), if the plate is an unverified on-device detection and online sizing is enabled (pltCloudVisualSizingEnabled = 1.0 in Settings under Plate Tracking), decode the exact anchor frame (OPTION_CLOSEST, up to 1024 px), draw a dark-halo cyan rectangle slightly outside the box so the plate face stays untouched, and send a brand-free prompt at HIGH media resolution, LOW thinking, and cacheControl: OFF using gemini-4-hydrogen first with gemini-helium fallback (skipping gemini-3.8-flash). Skip manual picks, cloud-located picks, already cloud-sized picks, and verified offline color-ring matches. Accept only HIGH or MEDIUM confidence verdicts in 10.0–48.0 cm (snapping near-45 cm values to 45.0 cm) and save them as 'cloud-sized <N>cm plate (...)' so they are never re-queried. Reuse early offline reps with zero re-tracking when the confirmed diameter agrees within 2%; re-track once when a smaller plate is discovered. Degrade silently to D-FINE's offline anchor when offline, missing a key, or receiving LOW confidence.",
      alternatives: [
        { option: "Ask Gemini to re-detect the plate box from scratch", reason: "Single-frame vision cannot see motion and risks jumping from the moving near plate onto a stationary rack plate or the far side of the barbell." },
        { option: "Include gemini-3.8-flash in the sizing fallback chain", reason: "On the 15-plate live probe, Flash hit only 12/15 within 10% (5.01% mean error, 1 failure) and misread full-size 45.0 cm bumpers as 31.0 cm and 35.0 cm." },
        { option: "Estimate size offline from body height or bar-sleeve geometry", reason: "Body height scattered 45 cm plates from 34 to 84 cm due to perspective, and generic 5 cm sleeve-ellipse estimation hit only 2/13 within 10%." },
        { option: "Wait for 100% offline dual-plate span / weight OCR", reason: "Remains the long-term offline goal, but requires broader multi-brand small-plate recordings first; box-guided online sizing delivers immediate accuracy at ~$0.0056/set." }
      ],
      pros: [
        "15/15 within 10% on the 15-plate live probe (0.43% mean error on Hydrogen, 0.48% on Helium) and 7/8 within 0.0–2.4% under the brand-free 8-plate probe—handling look-alike white 10 lb vs. 1.25 lb plates and rubber-grip lines with zero brand hardcoding.",
        "Zero box-jump risk because box_2d is omitted from the schema and D-FINE's exact box coordinates are preserved verbatim.",
        "Zero pre-debrief latency penalty, zero re-tracking on confirmed 45 cm bumpers (2% fast path), and zero extra cost on calibrated color-ring matches, manual picks, or already cloud-sized sets."
      ],
      cons: [
        "Adds ~$0.0056 and ~2.5 s (Hydrogen) to ~4.4 s (Helium fallback) post-debrief on sets with unverified on-device plates (logged separately under mode='plate_sizer'; a second ~$0.0056 call runs if Hydrogen returns LOW confidence).",
        "Under the brand-free prompt, one compact 39.8 cm 45 lb rubber-grip plate was read as 45.0 cm (13.1% error) on both models; still editable via the 1-tap manual plate picker.",
        "When Gemini returns MEDIUM confidence and the implied scale diverges by > 35% from a reliable standing-height pose scale, the tracker's existing safety override still applies."
      ],
      cites: [12, 21]
    },
    {
      num: 19,
      title: "Suppress Unreliable On-Device Squat Lateral Hip-Shift Check (SQ-11) by Default",
      domain: "Coaching & Trust",
      status: "Accepted",
      date: "2026-12-26",
      file: "../adr/0019-suppress-unreliable-on-device-squat-hip-shift-check.md",
      summary: "Extends ADR 13 (without replacing it): disable noisy on-device rear-view squat hip-shift detection by default ('not measured'), delegate visual hip-shift review to Gemini with explicit LEFT/RIGHT wording, and wire explicit directional left/right cues across live speech and review screens.",
      context: "In straight-ahead or straight-behind back-squat sets, the on-device lateral hip-shift rule previously took the peak single-frame signed pelvis-minus-ankle horizontal offset relative to standing (3.5 cm threshold). Auditing real gym recordings revealed it fired on 75 of 104 (72%) counted rear-view reps across 23 of 25 sets, with physically implausible spikes up to +21.9 cm and −27.2 cm caused by single-frame BlazePose ankle-span collapses or left-right swaps while claiming 0.92–0.99 visibility. Even after taking the median across the bottom/ascent window, sustained bottom hip-dot drift still reached +4.7 to +5.4 cm on visually centered squats. Firing explicit left/right voice cues on a 72% false-alarm detector would actively tell a lifter to load unevenly under a barbell.",
      decision: "Turn off on-device squat lateral hip-shift evaluation by default via a named Settings switch (sq11PhoneHipShiftEnabled = 0.0 under Back Squat; 1.0 opts back in), recording SQ-11:hip_shift_not_measured and stripping pose-derived hip-shift drawings when off. Notify the post-set Gemini prompt that the phone did not measure hip shift and instruct it to judge visually from front/rear angles while always naming the lifter's LEFT or RIGHT side in both title and correction cue. Keep explicit directional left/right cue wiring active across pre-cached SoundPool voice clips (≤ 12 words), rep cards, next-set focus, and video captions for all asymmetry faults (hip shift and uneven press) whenever reported visually by AI or when a user opts into the on-device toggle.",
      alternatives: [
        { option: "Harden on-device SQ-11 with median smoothing, ankle-collapse rejection, and a 6–7 cm threshold", reason: "Even the bottom-window median reached +5.4 cm on visually centered squats due to sustained waistband hip-dot drift, mirroring the bias behind ADR 13." },
        { option: "Keep generic non-directional wording ('Drive evenly through both feet')", reason: "Left lifters guessing which side they shifted toward when reviewing a genuine asymmetry." }
      ],
      pros: [
        "Eliminates the 72% rear-view hip-shift false-alarm rate and prevents misleading left/right cues under load.",
        "Preserves explicit left/right coaching direction whenever Gemini spots a real hip shift visually or when a user enables the on-device toggle.",
        "Reversible in Settings with no database migration; pairs with neutral side/oblique rep-card labels ('not measured on phone · no AI flag') after a real AI review."
      ],
      cons: [
        "No live between-rep hip-shift voice cue fires while the default switch stays off; hip-shift feedback is delivered post-set by cloud video review.",
        "Re-enabling on-device hip shift by default requires either a stronger pose backend or a Stage 4 on-device classifier validated against human-labelled rear-view squats."
      ],
      cites: [1]
    }
  ];

  /* Model Comparison across latest Gemini tiers & thinking levels (scored on Stage 1 human-labelled 14 sets) */
  const MODEL_COMPARISON = [
    {
      model: "gemini-helium (LOW)",
      role: "Current Default (ADR 16)",
      chosen: true,
      pricing: "$1.50 in / $7.50 out",
      estCost: "$0.077 / set uncached ($0.073 billed)",
      repEasy: "8/8 (100%)",
      repHard: "6/6 (14/14 all!)",
      latency: "18.2 s med TTFS · 21.4 s med total",
      reliability: "14/14 OK · 0 busy · 40.0% Fault F1",
      notes: "Ranked #1 on every metric across the 14 human-labelled sets: 40.0% fault F1 (31.2% P / 55.6% R, only 3 AI-originated FPs), 14/14 reps, 0 busy errors, and 59% cheaper than Carbon. One 143 s latency outlier."
    },
    {
      model: "gemini-helium (MEDIUM)",
      role: "High-Reasoning Option",
      chosen: false,
      pricing: "$1.50 in / $7.50 out",
      estCost: "$0.092 / set (~3.1k thought tok)",
      repEasy: "8/8 (100%)",
      repHard: "6/6 (14/14 all!)",
      latency: "15.7 s med TTFS · 19.1 s med total",
      reliability: "14/14 OK · 0 retries · 36.0% Fault F1",
      notes: "51% cheaper than Carbon with faster median completion (19.1 s), tighter tail (93 s max), and 0 retries; tied Carbon LOW on fault F1 (36.0%). In blind video-only A/B testing hit 75.0% precision (4/4 clean sets) but 16.7% recall."
    },
    {
      model: "gemini-4-carbon (LOW)",
      role: "Previous Default (Optional)",
      chosen: false,
      pricing: "$4.00 in / $20.00 out",
      estCost: "$0.186 / set (40.8k tok)",
      repEasy: "8/8 (100%)",
      repHard: "2/6 (10/14 all)",
      latency: "17.2 s med TTFS · 28.2 s med total",
      reliability: "14/14 OK · 0 busy · 36.0% Fault F1",
      notes: "Replaced by Helium as default (ADR 16): 2.4× pricier, weaker occluded rep counts (10/14 vs 14/14), and slightly lower fault F1 (36.0% vs 40.0%; 28.1% P / 50.0% R), though slightly stronger on lift-variant tagging (13/14)."
    },
    {
      model: "gemini-4-carbon (MEDIUM)",
      role: "Flagship High-Reasoning",
      chosen: false,
      pricing: "$4.00 in / $20.00 out",
      estCost: "$0.20–$0.35 / set (+2.6k–7.3k thought tok)",
      repEasy: "Not separately re-run",
      repHard: "15/15 (100% on hard subset)",
      latency: "30–134 s (slower; +2.6k–7.3k reasoning tok)",
      reliability: "15/16 answered on Flex",
      notes: "Fixed every hard rep count and caught 6/6 slightly-high squats, but 3–4× more expensive than Helium and much slower inside a rest window."
    },
    {
      model: "gemini-4-neon (LOW)",
      role: "Tested Alternative",
      chosen: false,
      pricing: "$3.00 in / $15.00 out",
      estCost: "~$0.161 / set (~1.7k implicit thought tok)",
      repEasy: "14/14 (100%)",
      repHard: "12/12 (100%)",
      latency: "28.2 s med TTFS · 34.5 s med total",
      reliability: "22 busy hits · 31.2% Fault F1",
      notes: "100% rep accuracy on completed calls, but frequent HTTP 503 busy rejections (7 failed after retries), slower latency, and lower fault F1 (31.2%)."
    },
    {
      model: "gemini-4-hydrogen (LOW & MED)",
      role: "Fast Mid-Tier (Unavailable)",
      chosen: false,
      pricing: "$1.50 in / $7.50 out",
      estCost: "~$0.07–$0.09 / set (when up)",
      repEasy: "0/14 completed",
      repHard: "0/14 completed",
      latency: "Failed fast (< 1 s per 503)",
      reliability: "0/28 OK · 84/84 HTTP 503 busy",
      notes: "Every attempt across all 14 LOW and 14 MEDIUM long-video debrief runs returned HTTP 503 UNAVAILABLE ('experiencing high demand'), making it unsuitable as a primary debrief model. On lightweight single-frame plate sizing (ADR 18), however, it succeeded 15/15 (2.5 s med) and serves as primary with gemini-helium fallback."
    },
    {
      model: "gemini-3.8-flash (Untuned)",
      role: "Tested Budget / Future SFT",
      chosen: false,
      pricing: "$1.50 in / $7.50 out",
      estCost: "~$0.06 / set (lean)",
      repEasy: "8/8 (echoed phone count)",
      repHard: "2/6 (10/14 all)",
      latency: "2.3 s warm / 6.9 s cold",
      reliability: "High availability · 32.0% Fault F1",
      notes: "Too weak untuned (echoed phone counts, emitted a cross-lift fault code, 32.0% F1), but remains a target candidate for Stage 3 supervised fine-tuning at ~300 sets."
    }
  ];

  /* NEW: Actual production prompts from GeminiContract.kt (cleaned for readability, verbatim rules) */
  const GEMINI_PROMPTS = [
    {
      id: "static-system",
      title: "1. Static System Coaching Instruction (~8,985 tokens, sent once)",
      sourcePath: "core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt",
      summary: "Sets the coach persona, strict JSON output rules, plain-English gym language rules, rep-counting guardrails, the full 4-lift biomechanical guide, and 1 worked reference case.",
      body: `You are an experienced barbell strength coach (powerlifting and general strength). You are direct, specific, use short external cues, and never use hype or motivational filler.

GROUND TRUTH RULE: The kinematic JSON provided in the request is measured by on-device pose tracking and is authoritative for angles, timing, bar path, and velocity. Use the video and phase stills to confirm, to assess visual-only aspects that 33 landmarks cannot capture (lumbar spine neutrality vs flexion, knee tracking/valgus, bar tilt, bracing, grip symmetry, foot stability, bar control), and to flag any disagreement in \`disagreement_with_measurements\` — never by altering or contradicting the measured angle/speed numbers.

REP COUNT VERIFICATION RULE: Always watch the full video clip and count ONLY completed reps where the lifter is actually holding and moving the barbell through a full rep (never count walking out, unracking, re-racking, setting the bar down, or standing up empty-handed). Set \`observed_rep_count\` to the true number of completed barbell reps you see. List any phantom/non-bar phone reps in \`false_rep_indices\`.

LIFT, REP TIMES AND LIFTER RULE: Set \`detected_lift\` from the video alone (DEADLIFT, BACK_SQUAT, BENCH_PRESS, OVERHEAD_PRESS, or OTHER). In \`rep_times\` list one {start_s, end_s} for every completed rep you counted. Set \`lifter_box\` to the normalized box containing the lifter (excluding bystanders).

SCOPE, LANGUAGE & SAFETY RULES: Report at most 3 issues ranked by injury relevance (severity 3) -> efficiency (2) -> polish (1), each tied to 1-based rep numbers and 0.5-3.0 s clip timestamps. Write in plain everyday gym English (never put catalog codes or developer threshold jargon in visible text). Phrase \`correction_cue\` as an imperative external action (<= 12 words). Never give medical diagnoses, never tell the lifter to "push through" pain, and never issue a mid-rep "stop" command.

OUTPUT FORMAT: Output strictly valid JSON conforming to the attached responseSchema, with \`summary\` as the very first field (<= 2 sentences, <= 240 chars) so streaming audio can begin speaking immediately.

=== SECTION 1: AUTHORITATIVE FAULT CATALOG & CUE VOCABULARY ===
[All 4-lift fault definitions, priority ranks, live/between-rep external cues, and drills from CueLibrary.ENTRIES]

=== SECTION 2: DETAILED BIOMECHANICAL REFERENCE GUIDE BY LIFT ===
- Deadlift (Conventional / Sumo / Straight-Leg): setup over midfoot, slack pull, hips/shoulders rising together, visual lumbar flexion (DL-12), lockout without hyperextension, hip-hinge descent.
- Back Squat (High Bar / Low Bar / SSB / Box): strict visual rules for bar shelf & real box contact, depth standard, visual knee valgus (SQ-8), lateral hip shift (SQ-11), butt wink (SQ-9), upper-back fold (SQ-12).
- Bench Press (Flat / Paused / Close-Grip / Incline): grip width & bench angle rules, 5-point contact, touch point, forearm verticality, J-curve press, glutes on pad, visual bar tilt (BP-8) & foot slip (BP-9).
- Overhead Press (Strict / Push Press): knee lock vs intentional leg drive, rack shelf, bar path close to face, stacked overhead lockout, visual uneven arm lockout (OP-8).

=== SECTION 3: WORKED REFERENCE CASE #1 ===
[Single 4-step diagnostic walkthrough — reduced from 18 duplicated copies in ADR 12, saving ~20.4k tokens/review]`
    },
    {
      id: "dynamic-user",
      title: "2. Dynamic Per-Set User Context & Squat Depth Override (~2,400 tokens + video + stills)",
      sourcePath: "core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt",
      summary: "Built per set and sent alongside the trimmed 8/5 fps video and up to 24 exact-frame 768 px stills. Explicitly withholds unmeasured squat depth/heel/lockout checks and attaches at most 1 same-day prior set.",
      body: `=== CURRENT SET CONTEXT ===
Lift: Back Squat (not specified — judge from video)
Load: 225 lb | Target reps: 5
Lifter profile: height=178.0 cm, experience=intermediate
[Optional: Lifter injury/coach notes (respect strictly)]
[Optional: Recently thumbs-downed fault IDs to deprioritize]
Camera (share of set each body part was seen): head 98%, torso 94%, hips 82%, knees 91%, feet 95%; lowest 82% (good)
Set \`camera_feedback\` to null and do not comment on camera placement or framing anywhere in the report.
Uploaded video clip duration: 34.2 s (sampled at 8 fps)

=== PREVIOUS SET (same lift, variation and load, earlier in this workout) ===
Recorded 4 min before this set | Load: 225 lb | Reps: 5
Issues its review reported: SQ-2 "Hips rising faster than chest" on reps 4, 5
Its summary: "Solid tempo across 5 reps, with slight forward chest pitch on the final two."
Focus it gave for the next set: "Drive upper back up into the bar out of the bottom."
[Or explicitly: "None. Set progress_vs_previous to null."]

=== ON-DEVICE MEASURED KINEMATIC GROUND TRUTH (JSON) ===
{ per-rep timestamps, bar speed (m/s), ROM (cm), velocity loss %, bar path, not_evaluated: ["SQ-1", "SQ-4", "SQ-6"] }

=== SQUAT DEPTH === (included on Back Squat sets)
The phone did NOT measure squat depth on this set. \`SQ-1\` is listed under \`not_evaluated\` and \`squat_depth_relative_to_knee_cm\` is null. Do not work depth out from the joint angles in the JSON; judge depth yourself from the video and the bottom keyframes, one rep at a time.
The lifter's depth standard is PARALLEL: report \`SQ-1\` (source = visual) ONLY for reps where the hip crease clearly stays above the top of the knee. Do not praise squat depth; mention depth only when reporting \`SQ-1\`.
The phone did NOT measure heel lift (\`SQ-4\`) or top lockout (\`SQ-6\`). Judge both visually from the video only.

Return ONLY valid JSON conforming to the CoachReport schema with \`summary\` first.`
    },
    {
      id: "post-rep",
      title: "3. Optional Between-Rep Enrichment Prompt (Loop 2, off by default)",
      sourcePath: "core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt",
      summary: "Compact prompt sent with 3–5 exact keyframes from a single completed rep when experimental Loop 2 is enabled; spoken only if returned in ≤ 4.0 s while the lifter is still paused.",
      body: `You are an experienced barbell strength coach giving fast between-rep feedback.
Lift: Deadlift (Conventional) — Rep #2.
Measured rep metrics JSON (authoritative ground truth): { rep #2 angles, bar speed, ROM }
Deterministic rule flags on this rep: none
Inspect the 3–5 exact-frame keyframes for this rep alongside the metrics.
Return ONLY valid JSON with: \`id\` (catalog fault id such as DL-7, SQ-1, BP-1, OP-1, or "other" / "clean"), \`confidence\` (0..1), \`correction_cue\` (<= 12 words, concrete external cue, no motivational/stop words), and \`tip\` (<= 25 words).`
    },
    {
      id: "plate-sizer",
      title: "4. Online Box-Guided Plate Sizing Prompt (ADR 18, single frame, ~$0.0056/set)",
      sourcePath: "core/src/main/kotlin/com/example/formcoach/core/gemini/PlateAnchorContract.kt",
      summary: "Sent post-debrief ONLY for unverified on-device plate detections (never manual picks, calibrated color-ring matches, or already cloud-sized sets). Uses one exact frame (<= 1024 px) with a cyan rectangle drawn outside D-FINE's box at HIGH media resolution, LOW thinking, and cacheControl: OFF. Omits box_2d so the cloud model cannot jump to another plate.",
      body: `This is a frame from a bench press set. Inspect ONLY the barbell weight plate highlighted inside the bright cyan rectangle (approximate region [ymin=300, xmin=250, ymax=550, xmax=450] on a 0..1000 scale). Ignore any plates stored on racks or on the far end of the barbell.

Estimate the highlighted plate's physical outer diameter in centimeters (\`estimated_diameter_cm\`) using:
(1) any readable printed weight or markings (full-size Olympic bumper plates are 45.0 cm across weights 10–55 lb; non-bumper cast-iron and rubber-grip plates scale down with weight: ~40–45 cm for 45 lb [compact commercial rubber-grip 45 lb plates are ~40 cm, about 8× sleeve diameter, vs ~9× for 45.0 cm], ~35–36 cm for 35 lb, ~31–32 cm for 25 lb, ~23–24 cm for 10 lb, ~20 cm for 5 lb, ~16–17 cm for 2.5 lb; compact fractional/change plates: ~22–23 cm for 10 lb, ~20–21 cm for 5 lb, ~16–17 cm for 2.5 lb, ~13 cm for 1.25 lb), AND
(2) its diameter relative to the 5.0 cm (2 in) Olympic barbell sleeve and the lifter's hands (e.g., 45 cm is ~9× sleeve diameter; 20 cm is ~4×; 13 cm is ~2.6×).

If a small change plate is stacked directly outside a larger plate that fills the cyan box, size the larger plate filling the cyan box.
Set \`is_standard_45cm\` to true ONLY if the highlighted plate is a full-size 45 cm Olympic bumper or 45 cm iron plate (diameter >= 43 cm); set false for smaller plates.
Set \`diameter_confidence\` to HIGH, MEDIUM, or LOW (LOW is rejected offline-safely).

[Response schema: is_standard_45cm, estimated_diameter_cm, diameter_confidence, label — no box_2d; zero brand names; models: gemini-4-hydrogen -> gemini-helium, skipping Flash.]`
    }
  ];

  const POSE_BACKENDS = [
    { name: "MediaPipe BlazePose (GHUM)", chosen: true, keypoints: "33 (incl. heels & toes)", coords: "2D + 3D world", runtime: "First-party Android GPU/CPU", license: "Apache-2.0", verdict: "Chosen (ADR 5). Tracks feet, offers 2D/3D output, and swaps cleanly between Full (9.0 MB) and Lite (5.5 MB) models under heat." },
    { name: "ML Kit Pose Detection", chosen: false, keypoints: "33 (BlazePose family)", coords: "2D + depth", runtime: "First-party Android", license: "Google ML Kit Terms", verdict: "Rejected: fewer runtime controls for deterministic offline video replay." },
    { name: "MoveNet (Lightning / Thunder)", chosen: false, keypoints: "17 joints", coords: "2D only", runtime: "LiteRT / TFLite", license: "Apache-2.0", verdict: "Rejected: faster (> 30 fps), but omits heels and toes needed for midfoot balance checks." },
    { name: "YOLO11-pose", chosen: false, keypoints: "17 joints", coords: "2D only", runtime: "ONNX / TFLite", license: "AGPL-3.0 (Blocked)", verdict: "Rejected: copyleft AGPL license is disallowed and lacks foot landmarks." },
    { name: "RTMPose", chosen: false, keypoints: "17 / 26 / 133", coords: "2D only", runtime: "Custom 2-stage ONNX", license: "Apache-2.0", verdict: "Rejected for v1: no official Android SDK or built-in 3D coordinates." },
    { name: "ViTPose / Sapiens", chosen: false, keypoints: "17–308", coords: "2D / 3D", runtime: "Server GPU (0.3B–5B)", license: "Apache-2.0 / Custom", verdict: "Rejected: far too heavy to run live on a smartphone." }
  ];

  const PLATE_PIPELINE_STEPS = [
    { num: "1", name: "Find Moving Frames", metric: "Ignores rack plates", detail: "Scans for moments with the strongest frame-to-frame motion first. Spare plates sitting still on the squat rack have zero motion and are ignored immediately.", codePath: "core/src/main/kotlin/com/example/formcoach/core/pose/OfflinePlateSelector.kt" },
    { num: "2", name: "Detect the Plate", metric: "1.3–1.7 s / cand (Pixel 9)", detail: "Runs an open-source object detector (D-FINE-Small, 39.5 MiB / 41.38 MB FP32 ONNX) offline via ONNX Runtime (614 ms cold session load on Pixel 9, 4 threads, ALL_OPT). Works on ANY round barbell plate regardless of brand, color, or size. Across warm Pixel 9 runs (1,294–1,681 ms/candidate), each 3-candidate pass (4,856–5,042 ms) splits into 51.3–55.0% exact OPTION_CLOSEST frame decodes (594–831 ms current + 1,790–2,053 ms ±350 ms motion neighbors), 42.1–45.4% ONNX session.run() (2,122–2,203 ms, 707–734 ms/cand; vs. 55–165 ms on Mac CPU), 1.4–1.5% tensor fill, and 0.7–1.3% post-processing. A smaller 11.9 MB INT8 variant was rejected because confidence fell from 0.47 to 0.25 and Mac CPU time worsened from 58 ms to 88 ms/frame.", codePath: "app/src/main/java/com/example/formcoach/pipeline/OnDevicePlateDetector.kt" },
    { num: "3", name: "Filter Bad Boxes", metric: "10/10 close-ups saved", detail: "Discards false detections overlapping the lifter's torso and caps plate width at 38% of frame width—chosen empirically across 145 mapped videos where 21 of 22 moving boxes > 34% were real close-up bumpers while one 39.0% box was a false whole-bar detection.", codePath: "core/src/main/kotlin/com/example/formcoach/core/pose/OfflinePlateSelector.kt" },
    { num: "4", name: "Identify Plate Size", metric: "45 cm · rings · AI (ADR 18)", detail: "Offline: assumes a standard 45 cm Olympic plate by default and checks calibrated color rings across two moving frames for known small plates (20.5 cm blue 5 lb and 17.0 cm 2.5 lb; 0 false matches across 1,000+ negatives). Online (ADR 18, shipped): once debrief upload is allowed, any unverified on-device pick gets one brand-free Gemini visual check on a single cyan-boxed exact frame (<= 1024 px, Hydrogen → Helium fallback, ~$0.0056/set)—keeping D-FINE's exact moving box, reusing early reps within 2% with zero re-tracking, and re-tracking once if a non-45 cm plate is discovered. Degrades silently offline; long-term 100% offline generalization targets 220 cm dual-plate span or weight-number OCR.", codePath: "core/src/main/kotlin/com/example/formcoach/core/gemini/PlateAnchorContract.kt" },
    { num: "5", name: "Decode Video Colors", metric: "Fixed black plates", detail: "Reads the video's declared color range (full-range BT.709 on Pixel 9, which uses the full 0–255 brightness range) instead of assuming legacy broadcast TV range (16–235). That stopped dark grays from clamping ('crushing') to pure black against dark gym mats, restoring black-plate deadlifts from 4→6 reps at 100% lock.", codePath: "core/src/main/kotlin/com/example/formcoach/core/pose/YuvToRgb.kt" },
    { num: "6", name: "Track 2D at 30 fps", metric: "≤ 0.04 m/s vs video", detail: "Runs custom 2D computer-vision tracking written in pure Kotlin (no C++ OpenCV needed): Pass 1 streams forward one 270×480 frame at a time and Pass 2 reuses a pooled 1.5 s backward chunk buffer (max 46 frames = 17.1 MiB, well under the 35 MB analytical bound; post-M_PLT10 peak Java delta is +39.8–61.7 MiB from per-frame stepFrame FloatArrays, returning to 2.4 MiB after GC). Combines CIE-Lab color scoring (shadow-resistant plate vs. background separation) with Normalized Cross-Correlation (NCC) patch matching across a local X/Y window to track both horizontal bar path and vertical speed using the plate's diameter as a ruler.", codePath: "core/src/main/kotlin/com/example/formcoach/core/pose/BarbellPlateTracker.kt" },
    { num: "7", name: "Guard Edges & Travel", metric: "3/3 clipped OHP caught", detail: "Two empirically set safety guards: (1) Edge guard: if the plate comes within 1.5 px of a frame edge for 3+ frames during reps (all 3 clipped OHP sets had 9–141 edge frames; tightest clean set stayed ≥ 4.7 px away), drop speed/ROM and keep count only. (2) Travel check: warn locally if bar travel differs > 25% from ≥ 3 prior sets of the same lift (all 40 valid sets stayed within 14.7%; requiring ≥ 3 sets prevents one outlier from skewing the median).", codePath: "core/src/main/kotlin/com/example/formcoach/core/pose/PlateTravelCheck.kt" }
  ];

  const PLATE_SIZING_OPTIONS = [
    { method: "45 cm Default Ruler + Calibrated Color-Ring Matcher", chosen: true, measured: "8/10 blue 20.5 cm plates matched; 0 false positives across 1,000+ negatives; ≤ 0.04 m/s vs video recheck", verdict: "Chosen offline base layer (ADR 10). Zero setup friction and zero cloud cost on standard 45 cm bumpers and calibrated small plates, plus a 1-tap repair picker. Extended online by ADR 18 for unrecognized plates; long-term offline generalization targets 220 cm dual-plate span or weight OCR." },
    { method: "Estimate Plate Size from Lifter Height", chosen: false, measured: "45 cm bumpers read 34 to 84 cm; 20.5 cm plates read 21 to 30 cm", verdict: "Rejected: perspective makes the closer plate look larger than the body behind it, overlapping across angles." },
    { method: "Measure the 5 cm Olympic Bar Sleeve (Offline Geometry)", chosen: false, measured: "Only 2 of 13 sets landed within 10% of true plate size", verdict: "Rejected as a standalone offline estimator: a 6 to 12 pixel bar sleeve is too blurred by motion and angled camera views." },
    { method: "Ask Lifter to Type Diameter Before Every Set", chosen: false, measured: "100% accurate when typed, but slows down workouts", verdict: "Rejected for normal use; kept strictly as an optional post-set repair picker." },
    { method: "Box-Guided Online Gemini Visual Sizing (ADR 18)", chosen: true, measured: "15/15 within 10% (0.43% Hydrogen / 0.48% Helium mean err; ~$0.0056/call); 7/8 within 0.0–2.4% brand-free (one 39.8 cm compact 45 lb grip read as 45.0 cm); Flash hit only 12/15 and was excluded", verdict: "Shipped short-term bridge (ADR 18). Runs post-debrief ONLY on unverified on-device D-FINE boxes (cyan-outlined exact frame, no box_2d so it never jumps to rack plates), skips re-tracking within 2%, and degrades silently offline until 100% offline dual-plate span / OCR is ready." }
  ];

  /* NEW: Single-Camera Monocular Limitations & Ideal Hardware Setups */
  const SINGLE_CAMERA_LIMITS = [
    {
      limit: "Perspective & scale ambiguity ('closer looks bigger')",
      physics: "A single flat lens projects 3D depth onto a 2D sensor and throws away distance (Z). Because the near barbell plate sits ~1 m closer to the tripod than the lifter's torso, body-height calibration misread identical 45 cm plates anywhere from 34 cm to 84 cm.",
      mitigation: "Anchor scale directly on a rigid object in the bar's own plane (the 45 cm Olympic plate ruler), supplemented by calibrated visual rings, shipped box-guided online AI sizing (ADR 18), and 220 cm dual-plate span / weight OCR long term."
    },
    {
      limit: "Self-occlusion by plates, rack uprights & near limbs",
      physics: "From a side angle, a 45 cm bumper plate physically blocks the lifter's hip crease, elbows, and ankles at key phases (deadlift floor setup, squat bottom, bench touch), while power-rack uprights slice across the torso.",
      mitigation: "Combine body pose with offline 2D plate tracking (which tracks the blocking plate itself!), disable unreliable occluded squat rules (ADR 13), and enforce a ≥ 80% per-rep visibility gate on live voice cues."
    },
    {
      limit: "Out-of-plane 2D angle blind spots",
      physics: "Every single camera angle trades away one dimension: a strict side view sees depth and forward bar drift clearly but cannot see knee cave (valgus) or uneven bar tilt; a rear/front view sees symmetry but turns round plates edge-on and hides squat depth.",
      mitigation: "Recommend a 35°–45° rear-oblique angle for squats/deadlifts/presses (showing both sagittal motion and symmetry), warn when filming straight-on, and suppress angle-blind checks like rear-view depth."
    },
    {
      limit: "30 fps rolling-shutter motion blur",
      physics: "At 30 fps (33 ms/frame), small features like a 5 cm barbell sleeve blur across pixels (only 2/13 readable), and explosive lifts (Olympic snatch/clean at 1.6–2.3 m/s) jump 5–8 cm per frame across local search windows.",
      mitigation: "Works cleanly across powerlifting speeds (0.15–1.0 m/s) using whole-plate 2D patch tracking; Olympic lifts would require a 60–120 fps capture tier."
    },
    {
      limit: "Low gym lighting, dark plates & tight room spacing",
      physics: "Dim garage/gym corners crush black plates into black rubber flooring under legacy video color assumptions, and tight spaces force close tripods where overhead presses clip the top edge of the lens.",
      mitigation: "Decode full-range BT.709 color explicitly (ADR 10), run an overhead headroom check before pressing, and drop speeds automatically whenever the plate touches within 1.5 px of a frame edge."
    }
  ];

  const IDEAL_SETUPS = [
    {
      setup: "1. Single Phone at 35°–45° Oblique on a Tripod",
      badge: "FormCoach Today (Sweet Spot)",
      badgeClass: "pill-measured",
      solves: "Zero extra hardware, 30-second setup, works in any gym. Captures both bar path/depth and rough symmetry; plate ruler + multimodal AI overcome most single-lens blind spots.",
      tradeoffs: "Still limited by perspective on unknown small plates, occasional rack/plate occlusion, and cannot match two-angle precision for simultaneous depth + knee valgus."
    },
    {
      setup: "2. Two Synchronized Orthogonal Cameras (Side + Rear/Front)",
      badge: "Best Pure-Vision Upgrade",
      badgeClass: "pill-math",
      solves: "Eliminates out-of-plane blind spots (simultaneous depth, bar path, knee cave, and bar tilt), sees around rack posts, and unlocks true 3D triangulation without guessing plate sizes.",
      tradeoffs: "Requires two tripods, millisecond clock sync across phones, 2× storage/upload bandwidth, and is awkward to set up in crowded commercial gyms."
    },
    {
      setup: "3. Single Phone + Bar-Mounted Velocity Sensor (Tether or IMU)",
      badge: "Best Solo VBT Accuracy",
      badgeClass: "pill-neutral",
      solves: "A linear velocity transducer (e.g. GymAware/Vitruve) or bar-end IMU delivers ground-truth sub-millimeter bar speed and ROM regardless of camera angle, lighting, or plate diameter, while the phone coaches form visually.",
      tradeoffs: "Adds $250–$2,000 of dedicated hardware to charge, carry, and attach to every barbell."
    },
    {
      setup: "4. Fixed Multi-Camera 60–120 fps / Stereo Depth Rig",
      badge: "Pro Sports Lab Ideal",
      badgeClass: "pill-warn",
      solves: "Calibrated multi-view global-shutter cameras (or active RGB-D stereo depth) solve scale, occlusion, bilateral 3D symmetry, and explosive Olympic-lift motion blur completely.",
      tradeoffs: "Permanent rack installation, multi-camera spatial calibration, and thousands in hardware—great for a pro facility, impractical for a solo lifter's phone."
    }
  ];

  /* NEW: Explicit Three-Counter Data Sources & Merge Rules for Section 7 zippy */
  const DATA_SOURCES_MATRIX = [
    { source: "Body Pose (MediaPipe)", measures: "33 body joints, live rep count, live phase/pause timing, joint visibility, rough wrist speed/ROM (fallback only)", strengths: "Works live offline at < 20 ms voice latency; works even on an empty bar with zero plates.", weaknesses: "Hidden by plates from side view; hip dot sits 7–19 cm high on waistband; wrist bar speeds off by -30% to +61%." },
    { source: "Barbell Plate (D-FINE + 2D Tracker)", measures: "True 2D bar path (X/Y), accurate bar speed (m/s), bar travel distance (cm), occlusion-proof rep count, exact bottom timestamps", strengths: "Rigid physical ruler fixed to the bar; works 100% offline even when plates completely hide arms/hips.", weaknesses: "Edge-on plates viewed straight from behind can miscount; requires plates on the bar; unknown small diameters need 1-tap sizing." },
    { source: "Cloud AI (Gemini Video + Stills)", measures: "Visual-only form faults (back rounding, knee cave, butt wink, depth), lift & variation verification, rep count + rep timestamps", strengths: "Sees holistic biomechanics impossible for 33 dots; catches non-barbell movements like standing up empty-handed.", weaknesses: "Post-set only (25–45 s); costs $0.14–$0.22/set; can occasionally miscount fast touch-and-go sets or echo phone hints." }
  ];

  const MERGE_RULES = [
    { rule: "1. Wrong-lift check runs first", logic: "If Cloud AI detects a completely different lift than selected (e.g., Deadlift filmed under Squat), halt normal merge and automatically re-run local analysis under the detected lift (with an Undo button).", why: "Joint thresholds and phase state machines are lift-specific—merging rep counts under the wrong lift produces meaningless metrics." },
    { rule: "2. Protect AI-timed phone reps before dropping non-reps", logic: "Remove a phone rep listed in AI's false_rep_indices ONLY if the AI's own rep_times do NOT overlap it AND the remaining phone count matches AI's count.", why: "Cleanly removes empty-handed stand-ups or walk-outs without letting a self-contradictory AI response wipe a genuine rep." },
    { rule: "3. Body vs. AI count-only fallback requires ≥ 2 missed reps outside span", logic: "When Body measured reps > 0 and AI saw more reps, drop to count-only AI_ESTIMATE ONLY if ≥ 2 of AI's timed reps lie completely outside the phone's tracked time window.", why: "Protects valid measured speeds from 1-rep AI overcounts while still catching sets where the phone stopped tracking halfway through." },
    { rule: "4. Plate wins over Body — except when an auto plate stands alone against agreeing Body + AI", logic: "Manual hand-picked plates always win. Automatic D-FINE plate tracks win by default (giving accurate bar speed), EXCEPT when Body and AI agree on a different count (e.g., both say 6 while an edge-on plate glitch says 4) or when no plates are detected (empty bar)—then Body measurements are kept.", why: "Uses plate tracking for bar speed whenever it is trustworthy, while letting agreeing Body + AI catch straight-from-behind plate miscounts." },
    { rule: "5. Edge-clip & visibility gates suppress bad speeds", logic: "If the plate touches within 1.5 px of a screen edge for 3+ frames during reps, hide plate speed/ROM (falling back to Body if valid, else count-only). If no valid measurements remain, label honestly as AI_ESTIMATE or NOT_ANALYZED.", why: "A plate leaving the frame cuts measured bar travel in half—hiding speed protects long-term VBT Trends." }
  ];

  const RULE_PRUNING = [
    { check: "Squat depth (on-device)", evidence: "Falsely flagged 37 of 41 good squats because BlazePose places the hip dot on the shorts waistband (7–19 cm too high) and plates hide the hip at the bottom.", action: "Turned off by default ('not measured' stopgap); side-view cloud AI judges depth from unbiased exact bottom photos (5/5 clearly high caught, 0/24 false highs).", adr: "ADR 13" },
    { check: "Squat heel lift (on-device)", evidence: "Under occlusion, foot joints drifted upward onto the shin while still claiming high confidence, causing 17/162 false alarms while standing flat.", action: "Turned off by default ('not measured') and withheld from cloud prompts.", adr: "ADR 13" },
    { check: "Squat soft lockout (on-device)", evidence: "Fixed 165° angle fired falsely on 43/171 reps (12/36 sets already read < 165° standing); a relative 8° rule missed 2/2 deliberate bent-knee sets.", action: "Turned off by default ('not measured') to eliminate false spoken 'Stand tall' cues.", adr: "ADR 13" },
    { check: "Occluded mid-rep live cues", evidence: "Pre-set framing passed before rep 1, so side-view sets whose visibility later fell to 27–67% kept firing noisy cues.", action: "Added a per-rep ≥ 80% visibility gate before speaking any cue (trimmed noisy side-squat cues from 72 to 47).", adr: "ADR 13" },
    { check: "Kinematic squat variation guess", evidence: "Scored 0/9 recall on box squats and 1/9 (+2 false alarms) on Safety Squat Bar; false guesses primed Gemini to hallucinate specialty-bar faults.", action: "Turned off by default; send 'not specified' unless pinned; require 2 consecutive matching AI sets to auto-switch (0 false switches, 8/8 Box SSB confirmed).", adr: "ADR 14" },
    { check: "Deadlift early hip rise on oblique angles (DL-7)", evidence: "A 0.30 horizontal shoulder-spread floor let ~30–45° oblique deadlifts pass as pure side views (0.213–0.309 spread vs. 0.026–0.155 true side), distorting hip-vs-shoulder rise ratios.", action: "Gated DL-7 to true side views via dl7MaxShoulderXDiffRatio = 0.18 (and preferred active-rep frames for view-angle detection), omitting the ratio from cloud prompts when oblique.", adr: "M_DL7" },
    { check: "Squat lateral hip shift (on-device SQ-11)", evidence: "Fired on 75/104 (72%) rear-view reps across 23/25 sets due to single-frame BlazePose ankle-collapse/swap spikes (up to −27.2 cm) and sustained bottom hip-dot drift (+4.7 to +5.4 cm median) on centered squats.", action: "Turned off by default (sq11PhoneHipShiftEnabled = 0.0); delegated visually to Gemini with explicit LEFT/RIGHT direction and wired directional cues across live audio and review screens.", adr: "ADR 19" },
    { check: "Squat sagittal torso rise & bar drift (SQ-2 / SQ-3 / SQ-7)", evidence: "Mixing 3D trunk-angle magnitude with a binary 2D sign caused up to 86.9° jumps from a 1 px crossing (4/4 flagged reps on sets 85 & 161 actually became more upright); blending a teleported far foot (+50 cm at 0.85–0.95 visibility) and oblique 11.3 cm heel separation inflated bar drift to 30–31 cm.", action: "Switched trunkInclination to continuous single-space atan2(dx, |dy|), used 3-frame median back-angle drop for SQ-2, rejected far-foot blends > 12 cm, gated SQ-3/SQ-7 to oblique_view at the set level when median visible heel separation > 8.5 cm (≥ 5 frames) and SQ-3 to foot_tracking_unstable when p05–p95 near-foot drift > 18 cm, and anchored SQ-3 to the rep's median midfoot.", adr: "M_SQ2" }
  ];

  /* NEW: Device Resource Footprint, Battery & Storage Budget Data */
  const RESOURCE_METRICS = [
    { area: "RAM, ONNX Native & Heap (Pixel 9)", measured: "429.6 MiB peak PSS · 605.1 MiB VmHWM · 328 MiB ONNX native", provenance: "Measured (Pixel 9)", detail: "50 ms polling across 37–42 s clips (sets 159/161/163, post-M_PLT10): loading the 41.38 MB FP32 D-FINE session (ALL_OPT, 4 threads) pins native heap from 7.1 → 327.9 MiB (+320.8 MiB; PSS +221–230 MiB) for the process lifetime; warm inference adds +29–36 MiB Java / +26–34 MiB native. During 2D plate tracking (270×480), Pass-2 chunk buffer pooling (RgbBufferPool) caps RGB frames at 17.1 MiB (max 46 frames, matching the < 35 MB analytical bound; native delta flat at +0.3–0.4 MiB). Peak Java delta dropped from +66.6–86.2 MiB to +39.8–61.7 MiB (-46.4 MiB on 12-chunk set 159; tracker peak PSS 417.5 MiB); remaining churn above 17.1 MiB comes from per-frame FloatArrays inside BarbellPlateTracker.stepFrame and returns cleanly to 2.4 MiB after GC (zero leak). Interactive UI heap previously measured 105.9 / 512 MB (1.65 GB MemAvailable)." },
    { area: "CPU / GPU & Frame Rate", measured: "571 ms GPU init · ~18 fps live · 707–734 ms D-FINE ONNX", provenance: "Measured (Pixel 9)", detail: "MediaPipe BlazePose runs on Tensor G4 GPU delegate; concurrent 720p H.264 encode + preview limits live pose to ~18 fps (55 ms/frame). Core kinematics/rules processed 1,243 frames (41.4 s) in 43 ms (969× real-time). D-FINE cold session load takes 614–817 ms; warm 3-candidate passes (4,827–5,042 ms; cold 4,897–5,363 ms) split into ~51–55% OPTION_CLOSEST decode (curr + deferred ±350 ms neighbors skipped on empty detections) and ~42–45% ONNX session.run() (707–734 ms/cand; vs. 55–165 ms on Mac CPU). Full-clip 2D tracking on 37–42 s clips dropped 2.22× in M_PLT10 (229.5 → 103.3 s total, 27.1–47.4 s/clip even 100% in Dozing mode, 3/3 bit-exact rep hashes): YUV→RGB fell 8.68× (174.9 → 20.2 s, 5.7–8.6 s/clip) via bulk plane copies, cached separable 1D index tables, and 256-entry LUTs, leaving BarbellPlateTracker.stepFrame (41–74%) as the largest remaining stage." },
    { area: "Thermals & Automatic Protection", measured: "46.9°C SoC · 35.9°C skin · Thermal Status = NONE", provenance: "Measured + Ladder", detail: "Spot-checked on Pixel 9 across multi-lift E2E tests. Android PowerManager thermal listener automatically steps down to 960×540 + 5.5 MB lite pose model at SEVERE, and pauses MP4 recording while preserving live coaching at CRITICAL." },
    { area: "Battery Impact & Measurement", measured: "0% drop (53 s hardware E2E); ≤ 40% / 60 min target", provenance: "Target + Protocol", detail: "Dim OLED preview overlay (#D905070A) lowers screen draw during active sets. Full 60-minute continuous tripod discharge has NOT been measured yet—requires resetting adb dumpsys batterystats before a 1-hour gym session and pulling a bugreport (protocol below)." },
    { area: "App Install Size (Disk)", measured: "95 MB R8 release (pre-ONNX) · ~135–145 MB est. release w/ ONNX · 254 MiB debug", provenance: "Measured (Gradle)", detail: "Bundled offline ML weights total 54.0 MB: D-FINE plate detector (39.5 MiB), BlazePose Full (9.0 MB), and BlazePose Lite (5.5 MB). Debug APK includes unstripped multi-ABI debug symbols (~254 MiB)." },
    { area: "Per-Set Video & Tracking Disk", measured: "9.99 MB median MP4 (mean 10.66 MB, max 23.66 MB) + ~100–400 KB landmarks", provenance: "Measured (322 clips)", detail: "Matches 2.5 Mbps encoding math (34 s median × 2.5 / 8 = 10.6 MB). First 24 hours keep BOTH trimmed + untrimmed copies (~21 MB/set median, ~38 MB/min max); untrimmed copy auto-deletes after 24 h. SQLite DB + snippets stay tiny (~few MB total)." }
  ];

  const RETENTION_SCENARIOS = [
    { policy: "Default: 14-day video auto-delete (24 h untrimmed backup)", setsPerWeek: "12 sets/wk (3 workouts)", typicalDisk: "~255 MB steady-state", worstCase: "~510 MB (if every set is 60 s)", notes: "Videos older than 14 days delete automatically unless pinned as a Personal Baseline; SQLite metrics, snippets, and AI reviews stay forever (< 50 MB/year)." },
    { policy: "Default: 14-day video auto-delete (heavy training)", setsPerWeek: "24 sets/wk (6 workouts)", typicalDisk: "~510 MB steady-state", worstCase: "~1.0 GB (all 60 s sets + 24 h buffer)", notes: "Self-bounded: never grows unbounded regardless of how many years you use the app." },
    { policy: "Keep Forever (0-day retention, e.g. ML training dataset)", setsPerWeek: "12 sets/wk (~624 sets/yr)", typicalDisk: "~6.7 GB / year", worstCase: "~11.7 GB / year (all 60 s sets)", notes: "Recommended only while building the ~300-set fine-tuning dataset (~3.2 GB at median clip size). Guarded by an automatic warning banner whenever free phone storage drops below 2.0 GB." },
    { policy: "Keep Forever (heavy lifter, 1 year)", setsPerWeek: "24 sets/wk (~1,248 sets/yr)", typicalDisk: "~13.3 GB / year", worstCase: "~23.4 GB / year (all 60 s sets)", notes: "Users can tap 'Delete Video from Phone' on any set (or switch back to 14-day auto-delete) to reclaim space while keeping every rep metric and AI review." }
  ];

  /* NEW: Platform Extensibility (Forward-Looking Analysis — Not Implemented) */
  const EXTENSIBILITY_MATRIX = [
    {
      exercise: "Hip Thrust (Barbell)",
      category: "Free-weight barbell",
      feasibility: "High (Straightforward)",
      feasClass: "pill-measured",
      poseFit: "Good from side view: hip hinge angle (shoulder–hip–knee) and bar height over pelvis are unobstructed.",
      plateFit: "Excellent: standard 45 cm bumper plates move mostly vertically in side view—D-FINE and 2D plate tracking work out of the box.",
      gaps: "Needs a new LiftType, setup detector (seated upper back on bench rather than standing), lockout threshold (full horizontal pelvis without lumbar hyperextension), and fault rules/prompts.",
      effort: "Low–Medium (~1–2 weeks)"
    },
    {
      exercise: "Olympic Lifts (Snatch, Clean & Jerk)",
      category: "Explosive free-weight",
      feasibility: "Medium–Hard (Major Pipeline Changes)",
      feasClass: "pill-warn",
      poseFit: "Challenging: rapid pull-under/catch phases blur limbs at 30 fps; BlazePose struggles when arms whip overhead or rack rapidly.",
      plateFit: "Hard at 30 fps: peak bar speeds hit 1.6–2.3 m/s (vs. 0.2–1.0 m/s in powerlifting), causing heavy motion blur and large inter-frame plate jumps across our local 2D search window.",
      gaps: "Needs 60–120 fps capture (doubling video bitrate/storage), multi-phase state machine (1st pull, scoop/transition, 2nd pull, turnover, catch, recovery, split jerk), higher Gemini fps (15+ fps), and specialized biomechanics prompts.",
      effort: "High (new capture tier + state machine)"
    },
    {
      exercise: "45° Plate-Loaded Leg Press",
      category: "Guided machine (plates)",
      feasibility: "High (Most Feasible Machine)",
      feasClass: "pill-measured",
      poseFit: "Moderate: torso is fixed on the pad, knees/hips/ankles are visible from side view to check depth and butt-lift off the seat.",
      plateFit: "High with 1 math tweak: sled carries real 45 cm plates moving along a straight angled rail—project 2D plate velocity along the rail vector instead of strictly vertical Y!",
      gaps: "Needs rail-angle projection (v = √(vx² + vy²)) instead of vertical-only speed, plus seat-pelvis lift & knee-cave rules. No live cues needed during eccentric if depth is safe.",
      effort: "Low–Medium (~1–2 weeks)"
    },
    {
      exercise: "Belt Squat (Cable or Lever)",
      category: "Machine / specialty lower",
      feasibility: "Medium",
      feasClass: "pill-warn",
      poseFit: "Good for rep counting (hips/shoulders move cleanly up and down without a bar blocking the torso), same BlazePose waistband depth caveat applies.",
      plateFit: "Poor–Moderate: weight stack or lever plates often sit low between the legs, under the platform, or behind metal shrouds where the camera cannot see a clean round plate.",
      gaps: "Likely relies on body-pose rep counting + cloud AI review (forgoing plate-calibrated bar speed unless an exposed side-loaded plate arm is visible).",
      effort: "Medium"
    },
    {
      exercise: "Lat Pulldown / Cable Stack Machines",
      category: "Shrouded cable stack",
      feasibility: "Low–Medium (Counts & AI Only)",
      feasClass: "pill-danger",
      poseFit: "Usable for rep counting (wrist/elbow vertical stroke + torso lean angle to catch excessive swinging), though dark gyms and machines partially block elbows.",
      plateFit: "Not viable with current plate tracker: rectangular iron weight bricks hidden inside metal safety shrouds break round-plate D-FINE detection and have no standard diameter ruler.",
      gaps: "No plate-calibrated velocity without tracking the handle/attachment or an unshrouded stack pin; realistic scope is rep counting + torso-swing live check + Cloud AI form review.",
      effort: "Medium (new non-plate tracking path)"
    }
  ];

  const ROOM_TABLES = [
    { name: "lifter_profiles", group: "Profile", pk: "id", fk: "—", fields: "height_cm, units, experience_level, coach_notes, created_at", desc: "Lifter height, units, experience level, and injury/coach notes respected by Gemini." },
    { name: "baselines", group: "Profile", pk: "id", fk: "lifter_id → lifter_profiles", fields: "lift, variant, start_angles, rom_cm, reference_rep_id, normalized_landmark_sequence", desc: "Personal baseline ROM, starting angles, and pinned Best Rep anchor per lift and variation (protects pinned videos from auto-expiry)." },
    { name: "sessions", group: "Workout", pk: "id", fk: "lifter_id → lifter_profiles", fields: "started_at, ended_at, notes", desc: "Groups all sets filmed during one gym session." },
    { name: "sets", group: "Workout", pk: "id", fk: "session_id → sessions", fields: "lift, variant, load, video_uri, landmark_file_uri, trimmed_start, trimmed_end, analysis_source, ai_plate_box_json, ai_suggested_variant, user_rpe", desc: "Core set record storing file URIs, raw trim offset, trust label, plate box, variation pin, and lifter RPE." },
    { name: "reps", group: "Kinematics", pk: "id", fk: "set_id → sets", fields: "index, counted, phase_timestamps, durations, rom_cm, bar_path, mean_concentric_velocity, pose_coverage", desc: "Per-rep speeds, bar path, travel distance, and timestamps strictly in raw recording time." },
    { name: "faults", group: "Kinematics", pk: "id", fk: "rep_id → reps", fields: "fault_id, severity, confidence, phase, frame_range, measured_value, threshold_value", desc: "Detected form issues tied to exact reps and frame ranges for freeze-frames and Trends." },
    { name: "cue_logs", group: "Live", pk: "id", fk: "set_id → sets", fields: "timestamp, fault_id, text, trigger_values, delivered, suppressed_reason", desc: "Audit log of every spoken or suppressed live voice cue during the set." },
    { name: "coach_reports", group: "Cloud AI", pk: "id", fk: "set_id → sets", fields: "model, prompt_tokens, candidates_tokens, thoughts_tokens, cached_tokens, actual_cost_usd, latency_ms, time_to_summary_ms, summary, issues", desc: "Structured Gemini debrief JSON, exact token usage, TTFS/total latency, and cost ledger." },
    { name: "snippets", group: "Media", pk: "id", fk: "report_issue_id → coach_reports", fields: "issue_fault_id, rep_indices, start_ts, end_ts, file_uri, overlay_config", desc: "Short highlight clips preserved permanently even after full workout videos expire after 14 days." },
    { name: "feedback", group: "Learning", pk: "id", fk: "report_id → coach_reports", fields: "report_issue_id, issue_index, issue_fault_id, thumbs, note", desc: "Lifter thumbs-up/down ratings driving automatic live cue muting and AI deprioritization." },
    { name: "issue_questions", group: "Cloud AI", pk: "id", fk: "set_id → sets", fields: "issue_key, question, answer, asked_by_voice, used_video, model", desc: "Follow-up 'Ask AI' Q&A threads attached to individual coaching issues." },
    { name: "ground_truth_rep_labels", group: "Eval", pk: "id", fk: "set_id → sets", fields: "rep_number, fault_ids_json, max_severity, primary_fault_clip_sec, is_deliberate_fault, free_text_note", desc: "Human blind per-rep fault labels used to score model precision/recall (Stage 1 of ADR 15)." },
    { name: "set_eval_ratings", group: "Eval", pk: "id", fk: "set_id → sets, report_id → coach_reports", fields: "variant_tag, issue_ratings_json, actionability_score, created_at", desc: "Side-by-side human ratings comparing coaching usefulness across models." }
  ];

  const QUALITY_GATES = [
    { gate: "Core logic unit tests (JVM)", cmd: "./gradlew :core:test", result: "100% passing (hundreds of fast JVM tests)", note: "Runs on a laptop JVM in seconds with zero Android dependencies." },
    { gate: "Core test coverage floor", cmd: "./gradlew :core:jacocoTestCoverageVerification", result: "≥ 90% line coverage enforced (measured ~95%)", note: "Build fails automatically if coverage drops below 90% or any Kotlin compiler warning appears." },
    { gate: "Real-gym saved-set replay", cmd: "./gradlew :core:evalSavedSets", result: "0 regressions across confirmed gym corpus", note: "Replays saved real-gym recordings through production tracking and reconciliation logic." },
    { gate: "Android UI & DB unit tests (Robolectric)", cmd: "./gradlew :app:testDebugUnitTest", result: "100% passing (Compose, Room migrations, retention)", note: "Runs Android UI flows, full sequential Room SQL migrations, and thermal/storage tests without an emulator." },
    { gate: "Android Emulator & Device E2E", cmd: "./gradlew :app:connectedDebugAndroidTest", result: "2 instrumented suites (androidTest)", note: "Exercises live UI navigation, SQLite persistence, MediaPipe GPU init, and Audio on Android emulator or physical Pixel 9." },
    { gate: "Android 15+ 16 KB page check", cmd: "./gradlew :app:verify16KbAlignment", result: "7 / 7 native libraries aligned", note: "Confirms MediaPipe and ONNX Runtime native .so libraries comply with Android 15+ 16 KB virtual memory paging." },
    { gate: "Open-source license check", cmd: "./gradlew :app:checkNoAgplDependencies", result: "PASS (zero AGPL / GPL)", note: "Prevents copyleft dependencies from entering the build." },
    { gate: "Zero real gym media in git", cmd: "./gradlew :app:checkNoRealMediaInRepo", result: "PASS (0 workout media tracked)", note: "Ensures private workout videos never accidentally get committed." },
    { gate: "Release code shrinking (R8)", cmd: "./gradlew :app:assembleRelease", result: "43.1% smaller release APK", note: "Minifies code and shrinks unused resources; pre-ONNX APK shrank 167 MB → 95 MB." }
  ];

  const ROADMAP_STAGES = [
    { stage: "Stage 1", title: "Human-label 22 benchmark sets", status: "Complete (22/22)", statusClass: "pill-measured", cost: "$0 cloud spend", summary: "Blindly labelled per-rep form faults on all 14 test sets + 8 clean holdout sets using the local labelling web app.", details: "Scored every saved cloud review across Carbon, Neon, Flash, and Helium, promoted Gemini Helium to default (ADR 16), and validated the Calibrated Hybrid prompt across all 22 sets (ADR 17: false positives 28 → 2, precision 24.3% → 71.4%, clean sets 11/12, latency 13.0 s, $0.083/set).", exitGate: "Completed: 22/22 sets annotated (234 scorable cells, 12 clean sets), ADR 16 & ADR 17 shipped." },
    { stage: "Stage 2", title: "Harden on-device tracking", status: "Complete (core)", statusClass: "pill-measured", cost: "~55–60% cheaper cloud", summary: "Make offline rep counting, plate bar speed, video trimming, prompt calibration, and live coaching reliable without cloud tuning.", details: "Delivered offline D-FINE plate tracking (94/103 sets counted across angles), three-counter reconciliation and rear-view squat trim hardening (66/71 on the confirmed replay study), prompt dedup + cacheControl: OFF (~$0.08 saved/set), latest-only Gemini pricing catalog, island-aware trim tightening (bringing all 6/6 measured > 60 s clips under 60 s and cutting ~16.2% of trimmed duration), Calibrated Hybrid prompt (ADR 17: -93% FPs, -29% latency), box-guided online small-plate visual sizing (ADR 18: ~$0.0056/set, Hydrogen → Helium fallback), deadlift oblique-angle gate (M_DL7), calibrated side-view camera checks (M_TRK1), default-off hip-shift gate with explicit left/right asymmetry cues and neutral AI-reviewed squat rep-card labels (ADR 19), squat sagittal SQ-2/SQ-3/SQ-7 hardening with continuous trunk inclination and set-level oblique heel/foot guards (M_SQ2), manual-Start live coaching (49/53 starts), and edge/travel guards. Next: expand labels (Part 3 — 69 sets, in progress).", exitGate: "Phone counts and speeds hold up across angles and plate sizes while quietly accumulating ~300 clean sets." },
    { stage: "Stage 3", title: "Helium default (done) · SFT (~300 sets)", status: "Helium live · SFT planned", statusClass: "pill-measured", cost: "-59% live · -75% SFT", summary: "Promoted Gemini Helium to default (ADR 16, $0.077/set); fine-tune a fast video model once ~300 labelled sets exist.", details: "Gemini Helium beat Carbon on both rep counting (14/14 vs 10/14) and Stage 1 fault F1 (40.0% vs 36.0%) at 59% lower cost, earning promotion to the default debrief model. Supervised fine-tuning once ~300 labelled sets accumulate (~75/lift) remains the path to push fault F1 well past zero-shot models.", exitGate: "Helium promoted via ADR 16; tuned student model must beat Helium on held-out human labels." },
    { stage: "Stage 4", title: "Run student models on-device", status: "North star", statusClass: "pill-math", cost: "$0/set · offline", summary: "Distill tiny LiteRT neural networks (< 5 ms CPU pose model + 50–200 ms keyframe vision classifier).", details: "First train a compact sequence network over pose + plate tracks (< 5 ms CPU), then train a lightweight mobile keyframe classifier directly on labelled squat-bottom and deadlift stills—permanently replacing ADR 13 and ADR 19's disabled-rule stopgaps for depth, lockout, and hip shift while calling cloud AI only on rare low-confidence sets.", exitGate: "Promote each fault detector one at a time only when its held-out precision beats deterministic rules." }
  ];

  const OPEN_GAPS = [
    { area: "Fault recall on subtle visual errors (ADR 17 trade-off)", gap: "ADR 17 cut cloud false positives by 93% (28 → 2, 71.4% precision, 11/12 clean sets clean), leaving recall at 27.8% on subtle low-resolution visual faults (overhead front-rack elbow angle, mild deadlift lean-back, lower-back rounding).", impact: "Next priority: expand the human-labelled dataset beyond 22 sets (Part 3 from newer workouts) to recalibrate individual geometric rules and build toward Stage 3 fine-tuning (~300 sets)." },
    { area: "Offline-only small-plate sizing & compact grip plates", gap: "Short-term online visual sizing shipped in ADR 18 (~$0.0056/set), but offline sets with uncalibrated non-45 cm plates still default to 45 cm until edited, one compact 39.8 cm 45 lb grip plate read as 45.0 cm (13.1% error) under the brand-free prompt, MEDIUM-confidence verdicts keep the 35% pose-scale guard, detector boxes run 2–14% tall (~5–6% low auto speeds), and no physical rotary encoder (e.g. GymAware) has been benchmarked yet.", impact: "Long-term path: replace the online sizing bridge with 100% offline vision (220 cm dual-plate barbell span or on-device weight OCR) once multi-brand small-plate footage is recorded." },
    { area: "On-device Pixel 9 battery soak & stepFrame scratch reuse", gap: "M_PLT10 cut 2D tracker YUV→RGB time 8.68× (174.9 → 20.2 s; 3-clip total 229.5 → 103.3 s, 3/3 bit-exact rep hashes), pooled Pass-2 chunk buffers (Java deltaPeak +66.6–86.2 → +39.8–61.7 MiB), and deferred ±350 ms D-FINE neighbor decodes until detections exist. Two items remain: (1) BarbellPlateTracker.stepFrame is now 41–74% of tracking time (under Dozing) and allocates per-frame pmap/fineGrid/extractRgbPatch FloatArrays, and (2) the 60-minute continuous tripod battery drain has not been profiled yet.", impact: "Reusing stepFrame FloatArray scratch buffers is an optional future polish; full-session dumpsys batterystats soak remains to be measured." },
    { area: "Live pose frame rate & squat checks", gap: "Live pose averages ~18 fps on Pixel 9 (vs. 25 fps target), and on-device squat depth/heel/lockout (ADR 13) and lateral hip-shift (ADR 19) checks remain off by default as intentional stopgaps until Stage 4's keyframe classifier. (Front-oblique SQ-2/SQ-3 sign-flip and far-foot-blending artifacts were fixed in M_SQ2 with set-level heel-separation and foot-drift guards.)", impact: "No live squat depth or hip-shift cue; side/oblique filming is needed for post-set AI depth review and front/rear filming for post-set AI hip-shift review (side/oblique rep cards show 'not measured on phone · no AI flag' when clean)." },
    { area: "Second-angle home-gym capture (optional)", gap: "Single-camera geometry cannot simultaneously observe side-view bar path/depth and rear-view knee valgus/symmetry.", impact: "Tracked as a future zero-install Browser Companion Camera milestone (spare iPhone/Android/laptop via QR + local HTTPS/WebRTC + < 2 ms speaker-chirp audio sync)." },
    { area: "Public Play Store auth & billing", gap: "v1 uses a local Keystore-encrypted personal API key (on-device price catalog simplified to latest active rates only).", impact: "Public launch requires Firebase AI Logic + App Check + subscription/quota billing." }
  ];

  const CITATIONS = [
    { id: 1, category: "Vision & Signal", title: "BlazePose: On-device Real-time Body Pose Tracking", meta: "Bazarevsky, V., Grishchenko, I., Raveendran, K., Zhu, T., Zhang, F., & Grundmann, M. (2020). Google Research. arXiv:2006.10204.", url: "https://arxiv.org/abs/2006.10204" },
    { id: 2, category: "Vision & Signal", title: "1€ Filter: A Simple Speed-based Low-pass Filter for Noisy Input in Interactive Systems", meta: "Casiez, G., Roussel, N., & Vogel, D. (2012). ACM CHI 2012, pp. 2527–2530. DOI: 10.1145/2207676.2208639.", url: "https://doi.org/10.1145/2207676.2208639" },
    { id: 3, category: "Vision & Signal", title: "D-FINE: Redefine Regression Task in DETRs as Fine-grained Distribution Refinement", meta: "Peng, Y., Li, H., Wu, P., Zhang, Y., Sun, X., & Wu, F. (2024 / ICLR 2025 Spotlight). arXiv:2410.13842.", url: "https://arxiv.org/abs/2410.13842" },
    { id: 4, category: "Vision & Signal", title: "D-FINE-Small Weight-Plate Detector Weights (Apache-2.0)", meta: "aguxez/snap-plate-dfine-small-v87-gt25 (ONNX FP32 41.38 MB, SHA-256 verified at build time).", url: "https://huggingface.co/aguxez/snap-plate-dfine-small-v87-gt25" },
    { id: 5, category: "Platform & API", title: "Gemini API — Video Understanding (videoMetadata.fps, 1 fps default, 70/280 tok/frame)", meta: "Google AI for Developers Official Documentation.", url: "https://ai.google.dev/gemini-api/docs/video-understanding" },
    { id: 6, category: "Platform & API", title: "Gemini Live API — Capabilities & Session Limits (1 fps video @ 768×768)", meta: "Google AI for Developers Official Documentation.", url: "https://ai.google.dev/gemini-api/docs/live" },
    { id: 7, category: "Platform & API", title: "MediaPipe Pose Landmarker (Android Guide)", meta: "Google AI Edge Official Documentation (33-landmark topology, live and video modes).", url: "https://ai.google.dev/edge/mediapipe/solutions/vision/pose_landmarker" },
    { id: 8, category: "Platform & API", title: "Android CameraX Recorder.Builder.setTargetVideoEncodingBitRate", meta: "Android Developers API Reference (introduced in CameraX 1.3).", url: "https://developer.android.com/reference/androidx/camera/video/Recorder.Builder" },
    { id: 9, category: "Platform & API", title: "Android MediaMetadataRetriever — OPTION_CLOSEST vs OPTION_CLOSEST_SYNC", meta: "Android Developers API Reference (exact frame decode vs nearest keyframe).", url: "https://developer.android.com/reference/android/media/MediaMetadataRetriever" },
    { id: 10, category: "Platform & API", title: "Support 16 KB Page Sizes on Android 15+", meta: "Android Developers Guide (memory page alignment mandate).", url: "https://developer.android.com/guide/practices/page-sizes" },
    { id: 11, category: "Platform & API", title: "YouTube Recommended Upload Encoding Settings (H.264 Bitrate Reference)", meta: "Google Support (8 Mbps 1080p30, 5 Mbps 720p30, 2.5 Mbps 480p reference baseline).", url: "https://support.google.com/youtube/answer/1722171" },
    { id: 12, category: "Platform & API", title: "Gemini Developer API Pricing & Context Caching Documentation", meta: "Google AI for Developers (latest standard rates verified Dec 2026: Carbon $4/$20, Neon $3/$15, Hydrogen/Helium $1.50/$7.50, implicit cache 1.25× write surcharge & cacheControl opt-out).", url: "https://ai.google.dev/gemini-api/docs/pricing" },
    { id: 13, category: "Sports Science", title: "Movement Velocity as a Measure of Level of Effort During Resistance Exercise", meta: "Morán-Navarro et al. (2019). J Strength Cond Res. DOI: 10.1519/JSC.0000000000002017.", url: "https://doi.org/10.1519/JSC.0000000000002017" },
    { id: 14, category: "Sports Science", title: "Relationship Between Velocity Loss and Repetitions in Reserve in Bench Press and Back Squat", meta: "Rodríguez-Rosell et al. (2020). J Strength Cond Res (r = 0.93–0.97). DOI: 10.1519/JSC.0000000000002881.", url: "https://doi.org/10.1519/JSC.0000000000002881" },
    { id: 15, category: "Sports Science", title: "RPE and Velocity Relationships for the Back Squat, Bench Press, and Deadlift in Powerlifters", meta: "Helms et al. (2017). J Strength Cond Res (r = -0.79 to -0.87; lift- & individual-specific velocity-RPE profiles). DOI: 10.1519/JSC.0000000000001517.", url: "https://doi.org/10.1519/JSC.0000000000001517" },
    { id: 16, category: "Sports Science", title: "Attentional Focus and Motor Learning: A Review of 15 Years", meta: "Wulf, G. (2013). Int Rev Sport Exerc Psychol (external cues outperform internal cues). DOI: 10.1080/1750984X.2012.723728.", url: "https://doi.org/10.1080/1750984X.2012.723728" },
    { id: 17, category: "Sports Science", title: "Videotape Replay and Motor Learning: A Review", meta: "Rothstein, A. L., & Arnold, R. K. (1976). Quest / Motor Skills research synthesis (video replay works best with targeted cues).", url: null },
    { id: 18, category: "Architecture", title: "Documenting Architecture Decisions", meta: "Nygard, M. (2011). Relevance Blog (origin of immutable numbered ADRs).", url: "https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions" },
    { id: 19, category: "Platform & API", title: "Gemma 4 & LiteRT-LM On-Device Multimodal Model Specifications", meta: "Google AI for Developers (Gemma 4 E2B/E4B mobile footprint: ~2.58–3.65 GB storage, ~0.7–1.7+ GB RAM).", url: "https://ai.google.dev/gemma/docs/gemma-4" },
    { id: 20, category: "Platform & API", title: "Firebase AI Logic, App Check & Android Battery Profiling Docs", meta: "Google Firebase AI Logic (Blaze pay-as-you-go developer billing + Play Integrity attestation) & Android dumpsys batterystats / PowerManager Thermal API.", url: "https://firebase.google.com/docs/ai-logic" },
    { id: 21, category: "Platform & API", title: "Gemini API — Context Caching (Explicit & Implicit Cache-Write Policy)", meta: "Google AI for Developers Official Caching Guide (minimum token floors, explicit TTL cache lifecycle, 1.25× implicit write surcharge, cacheControl opt-out).", url: "https://ai.google.dev/gemini-api/docs/caching" },
  ];

  return {
    GH_BASE,
    METRICS,
    GLOSSARY,
    LOOP_NODES,
    ADRS,
    MODEL_COMPARISON,
    GEMINI_PROMPTS,
    POSE_BACKENDS,
    PLATE_PIPELINE_STEPS,
    PLATE_SIZING_OPTIONS,
    SINGLE_CAMERA_LIMITS,
    IDEAL_SETUPS,
    DATA_SOURCES_MATRIX,
    MERGE_RULES,
    RULE_PRUNING,
    RESOURCE_METRICS,
    RETENTION_SCENARIOS,
    EXTENSIBILITY_MATRIX,
    ROOM_TABLES,
    QUALITY_GATES,
    ROADMAP_STAGES,
    OPEN_GAPS,
    CITATIONS
  };
})();

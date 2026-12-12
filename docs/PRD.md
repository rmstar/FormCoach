FormCoach — AI Lifting Form Coach for Android
Product Requirements Document (v1.2 — for implementation with an agentic Android build tool: Google AI Studio Android build mode or Android Studio Agent Mode)

Working title: FormCoach. Target: native Android (Kotlin + Jetpack Compose). Target device class: Pixel 8 / 9 / 10. Distribution for v1: personal prototype, sideloaded via USB/ADB.

0. Instructions to the implementing agent (read first)
   Build exactly what is specified here, in the milestone order in Section 16. Milestone 1 is "record a set → Gemini debrief with timestamped snippets" with no live coaching at all; the live coaching layer is added afterwards, one lift at a time, deadlift first. Do not build all four lifts' live layers at once.
   Real-time feedback is produced on-device by a deterministic rules engine over pose landmarks — never by a cloud model. Gemini is used only for post-set (and optionally post-rep) analysis. See Section 4 for the rationale; do not "simplify" this into streaming video to Gemini.
   All numeric thresholds in this document are initial defaults. Implement them as named, user-editable constants (Settings → Advanced → Thresholds) with a "reset to defaults" action. Do not hard-code them inline.
   Where this document says a fault is "visual check only," do not attempt to detect it from landmarks. It is delegated to Gemini's video analysis with an explicit lower-confidence label.
   Build the developer tooling in Section 15 (landmark recorder/replayer, debug overlay, cue log) as part of Milestone 0, not at the end. The rules engine cannot be tuned without it.
   Model IDs: the post-set debrief uses the flagship reasoning model gemini-4-argon (Gemini 4 Argon: text/image/video/audio input; agentic video understanding supported, defaults to static; 1M-token unified context; not offered on the Live API). The optional post-rep enrichment and the "Quick debrief" option use the current stable Flash model (gemini-3.8-flash as of October 2026). Verify both IDs at build time and expose each as a single configurable constant.
   Video sampling rate is an explicit parameter, never the default. Gemini samples uploaded video at 1 frame per second unless told otherwise; a barbell rep lasts 1–3 s, so the default would show the model one or two pictures of each rep. Every video request must set the sampling rate per GEM-3.
   If a library or API this document assumes is unavailable in the build environment, stop and report the gap with a proposed substitute rather than silently changing the architecture. Known-sensitive assumptions: MediaPipe Tasks Vision (Pose Landmarker) dependency; CameraX triple use-case binding (Preview + ImageAnalysis + VideoCapture); Media3 Transformer for clip transcoding; Google GenAI SDK for Kotlin supporting inline video bytes, video metadata (fps, start/end offsets) and a JSON response schema.
   Do not add a backend, Firebase, accounts, analytics, or cloud storage in v1. All data is on-device. The Gemini API key is supplied by the user at runtime through a Settings screen and stored encrypted on device (see SEC-1). Document the production path (Firebase AI Logic + App Check) in a README but do not implement it.
   Prefer correctness and silence over false corrections. When the system is not confident (bad framing, occlusion, low landmark visibility), it must say nothing rather than guess. This is a hard product rule (CUE-7).
   Comprehensive automated tests are part of every milestone, not a follow-up. Section 15.2 defines the test layers, the architecture that makes them possible (frame-source abstraction, injectable clocks, fake Gemini client, pure-Kotlin core) and the gates that must pass before a milestone is declared done or handed to the owner for on-device testing. Write tests alongside the code they cover; report coverage and the gate results in the milestone notes; never mark a gate as passed without running it.
1. Summary

FormCoach turns an Android phone on a tripod into a lifting coach for the four main barbell lifts — deadlift, back squat, bench press, overhead press. The lifter starts a set, the app watches through the camera and:

during setup, gives short spoken cues to fix the starting position (e.g., "Too far over the bar — hips down");
between reps, names the single most important fault from the previous rep and gives one quick fix (e.g., "Hips shot up early — push the floor away");
after the set, produces a coach's debrief: ranked issues with video snippets (skeleton, bar path and reference-line overlays, ghost overlay of the lifter's best rep), why each matters, the correction cue, a drill, and a focus plan for the next set;
over time, tracks fault frequency, bar speed and consistency per lift.
1.1 Goals (v1)
ID	Goal	Measure
G1	Hands-free operation for a solo lifter with the phone on a tripod 2.5–4 m away	Entire set (start → debrief) completes without touching the phone
G2	Live cues that are fast enough to be acted on	≤ 300 ms from camera frame to start of audio for canned cues
G3	Trustworthy: cues are rare, specific and right	≤ 1 false-positive cue per clean set on the owner's validation recordings; rep count accuracy ≥ 95%
G4	Useful post-set debrief with evidence	Every reported issue is tied to rep numbers and a playable snippet with overlays
G5	Works offline for everything except the Gemini debrief	Airplane-mode set completes with rules-only summary
1.2 Non-goals (v1)
Not a workout planner / program generator / logbook replacement (load and reps are recorded, nothing is prescribed beyond "next set focus").
No frontal-plane analysis (knee cave, bar tilt, left/right asymmetry) from live landmarks — single side-view camera only. These are visual-check-only via Gemini, and a "front view mode" is backlog.
No accounts, sync, sharing, social features, or multi-device capture.
No Olympic lifts, variations beyond those listed (sumo deadlift, front squat, push press are backlog), or dumbbell work.
Not a spotter and not medical advice. The app never tells the lifter to "push through."
1.3 Primary user & context
The owner, lifting alone in a commercial or home gym. Phone on a tripod, landscape, rear camera, 2.5–4 m from the lifter, perpendicular to the bar (true side view). Bluetooth earbuds or phone speaker for audio. Screen is read from a distance: big text, big state colors.
Secondary (supported but not optimized): the owner coaching another lifter while holding the phone.
2. Key user scenarios

S1 — Deadlift set, solo. Lifter opens FormCoach → taps Deadlift → enters 140 kg × 5 (optional) → places phone on tripod → Framing Assistant turns green ("Side view ✓ Full body ✓ Distance ✓ Light ✓") → lifter walks to the bar. The app auto-arms when it detects the lifter in a setup position with hands on the bar. Setup cue: "Bar over midfoot." Lifter adjusts; app says "Set." Rep 1 pulled; at lockout the app says "Good." Rep 2: hips rise early — at the top: "Hips shot up early — push the floor away." Rep 3 clean: "Better." Rep 5 ends; lifter walks away; after 8 s of no motion the set auto-ends; "Set done — five reps. Analyzing." The debrief appears 30–90 s later (the lifter is resting anyway) and is spoken as a 2-sentence summary; the lifter reviews snippets with evidence overlays on the phone between sets or later.

S2 — Squat set, between-rep timing. Squats have a 2–4 s pause at the top. Between-rep cue fires only during a detected pause ≥ 1.0 s; if the lifter immediately descends again, the cue is skipped (not delayed into the eccentric) and surfaces on the rep card instead.

S3 — Bad framing. The phone is placed at a 45° angle. The Framing Assistant stays amber: "Rotate the phone so you see me from the side." Live cues that need a side view stay disabled, and the app says so once.

S4 — Offline. No signal in the basement gym. Everything in S1 works except the Gemini debrief; the app shows the rules-only report and queues the Gemini analysis for when connectivity returns (user-controlled: Wi-Fi only / any network / never).

S5 — Review later. The lifter opens History → Deadlift → trend: "Hips-early flagged in 3 of the last 5 sessions; bar speed at 140 kg up 6% over 4 weeks."

3. Platform, build environment and tech stack
   Area	Decision	Notes
   Build tool	Native Android built with an agentic tool: Google AI Studio — Android build mode (zero-install start) or Android Studio with Gemini Agent Mode (recommended from the moment the live pose layer starts, Milestone 2)	Both use a standard Gradle project in Kotlin + Jetpack Compose (Material 3); AI Studio projects export as a ZIP that opens directly in Android Studio. This PRD applies unchanged to either.
   Language / UI	Kotlin, Jetpack Compose, Material 3, single-Activity, MVVM with unidirectional data flow, Kotlin coroutines/Flows
   Min / target SDK	minSdk 31, targetSdk latest stable	Pixel 8+ is the validation device; older devices are best-effort.
   Camera	CameraX: Preview + ImageAnalysis (for pose) + VideoCapture (Recorder) bound concurrently	Must gracefully fall back to Preview + ImageAnalysis (no recording) if the device rejects the triple binding (CAM-6).
   Pose estimation	MediaPipe Tasks Vision — Pose Landmarker (33 landmarks incl. heels/toes, image + world coordinates). LIVE_STREAM mode with the full model and GPU delegate for live coaching; VIDEO mode with the heavy model for the offline pass over recordings (POSE-12); lite as thermal fallback	On-device only. Alternatives considered: YOLO11-pose (17 keypoints, no heel/toe, 2D only), RTMPose (more accurate, two-stage, no native 3D — the upgrade path if accuracy becomes the bottleneck), Sapiens (server-only).
   Rules engine	Pure Kotlin module with no Android dependencies, unit-tested against recorded landmark fixtures	This is the "real-time AI coach."
   Audio out	Android TextToSpeech, with the fixed cue library pre-synthesized to audio files at first launch for sub-100 ms playback; dynamic text uses live TTS	Audio focus requested with ducking so music lowers during cues.
   Speech in (P1)	Android SpeechRecognizer (on-device where available) for "Coach, start / end / replay"	P0 relies on auto-arm/auto-end instead.
   Cloud model	Gemini API via the Google GenAI SDK for Kotlin/Android; structured JSON output via response schema; gemini-4-argon for the debrief, Flash for post-rep enrichment and "Quick debrief"	Direct client calls with a user-supplied key (prototype only).
   Video processing	Media3 Transformer for trimming/transcoding set clips and snippets; MediaMetadataRetriever / Media3 for frame extraction
   Storage	Room (sessions/sets/reps/faults/reports), DataStore (settings), app-private storage for video (raw set recordings and snippets), EncryptedSharedPreferences for the API key
   Rendering overlays	Compose Canvas over the camera preview and over the video player	3D viewer is backlog (Section 18).
   On-device LLM / VLM (Gemma 3n via LiteRT-LM, Gemini Nano via ML Kit GenAI Prompt API, SmolVLM2 / Qwen3-VL-2B class models)	Not in v1.	See Section 4.3.

AI Studio environment constraints to plan around: the in-browser emulator cannot exercise the camera — all camera testing happens on a physical Pixel over USB/ADB. Firebase integration is documented as limited/unsupported in AI Studio's native Android builds (it is a web-build feature) — hence the user-supplied API key in v1. Keep the Gemini client behind a single repository interface so that swapping to Firebase AI Logic later is a one-file change. Expected hand-off: Milestones 0–1 are comfortable in AI Studio; the live pose layer (CameraX triple binding, GPU delegate tuning, thermal behavior, logcat-driven debugging) is where Android Studio Agent Mode's device tooling pays for itself — export the ZIP at that point rather than fighting the browser sandbox.

4. System architecture
   4.1 Three feedback loops with different latency budgets
   Loop	Where it runs	Budget	Input	Output
   L1 Live	On-device: CameraX → Pose Landmarker → smoothing → features → lift state machine → rules engine → cue arbiter → audio/overlay	≤ 300 ms frame→audio (target 150 ms)	25–30 fps landmark stream	Setup cues, between-rep cues, rep count, phase, overlays
   L2 Post-rep (P1, optional)	Hybrid: rules engine (always) + optional Gemini Flash enrichment	Rules: immediate. Gemini: ≤ 4 s or discarded for speech	Per-rep metrics JSON + 3–5 keyframes	One cue + one tip for the rep card; spoken only if the lifter is still paused and no canned cue was spoken for that rep
   L3 Post-set	Cloud: Gemini 4 Argon (default) / Flash ("Quick debrief")	Spoken summary ≈ 25–60 s and full report ≈ 40–90 s after set end (estimate, Appendix E.4; measured in M1); runs in the background while the lifter rests; never blocks the next set	Trimmed set clip sampled at 8–10 fps + per-rep keyframes + per-rep kinematics + fault flags + last 3 reports for this lift	Ranked issues with timestamps, corrections, drills, positives, next-set focus; the app cuts snippets at returned timestamps
   4.2 Decision: cloud vs on-device models (with rationale)

Decision: hybrid. On-device deterministic analysis for anything time-critical; Gemini for reasoning, explanation and prioritization after the fact.

Why Gemini is not in the live loop:

A rep's concentric phase lasts ~0.8–3 s. Any cue that needs a network round trip arrives after the moment has passed.
The Gemini Live API ingests video at a maximum of ~1 frame per second, caps audio+video sessions at roughly 2 minutes of context (128k tokens) without compression, and cycles WebSocket connections at ~10 minutes. It cannot see a 1-second hip-shoot, and a 5-rep set with rests exceeds its comfortable session length. It is designed for slow-paced visual context, not sport motion. Gemini 4 Argon is not offered on the Live API at all. The Live API is therefore out of scope for v1 entirely (a between-sets voice Q&A use is on the backlog).
The same 1 fps default applies to uploaded clips — "1 frame per second" means the model keeps one picture per second of video and discards the other 29. For recorded clips this is fixable by setting the sampling rate explicitly (GEM-3); for the Live API it is not.
Deterministic rules are testable, explainable, free, offline and have zero hallucination risk — the properties that matter for a cue delivered while someone is under load.

Why Gemini is the right tool for L3 (and optionally L2):

Post-set, latency of 30–90 s is acceptable and the model can look at the whole set with the measured numbers as ground truth.
Some faults (lumbar rounding, butt wink, knee cave, bar whip, grip/foot details) are not derivable from 33 landmarks but are visible in the pixels to a vision model.
Prioritization, explanation, drills, positives and continuity ("last session we worked on X") are language tasks.

Principle: numbers from the rules engine, words from Gemini. Gemini must never contradict a measured quantity; it may flag disagreement (GEM-9) and it may add visually-observed issues with its own confidence label.

Why the live layer still exists if the debrief is the star: without it there are no setup corrections before the first rep, no between-rep fixes, no rep timestamps/bar path/angles to anchor the debrief, no offline mode, and no ghost overlay. The live layer is the second milestone, not the first, precisely so that the debrief can be evaluated on the owner's own lifts before the harder work begins.

4.3 Decision: no on-device LLM / VLM in v1

What exists today for on-device visual reasoning on a Pixel 8/9/10, and why none of it is in v1:

Option	What it is	Realistic behavior on a Pixel 9	Verdict for v1
Gemma 3n (E2B/E4B) via LiteRT-LM	Bundled 2–4B multimodal model, image + audio input	1–2.5 GB model file, several GB RAM at inference; a handful of frames = 2–6 s time-to-first-token, then ~6–20 tokens/s	Post-rep speed at best, never mid-rep; competes for RAM/thermal with camera + pose + encoder
Gemini Nano via ML Kit GenAI Prompt API (AICore)	System-managed model, text + image prompt, streaming output; no bundling	Similar latency class; model variant depends on device tier	Lowest-friction way to try an on-device VLM later; same quality caveat as below
SmolVLM2 (2.2B/500M), Qwen3-VL-2B, LFM2-VL, FastVLM class	Open-weight small VLMs via llama.cpp / ExecuTorch / vendor runtimes	1.3–1.8 GB RAM at INT4; 2–6 s per query on a few keyframes	Same as above
Quality is the blocker, not speed. Small VLMs are weak at fine spatial and temporal judgments (is the back neutral or slightly rounded; did the hips rise 200 ms before the shoulders). They produce confident, generic feedback that is often wrong — the worst failure mode for a coach. Cloud Flash is faster than any of them for a per-rep call and far more accurate, so the only scenario where an on-device VLM wins is offline.
"Stream video to a model with streaming responses → TTS" is exactly what the Live API is in the cloud (with its 1 fps ceiling); on-device there is no streaming-video VLM — only "batch a few frames → answer in seconds." Neither gets inside a rep.
"Slice by rep, analyze each rep on-device" is feasible in principle (per-rep keyframe strips → small VLM → 2–6 s), but see the quality point. It is on the backlog as a lab mode (Section 18) whose output is compared against the Argon debrief on the same reps before it is ever allowed to speak.
The better on-device path is a distilled fault classifier, not a VLM (Section 18, item 1): let Argon label faults per rep on the owner's recordings, train a tiny temporal model over the MediaPipe joint-angle time series, and run that on device in milliseconds. v1 collects the data for it (DEV-1 landmark recordings + CoachReport labels + thumbs feedback).
Mid-set cue phrasing does not need an LLM; a curated cue library is better (consistent vocabulary, short, pre-synthesized audio).
4.4 Data flow (per set)
Framing Assistant validates the camera setup; stores a scale estimate (pixels per cm) from the lifter's known height while standing (POSE-8).
On arm, VideoCapture starts recording to app-private storage; ImageAnalysis frames feed Pose Landmarker; landmarks are timestamped against the recording's clock so that frame indices map to video timestamps (±1 frame).
The lift state machine segments setup/reps/phases; the rules engine evaluates checks at phase transitions and continuously during setup; the cue arbiter decides what, if anything, to say.
On set end: recording stops; the set is localized within the recording by the pose pipeline and trimmed per REC-2/REC-3 (lead-in and lead-out of walking are discarded; all persisted timestamps stay in raw recording time, REC-4); per-rep metrics, faults and bar paths are persisted; the rules-only report is shown immediately.
If allowed by the upload policy, the trimmed recording (sent as recorded in the default format; a transcoded proxy only for the "High quality" option — GEM-18), the phase stills and the kinematic JSON are sent to Gemini; the structured response is validated, stored, and used to cut snippets and render the debrief.
5. Camera, framing and pose pipeline requirements
   5.1 Camera
   ID	Requirement
   CAM-1	Default rear camera, landscape; front camera selectable (mirrored preview, un-mirrored analysis).
   CAM-2	ImageAnalysis target 1280×720 (fallback 960×540), KEEP_ONLY_LATEST backpressure, analysis on a dedicated executor; frames converted efficiently to the format Pose Landmarker expects with correct rotation handling.
   CAM-3	Recording format (upload-optimized by default). VideoCapture at 1280×720, 30 fps, H.264, with an explicit encoder target of 2.5 Mbps set through the Recorder's target-bitrate option (CameraX otherwise takes the device's EncoderProfiles default, which on current phones is ≈ 10–14 Mbps for 720p and ≈ 14–20 Mbps for 1080p). Rationale and the arithmetic are in GEM-18. User options: "High quality" (1080p30 at the device default bitrate; a 360p–480p proxy is transcoded for upload, at a latency and battery cost) and "720p60" (finer temporal resolution for playback; bitrate target 4 Mbps). Audio recording off by default (option on). Log the device's EncoderProfiles defaults and the configured target in the self-test (DEV-10).
   CAM-4	Recording starts when the set is armed and stops at set end; maximum 10 minutes per set as a safety stop.
   CAM-5	Timestamps: every landmark result carries the frame's presentation timestamp; the app records the recording start timestamp on the same clock so that any landmark event can be mapped to a video position.
   CAM-6	If triple use-case binding throws, fall back to Preview + ImageAnalysis, continue coaching, and show a persistent "Not recording — device limitation" banner. Never crash.
   CAM-7	Keep the screen on during a set; dim preview option to save battery when the lifter cannot see the screen anyway.
   CAM-8	Thermal: on thermal status SEVERE or above, switch Pose Landmarker to the lite model and analysis resolution to 960×540; on CRITICAL, stop recording but keep coaching, and notify.
   5.2 Framing Assistant (pre-set state)
   ID	Requirement	Pass criterion (defaults)
   FRM-1	Full body visible with margin	All of nose, shoulders, hips, knees, ankles with visibility ≥ 0.5 and inside the frame with ≥ 5% margin
   FRM-2	Side view detected	Ratio of shoulder-to-shoulder pixel distance to torso length (shoulder-mid to hip-mid) ≤ 0.35 while standing; both shoulders' x within 10% of torso length of each other. For bench press (owner-approved 2026-11-17): a 35°–55° foot-side oblique view (or side view) is GREEN so barbell plates do not occlude wrists/elbows, whereas a straight-on foot/head view (`shoulderDx / torso >= frmBenchStraightOnMinShoulderTorsoRatio`, default `0.85`, and `hipDx / torso >= 0.50`, even when ankles are staggered vertically) is classified `FRONT_REAR` (AMBER) and prompts the lifter to move to a 35°–55° foot-side angle.
   FRM-3	Distance	Lifter's standing pixel height between 45% and 85% of frame height
   FRM-4	Camera height	Estimated camera height between knee and hip: check that the vertical pixel distance hip→knee vs knee→ankle ratio is within 15% of the world-landmark ratio (perspective sanity check); otherwise prompt "Lower/raise the phone to about hip height"
   FRM-5	Lighting	Mean luminance of the lifter's bounding box within an acceptable band; warn on strong backlight (lifter much darker than background)
   FRM-6	Bar/plates region likely visible	For deadlift and squat: frame bottom edge at least 10% of frame height below the ankles; for bench: bench and bar at lockout both inside frame; for OHP: ≥ 1.2 × arm length clearance above the head
   FRM-7	Lift-specific camera guidance text and a thumbnail illustration per lift: deadlift/OHP — side view, phone at hip/chest height, 2.5–4 m; squat — 20°–45° front-oblique (or side view) at hip height; bench — 35°–55° foot-side oblique at bench-pad height, 2–3.5 m, keeping plates clear of wrists and elbows while showing the full bar path and hips (owner-approved 2026-11-17)
   FRM-8	All checks are shown as a large checklist; overall state color (red/amber/green) is visible from 4 m; voice announces "Ready" once green for 1 s
   FRM-9	If any side-view-dependent check is red when the set starts anyway, the live checks that depend on it are disabled for that set and the debrief notes the framing problem
   5.2.1 Spoken tracking check — added 2026-11-16 (owner-approved)

    ID	Requirement
    TRK-1	Before the set, on the camera screen, saying "Coach, check camera" (wake word required; voice commands must be on) makes the app say whether the camera can see the lifter, and shows the same sentence on screen. The command is not listened for during a set.
    TRK-2	The verdict uses the camera frames of the last few seconds: every body part the selected lift is counted and judged from (squat: shoulders, hips, knees, feet; deadlift: shoulders, hands, hips, knees; bench: shoulders, elbows, hands; overhead press: shoulders, elbows, hands, hips) must be seen (left or right joint, at the rules' minimum visibility, inside the picture) in a minimum share of those frames. For bench press (owner-approved 2026-11-17), if the dominant camera angle is straight-on (`FRONT_REAR`), the check warns (`BAD_ANGLE`) and asks the lifter to move the camera to a 35°–55° side angle so pre-set voice guidance matches post-set analysis. Hidden parts are named in plain words; nobody in the picture and too few frames have their own sentences.
    TRK-3	The check also speaks when everything is in view ("Tracking looks good."), so silence never means unknown.
    TRK-4	Once per set, right after the first rep (counted or failed), the app says so when the lifter or a needed part was lost for a minimum share of that rep, naming what was lost. It says nothing when the rep was followed well. A setting turns this off. Limit: it needs the first rep to be detected.
    TRK-5	The window, the shares and the minimum frame count are named thresholds in Settings; the first-rep check is a named setting.
   5.2.2 Camera follow score and guidance — added 2026-11-22 (owner-approved)

    Rule from the owner: guidance must be actionable and correct; no guidance is better than incorrect guidance. Evidence (45 saved sets, dataset v3): the framing colour (FRM-8) does not predict whether a set is analyzed correctly (deadlifts were red about 85% of the time and counted right); the share of the set in which the camera saw the parts the lift is counted from does, imperfectly. With the least-seen part seen in 80% of the set or more, every set was counted right except three known special cases unrelated to the camera; under 80% (9 sets) 4 were wrong, 1 unscored, 2 only a count and 2 measured right. Bench press: lifter about 42–50% of the picture height, 5 of 5 fully measured and none poor; about 31–34%, 6 of 10 fully measured, and every poor bench set was in this group.

    ID	Requirement
    FRG-1	Follow score. Every set stores how much of it the camera followed (sets.follow_score_json): the share of the raw camera frames, from the first rep to the last (the whole recording when no rep was found), in which each body part the lift is counted from was seen, the lowest of those shares as the set's score, and the lifter's median height in the picture. Parts per lift, settled against the saved sets: squat — shoulders, hips, knees, feet; deadlift — shoulders, hands, hips (the plates routinely hide the knees without affecting the count, so they are not in the list, unlike TRK-2); bench — shoulders, elbows, hands; overhead press — shoulders, elbows, hands, hips. Saved sets get their score on the next re-check.
    FRG-2	Bands. Good (score at 90% or more), fair, and poor (under 80%) are named thresholds, as is the bench size line (FRG-6). They are re-derived as the dataset grows (FRG-9).
    FRG-3	Silence unless there is something to do. After a set the review screen states the score as a plain fact ("The camera saw your hands for 94% of this set."). Advice is added only when the score is poor and a fix of FRG-6 applies. The framing colour is never the reason for guidance. The count-only card carries no camera recipe.
    FRG-4	What the AI is told. The review request carries the measured share per body part, the lowest share and its band, instead of the framing status. The AI is asked for camera feedback only when the score is poor (what in the video hides the lifter; no camera angle or height), and is told to leave it empty otherwise. The AI's camera feedback is shown only when the score is poor; a rules-only report's camera note is never shown.
    FRG-5	Check in the lifting position. "Coach, check camera" (TRK-1..3) additionally judges, for bench press, how large the lifter is in the picture, and only when the lifter is lying down (the lifting position): too small, it says to move the camera closer. A lifter standing or sitting is not judged on size. The check after the first rep (TRK-4) is unchanged and runs by itself.
    FRG-6	Fixes are a short list, each backed by the saved sets. (a) Bench press, score poor and the lifter lower than the size line (default 38% of the picture height): "Move the camera closer." (b) Otherwise, score poor: the parts seen for less than the poor line are named — "Move the camera so nothing is between it and your {parts}." ("…and you." when every part was lost). Nothing else is offered until the saved sets support it; in particular no advice about camera angle or height.
    FRG-7	Carry the last set forward. Before a set, the camera screen shows the fix of the most recent set of the same lift when that set was followed poorly and is recent enough to be the same session (a named threshold, default 3 hours). It shows nothing otherwise.
    FRG-8	Framing status. The green / amber / red banner is no longer shown on the camera screen (the lift's camera tips stay one tap away) and the status is no longer sent to the AI. The live note about which checks a camera angle disabled (FRM-9) is still stored with the debrief and passed to the AI as context, and is shown as its own line (FRG-10). Everything else that depends on the framing status is unchanged until it has been recalibrated against saved sets.
    FRG-9	Eval. The saved-set eval (DEV-12) prints each set's follow score, least-seen part, band and lifter size next to its verdict, so the bands and the fixes can be checked against outcomes whenever sets are added.

    Limits: one lifter, one gym, 45 sets — the bands and the bench size line may not hold elsewhere. Fix (b) names what was hidden; it does not know what hid it. Two poorly followed bench sets were still measured right, so a poor score is a warning, not a verdict. Camera angle and height are not measured.

   5.2.3 Squat box label and the live-check note — added 2026-11-22 (owner-approved)

    Evidence (dataset v3): two heavy single squats were labelled box squats because one rep paused 0.45–0.50 s at the bottom and, with one rep, the same-depth check was skipped; the AI review said High Bar both times and was overruled. On the real box-squat sets the phone's own box detection never fired (typical pause 0.12–0.20 s); they carry the label because the AI review saw the box.

    ID	Requirement
    SQV-1	The phone infers a box squat from the pause at the bottom only with at least two reps (a named threshold) stopping at the same depth. One paused rep is never a box squat by itself. A box the AI review sees, or one the lifter picks, still counts.
    SQV-2	When a saved set is checked again, a stored box label is kept only if the lifter picked it or the latest AI review saw a box; otherwise it is re-derived from the reps (SQV-1).
    SQV-3	The saved-set eval (DEV-12) reports, for squats, every set the phone alone labels a box squat against the lifter's word, and fails when a set that was free of this gets it.
    FRG-10	Live-check note. The sentence saying which live checks the camera angle at the start of a set turned off or limited (FRM-9) is a fact about the set: the review screen shows it as its own line whatever the follow score, and never as camera advice. The sentences are plain facts without camera-angle recommendations; the former note for a side-on bench view (advice, no check turned off) is dropped. Limit: when the AI review wrote camera feedback of its own for the set, the note is not stored.

   5.2.4 Overhead press start position; AI review when no rep is found — added 2026-11-23 (owner-approved)

    Evidence: two overhead press sets of 8 (2026-11-22) were logged with no reps. The press itself was tracked (shoulders, elbows, hands and hips seen in 82–96% of the frames), but the set never started: the start position required a visible, straight knee and hip, and the legs dropped in and out of tracking. The AI review, which would have counted the reps, ran only when the app was next restarted.

    ID	Requirement
    OPS-1	Overhead press start position. The set starts from an upright torso (a named threshold on how far the hips sit to the side of the shoulders) with the bar at the shoulders, held still. Knees and ankles are not required, in the picture or straight. Checks that read the legs (OP-5) report not evaluated when the legs are hidden.
    OPS-2	Superseded by OPS-5 (2026-11-23): a set whose size in the picture cannot be judged is no longer shown with measurements.
    OPS-3	Overhead press bar speed. The mean speed of a rep is distance over time between the point where the hands leave the bottom tenth of the rep's travel and the point where they reach the top tenth; the peak is the fastest stretch of a named minimum length on the way up. Only unsmoothed frames in which the tracker really saw a hand are used (held or lost positions are not). The lines are named thresholds. Reference (three sets of 2026-11-22, speeds measured from the video by following the 45 cm plate): the earlier calculation was off by up to 0.23 m/s on a well-tracked set and showed 1.22 and 0.00 m/s on a poorly tracked one; this one is within 0.06 m/s on average and 0.09 at worst on the two sets whose size could be judged, reading about 0.05 m/s high on most reps because the hand tracking lags the bar.
    OPS-4	The saved-set eval (DEV-12) stores video-measured rep speeds as a reference where they exist and prints, per set, the average and largest difference from the phone's speeds.
    OPS-5	Size that cannot be judged (owner decision 2026-11-23). Centimetres come from the lifter's standing height in the picture. On an overhead press set where that height was seen too rarely or was not steady (named thresholds: share of standing frames within 10% of their median, default at least 60%; at least 30 standing frames), the reps are shown as counted and nothing is measured, with the reason stated: "The camera could not judge your size in the picture, so speeds and distances would be wrong." Evidence: six press sets measured right had 75–94% steady frames; the set of 2026-11-22 9:24 PM had 44%, and there the tracker drew the whole body about 20% too small, which no body measurement corrects (a torso-based scale was tested and was still about 19% low).

    Open (OPS): a rule to withhold the speed of a single rep whose way up was barely followed was planned and left out, because with OPS-3 even the worst-followed rep in the reference sets was within about 0.1 m/s and there is no data to set a cut-off. OPS-3 and OPS-5 apply to the overhead press only; deadlift and bench press keep the earlier speed calculation until video references exist for them. A scale from the hands' travel against the tracker's 3D estimate was within 3% on the three reference sets and is not used: three sets of one lifter are too little to rely on.

    FB-2 (amended by the owner, 2026-11-23): whenever the phone finds no rep in a recording, the AI review is started at set end under the upload policy, whether or not anybody was tracked. The AI review is the fallback for anything the pose tracking cannot follow. A recording too small to hold a set is not sent.

   5.3 Pose pipeline
   ID	Requirement
   POSE-1	MediaPipe Pose Landmarker, LIVE_STREAM mode, GPU delegate (CPU fallback), one person (num_poses = 1; if multiple people are detected, track the largest/most central and show a "multiple people" indicator).
   POSE-2	Output both normalized image landmarks (for overlays and pixel-space measurements) and world landmarks in meters (for angles and depth comparisons).
   POSE-3	Smoothing: One-Euro filter per landmark on image coordinates (tunable min-cutoff and beta), exponential smoothing on derived angles; hold last value for ≤ 5 consecutive low-visibility frames, then mark the joint as unavailable.
   POSE-4	Near-side selection: at set arm time, pick the body side with the higher mean visibility over 1 s as the "near side"; sagittal measurements use near-side joints, averaged with far side only when far-side visibility ≥ 0.7.
   POSE-5	Visibility gating: a measurement is valid only if every landmark it uses has visibility ≥ 0.6 (tunable). Checks consuming invalid measurements are skipped for that frame/phase and recorded as "not evaluated."
   POSE-6	Bar proxy (v1): midpoint of the visible wrists (near wrist only if the far wrist is invalid). Document that the bar passes through the hands in all four lifts so this approximates the bar center in the sagittal plane within a few centimeters.
   POSE-7	Midfoot: midpoint of heel and foot-index of the near foot; if invalid, estimate as ankle x + 40% of a nominal foot length derived from the scale; if the ankle is also invalid, midfoot-dependent checks are skipped.
   POSE-8	Scale: pixels-per-centimeter from the lifter's profile height measured over a 1 s standing window during framing; refined later by plate detection (backlog). Persist per set.
   POSE-9	Velocities: central-difference derivatives of smoothed bar height and hip height, converted to m/s using the scale; peak and mean concentric velocity per rep.
   POSE-10	Minimum sustained throughput: ≥ 25 fps landmark results on Pixel 8-class hardware while recording 1080p30; log and surface actual fps in the debug overlay.
   POSE-11	Known limitation to encode as behavior, not as a warning dialog: ankle/shin landmarks are frequently occluded by plates near the floor in deadlift and at the bottom of squat; checks that need them must tolerate dropout via POSE-5/POSE-7.
   POSE-12	Offline pose pass (Milestone 1): after a set is recorded, run Pose Landmarker in VIDEO mode with the heavy model over the trimmed recording (background work, progress shown). Its output feeds the same state machine, rules engine, kinematic JSON (9.4), keyframe extraction and playback overlays as the live stream. In Milestone 1 this is the only pose source; from Milestone 2 on it runs alongside live tracking and its results take precedence for the debrief and playback (higher accuracy, no dropped frames).
   POSE-13	Expected accuracy to design against (markerless pose vs. motion capture, side view, good light): knee angle ≈ 2–5° RMSE, hip ≈ 3–7°, spine/ankle ≈ 5–10°+, with transient 10–15° spikes when the bar or plates occlude joints. Consequences: thresholds in Section 7 carry buffer zones of at least this size, every check is phase-aware (evaluated over a window, never on a single frame), and faults that hinge on a few degrees (subtle lumbar flexion) are not rule-detected.
   5.4 Recording timeline: lead-in, lead-out, trimming and time bases

The lifter operates the phone alone: they start recording (or arm the app), walk to the bar, set up, lift, walk back and stop. A recording therefore contains a lead-in of anything from a few seconds to a minute or more (walking away from the phone, possibly filling the frame at first, unracking, walking out a squat, lying down on a bench), the set, and a lead-out. Nothing in the pipeline may assume the lift starts near the beginning of the recording.

ID	Requirement
REC-1	Lead-in is normal, not an error. Recording may run up to the 10-minute cap (CAM-4) before and after the set. The app never asks the lifter to "start recording right before the lift"; it says "Start, then walk to the bar — I'll find the set."
REC-2	Set localization is done by the pose pipeline, never by recording time. The offline pass (POSE-12) — and in M2+ the live state machine — classifies the recording into PRE (no person, person partially in frame, person moving toward/away from the camera, not in the lift's start posture), SET (from the first frame of the lift's static start posture, SEG-1, through the last lockout / return-to-start) and POST. Framing gates apply: only frames that pass FRM-1 (full body visible) may contribute to SETUP detection, so a lifter walking past the lens cannot arm the state machine.
REC-3	Trim window. The clip that is stored as "the set" and uploaded is SET extended by a lead-in of 3 s for squat and bench (to include the unrack/walkout or lie-down) and 2 s for deadlift and press, and a lead-out of 2 s — all configurable. Setup coaching (DL-1..5, OP-4/6, BP-2/6) depends on the static setup being inside the window, so the lead-in is measured from the first static frame at the bar, not from the first rep. The trim is a sync-frame cut without re-encoding (sub-second); because the cut lands on the nearest preceding sync frame, the stored clip may start up to one GOP (~1 s) earlier than requested — this is harmless and must be accounted for by recording the exact trim offset, not assumed to be zero. Owner decision 2026-11-21: the trim window must not depend on how many reps were counted. It runs from the first to the last moment the lifter is seen set up at the bar (start posture), never less than the counted reps, plus the lead-in and lead-out; with no measured reps the whole recording is kept. A rep the tracker misses is therefore still in the stored clip and in the AI review.
REC-4	One canonical time base. All timestamps persisted in the database (phase boundaries, fault frame ranges, cue log, phase-still instants, snippet ranges, labels) are expressed in raw recording time, t_rec, as presentation timestamps of the original recording. Derived time bases are conversions, never stored as truth: clip time t_clip = t_rec − trim_start (what the uploaded clip and the model see); upload time t_up when rest compression (GEM-18, P1) is applied, defined by a piecewise-linear remap table stored with the set. Every timestamp returned by Gemini is interpreted in the time base of what was actually sent (t_up if compressed, else t_clip) and converted to t_rec before it is stored, displayed or used to cut a snippet. The response's timestamps are also validated to lie within the sent clip's duration; out-of-range values are flagged and clamped, never silently used.
REC-5	Phase stills and snippets are addressed in t_rec. Phase-still instants come from the state machine's phase boundaries (which are in t_rec), so the walk-in length has no effect on which frames are extracted. Snippets are cut from the stored clip using t_rec converted to the clip's own offset.
REC-6	Raw-recording retention. After a successful offline pass and trim, the untrimmed recording is deleted by default (option: keep for 24 h) to avoid storing minutes of walking; the trimmed clip is the retained artifact (NFR-5 retention rules apply to it). Owner decision 2026-11-21: the default is to keep the untrimmed recording beside the trimmed clip for 24 h and then delete it, so a wrongly cut clip stays recoverable; the stored video of a set is always the trimmed clip. The retention time is internal and has no Settings control.
REC-7	Walk-in/walk-out are first-class test cases. The pipeline-integration suite includes fixtures with lead-ins of 0 s, 15 s and 90 s (including the lifter's torso filling the frame at the start, a passer-by during the lead-in, and an unrack + walkout), and asserts identical rep timestamps in t_rec, identical phase stills and correct snippet frames across all three; time-base conversions have round-trip unit tests including the rest-compression remap.
6. Lift state machine and rep segmentation
   6.1 Common states

IDLE → FRAMING → ARMED (lifter in start posture, waiting) → SETUP (lift-specific static start detected) → REP (sub-phases below) → PAUSE (between reps) → … → SET_END → ANALYZING → REVIEW.

ID	Requirement
SEG-1	Auto-arm: when framing is green and the lifter has been in the lift's start posture (Section 6.2) with the bar proxy nearly static (< 2 cm/s) for ≥ 0.75 s, enter SETUP and start setup checks. Also arm from a manual "Start" (big button, countdown 10 s, configurable) and, in P1, a voice command.
SEG-2	Rep detection uses hysteresis thresholds on bar-proxy and hip vertical displacement, minimum phase durations (≥ 150 ms) and a minimum range of motion (≥ 60% of the lifter's calibrated ROM for that lift; first rep of a set calibrates if no baseline exists).
SEG-3	Phase boundaries are timestamped (setup end / concentric start, mid-points such as bar-at-knee, lockout, eccentric start, bottom) and stored per rep.
SEG-4	Auto set end: no rep for 8 s after the last lockout AND (lifter leaves frame OR bar static with lifter standing/walking away OR bar racked). Also "End set" button and P1 voice. A 10-minute hard cap. Clarification 2026-11-21: a lifter who stays in the start position at the bar (resting, adjusting grip) has not ended the set, however long the bar is still.
SEG-5	Pause detection (for between-rep cue timing): bar proxy speed < 2 cm/s for ≥ 0.6 s at the rep's end position.
SEG-6	Rep count is shown large on screen and spoken only if the setting "count reps aloud" is on (default off — the lifter counts).
SEG-7	Failed/partial reps: a concentric that reverses before lockout and returns to start is logged as a failed rep (not counted) and never generates a cue beyond "Logged a missed rep" at set end. Owner report 2026-11-21: six saved sets showed a failed rep although no rep was failed in any recorded set; every movement that was not counted had been logged as one. A movement that is not counted is logged as a missed rep only when it was an attempt at a rep: for squat and bench the bar came down at least segMissedRepMinTravelFraction of the set's typical rep; for deadlift and press the bar rose at least segMissedRepMinRiseFraction of it above where the movement started; and for a deadlift the elbows were not bent below segMissedPullMinElbowDeg at the top (hands rising on bent arms are a grip adjustment). Re-racking, grip adjustments and tracking blips are dropped silently (CUE-7). Known limit: a deadlift that stalls within the first quarter of the pull is not logged.
6.2 Lift-specific start postures and phase definitions
Lift	Start posture (for arming)	Rep phases	Lockout criterion
Deadlift	Lifter bent over, both wrists below knee height, bar proxy within 15 cm of the floor line (ankle y + scale), static	Setup → Concentric (bar leaves floor: bar height > start + 3 cm with upward velocity) → Bar-at-knee (bar y passes knee y) → Lockout → Eccentric → Bar on floor (bar height within 3 cm of start)	Hip angle ≥ 165° and knee angle ≥ 165° and bar velocity ≈ 0
Back squat	Standing with bar proxy at shoulder height (wrists near shoulder y), static	Standing → Eccentric (hip descends > 5 cm) → Bottom (hip vertical velocity sign change) → Concentric → Standing	Hip ≥ 165°, knee ≥ 165°
Bench press	Lying, arms extended, bar proxy above shoulder, static	Lockout → Eccentric → Touch/bottom (bar velocity reversal near chest) → Concentric → Lockout	Elbow angle ≥ 165°
Overhead press	Standing, bar proxy at clavicle/shoulder height, static	Rack → Concentric → Lockout overhead → Eccentric → Rack	Elbow ≥ 165° and wrist above head (nose y)
7. Fault detection catalog (rules engine)

All checks are evaluated in a stated phase, use the geometry in Appendix A, respect visibility gating (POSE-5), and map to cue-library entries in Appendix B. "Severity" drives arbitration (3 = safety/injury-relevant, 2 = efficiency, 1 = polish). Thresholds are defaults; where a personal baseline exists (Section 7.5), the baseline-relative threshold takes precedence.

7.1 Deadlift (conventional)
ID	Fault	Phase	Signal	Default threshold	Sev
DL-1	Bar not over midfoot at start	SETUP	Horizontal distance bar-proxy ↔ midfoot	> 5 cm (either direction)	2
DL-2	Shoulders too far ahead of the bar ("leaning too far over the bar")	SETUP	Horizontal offset shoulder ↔ bar-proxy, positive = shoulder ahead (toward toes)	> 10 cm ahead	2
DL-3	Shoulders behind the bar	SETUP	Same as DL-2	< −2 cm (behind)	2
DL-4	Hips too high at start	SETUP	Back angle (hip→shoulder vs horizontal)	< 15°, or > 8° lower than personal baseline	2
DL-5	Hips too low at start (squatting the pull)	SETUP	Back angle	> 50°, or > 8° higher than baseline	1
DL-6	Bent arms / slack not pulled	Concentric start (first 100 ms after bar leaves floor)	Elbow angle	< 165°	2
DL-7	Hips rise early	Concentric, from floor to bar-at-knee	(a) Hip vertical rise ÷ shoulder vertical rise over the first 30% of bar travel to the knee; (b) decrease in back angle before bar-at-knee	(a) > 1.5, or (b) back angle drops > 10° before bar passes the knee	3
DL-8	Bar drifts away from the body	Concentric	Max horizontal distance bar-proxy ↔ line through midfoot (vertical)	> 5 cm forward at any sample	2
DL-9	Soft lockout	LOCKOUT	Hip or knee angle at end of concentric	< 165° held for < 200 ms before descent	2
DL-10	Hyperextension / leaning back at lockout	LOCKOUT	Trunk inclination past vertical (shoulder behind hip)	> 10°	2
DL-11	Knees-first descent (no hinge)	Eccentric	Knee angle decreases > 15° before bar-proxy passes below knee height	as stated	1
DL-12	Lumbar flexion (rounded lower back)	—	Visual check only (no spine landmarks). Keyframes at: bar-off-floor, bar-at-knee, lockout	n/a	3
DL-13	Velocity loss across the set (fatigue, informational)	SET	Mean concentric velocity of last rep vs first	drop > 20%	info
7.2 Back squat (high or low bar; selectable, affects baseline back angle only)
ID	Fault	Phase	Signal	Default threshold	Sev
SQ-1	Depth short	BOTTOM	World-landmark hip y vs knee y at bottom	Hip not ≥ 2 cm below knee (configurable: "competition" = below; "parallel" = ±0)	2
SQ-2	Hips shoot up out of the hole ("good-morning squat")	Concentric, first 50%	Hip vertical rise ÷ shoulder vertical rise; trunk inclination increase	ratio > 1.4 or inclination increases > 15°	3
SQ-3	Bar drifts forward of midfoot	Any rep phase	Horizontal distance bar-proxy ↔ midfoot vertical line	> 5 cm forward	2
SQ-4	Heels rising	BOTTOM / early concentric	Near heel y rises relative to foot-index y	> 2 cm	2
SQ-5	Uncontrolled descent	Eccentric	Eccentric duration	< 0.6 s (tunable per load)	1
SQ-6	Soft lockout / not standing fully	TOP	Hip or knee angle	< 165°	1
SQ-7	Bar path straightness (informational)	REP	Max horizontal deviation of bar-proxy from vertical line through start position	reported in cm; flagged if > 6 cm	info
SQ-8	Knee valgus (knee cave)	—	Visual check only (frontal plane)	n/a	3
SQ-9	Butt wink (posterior pelvic tilt at depth)	—	Visual check only	n/a	2
SQ-10	Velocity loss across set	SET	As DL-13	> 20%	info
7.3 Bench press

Camera: side view at bench height. Note to implementer: elbow flare is a transverse-plane fault and is only partially observable from the side; the sagittal proxies below are deliberately conservative.

ID	Fault	Phase	Signal	Default threshold	Sev
BP-1	Touch point too high (proxy for elbow flare)	TOUCH	Horizontal distance from bar-proxy to shoulder joint along the body axis at touch; expected: bar 8–20 cm caudal (toward feet) of the shoulder	Bar at or cranial of the shoulder line (< 3 cm caudal)	3
BP-2	Forearm not vertical at touch	TOUCH	Angle of elbow→wrist segment from vertical	> 15°	2
BP-3	No J-curve (bar pressed straight up over the chest)	Concentric	Horizontal travel of bar-proxy from touch to lockout toward the head	< 3 cm cranial travel	1
BP-4	Hips lifting off the bench	Concentric	Hip y rises relative to its touch-phase value. Owner decision 2026-11-22: switched off by default (bp4HipRiseCheckEnabled = 0). It fired on 7 of 8 measured bench sets although the glutes stayed on the pad: the hip point is hidden by the bench and plates, and a legal arch moves it. The AI review is told that an arch with the glutes on the pad is not BP-4. To be revisited together with camera framing guidance.	> 3 cm	3
BP-5	Bouncing off the chest	TOUCH	Dwell time at minimum bar height	< 80 ms and reversal acceleration above tunable limit	2
BP-6	Wrist extension (bent-back wrists)	Any	Angle between forearm (elbow→wrist) and hand (wrist→index)	> 30°	2
BP-7	Soft lockout	LOCKOUT	Elbow angle	< 165°	1
BP-8	Uneven lockout / bar tilt	—	Visual check only	n/a	2
BP-9	Feet moving / loss of leg drive	—	Visual check only	n/a	1
7.4 Overhead press (strict)
ID	Fault	Phase	Signal	Default threshold	Sev
OP-1	Excessive layback	Concentric	Trunk inclination from vertical (shoulder behind hip)	> 15° (tunable 10–20°)	3
OP-2	Bar drifts forward / around the face	Concentric, mid-range (bar between chin and top of head)	Horizontal distance bar-proxy ↔ vertical line through midfoot (or shoulder if midfoot invalid)	> 8 cm forward	2
OP-3	Lockout not stacked (bar not over shoulder/midfoot, head not through)	LOCKOUT	Horizontal distance bar-proxy ↔ shoulder vertical line; elbow angle	> 5 cm or elbow < 165°	2
OP-4	Elbows behind the bar at start	RACK (setup)	Elbow x relative to wrist x along the body axis	Elbow caudal/behind the wrist	1
OP-5	Knee dip (push-pressing a strict press)	Concentric start	Knee angle decrease before bar leaves the rack position	> 10°	1
OP-6	Rack position drifted forward	RACK	Horizontal distance bar-proxy ↔ shoulder	> 8 cm forward	1
7.5 Personal baselines (P1, but design the data model for it in P0)
ID	Requirement
BASE-1	"Calibration set": the user marks a light set as a baseline for a lift. The app stores the median start-position angles (back angle, shin angle, bar-to-shoulder offset), ROM, and the normalized landmark sequence of the best rep.
BASE-2	Baseline-relative thresholds (where listed) replace absolute ones once a baseline exists; the Settings → Thresholds screen shows both.
BASE-3	"Best rep" auto-selection per set: fewest faults weighted by severity, tie-break on highest mean concentric velocity; the user can pin any rep as the reference. The reference drives the ghost overlay (Section 10).
8. Cue engine (arbitration and delivery)
   ID	Requirement
   CUE-1	Cue timing modes (setting): A — Setup + between reps only (default); B — A plus mid-rep cues during the eccentric only; C — Silent (visual only). No mode speaks during the concentric.
   CUE-2	At most one spoken cue per opportunity (setup window, between-rep pause); choose the highest severity, then the most recently-unseen fault; ties broken by the lift's priority order (Appendix B).
   CUE-3	Setup cues repeat at most every 3 s while the condition persists, and the app says "Set" once all setup checks pass for 0.5 s.
   CUE-4	Between-rep cue is spoken only inside a detected pause (SEG-5). If the next rep starts first, the cue is not spoken; it is shown on the rep card and may be included in the debrief.
   CUE-5	The same fault cue is not repeated on consecutive reps; on the third occurrence in a set it escalates to the "tip" variant (longer sentence), after which it is silent for the remainder of the set and flagged for the debrief.
   CUE-6	Positive reinforcement: when a previously-flagged fault is absent on the next rep, say "Better" (once per fault per set). When a rep has no faults, say "Good" (setting: on/off, default on).
   CUE-7	Confidence gate: no cue is spoken if any landmark used by the check was invalid during the evaluation window, if framing is not green, or if pose fps dropped below 15 during the rep. Show a small "low confidence" glyph instead.
   CUE-8	Cue wording comes only from the cue library (Appendix B) in L1. Max 6 words for setup/mid-rep cues, max 12 for between-rep cues, max 25 for tips. Every cue (spoken, AI `correction_cue`, Video caption, and Trends) is phrased as a concrete action telling the lifter what to do, never merely restating what went wrong, and is labeled `"Correction cue"` in the UI (owner/tester feedback 2026-11-17).
   CUE-9	Audio: pre-synthesized files for every library cue (generated with the device TTS at first launch and whenever the voice changes); dynamic text via TTS; request transient audio focus with ducking; respect Bluetooth output. Document that Bluetooth adds ~150–250 ms latency and that mode B is therefore best with the phone speaker.
   CUE-10	A cue log (text, timestamp, fault id, triggering values) is stored per set for debugging and for the Voice Cues view in the rep card. Only cues logged by the live session are stored; the post-set pass never simulates cue logs. Each entry records `delivered` (the arbiter decided to speak) and `spoken` (the audio engine reported that playback started at a non-zero volume). The Voice Cues view and the per-rep cue line are shown only for entries with `spoken = true`; sets with no spoken cue show neither (owner feedback 2026-11-28). Whenever a saved set's reps are written again (a re-measure from the barbell plate, an AI re-analysis, a landmark repair), the fault rows take their "cue was spoken" mark from the set's stored cue log (M_PLT6, 2026-12-12); until then those paths wrote the rows without the mark.
   CUE-11	Never issue motivational or "keep going / push through" cues; never issue a "stop" cue (the app is not a spotter). If a rep is failed (SEG-7), say nothing until set end.
9. Gemini integration
   9.1 Post-set debrief (L3) — P0
   ID	Requirement
   GEM-1	Trigger: automatically at SET_END if the upload policy allows (Wi-Fi only / any network / never → rules-only); otherwise queued, visible in the set's status. Manual "Analyze now", "Quick debrief (Flash)" and "Re-analyze" actions.
   GEM-2	Inputs: (1) system instruction (9.3); (2) context: lift, variant, load and units if entered, target reps, lifter profile basics (height, experience level, any user-entered notes such as "recovering from low-back tweak"), camera side and framing status; (3) kinematic JSON (9.4) from the offline pose pass (POSE-12); (4) the set video; (5) per-rep keyframes; (6) the previous set by the owner's rule (S2S-1, Section 9.8), when that set has an AI review: how long before this set it was recorded, its load and rep count, and its review's summary, issues with their rep numbers and next-set focus, in one section of the request (S2S-2); when there is none the request says so. Until 2026-12-11 this was the previous ≤ 3 debriefs for the same lift from any day, variation or load.
   GEM-3	Video preparation and sampling. Trim to the set (±2 s). With the default recording format (CAM-3: 720p30 at 2.5 Mbps) the clip is sent as recorded — no transcoding; only the "High quality" recording option transcodes a 360p–480p proxy with Media3 Transformer before upload. Cap 90 s per request (longer sets: first 90 s plus phase stills for the remainder, or the Files API if the SDK supports it). Set the video sampling rate explicitly in the video metadata: default 8 fps for clips ≤ 60 s, 5 fps for 60–90 s; static processing mode; low media resolution by default (a "high detail" setting raises media resolution and is shown with its cost). Always also attach phase stills — in this document also called "keyframes" — which are JPEG still images decoded from the recording at the key instants of each rep (setup, first 150 ms of the concentric, mid-point: bar-at-knee / bottom / mid-press, lockout), long edge 768 px, sent as separate image parts at medium media resolution (560 tokens each). They give the model a sharper look at the instants that matter than the 70-token video frames do, independent of the sampling rate. Implementation note: "keyframe" here does not mean a codec I-frame / sync frame. Extract stills by decoding the exact frame at the requested timestamp (e.g., MediaMetadataRetriever OPTION_CLOSEST, not OPTION_CLOSEST_SYNC, which can return a frame up to one GOP — about a second — away). If the SDK does not expose video metadata (fps / start / end), call the REST endpoint directly for this request rather than silently falling back to 1 fps. Owner decision 2026-11-21: when the stored clip is longer than the 90 s cap, the excess is to be cut from the walk-in and the walk-out at both ends, keeping the reps, instead of sending only the first 90 s. Not yet implemented (the code still sends the first 90 s); to be built when a set first exceeds the cap.
   GEM-4	Output: strict JSON per the schema in Appendix C, requested via the SDK's response-schema / JSON mode. Validate on receipt; on schema failure, retry once with a repair instruction; on second failure, show the rules-only report and the raw text in a collapsed "model output" section. Owner decision 2026-11-21: "schema failure" means structure only — unparseable JSON, a missing or blank required field, a value outside its range or enum, an issue without rep numbers or a timestamp range, or the safety flag without a reason. The Appendix C lengths are stated to the model but a review is never rejected for running over them: text is shown as written up to twice its length and cut at a word boundary beyond that, and more than 3 issues or positives keep the first 3 (eight complete reviews of real sets had been discarded, after a second paid request each, for text 2 to 92 characters over). When a saved set is re-checked on the phone and still has no AI review, the reason its last AI review failed is carried over to the new rules-only report so the retry notice stays. Network timeouts for the review are named constants (connect 20 s, write 120 s, read 120 s) and are not lifter settings; a 240 s read limit was tried and withdrawn on 2026-11-22 because a request that got no answer then cost four minutes before its retry. Only one AI review of a set runs at a time: a request for a set whose review is still running is ignored (two paid reviews of one set had run side by side). Each review records what started it, how many attempts it took and how long each took, with its usage (GEM-8).
   GEM-5	Model: gemini-4-argon by default for the debrief ("Deep" is the default — this is the product's core output). "Quick debrief" uses the Flash model with the same contract for cheaper/faster passes. Show the model, latency and token usage in the report footer.
   GEM-6	The app cuts snippets from the local recording at the returned timestamps (padding 0.5 s each side), renders overlays on playback (Section 10), and never uploads anything beyond what GEM-3 describes.
   GEM-7	The 2-sentence summary is spoken via TTS when the report arrives if the lifter is still on the Live/Review screen; otherwise it is shown silently. Spoken text spells out "rep" as "repetition" (the speech engine read it as "representative"); text on screen is unchanged.
   GEM-8	Cost guardrail. Before sending, estimate input tokens = (clip seconds × sampled fps × tokens per frame) + (keyframes × tokens per image) + text tokens, and output tokens = JSON (~1.5k) + thinking allowance; price both with the current rates (Appendix E) and show the estimate, the actual usage_metadata counts after the call, and a per-session running total in Settings → Usage. Calibrate the estimator against actuals. Default configuration (8 fps, low media resolution, 20 keyframes at medium resolution, low thinking) costs ≈ $0.15 per set on Argon at introductory pricing (≈ $0.31 at standard pricing from 1 Dec 2026) and ≈ $0.06 on Flash; a 15-set workout ≈ $2.3 (introductory) to $4.6 (standard) on Argon. Worked numbers in Appendix E. Settings expose fps, media resolution, keyframe resolution, thinking level and model so the owner can tune cost against quality.
   GEM-9	Disagreement handling: the schema includes a field where the model states any disagreement between what it sees and the measured values; the UI shows these as "Model note (unverified)". Measured values are never overwritten.
   REP-AI-1	AI video rep-count verification: the post-set debrief schema includes optional `observed_rep_count` (true completed barbell reps visible in the video, excluding walk-outs, unracking, setting the bar down, or standing up empty-handed), `false_rep_indices` (1-based on-device rep indices that were non-bar / phantom movements), and `rep_count_note` (brief plain-English explanation when the count differs). Counts above `gemAiRepCountMaxPlausibleReps` (named constant surfaced in Settings) are ignored.
   REP-AI-2	Reconciliation policy: (a) if the AI observed fewer reps and pinpointed the exact non-bar rep(s) in `false_rep_indices`, drop only those flagged rep(s), renumber the remaining measured reps 1..K, remap issue rep indices, and recalculate per-set speed, fatigue, and form checks strictly from the real reps; (b) if the AI observed more reps than on-device pose tracking (e.g., occluded reps missed by the camera) — or fewer reps without pinpointing which exact rep was false (CUE-7) — convert the whole set to count-only (`count_only_reps = observed_rep_count`, measured reps cleared) so partial speeds are never displayed. Owner decision 2026-11-22 (supersedes the "observed more reps" half of (b); rule and evidence in docs/REP_COUNT_RULE.md): when the AI counts more reps than the phone measured and names no phone rep as false, the phone's measured reps are kept and the AI's count is shown as a note; the AI's count replaces them only when the AI places at least gemAiMinRepsOutsidePhoneSpan (default 2) reps outside the stretch of the recording covered by the phone's reps. On the owner's sets the phone was right in every plain disagreement of this kind (3 of 3), while the AI was right whenever the phone had lost the lifter (4 of 4). An AI count of 0 follows the same rule: measured reps are removed only when the AI names them as false.
   REP-AI-3	Persistence and transparency: AI rep-count fixups are applied on initial debrief and on manual re-analysis, survive later landmark repairs (`repairSetSegmentationFromLandmarks`) while automatically upgrading back to measured reps if improved segmentation matches the AI count, and display a brief verification note on the Set Review screen whenever the AI adjusted the rep count. Owner-approved 2026-12-11 (M_PLT4): when the AI review's count differs from the phone's measured count, the Set Review screen shows "The AI review counted X reps; the phone measured Y. The phone's measurements are shown." for plate-measured sets as well as body-measured ones, without the "Rep count verified by AI video review" lead-in; when the counts agree on a plate-measured set nothing is shown.
   GEM-10	Issues the model raises that are not in the rules' fault catalog (e.g., spinal rounding, knee cave) are shown with a "visual assessment" badge and the model's confidence; they do not generate L1 cues in future sets.
   GEM-11	Feedback loop: thumbs up/down per issue, stored with the report (used later for threshold tuning and for training the distilled classifier in Section 18; no upload).
   GEM-15	Agentic video mode experiment (developer setting, off by default): Argon supports agentic video understanding (media_processing = "agentic"; the default is "static"), in which the model itself navigates the timeline and chooses the sampling rate per slice — adaptive, model-chosen, with no documented fixed ceiling; the docs recommend static mode for clips under ~5 minutes because the agentic loop adds reasoning round-trips. Provide a toggle to send the request agentic with no explicit fps, log tokens/latency, and let the owner compare report quality against the static 8 fps default on the same sets. Promote to default only if it is at least as accurate on the owner's evaluation set (Section 19).
   GEM-16	Thinking level. The debrief request sets thinking_level = LOW by default (the task is structured interpretation of measured data plus a short video, not open-ended reasoning); MEDIUM is an evaluation variant and a user setting. Thinking tokens are billed as output and generated sequentially, so this is the largest controllable latency and output-cost lever.
   GEM-17	Stream and speak early. Request a streaming response; the schema's first field is summary, so the app parses and speaks the summary as soon as that field is complete, while issues are still streaming. Report time-to-summary and time-to-complete separately in the footer and in developer logs.
   GEM-18	Upload path and why the app records at 720p / 2.5 Mbps instead of transcoding after the set. Facts: (a) CameraX's Recorder has no fixed bitrate of its own — it takes the device manufacturer's EncoderProfiles/CamcorderProfile value unless the app sets a target bitrate explicitly (Android reference: Recorder.Builder.setTargetVideoEncodingBitRate); on current phones those defaults are roughly 10–14 Mbps for 720p and 14–20 Mbps for 1080p30 (device-specific; DEV-10 logs the actual values). (b) YouTube's published upload recommendations — a reasonable quality reference for human viewing of general content — are 8 Mbps for 1080p30, 5 Mbps for 720p30, 2.5 Mbps for 480p (support.google.com/youtube/answer/1722171). (c) What the model sees is bounded by media_resolution: 70 tokens per sampled frame at low/medium, i.e., a heavily downsampled frame — bitrate above a couple of Mbps at 720p adds nothing to debrief quality. (d) Upload time is linear in file size: size = bitrate × seconds; time = size ÷ uplink. Arithmetic for a 60 s set: 2.5 Mbps → 150 Mbit = 18.75 MB → 7.5 s at 20 Mbps, 15 s at 10 Mbps, 30 s at 5 Mbps. Device-default 1080p at 16 Mbps → 960 Mbit = 120 MB → 48–192 s. Trade-off: a static tripod shot with one moving person compresses well, so 2.5 Mbps H.264 at 720p is adequate for on-phone playback and for the phase stills (which are downscaled to 768 px on the long edge anyway, so a 1080p source does not sharpen them), while keeping upload inside the rest period. Transcoding a 1080p recording down to a proxy after the set would recover upload time but serializes an on-phone decode→scale→encode pass ahead of the upload — roughly 6–30 s for a 60 s set depending on codec throughput (derivation in Appendix E.5; energy cost is negligible, the cost is latency, complexity and an extra failure mode) — in the exact window where the lifter is waiting for the debrief. Hence the default is "record once, in the format you will upload"; "High quality" remains a user option for those who value playback fidelity over debrief latency. Use the Files API with resumable upload when available (upload starts the moment the set ends and survives connection drops); inline data otherwise (the docs allow < 100 MB inline, which the default format never approaches). P1 optimization: compress inter-rep rests longer than 3 s down to 1 s before upload, keeping a time-remap table so returned timestamps map back to the original recording (typically a 30–40% reduction for a 5-rep set).
   GEM-19	Prompt ordering for implicit caching — what and why. Facts: Gemini 4 Argon supports implicit context caching only (explicit caching is not supported) for shared prompt prefixes of 6,144 tokens or more, with durable caching enabled by default (Gemini 4 getting-started guide: docs.cloud.google.com/gemini-enterprise-agent-platform/models/start/get-started-with-gemini-4, "Implicit context caching"; Argon model page: ai.google.dev/gemini-api/docs/models/gemini-4-argon, "Caching: Supported (Implicit only)"; mechanism and cached_content_token_count: ai.google.dev/gemini-api/docs/caching). Cached input tokens are billed at the context-caching rate — $0.10 per 1M through 30 Nov 2026, $0.20 after — instead of $2 / $4 (pricing page), and the prefill work for those tokens is skipped, which lowers time-to-first-token. Why order matters: caching is prefix matching — the server reuses computation only for the leading run of tokens that is byte-identical to a recent request. Any per-set content placed early (the lifter's load, the date, the video) changes the prefix and defeats the cache for everything after it. Therefore the request is assembled as: (1) the static system instruction and coaching reference material — fault catalog, cue vocabulary, output rules, worked examples — kept identical across requests and large enough to clear the 6,144-token minimum (fill it with genuinely useful reference content, never junk); (2) per-lifter context (changes rarely); (3) the per-set video, phase stills and kinematic JSON (changes every request). Hits are best-effort, not guaranteed, and the durable tier expires within 24 h, so sets within one workout are the realistic win; confirm by logging cached_content_token_count from usage_metadata and show the hit rate in Settings → Usage. Check the caching page for Flash's minimum, which may differ.
   9.2 Post-rep enrichment (L2) — P1, off by default
   ID	Requirement
   GEM-12	Input: the rep's metrics JSON, its fault flags, and 3–5 keyframes; output: one cue (≤ 12 words), one tip (≤ 25 words), fault id (catalog id or "other"), confidence.
   GEM-13	Spoken only if it arrives within 4 s, the lifter is still in PAUSE, and no library cue was spoken for that rep. Otherwise it updates the rep card only.
   GEM-14	Disabled automatically when the inter-rep pause for the current set is observed to be < 3 s (touch-and-go).
   9.3 System instruction — required content (write it as prose in the app; this is a content spec, not code)
   Persona: an experienced barbell strength coach (powerlifting / general strength), direct, specific, uses short external cues, no hype.
   Ground truth: the kinematic JSON is measured by on-device pose tracking and is authoritative for angles, timing, bar path and rep count. Use the video to confirm, to assess things the numbers cannot (spine position, knee tracking, bar tilt, bracing, grip, foot position, control), and to flag any disagreement — in the disagreement field, never by altering numbers.
   Scope: comment only on what is visible/measured in this set. Maximum 3 issues, ranked by injury relevance first, then efficiency. Every issue must cite rep numbers and a timestamp range from this clip (format MM:SS.s; precision is bounded by the sampling rate, so prefer ranges of 0.5–3 s that bracket the event rather than single instants). If the set is clean, say so briefly and give one refinement.
   Positives: name up to 3 things done well that the lifter should keep doing, each tied to reps/timestamps where possible — these are reinforced in later debriefs if they persist.
   Continuity: when the request describes a previous set (S2S-2), say in one sentence what changed since that set: which of its issues improved, persisted or worsened. When the request says there is no earlier set, leave the comparison empty.
   Language: corrections as external cues ("push the floor away"), one concrete drill per issue, no medical diagnosis, no "push through pain" advice; if anything looks acutely unsafe (e.g., severe spinal flexion under load), set the safety flag and recommend reducing load and/or consulting a coach.
   Camera: if framing limited the analysis, say what to change next time.
   Output: only the JSON schema; no markdown; keep each text field within the stated length limits.
   9.4 Kinematic JSON — required content

Per set: lift, variant, load/units, camera side (near side L/R), framing status, scale (px/cm), pose fps stats, rep count, failed reps, set duration. Per rep: rep index, timestamps for each phase boundary (seconds from clip start), durations (eccentric, concentric, bottom dwell, pause after), ROM (cm), bar path polyline (downsampled to ~20 Hz; x,y in cm relative to start), max horizontal bar deviation (cm), peak and mean concentric velocity (m/s), key angles at key instants (back angle at start, at bar-at-knee, at lockout; hip/knee/elbow angles at start/bottom/lockout; trunk inclination max), hip-vs-shoulder rise ratio in early concentric, fault flags with measured values and confidence, "not evaluated" list with reasons (occlusion, framing). Keep under ~8k tokens by downsampling polylines.

   9.5 Follow-up questions on feedback cards ("Ask AI") — added 2026-11-16 (owner-approved)

    ID	Requirement
    ASK-1	Every feedback card on the Coach tab (the coach summary, what you did well, focus for next set, and each issue card, AI-spotted or measured on the phone) has an Ask AI button. It is disabled, with the reason in plain words, when there is no API key, no connection, or uploads are set to Never. "Look at the video again" is offered under the latest text-only answer and follows the upload policy (Wi-Fi only waits for Wi-Fi).
    ASK-2	A question can be typed or spoken. Voice uses the phone's speech recognition for a single utterance (no wake word). The recognised question is shown in the text box before anything is sent.
    ASK-3	The question is sent with that card's content as the lifter sees it (title, what was seen, why it matters, cue, drill, reps, whether it was measured on the phone or spotted by the AI), the set's lift, variation, load, camera view and measured per-rep numbers, and the latest earlier questions and answers on the same card. A count-only set sends no speeds. By default no video is sent; "Look at the video again" re-asks the latest question with the card's clip (or the set's clip) attached, with the sampling rate set explicitly (GEM-3) from Settings.
    ASK-4	Answers are plain English, at most the configured number of sentences, labelled as AI. The AI is told it may not invent measurements and must say so when something was not measured or the camera angle could not show it. An answer that quotes a speed, angle or distance that is not among the numbers it was sent is retried once and, if it still does, not shown (CUE-7).
    ASK-5	Answers are shown under the card. An answer to a question asked by voice is read aloud (setting, on by default); typed questions are answered silently.
    ASK-6	Questions and answers are stored on the phone with the set, per card, survive app restarts and a re-run of the AI review, and are deleted with the set.
    ASK-7	The model, the longest answer, how many earlier questions are sent and read-aloud are named settings surfaced in Settings (default model: the current flash-class model, gemini-4-hydrogen). No model names appear in the consumer UI.
    ASK-8	Each question's token use and cost are recorded in the usage ledger like AI reviews, including attempts whose answer could not be shown.
   9.6 Gemini fallback when a set cannot be analyzed on the phone — added 2026-11-22 (owner-approved)

    Until the on-device model of Section 18 exists, a set the landmark pipeline cannot follow is analyzed from its video by the AI review. Built in two phases: FB-1..5 and FB-7..10 first, FB-6 second.

    ID	Requirement
    FB-1	Trust check. After the on-device pass, and again after each AI review, one rule for all four lifts and their variations decides whether the on-device analysis stands. It does not when: someone was in the picture but no rep was found; the lifter was out of view for more than the poor-tracking limits; the AI review counted a different number of reps and did not say which on-device reps were wrong (REP-AI-2b); or the AI review saw a different lift (FB-4).
    FB-2	Automatic AI review. A set that fails the trust check is reviewed automatically under the upload policy (GEM-1), in the same single request as the normal review. With no key, no connection or uploads set to Never, the set says the review is pending and why.
    FB-3	The AI review also returns: detected_lift (the lift performed, judged from the video alone; one of the four lifts or OTHER), rep_times (start and end of every rep it counted, seconds from the start of the sent clip, one entry per counted rep), and lifter_box (the part of the picture containing the lifter, as fractions of the frame). Rep times are converted to raw recording time at the response boundary (REC-4). These answers never invalidate a review: an unusable one is dropped, and rep times are used only when there is exactly one per counted rep.
    FB-4	Wrong lift selected. When detected_lift differs from the lift the set was filmed as, the app re-runs the on-device analysis as the detected lift from the saved landmark stream (no upload), relabels the set automatically, shows "Filmed as X, analyzed as Y" with an Undo, and requests one new AI review for the corrected lift automatically. Undo restores the original lift and its analysis and is not overridden again.
    FB-5	AI-estimated set. When the set still cannot be measured on the phone, the Reps tab lists the reps the AI counted with their times, each tappable to jump the video there, labelled as an AI estimate. No speed, tempo or bar path is shown or estimated; those views say in one plain sentence why they are empty (CUE-7). Form findings come from the AI review with the existing "visual assessment" badge (GEM-10).
    FB-6	Re-scan on the lifter (second phase). When the tracker followed the wrong person or lost the lifter and the video is on the phone, the video is re-scanned cropped to lifter_box and the result is kept only when its rep count equals the AI's count. A confirmed re-scan yields measured reps, speeds and bar path; otherwise FB-5 applies.
    FB-7	Every set shows how it was analyzed: measured on the phone, measured after a re-scan, or AI estimate; when it is not the first, one sentence says why (lifter lost, no reps found, the AI counted differently, different lift).
    FB-8	The AI's count, rep times, lift and lifter box are stored with the set and exported with the dataset (DEV-7, DEV-12) as labels for the on-device model.
    FB-9	Eval. The saved-set eval scores the AI side against the lifter's ground truth per set (rep count, lift, rep times where known), per model. A model or prompt change must not make any set worse. This gates the model switch. Status 2026-11-22: the runner reports the stored reviews' rep count and lift per set; the per-model comparison on the saved videos and its gate are not built yet. Status 2026-12-11 (M_PLT4): for sets filmed with the wrong lift selected the runner requires every stored review that names a lift to name the lift performed, and for sets marked expectsProgressNote it requires the latest stored review to carry a non-empty progress_vs_previous; both are recorded in the baseline and a later miss fails the run. Stored reviews only: re-running a model on the saved videos is still not built. Status 2026-12-11 (M_S2S1): the runner also checks which set the previous-set rule (S2S-1) picks on sets where the lifter named it (three sets); whether the comparison sentence itself is right is not scored and needs the lifter's fault labels.
    FB-10	Model routing. The FB-3 answers ride on the review request that already watches the video; no separate pre-check request is made. Whether a cheaper model is accurate enough for count, lift and rep times is decided by FB-9.

   9.7 Gemini-anchored barbell plate tracking — added 2026-11-23 (owner-approved Option A)

    When MediaPipe pose tracking fails due to rack/plate occlusion, off-axis angles, or top-down lifts (e.g. RDL), the barbell plate itself remains visible from almost every gym camera position and provides an exact physical ruler (45 cm IWF standard plate diameter).

    ID	Requirement
    PLT-1	Single-frame plate localization. After the post-set AI review returns rep_times, the app extracts one upright JPEG frame near rep 1 via MediaMetadataRetriever OPTION_CLOSEST (never sync-frame) and asks a flash-class Gemini model (plateLocatorModelId, default gemini-4-hydrogen) for the closest moving barbell plate's native box_2d [ymin, xmin, ymax, xmax] (0..1000) and is_standard_45cm flag. The box is cached per set in Room (sets.ai_plate_box_json, DB v10 MIGRATION_9_10) in raw recording time t_rec (REC-4) so subsequent re-checks do not repeat the call.
    PLT-2	Color-agnostic, rotation-invariant 30 fps plate tracking. A pure-Kotlin streaming tracker (BarbellPlateTracker) learns a 3D CIE-Lab foreground-vs-rim likelihood model plus an adaptively updated inscribed 70% RGB NCC template from the single anchor box, streaming sequentially backward over the short pre-anchor buffer and forward across the rest of the set at pltTrackTargetWidthPx (270 px) in bounded memory (<25 MB) with zero OpenCV dependency. Works across yellow, red, blue, green, black, and iron plates even when plates spin on the sleeve.
    PLT-3	Per-rep kinematics from the plate. Scale is calibrated directly from the anchor plate's vertical diameter divided by pltStandardPlateDiameterCm (45.0 cm). Within each Gemini rep window, the tracker extracts raw t_rec phase timestamps, eccentric/concentric/dwell/pause durations, ROM (cm), mean concentric velocity over 10–90% of upward travel, 0.20 s peak velocity, max horizontal drift (cm), and ~20 Hz bar-path samples.
    PLT-4	Primary post-set measurement for barbell sets. When tracking succeeds (isStandard45cm == true, every rep extracted, and overall locked frame fraction >= pltMinLockedRepFraction), plate-tracked reps are persisted as counted RepEntity rows (preserving overlapping MediaPipe joint angles and faults when available) with SetAnalysisSource.PLATE_TRACKED (treated identically to MEASURED across Reps & Speed, Slowdown %, Effort, Bar Path, and Trends) and countOnlyReps = 0.
    PLT-5	Safe fallback (CUE-7). When the plate is non-standard (e.g. small 10 lb/25 lb plate or dumbbell), no plate box is returned, or lockedRepFraction < pltMinLockedRepFraction, plate tracking is rejected without emitting bad numbers; existing MediaPipe measured reps or AI_ESTIMATE fallback are preserved.
    PLT-6	Settings & model routing. plateLocatorModelId and all plt* thresholds (pltEnabled, pltStandardPlateDiameterCm, pltMinTrackConfidence, pltMinLockedRepFraction, pltTrackTargetWidthPx) are named constants surfaced in Settings; usage is recorded in the usage ledger.
    PLT-7	No automatic startup API backfill. Older sets are never sent to Gemini on app launch; landmark-only repairs preserve existing PLATE_TRACKED measurements and never trigger Gemini calls.
    PLT-8	Real-video verification & unit coverage. Pure-Kotlin BarbellPlateTracker is verified on real gym videos across camera angles, lifts (squat, RDL, OHP, bench), and plate colors (yellow, red), alongside pure-Kotlin unit tests and Robolectric pipeline + UI tests.
    PLT-9	Pure plate-wave rep segmentation (zero MediaPipe, zero Gemini rep_times dependency). BarbellPlateTracker.segmentRepsFromTrajectory segments reps directly from the calibrated 1D vertical plate trajectory y_cm(t) using hysteresis peak/valley detection (pltWaveHysteresisCm = 12.0 cm) and P75 ROM gating (pltWaveMinRepRomCm = 20.0 cm, pltWaveMinRomFractionOfP75 = 0.55), automatically distinguishing top-start lifts (squat, bench, RDL) from bottom-start lifts (OHP, floor deadlift) and rejecting short unrack/re-rack jitter. VideoPlateTrackRunner uses a two-pass bounded-memory MediaCodec pipeline (forward from anchor, then chunked 1.5 s backward passes, <35 MB peak RAM) so full clips are tracked cleanly from any anchor timestamp. Owner-approved 2026-12-11 (M_PLT4): a cycle is rejected as jitter when it lasts less than pltWaveMinRepDurationMs (default 650 ms) from turning point to turning point, and as too long when the movement itself, once the standing time before the rep and the pause after it are trimmed off, lasts more than pltWaveMaxRepDurationMs (default 16 000 ms). Before this change the 16 s limit included the standing time, which dropped a first rep that followed a 10 s stand (Nov 30 9:07 PM squat).
    PLT-10	Resilient anchor frame selection & 3-model plate-locator fallback. When Gemini rep_times is empty or fails strict FB-3 observed_rep_count consistency, usableRepTimes retains valid non-backwards ranges as optional anchor hints (without weakening FB-3 strict repTimes), and VideoPlateTrackRunner.findPeakMotionAnchorRawMs selects a mid-rep peak-motion anchor frame directly on-device via ~2 fps 90p frame-difference energy. Single-frame plate localization uses a 3-model fallback chain (plateLocatorModelId -> flashModelId -> debriefModelId) so transient 503/timeout on the primary locator never drops bar speed.
    PLT-11	One-tap measurement & re-measurement for every set with a video. MeasureBarSpeedCard appears on any unmeasured set with a stored video and API key even when ai_rep_times_json is absent. Measured sets whose analysisSource != PLATE_TRACKED, and plate-measured sets in the cases of PLT-16, expose "Re-measure from Barbell Plate" inside More options (preserving overlapping MediaPipe joint angles and faults while replacing speed/bar path with plate kinematics). FramingGuideCard clarifies that bar speed & path track the barbell plate directly (preserving TRK-3 "Tracking looks good."). Owner-approved 2026-12-12 (M_PLT6): when a set is measured again, the form rules of its body-tracking reps are worked out exactly as an AI re-analysis works them out: over the frames of the stored clip, with the camera view the set was filmed from, the lifter's personal baseline and the box depth (OfflinePosePass.analyseSavedSetBodyTracking, shared by both paths). A check that the camera view switched off therefore stays off, and the front/rear checks keep running (CUE-7). Until then a re-measure assumed a side view and left out the baseline, which added side-view flags to sets filmed at an angle or from behind and dropped their knee and hip-shift flags.
    PLT-12	Real-video, unit, and Robolectric verification for PLT-9..PLT-13. Verified on 11 real gym videos (12 cases including a small 5 lb blue change plate on set_52) using production pure-Kotlin BarbellPlateTracker with zero Gemini rep_times and zero MediaPipe landmarks, alongside :core unit tests (>=90% JaCoCo) and :app Robolectric pipeline + UI tests.
    PLT-13	All plate sizes via 3-tier physical ruler & adaptive decode resolution. PlateAnchorContract prompts Gemini to box the largest outermost plate on the nearest sleeve and return estimated_diameter_cm and diameter_confidence (HIGH/MEDIUM/LOW) for any plate size (45 cm bumpers/45 lb iron down to 2.5 lb change plates). BarbellPlateTracker.resolveScalePxPerCm applies a 3-tier ruler: (1) standard 45 cm diameter; (2) HIGH/MEDIUM estimated diameter cross-checked against steady pose standing height (resolution-normalized scalePxPerCm / poseFrameHeightPx); (3) steady standing-height fallback for LOW confidence, rejecting cleanly (CUE-7) only when neither plate diameter nor steady standing size is available. When the boxed plate spans < 8% of frame height, VideoPlateTrackRunner boosts decode short-edge resolution to pltSmallPlateTargetWidthPx (360p).
    PLT-14	On-device Apache-2.0 plate detector & motion-gated selector. OnnxDfinePlateDetector runs Apache-2.0 D-FINE-Small (aguxez/snap-plate-dfine-small-v87-gt25, plate_detector_dfine.onnx staged outside git via :app:downloadPlateDetectorModel with SHA-256 verification) over MIT-licensed ONNX Runtime Android (16 KB ELF aligned) on up to 3 peak-motion OPTION_CLOSEST frames (early-exiting on frame 1 when confidence >= pltOfflineEarlyExitScore and motion >= pltOfflineEarlyExitMotion). Pure-Kotlin OfflinePlateSelector decodes padded 672x672 coordinates, filters out oversized lifter boxes and stationary rack storage plates via physical plate geometry + local frame-difference motion energy (>= pltOfflineMinMotionEnergy), and selects the closest moving plate. Owner-approved 2026-12-11 (M_PLT4): the frame-fraction size limits did not stop a lifter filmed from far back from being picked as the plate. A detected box that contains a shoulder, a hip, a knee and an ankle of the tracked lifter (pose frame within pltOfflineLifterPoseMaxGapMs of the candidate frame, joints at or above pltOfflineLifterJointMinVisibility, mapped from the pose frame into the stored video) is the lifter and is never chosen; when the lifter's standing size is known, neither is a box that works out taller than pltOfflineMaxPlateHeightCm (default 95 cm). When these checks leave one of the starting candidate frames without a moving plate, the frames pltOfflineRetryStepMs (default 500 ms) and twice that later are looked at, up to pltOfflineMaxExtraFrames (default 4) extra frames per search.
    PLT-15	Ruler for a plate found on the phone (CUE-7). Rewritten 2026-12-11 (M_PLT5, owner-approved). The plate itself is the ruler: OfflinePlateSelector.buildOfflineAnchorBox takes a plate found on the phone as a standard plate (pltStandardPlateDiameterCm, 45 cm). The lifter's standing size cannot settle the plate's size, because the plate is not at the lifter's distance from the camera: the plate on the near end of the bar looks bigger, one on the far end smaller (on 56 of the owner's saved sets, real 45 cm plates worked out at 34 to 84 cm). With a steady standing size, the size the box works out at (boxHeightFrac / poseScaleNormPerCm) is used only to catch a box that is clearly too small: under pltOfflineSmallPlateBelowCm (30 cm) it is a small plate of that size, backed by the standing-height ruler as before; under pltOfflineMinPlateCm (12 cm) it has no ruler. Without a steady standing size the Settings constant pltOfflineDefaultPlateDiameterCm applies (default 45.0 cm; 0.0 enables strict CUE-7 rejection), unchanged. A box that works out taller than pltOfflineMaxPlateHeightCm is rejected before this (PLT-14, M_PLT4). A saved pick that the phone found by itself has its ruler worked out again by this rule each time it is used (OfflinePlateSelector.withCurrentRuler); picks from the cloud locator and picks made by hand are kept as stored. Until 2026-12-11 a plate that worked out at more than 55 cm was measured with the lifter's standing height, which stretched every distance and speed by how much nearer the plate was (16 to 70% on six of the owner's sets), and one that worked out between 30 and 34.9 cm was taken as a small plate. Known limit: a plate that really is smaller than 45 cm is read as 45 cm unless it works out under 30 cm. The owner's plates are all 45 cm; telling plate sizes apart from the picture is a later step, and until then a pick made by hand with its size (PLT-17) covers a smaller plate.
    PLT-16	Offline-first set-end execution & mode setting. OfflinePosePass.processRecordedSet runs plate tracking at set end even when completely offline (UploadPolicy.NEVER, airplane mode, or no Gemini API key) without making any network calls. PlateDetectionMode (OFFLINE_FIRST [default, falling back to Gemini 3-model chain only when online and offline detection misses], GEMINI_FIRST, OFFLINE_ONLY) and all pltOffline* thresholds are surfaced in Settings. Owner-approved 2026-12-11 (M_PLT4): a plate pick that was found automatically (saved with the set, found on-device, or returned by the cloud locator) is checked with the PLT-14 lifter and size checks each time it is about to be used; a pick that fails is discarded and the search runs again. A pick the lifter made by hand (PLT-17) is never discarded. "Re-measure from Barbell Plate" is offered on a plate-measured set as well when the AI review counted a different number of reps than the phone measured, so that a wrong saved pick can be replaced without a new AI review. From 2026-12-11 (M_PLT5) it was also offered on a plate-measured set that was measured with the lifter's standing height instead of the plate; that rule is replaced by the next one. Owner-approved 2026-12-12 (M_PLT6): a re-measure the lifter starts looks afresh for a saved pick that the phone had found by itself. The on-device search runs again, looking at the moments of most movement first and at the AI review's first rep after them, and its pick replaces the saved one. When that search finds nothing, the saved pick is used (with its ruler by PLT-15) and the cloud locator is not asked. A saved pick from the cloud locator, or one made by hand, is used again as stored. When the new pick cannot be followed through the reps, the set keeps its numbers and its saved pick; the pick of a failed attempt is stored only on a set that had none. "Re-measure from Barbell Plate" is therefore offered on every plate-measured set whose saved pick the phone found by itself (SetAnalysisNotices.offersPlateRemeasure, plateMeasuredFromPhonesOwnPick), which includes a set measured with the lifter's standing height, and as before when the AI review counted differently. Owner's decision 2026-12-12 (M_PLT6B): every plate search on the phone, at the end of a set, inside an AI re-analysis and in a re-measure, looks at the moments of most movement first and at the AI review's first rep after them (OfflinePosePass.tryPlateTrackAndPersist). Until then the search at the end of a set and inside an AI re-analysis looked at the AI review's first rep first whenever the review's rep times were known; at that moment the lifter can be standing still with the bar, and the search then took the lifter's upper body for the plate. The frame sent to the cloud locator is not changed: the AI review's first rep when known. Not changed either: an AI re-analysis uses a saved pick again when it passes the checks.
    PLT-17	Offline 1-tap "Pick Plate Manually" & diameter picker. MeasureBarSpeedCard and Re-measure from Barbell Plate work even without a Gemini API key. PlatePickerDialog renders an upright OPTION_CLOSEST mid-rep frame where the lifter taps the plate center, adjusts the rim ring, and selects any plate diameter (45 cm, 36 cm / 35 lb, 30 cm / 25 lb, 23 cm / 10 lb, 20.5 cm / 5 lb) to measure 100% offline via OfflinePosePass.trackPlateWithManualAnchor.
    PLT-18	Offline real-video, unit, Robolectric, and 16 KB ELF verification. Verified 11/11 exact rep counts and 100.0% frame lock end-to-end across all 11 real gym videos (55-164 ms detection, zero Gemini, zero MediaPipe), alongside OfflinePlateSelectorTest, PipelineIntegrationTest, BenchBugsUiAndHistoryRobolectricTest, :core >=90% JaCoCo, and :app:verify16KbAlignment.
    PLT-19	Bar-travel check for plate-measured sets (CUE-7). Added 2026-12-12 (M_PLT7, owner-approved). A lifter's bar travel for one lift and variation hardly changes from set to set, so a plate-measured set whose travel is far from the lifter's other plate-measured sets was probably measured from the wrong object or with the wrong ruler. PlateTravelCheck compares the set's typical travel (the median over its counted reps) with the lifter's usual travel (the median over the typical travel of the lifter's other plate-measured sets of the same lift and variation). With fewer than pltTravelCheckMinOtherSets other sets (3) it says nothing. When the two differ by more than pltTravelCheckMaxDeviationPct (25%), the set's review screen shows one line under the speed tiles, for example "Bar travel reads 21 cm here. Your other Conventional Deadlift sets read about 54 cm. The plate may have been picked wrongly.", with a button that opens Pick Barbell Plate Manually (PLT-17). The button is left out when the set has no video or plate tracking is switched off. The check only warns: it changes no stored number, hides none, and does nothing by itself. It needs no AI and no network. It is worked out when a set's review is loaded; nothing is stored for it. Sets measured from the body are neither judged nor counted among the other sets (they use another ruler). Both numbers are named thresholds listed in Settings (Section 0 #3). Known limits: a real change in how the lift is done (a deficit, another box height) is flagged too; when half of a group is wrong the check cannot tell which half and flags both; errors under the limit are not caught. The check replaces the AI cross-check of bar travel considered on 2026-12-11: in its test the AI review gave back the phone's own travel figures on 3 of 10 sets.

   9.8 Comparing a set with the one before it — added 2026-12-11 (owner's rule)

    The AI review says in one sentence how a set compares with an earlier one (progress_vs_previous, Appendix C). The owner found this helpful on a deadlift set and defined which earlier set it is to be compared with. The sentence is part of the review already paid for; no extra request is made.

    ID	Requirement
    S2S-1	The previous set. The previous set of a set is the set recorded right before it with the same lift and the same variation, provided that it was recorded on the same calendar day (in the phone's time zone), started at most gemPreviousSetMaxGapMin minutes before it (default 30; a named threshold in Settings) and has the same load. A load that was not entered on either set is taken to be the same; loads entered in different units are not converted and count as different. When the set right before it fails one of these, there is no previous set: an older set that would pass is not looked for. A set recorded later is never the previous set, and neither is a second stored copy of the same recording. A different variation is a different lift. After the app corrects a wrongly selected lift (FB-4), the rule uses the corrected lift and variation. The rule is PreviousSetRule in the pure-Kotlin core.
    S2S-2	The request. When the previous set has an AI review, the review request describes that set once, in its own section after the clip line: how many minutes before this set it was recorded, its load, its rep count as the app shows it, and its review's summary, issues with their rep numbers, and next-set focus. Otherwise (no previous set, or one without an AI review) the section says there is no earlier set to compare with and the model is told to leave progress_vs_previous empty; a sentence it returns anyway is dropped before the review is stored. The previous set's video is not sent.
    S2S-3	The screen. On the set review, under the Coach Summary, the sentence is shown with the label "Compared with your <time> set", naming the previous set by the time it was recorded. A review stored before 2026-12-11 names no set (it was compared with up to three earlier reviews of the lift) and is labelled "Compared with earlier sets"; when the named set has since been deleted the label is "Compared with the set before this one". Without a sentence nothing is shown. The spoken summary (GEM-7) is unchanged.
    S2S-4	The stored link, and keeping the history safe. Each AI review stores the id of the set it was compared with (CoachReport.compared_with_set_id, null when none). This is database format 12; the 11 to 12 migration adds the column and keeps every row. The database is opened without a destructive fallback: a format the build cannot read makes opening fail and leaves the file as it is (until 2026-12-11 every table was dropped in that case). The app's versionCode is kept at least equal to the database format version, so Android refuses to install an older build over newer data unless a downgrade is forced; builds made before 2026-12-11 still erase a newer database when forced over it.

10. Overlays and playback
    ID	Requirement
    OVL-1	Live overlay: skeleton (near side bold, far side thin), bar-proxy dot with a 2 s trail, vertical reference line through midfoot (deadlift/squat/OHP) or through the shoulder (bench), squat depth line (knee height) that turns green at depth, phase color ring (setup amber / eccentric blue / concentric green / lockout white), rep counter, last cue text (large), confidence glyph, recording indicator, fps in debug mode.
    OVL-2	Playback overlay (snippets and full set): same as live plus collapsible angle readouts (back angle, hip, knee) at the scrub position, fault markers on the scrub bar, 0.25×/0.5×/1× speed, frame step, loop a snippet. Video tab layout (owner/tester feedback 2026-11-17): hero video viewport first, integrated player control card directly beneath, Coach-tab-style Form Checks card with green `"Correction cue:"` pill, Clips & Reps card (highlighting reps with issues), and a compact Overlays card with a collapsible color legend.
    OVL-3	Bar path comparison: all reps' bar paths overlaid on one still from the set, colored by rep index; horizontal deviation per rep listed.
    OVL-4	Ghost overlay: render the reference rep (BASE-3) as a translucent skeleton over the current rep, aligned at the hip midpoint, scaled by torso length, and time-normalized per phase (eccentric 0→1, concentric 0→1) so that the ghost is at the same phase fraction as the playing frame. Color-code joints whose angle differs from the reference by more than a tunable margin (default 10°).
    OVL-5	Overlays are drawn in Compose over the video; export of a snippet with burned-in overlays is backlog.
    OVL-6	3D rotatable stick figure from world landmarks: backlog (Section 18). Note for the future: single-camera depth is inferred and jittery; it should be labeled as approximate.
    OVL-7	Fault evidence overlays (stick-figure "show me where it's wrong"). Every issue in a debrief or rep card is rendered on its snippet with a fault-specific overlay drawn from the lifter's own landmarks: the measured segment in red, the target/acceptable zone in green, and the measured number next to it. The catalog is in the table below; Gemini-raised issues with no rule (visual assessments) use the generic variant: the region highlighted plus the keyframe side-by-side with the same instant from the lifter's reference rep.
    OVL-8	Corrected-pose ghost for static setup faults (DL-1…DL-5, OP-4, OP-6, BP-2, BP-6): draw a dashed copy of the lifter's own skeleton with the offending segment rotated/translated to the nearest acceptable value (e.g., torso rotated about the hip until the shoulder sits 0–8 cm ahead of the bar; bar moved over midfoot) so that the lifter sees their own body in the corrected position rather than a generic avatar. Not attempted for dynamic faults — the ghost of the reference rep (OVL-4) covers those.

Fault evidence overlay catalog (all drawn in the sagittal image plane; "plumb line" = vertical line through the midfoot):

Fault(s)	Overlay
DL-1, SQ-3, DL-8 (bar vs. midfoot)	Plumb line from midfoot; bar-proxy dot and trail; horizontal offset arrow with the distance in cm; green band ±3–5 cm around the plumb line
DL-2 / DL-3 (shoulders vs. bar at setup)	Vertical line through the bar; shoulder marker; green target band 0–8 cm ahead of the bar; red arrow from the band to the shoulder when outside
DL-4 / DL-5 (back angle at setup) and "leaning too far forward" generally	Torso segment hip→shoulder in red; a green wedge at the hip showing the acceptable back-angle range (baseline ±8°, or the absolute defaults); a vertical reference line rising from the hip so the lean is read against vertical; angle value shown
DL-7, SQ-2 (hips rise early / good-morning)	Two vertical arrows from the hip and the shoulder sized by their rise over the first 30% of the concentric; ratio shown; a green equal-length pair for reference; plus the back-angle wedge at concentric start vs. bar-at-knee
DL-6 (bent arms at the break)	Elbow angle arc in red with the value; a straight dashed shoulder→wrist line as the target
DL-9, SQ-6, BP-7, OP-3 (lockout)	Hip/knee/elbow angle arcs at the top frame with values; green when ≥ 165°, red otherwise; for OP-3 also the bar vs. shoulder plumb line
DL-10, OP-1 (lean back / layback)	Vertical line rising from the hip; torso segment; red wedge between them with the inclination value; green zone ≤ 10° (DL-10) / ≤ 15° (OP-1)
DL-11 (knees-first descent)	Knee angle trace vs. bar height over the eccentric, drawn as a small inset graph with the moment the knee bent before the bar passed the knee marked
SQ-1 (depth)	Horizontal depth line at knee height; hip marker; red gap arrow with the shortfall in cm; green when the hip is below
SQ-4 (heels)	Heel and toe markers; red vertical arrow when the heel rises; value in cm
SQ-5 (fast eccentric)	Timer bar for the eccentric with the duration vs. the target
SQ-7, BP-3 (bar path)	Full bar path polyline colored by phase; plumb line (SQ) or shoulder line at lockout (BP); max horizontal deviation arrow with value; for BP-3, the expected direction of travel (toward the head) drawn as a faint arrow
BP-1 (touch point)	Shoulder line across the torso; touch point marker; green band 8–20 cm caudal of the shoulder; red arrow when the touch is above it
BP-2 (forearm stack)	Elbow→wrist segment in red with angle from vertical; dashed vertical through the elbow as the target
BP-4 (hips off bench)	Hip marker trail during the press; red vertical arrow with the rise in cm
BP-5 (bounce)	Bar height trace around the touch with the dwell time annotated
BP-6 (wrist extension)	Forearm and hand segments with the angle arc; dashed straight continuation as the target
OP-2, OP-6 (bar forward)	Plumb line / shoulder vertical; bar-proxy trail; horizontal offset arrow with value; green band ±5–8 cm
OP-4 (elbows behind bar)	Elbow and wrist markers with a horizontal arrow showing which is ahead
OP-5 (knee dip)	Knee angle arc at press start with the dip value
Visual-only issues (DL-12, SQ-8, SQ-9, BP-8, BP-9)	Region highlight (lower back / knees / bar ends / feet) on the model's keyframe, side-by-side with the lifter's reference rep at the same phase fraction; the model's "what I see" text beneath; labeled "visual assessment" with confidence
11. Screens and UX flows

Readability from 3–4 m is the governing constraint on Live and Framing screens: minimum 48 sp for the rep counter and state text, ≥ 32 sp for cues, high-contrast dark theme by default.

Screen	Content & behavior
Home	Start a set (lift tiles: Deadlift / Squat / Bench / Press), recent sets with status (rules-only / analyzed / queued), lifter profile shortcut, settings.
Set setup	Lift, variant (conventional; high/low bar; strict press), load + units (optional), target reps (optional), cue timing mode, camera (rear/front), upload policy indicator, "Framing guide" illustration for the chosen lift. One tap → Framing.
Framing Assistant	Full-screen preview with skeleton; checklist (FRM-1…6) with icons; big state color; voice "Ready"; auto-arm explanation line ("Walk to the bar and set up — I'll start automatically"); manual Start with countdown; Back.
Live	Preview + OVL-1; large rep counter and phase ring; last cue text; set timer; "End set" (large, bottom corner, also reachable via auto-end); low-confidence glyph; thermal/recording banners. No other controls.
Set review	(UI-REVIEW) Header: lift, load, reps, duration, mean velocity, velocity loss. Tabs: Coach (Gemini or rules-only: summary, under it how the set compares with the one before it when the review says so (S2S-3), What You Did Well, Focus For Next Set, ranked issues with `"Correction cue:"` pill and slow-mo "See it" links; safety flag banner if set; thumbs per issue; Ask AI — no redundant Set Video & Rep Snippets card on Coach since the Video tab owns playback), Video (full set & rep clips with OVL-2, Form Checks, and best-rep ghost toggle), Details (Reps speed/fault breakdown + Voice Cues log, shown only when at least one cue was actually spoken per CUE-10 + Bar Path OVL-3). Actions: Re-analyze, Pin reference rep, Delete video (keep metrics), Add note.
History	(TRENDS-SUMMARY) Per lift & exercise variation: Set Log list of sets; Trends & VBT: KPI strip, aggregated "What You Did Well" and "Focus For Next Set" coaching summary cards across all sets of the selected variation (deterministically combined from stored AI reviews and measured form checks, zero extra AI calls), mean concentric velocity at a given load over time, strength & effort card, bar-path deviation over time, depth consistency (squat), and set-by-set comparison table. Filters by date range and load.
Lifter profile	Height, units, experience level, notes for the coach (free text, e.g., injuries to be careful about — included in GEM-2 context), baselines per lift (view/clear/re-calibrate).
Settings	Gemini API key (SEC-1), model ids (Flash/Pro), upload policy, cue voice & volume, cue timing mode default, "Good/Better" reinforcement on/off, count reps aloud, recording quality, auto-delete raw video after N days (default 14; snippets kept), Advanced → Thresholds (every default in Section 7 and the pipeline constants, with reset), Developer tools (Section 15), Usage (tokens/estimated cost), About/Disclaimer.
First launch	Disclaimer and acknowledgment (Section 14, SAFE-1), camera/mic permissions with rationale, API key entry (skippable: app works rules-only), profile height, pick a voice, 30-second framing tutorial.

Hands-free specifics: everything after "Start" on Set setup requires no touch (auto-arm, auto-end, spoken summary). "Coach, start / end set / replay last rep / what happened" voice commands are P1 (SpeechRecognizer active only in FRAMING, PAUSE-after-set and REVIEW states to limit battery and false triggers).

12. Data model (entities and key fields)
    Entity	Key fields
    LifterProfile	id, height_cm, units, experience_level, coach_notes, created_at
    Baseline	lifter_id, lift, variant, start_angles (back, shin, bar-shoulder offset), rom_cm, reference_rep_id, normalized_landmark_sequence (phase-normalized), created_at
    Session	id, lifter_id, started_at, ended_at, notes
    Set	id, session_id, lift, variant, load, units, target_reps, cue_mode, camera_facing, near_side, framing_status, scale_px_per_cm, video_uri, video_duration, trimmed_start/end, recording_fps, pose_fps_stats, status (recorded / rules_only / queued / analyzed / failed), created_at
    Rep	id, set_id, index, counted (bool), phase_timestamps, durations, rom_cm, bar_path (compressed polyline), max_bar_deviation_cm, peak_velocity, mean_velocity, angles_at_key_instants, hip_shoulder_rise_ratio, faults (list of Fault), not_evaluated (list with reasons), is_reference
    Fault	id, rep_id, fault_id (catalog), severity, confidence, phase, frame_range, measured_value, threshold_used, cue_spoken (bool), cue_text
    CueLog	set_id, timestamp, fault_id or event, text, trigger_values, delivered (bool), spoken (bool), suppressed_reason
    CoachReport	id, set_id, model, mode (flash/deep), request_token_estimate, latency_ms, raw_json, summary, issues (list), positives, next_set_focus, safety_flag, disagreement_notes, camera_feedback, created_at, compared_with_set_id (the set the review was compared with, S2S-4; null when none)
    Snippet	id, report_issue_id, rep_indices, start_ts, end_ts, file_uri (lazily cut), overlay_config
    Feedback	report_issue_id, thumbs (up/down), note
    Settings (DataStore)	all settings in Section 11; thresholds map keyed by constant name

Retention: raw set video auto-deleted after N days (default 14) unless pinned; snippets, metrics and reports retained; "Delete all data" in Settings.

13. Security, privacy and safety
    ID	Requirement
    SEC-1	Gemini API key entered by the user in Settings, stored in EncryptedSharedPreferences, never logged, never included in exports. README documents the production path: Firebase AI Logic + App Check (Play Integrity) after exporting to Android Studio.
    SEC-2	Network calls only to the Gemini API; no third-party SDKs that phone home; no analytics in v1.
    PRIV-1	Video and landmarks stay on device unless the upload policy allows the GEM-3 clip; the policy defaults to "Wi-Fi only"; an "ask every time" option exists.
    PRIV-2	Clear per-set indicator of what was uploaded (clip duration, keyframe count).
    PRIV-3	Other people in frame: multi-person detection shows an indicator; the user is responsible for framing; no face blurring in v1 (backlog).
    SAFE-1	First-launch disclaimer: not medical advice; automated feedback can be wrong; lift within your ability; the app cannot spot you. Must be acknowledged once; viewable in About.
    SAFE-2	The safety flag from GEM-4 renders as a prominent banner with the model's reason and a recommendation to reduce load / consult a coach; it is informational and never auto-changes anything.
    SAFE-3	CUE-11 (no "push through", no "stop") is enforced in the cue library and in the Gemini system instruction.
    13.1 Repository hygiene (private hobby project; no public release planned)

The project is a private, personal-use build kept in a private repository. No open-source release process, license review or distribution is in scope. Three hygiene rules still apply because they are cheap now and expensive to retrofit:

ID	Requirement
OSS-1	No secrets or environment-specific identifiers in code. API keys, Google Cloud project IDs, bucket names, model IDs and endpoints are runtime configuration (Settings / DataStore) with documented defaults; the repository must build and run with none of them set (rules-only mode).
OSS-2	Keep real recordings out of the repository. Fixture videos, landmark streams from real recordings, phase stills and evaluation bundles (DEV-7) live in the owner's private storage, not in the source tree; the repository carries only DEV-9 synthetic fixtures. A repository ignore list and a pre-commit check for media file types outside the synthetic fixtures directory enforce this.
OSS-3	Third-party notices file. Maintain a list of dependencies and their licenses as the build adds them, so that the question "what is in this app" can be answered in a minute if the project's status ever changes. If the project is ever shared outside Google, go/releasing
applies at that point; nothing else in this section anticipates it.
14. Non-functional requirements
    ID	Requirement	Target
    NFR-1	Live latency, canned cue	≤ 300 ms frame → audio start (target 150 ms); measured and logged in developer mode
    NFR-2	Pose throughput during 1080p30 recording on Pixel 8/9/10	≥ 25 fps sustained for 20 minutes; UI ≥ 50 fps
    NFR-3	Thermal behavior	45-minute session on Pixel 9 without reaching CRITICAL under CAM-8 fallbacks
    NFR-4	Battery	≤ 40% drain per 60-minute session on Pixel 9 with screen on at 50% brightness (document measured value)
    NFR-5	Storage	Default recording (720p30 at 2.5 Mbps) ≈ 19 MB/min; "High quality" 1080p30 at device-default bitrate ≈ 105–150 MB/min; warn when free space < 2 GB; auto-delete policy enforced
    NFR-6	Debrief latency	Argon, default settings: spoken summary within ~25–60 s of set end and full report within ~40–90 s (engineering estimate from the component model in Appendix E — upload, prefill, thinking, decode; no published end-to-end figure exists, so the app logs time-to-summary and time-to-complete per request and the estimate is replaced by measurements after the M1 evaluation); Flash "Quick debrief" materially faster; progress indicator; never blocks starting the next set
    NFR-7	Offline	L1 fully functional with no connectivity; queued analyses retried with backoff
    NFR-8	Reliability	The pose model is read into memory once per process and shared by every pose detector, and the re-check of saved sets waits while the live camera is running (two crashes inside the pose library on 2026-11-22: a second detector created during live tracking rewrote the model file the first was using). No crash on camera binding failure, pose init failure (show error state with retry), TTS unavailability (fall back to on-screen only), or malformed model output
    NFR-9	Accessibility	Large-text mode, high contrast, every spoken cue also shown on screen; TalkBack labels on review screens
    NFR-10	Localization	English only in v1; all strings externalized; units kg/lb
15. Developer tooling, testing and acceptance
    15.1 Developer tools (ship in Milestone 0, behind Settings → Developer)
    ID	Tool
    DEV-1	Landmark recorder: during any set, record the raw and smoothed landmark stream (image + world + visibility), frame timestamps, framing status and scale to a JSON file alongside the video.
    DEV-2	Replayer: load a recorded landmark file and run it through the full pipeline (state machine → rules → cue arbiter) without the camera, at 1× or as fast as possible, with the video shown in sync; prints the cue log and per-rep faults. This is how thresholds are tuned.
    DEV-3	Debug overlay: live angle readouts, bar-proxy coordinates, midfoot estimate, visibility per key joint, state machine state, pose fps, thermal status.
    DEV-4	Threshold editor: every constant from Sections 5–8 with live effect in the replayer.
    DEV-5	Gemini request inspector: view the last request (text parts, keyframes, video metadata) and raw response; re-send with an edited prompt.
    DEV-6	Fixture export: save a set's landmark file + expected faults as a named test fixture that the unit tests consume.
    DEV-7	Evaluation / training corpus export. For any selected sets, write a self-contained bundle: the trimmed set video, per-rep keyframes, the offline-pass landmark stream (DEV-1 format), the kinematic JSON, the exact Gemini request (text parts, media metadata, model, settings), the raw response, the parsed CoachReport, the owner's ratings and per-rep labels (DEV-8), and a manifest (JSONL, one row per set and one per rep) linking them all. Target is a local folder by default and, optionally, a Google Cloud Storage bucket in the owner's project (cdf-project-261000; bucket name configurable; upload via a signed-in Google account, Wi-Fi only). Every bundle is immutable once written (new analysis of the same set = new bundle version), so the corpus can be re-scored later as prompts, sampling rates or models change.
    DEV-8	Ground-truth labeling screen. For a set, step through reps with the overlay player and mark, per rep, which catalog faults the owner judges present (multi-select from Section 7 ids plus free text), a severity, and whether the model's report for that rep was right / partially right / wrong. Labels are stored with the rep and exported by DEV-7. This is both the evaluation ground truth and the training label source for the distilled classifier (Section 18).
    DEV-9	Synthetic lift generator (test-data tool, pure Kotlin). Produces landmark streams in the DEV-1 format from a parametric 2-D stick figure performing each lift with configurable anthropometry (segment lengths), tempo, rep count, camera scale/offset, noise/jitter level, dropout (occlusion) bursts, injected faults with magnitudes (e.g., hip-shoot ratio 1.8, depth short by 4 cm, layback 20°), and a configurable lead-in/lead-out (no person → person walking in from near the lens → settling into the start posture; the reverse at the end). This is what the automated tests run against before any real recordings exist, and it is how edge cases (partial reps, walk-offs, two people, extreme proportions, long walk-ins) are produced on demand.
    DEV-10	Device self-test (first launch on a new device, and on demand from Settings). Runs and reports, with specific pass/fail messages: camera open; triple use-case binding (or which fallback was taken); pose model load and inference time on a bundled test image; sustained pose fps over a 5 s camera sample; TTS engine availability and the pre-synthesized cue cache; microphone (P1); free storage; network reachability; API key validity via a minimal text request (if a key is set). Results are stored and attached to the diagnostics bundle (DEV-11).
    DEV-11	Diagnostics bundle. One tap exports logs (structured, last 24 h), the self-test results, device/thermal info, settings, the cue log of the last set and (optionally) the last set's bundle, for bug reports.
    DEV-12	Saved-set regression eval. Landmark streams, videos and stored AI reports of real recorded sets are kept as versioned, write-once datasets in the owner's private storage (never in the repository, OSS-2; the storage location is local configuration, OSS-1). The repository carries lifter-confirmed ground truth (rep count, variation and missed reps per set), a baseline of per-set verdicts, and a JVM runner that replays each landmark stream through the on-device pipeline and fails when any set scores worse than the baseline. Changes to segmentation, rep counting, variant classification or the Gemini model must run it and report the per-set result. The runner is not part of the default gates, because the repository must build without the dataset. Ground truth may also record the lift a set was filmed as when the wrong lift was selected (filmedAsLift) and that the set's AI review is expected to compare it with earlier sets (expectsProgressNote); both are scored as described under FB-9. Ground truth may also name the previous set of a set by the owner's rule (previousSetId), or state that it has none (noPreviousSet), together with the time zone the sets were recorded in (timeZoneId); the runner applies S2S-1 to the recording times in the dataset's manifest and holds the result to the baseline (previousSetPicked).
    15.2 Testing strategy (mandatory; applies to every milestone)

The first run on a real device must not be the first time the pipeline is exercised end to end. The implementing agent treats the following as part of each milestone's definition of done, not as a follow-up.

Architecture requirements that make the app testable

ID	Requirement
TEST-1	Frame-source abstraction. The pose/recording pipeline consumes frames from a FrameSource interface with two implementations: CameraX (production) and a video-file / landmark-file source (tests, replayer, emulator). Everything downstream of the camera — pose, smoothing, state machine, rules, cue arbiter, recording-clock alignment, overlays — must run unchanged on the file source. This is what allows the full pipeline to be exercised on the Android emulator, where the physical camera is unavailable.
TEST-2	Injectable clocks and schedulers. All timing logic (pause detection, cooldowns, auto-arm/auto-end, set timers, upload retry/backoff) uses an injected clock/dispatcher so tests run deterministically and fast.
TEST-3	Gemini client behind an interface with three implementations: real (SDK or REST), recording (captures real responses into fixtures), and fake (replays fixtures; can inject malformed JSON, truncation, errors, slow responses, and streaming chunk boundaries that split the summary field).
TEST-4	Pure-Kotlin core. Geometry, state machines, rules engine, cue arbiter, kinematic JSON builder, cost estimator, time-remap tables and schema validation live in a module with no Android dependencies so they run as fast JVM unit tests.

Test layers and what each must cover

Layer	Scope	Minimum content
Unit (JVM)	Every function in Appendix A; every fault check in Section 7; each lift's state machine; cue arbiter (priority, cooldown, escalation, confidence gate, pause gating, mode A/B/C); kinematic JSON builder; cost estimator (Appendix E constants) and usage_metadata calibration; time-remap for rest compression; snippet window math; schema validation; settings/threshold serialization	Each fault check: ≥ 1 positive and ≥ 1 negative case from DEV-9 synthetic streams at three anthropometries (short/average/tall), plus boundary cases at ±1° / ±1 cm around each default threshold proving the buffer zones; each state machine: clean set, partial rep, failed rep, re-rack, walk-off mid-set, two-person frames, dropout bursts of 3/6/30 frames, scale errors ±15%. Coverage target: ≥ 90% line coverage on the pure-Kotlin core, enforced in the build.
Pipeline integration (JVM + Robolectric or instrumented)	File source → offline pose pass → segmentation → kinematic JSON → (fake Gemini) → report → snippets → persistence	Runs on the owner's recorded fixture videos (DEV-6) as they accumulate, and before that on DEV-9 synthetic streams; every fixture is exercised with 0 s, 15 s and 90 s lead-ins (REC-7); asserts rep count, phase timestamps in raw recording time within ±2 frames, fault flags, snippet ranges, phase-still instants, Room contents; a golden-file test that fails on any unintended change to the kinematic JSON or the request body sent to Gemini.
Gemini contract	Request shape and response handling	Golden request test (model id, fps/resolution/thinking fields present, schema attached, summary-first field order); fake-client tests for: valid, missing fields, extra fields, wrong types, truncated JSON, empty issues, timestamps out of range, safety flag, streaming split mid-field, HTTP 429/5xx with retry, timeout → rules-only fallback. A manually triggered live smoke test (sends a 5 s bundled clip, asserts schema-valid response and logs tokens/latency) that is run and recorded before each milestone's acceptance.
UI (Compose instrumented, emulator)	Every screen in Section 11	Navigation graph; first-launch flow; permission grant/deny/"don't ask again" paths; Set setup → Framing (file source) → Live → Review → History; settings persistence across process death; threshold editor round-trip; large-text/contrast mode; TalkBack labels present; rotation and configuration changes mid-set do not stop recording or lose state.
Device / hardware (instrumented, physical Pixel)	What the emulator cannot do	CameraX binding matrix (triple, fallback) with explicit assertions on which path was taken; live pose throughput ≥ 25 fps over 60 s while recording (POSE-10), logged; recording-clock alignment (landmark timestamp ↔ video frame within ±1 frame, verified with a flashing-LED or on-screen timecode fixture); canned-cue latency measured frame→audio (NFR-1); thermal degradation ladder triggered via the thermal-status test hook; Bluetooth route change; TTS unavailable.
Robustness / failure injection	Every failure path in NFR-8 and Section 13	Camera busy or denied; pose model missing/corrupt; low storage; airplane mode at each stage (before set, mid-upload, mid-response); invalid/missing API key; app killed mid-set (recording finalized, set recoverable); clock jumps; corrupted fixture files; model output that contradicts measurements (shows "Model note", never overwrites).
Performance	Budgets in Section 14	Offline pose pass on a 60 s fixture completes within 2× real time on a Pixel 9; replayer runs all fixtures without a dropped assertion; Compose frame timing on Live and Review screens; memory high-water mark during a 10-minute set under the limit that leaves ≥ 1 GB free.
Static analysis	Whole project	Android Lint with warnings-as-errors for the pipeline modules; Kotlin compiler warnings-as-errors; StrictMode in debug builds (no disk/network on the main thread); a dependency-license check that fails on AGPL.

Gates (no milestone is "done" until all pass and the results are recorded in the milestone notes)

Unit and pipeline-integration suites green; coverage threshold met.
UI suite green on the emulator using the file frame source, including a scripted end-to-end run: first launch → settings → import a fixture video → analyze with the fake Gemini → review → open a snippet → history.
Gemini golden-request test green; live smoke test run once and its token/latency numbers recorded.
Robustness suite green.
For milestones with a live component (M2+): device suite green on a physical Pixel, with fps, latency and binding-path numbers recorded.
DEV-10 self-test passes on the target device before any manual acceptance begins.
Known gaps are listed explicitly; nothing is silently skipped. If a test cannot be automated in the current environment (e.g., no device attached), it is listed as a manual pre-flight item with exact steps.

Fixture program (owner's part). On day one of M1, the owner records and imports a starter set of fixture videos: one clean set and one deliberately faulty set per lift, plus one bad-framing clip and one with a second person walking through frame. These are added to the pipeline-integration suite via DEV-6 and expanded every week; the synthetic generator (DEV-9) covers what has not been recorded yet.

15.3 Manual acceptance (owner, on-device, after the gates above)
Check	Pass
Deadlift 5×5 at working weight, Pixel on tripod, true side view	Rep count correct; ≤ 1 false cue per set on clean reps; a deliberately exaggerated hip-shoot rep is flagged as DL-7
Deliberate setup errors (bar 10 cm forward; shoulders way over the bar)	Correct setup cue within 1.5 s of becoming static; "Set" after fixing
Squat set with one deliberately high rep	SQ-1 flagged only on that rep
OHP set with exaggerated layback on one rep	OP-1 flagged only on that rep
Bench set	Rep count correct; BP checks produce no false positives on clean reps (precision prioritized over recall for bench)
45° camera placement	Framing stays amber; side-view-dependent cues disabled; debrief notes the framing
Airplane mode	Full set works; rules-only report; analysis queued and completes when back online (Wi-Fi)
Bluetooth earbuds	Cues audible; music ducks
30-minute continuous session	No CRITICAL thermal; fps ≥ 25 reported
16. Milestones and build order
    Milestone	Scope	Definition of done (in addition to the Section 15.2 gates)
    M0 — Project skeleton	Project, navigation, permissions, Settings (key, model ids, thresholds, developer), Room schema, FrameSource abstraction (TEST-1) with CameraX and file implementations, recording with CameraX Preview + VideoCapture, set trimming, offline pose pass (POSE-12) over the recording, OVL-1/OVL-2 skeleton on playback, DEV-1/DEV-2 (recorder/replayer working from the offline pass), DEV-3/DEV-4, DEV-9 synthetic generator, DEV-10 self-test, DEV-11 diagnostics, test scaffolding for every layer in 15.2	A recorded set plays back with a skeleton overlay; the replayer runs a recorded landmark file; the emulator end-to-end script runs on a file source; self-test passes on the owner's Pixel
    M1 — Record → Gemini debrief (no live coaching)	Set setup screen, Framing Assistant (checklist only; no cues), manual start/stop plus auto-end, lead-in/lead-out localization, trimming and time-base mapping (REC-1..7), GEM-1..11 and GEM-15..19 with gemini-4-argon, explicit fps, phase stills from the offline pass, schema validation, snippet cutting at returned timestamps (converted to raw recording time), fault evidence overlays (OVL-7) for issues the model ties to catalog ids, Set review (Debrief, Video tabs), spoken summary, usage screen, History (basic). Rep segmentation and kinematic JSON come from the offline pose pass; no rules-engine cues yet, but DL-1..DL-11 fault flags are computed offline and included in the JSON	The owner runs 20 real sets through it and rates the debriefs (Section 19 evaluation); snippets land on the right reps with 0 s, 15 s and 90 s lead-ins; cost per set is displayed and within expectation
    M2 — Live layer: deadlift	CameraX triple binding with fallback, live Pose Landmarker, Framing Assistant gating and voice, lift state machine live, auto-arm, DL checks live, cue arbiter and audio, between-rep timing, rep cards, cue log, bar path tab, OVL-8 corrected-pose ghost for setup faults	Owner's acceptance rows for deadlift pass; live skeleton ≥ 25 fps while recording
    M3 — Squat	Squat state machine, SQ-1..7, SQ-10; depth line; baseline calibration (BASE-1..3) and ghost overlay (OVL-4)	Squat acceptance rows pass; ghost overlay aligns on playback
    M4 — Overhead press	OP-1..6	OHP acceptance rows pass
    M5 — Bench press	BP-1..7, bench framing guidance, conservative thresholds	Bench acceptance rows pass with zero false positives on clean reps
    M6 — Polish	Voice commands (P1), post-rep enrichment (GEM-12..14, P1), trends, large-text/contrast pass, thermal and battery measurements, README with production path	NFR table measured and recorded

M1 comes before any live coaching on purpose: it delivers the highest-value output (the evidence-backed debrief) with the least technical risk, and it lets the owner judge Gemini's video analysis on their own lifts before the harder live layer is built. If the debrief quality is disappointing in M1, the prompt, sampling rate and keyframe strategy are fixed there — not papered over by live cues.

Bench is last on purpose: its most important fault (elbow flare) is the least observable from a side view, so it benefits from everything learned on the other three lifts.

17. Known limitations, risks and mitigations (keep visible in the README and About screen)
#	Limitation / risk	Mitigation in v1
1	Single side-view camera, landmark pipeline: frontal-plane faults (knee cave, bar tilt, asymmetry) cannot be measured by the rules engine, and are hard to see from a true side view even for a vision model or a human	Visual-check-only via Gemini with confidence; optional oblique-angle capture for Gemini-only review (Section 18); front-view mode in backlog
2	No spine landmarks: lumbar rounding — the most injury-relevant deadlift fault — cannot be measured by the rules engine; Gemini can see it in the pixels, but its precision on subtle rounding vs. neutral under load is unvalidated for this lifter	Gemini visual check at specific keyframes; never claim live detection; the M1 evaluation set (Section 19) measures how often the model is right about it
3	There is no universal "ideal form"; limb proportions change correct back/shin angles	Constraint-based checks (bar over midfoot, hips/shoulders rising together, lockout criteria) plus personal baselines and the lifter's own best rep as the ghost — not a generic avatar; fault evidence overlays show deviations from constraints, not from a template
4	Plates occlude ankles/shins near the floor; crowded gyms add people in frame	Visibility gating, midfoot fallbacks, "not evaluated" bookkeeping, multi-person indicator; precision over recall
5	Depth from one camera is inferred; world-landmark z is noisy	Use z only for coarse checks (depth comparison uses y); no 3D claims in v1
6	Real-time CV apps have a poor track record on heavy barbell lifts	Tripod + Framing Assistant + strict confidence gate + short cue vocabulary; the live layer is deliberately narrow and the debrief carries the depth
7	Gemini may hallucinate or over-coach	Numbers-as-ground-truth prompt design, ≤ 3 issues, timestamps required, schema validation, disagreement field, thumbs feedback
8	Gemini video sampling defaults to 1 fps on every request type	Explicit fps in video metadata on every request (GEM-3); REST fallback if the SDK lacks it; phase keyframes always attached; kinematic JSON carries the fast events
9	Argon debriefs cost real money at scale of a full workout	Cost estimate before send, running total, fps/resolution/model settings, Flash "Quick debrief"
10	AI Studio cannot test the camera in the emulator; no Firebase in native builds	All camera testing on-device via USB; user-supplied key; production path documented; expected hand-off to Android Studio Agent Mode at M2
11	CameraX triple stream can fail on some devices; thermal throttling on long sessions	CAM-6 fallback, CAM-8 degradation ladder
12	Bluetooth audio latency	Documented; mode B recommended only with phone speaker
13	Liability	SAFE-1..3
14	Threshold tuning requires the owner's own recordings	DEV-1..6 ship in M0; fixtures grow over time; distilled classifier path in Section 18
18. Backlog (post-v1, in rough priority order)
    North star (owner direction, 2026-11-21). Set analysis (finding the set in the recording, counting reps, per-rep timing and form findings) is to run on a model trained for this app and executed on the device. It replaces the MediaPipe-landmark pipeline where that pipeline cannot follow the lift, and it is meant to work across gyms, camera angles and lifters, not only in the owner's setup. Until that model exists: (a) the MediaPipe pipeline is the first source; (b) when it cannot analyze a set, Gemini analyzes the video instead (the fallback); (c) every saved set, its Gemini analysis and the lifter-confirmed ground truth (DEV-12) are kept, as evaluation data now and as training data later. This is why workout history, landmark streams and videos are retained. In the end state Gemini is called only for the rare sets the on-device model cannot analyze, so cloud cost is small. Item 1 below is one step on this path; where it says cross-lifter generalization is not a goal, this statement takes precedence.
    Distilled on-device fault model ("Argon as teacher"). Two stages, both trained from the DEV-7 corpus (Argon's per-rep issues, corrected by the owner's DEV-8 labels):
    Stage A — pose-sequence classifier. Input: the MediaPipe joint-angle, hip/shoulder height and bar-path time series for one rep, phase-normalized; model: a small temporal network (GRU / 1-D CNN / tiny transformer, ~100k–1M parameters); output: per-fault probabilities for the Section 7 catalog. Data need: ≈ 100–300 labeled reps per lift to beat the hand-tuned thresholds on the owner's own data (it is a personal model; cross-lifter generalization is not a goal). Inference: < 5 ms on CPU, so a verdict is available within ~100 ms of lockout — inside the 1 s per-rep target and usable for the between-rep cue. Training: minutes on a laptop or a Vertex AI Workbench / custom training job in cdf-project-261000; export to LiteRT; versioned alongside the thresholds it replaces, fault by fault, only when its precision on held-out reps exceeds the rule's.
    Stage B — video-based classifier for the visual-only faults. Input: a per-rep clip or keyframe strip (no landmarks); model: a mobile video network (e.g., a MoViNet-class streaming model or a 2-D CNN over keyframe strips) fine-tuned on the owner's clips with Argon-derived labels for back rounding, knee cave, bar tilt; inference ≈ 50–200 ms per rep on the Pixel GPU/TPU. Data need is an order of magnitude larger (≈ 1–5k reps with augmentation) and the model is specific to the owner's gym, clothing and camera placement — acceptable for a personal tool. Trained on Vertex AI (GPU custom job); exported to LiteRT.
    Economics: once Stage A covers a lift, Argon is no longer needed for detection on that lift; it can be invoked only for sets where the classifier flags something new, once per workout for the narrative, or replaced by Flash with the classifier's structured findings — cutting cloud cost by 10–100× while keeping the explanation quality. A server-side variant (hosted on a Vertex AI endpoint) is possible but adds nothing over on-device for a single user.
    Plate detection for precise bar center, automatic pixel-to-cm scale, and sticking-point detection (motion-gated circle detection around the moving barbell plate). **Prototype status (paused 2026-11-17):** offline motion-gated plate-tracking prototype benchmarked on 12 real recorded sets across all 5 lifts (RDLs, deadlifts, squats, bench, OHP) locked onto the plate on 11/12 sets (0.08–0.13 cm RDL reference error; 1 squat miss on small iron plates inside a dark torso mask — torso-mask refinement noted). **Paused per owner decision (2026-11-17)** until real RPE 9+ grind sets (and additional side-view iron/smaller-plate sets) are recorded so real sticking-point detection can be validated before building on-device plate tracking, overlays, or sticking-point tips.
    Oblique-angle capture mode (Gemini-only review). A 30–45° front-oblique framing preset in which live rules are disabled (sagittal measurements are invalid) but the recording goes to the Argon debrief, which can then see knee tracking and back position better than from a true side view.
    Front-view mode (second set-up, or second phone) for knee tracking, bar tilt and asymmetry with rules support.
    On-device VLM lab mode (offline fallback candidate). Per-rep keyframe strips sent to Gemini Nano (ML Kit GenAI Prompt API) or Gemma 3n (LiteRT-LM) after the set; output stored next to the Argon debrief for the same reps, never spoken. The purpose of running it in parallel is validation, not production: the DEV-7 corpus with Argon's reports and the owner's labels is the golden set, and the small model is promoted to an offline fallback only if its agreement with that golden set is acceptable. When online, Argon (or the Stage A classifier) remains the source of feedback.
    Voice Q&A with the coach between sets via the Gemini Live API (audio-only session with a Live-capable model, plus on-demand keyframes; session resumption and context compression required).
    3D viewer: rotatable stick figure from world landmarks in the Set review, labeled approximate.
    Variants: sumo deadlift, front squat, push press, pause bench, incline bench.
    Snippet export with burned-in overlays; share to coach.
    Multiple lifter profiles; coach mode UI.
    Wear OS haptic cues; media-button start/stop.
    Face blurring for bystanders.
    Program/log integrations (import today's planned sets).
19. Assumptions, evaluation protocol and open questions

Assumptions (confirmed with the owner): solo lifter on a tripod is the primary case; personal prototype sideloaded on a Pixel 8/9/10; hybrid architecture (on-device rules for live cues, Gemini 4 Argon for the debrief; Live API out of scope); 2D overlays with ghost rep and fault evidence overlays in v1.

M1 evaluation protocol (owner-run, before M2 starts).

Corpus: record ≥ 20 real sets across the four lifts (≥ 5 deadlift), including 3–4 sets with deliberately exaggerated faults (hip shoot, high squat, layback press, high touch on bench). Every set is analyzed with the default configuration and stored as a DEV-7 bundle, so videos, requests, raw responses, parsed reports and labels persist together and can be re-scored later.
Ground truth: the owner labels each rep in the DEV-8 screen before reading the model's report for that set (to avoid anchoring), then rates each reported issue.
Scoring per set: (a) top-issue agreement — does the model's #1 issue match the owner's #1; (b) timestamp accuracy — the returned range contains the labeled instant (yes/no) and its offset in seconds; (c) fabrication count — issues the owner judges not present; (d) deliberate-fault recall — exaggerated faults caught; (e) visual-only precision/recall — back rounding, knee cave, bar tilt against the owner's labels; (f) measured-vs-model disagreement — compare the model's qualitative claims to the kinematic JSON (e.g., "hips rose before the bar" vs. the hip/shoulder rise ratio); (g) actionability — would the owner change something next set (1–5); (h) cost and time-to-summary / time-to-complete from the footer.
Variants on the same corpus: static 8 fps vs. 1 fps (to quantify what the sampling rate buys), low vs. medium thinking, agentic mode (GEM-15), Flash "Quick debrief". Re-score from the stored bundles without re-recording.
Decision rule: freeze the prompt, sampling rate, keyframe strategy, media resolution and thinking level that maximize (a)+(d)+(e) subject to (c) ≤ 1 per 10 sets, then start M2. The same corpus becomes the first training set for the distilled classifier (Section 18).

Open items the implementer should surface, not decide silently:

Camera framing guidance (owner request 2026-11-22): built as FRG-1..9 (Section 5.2.2). Still open: the bands and the bench size line rest on 45 sets of one lifter and are to be re-derived as sets are added (FRG-9); no camera position is known that shows the hips on a bench while keeping the arms and bar clear, so BP-4 stays off; the rules-only report of a count-only set still writes a static filming sentence into its next-set focus; the home screen and the Angle Tips sheet still give the earlier, unverified angle recommendations (FRM-7).

Does the Kotlin SDK in use expose video metadata (fps, start/end offsets) and the processing-mode (static/agentic) setting for video parts? If not, implement the REST call for the debrief request; do not fall back to 1 fps.
Does the generated project allow adding the MediaPipe Tasks Vision dependency and bundling the pose model assets? If not, propose ML Kit Pose Detection (same landmark topology) as the substitute and note any API differences.
Confirm Media3 Transformer is acceptable for trimming/transcoding; otherwise propose MediaCodec-based trimming.
Inline request size limit vs. the transcoded clip: confirm the budget and whether the Files API is reachable from the SDK; otherwise lower the clip resolution/bitrate rather than the sampling rate.
Default load units (lb default until lifter chooses; kg supported).
Plate-tracking & sticking-point prototype (paused 2026-11-17): 11/12 prototype plate locks verified on existing sets; work intentionally paused until the owner records RPE 9+ grind sets to validate real sticking-point detection before committing to on-device implementation, video overlays, or coaching tips.
Appendix A — Geometry definitions (side view)

Points (near side unless noted): S shoulder, H hip, K knee, A ankle, E elbow, W wrist, HE heel, T foot-index (toe), N nose. Body axis: the line from H to S. "Toward the toes" is the positive horizontal direction for setup offsets; for bench, "cranial" means toward the head along the body axis.

Quantity	Definition
Hip angle	Angle at H between segments H→S and H→K (180° = fully extended)
Knee angle	Angle at K between K→H and K→A
Elbow angle	Angle at E between E→S and E→W
Back angle	Angle of segment H→S relative to horizontal (0° horizontal, 90° vertical)
Trunk inclination	90° − back angle, signed: positive when S is ahead of H (toward toes), negative when S is behind H (layback / hyperextension)
Shin angle	Angle of K→A relative to vertical
Forearm verticality	Angle of E→W relative to vertical
Wrist extension	Angle between E→W and W→index-finger landmark
Bar proxy	Midpoint of left and right W (or near W alone) in image space; height = y, horizontal = x
Midfoot	Midpoint of HE and T; fallbacks per POSE-7
Bar-to-midfoot offset	Horizontal distance in cm between bar proxy and midfoot (positive toward toes)
Shoulder-to-bar offset	Horizontal distance in cm between S and bar proxy (positive = shoulder ahead of the bar, toward toes)
Hip/shoulder rise ratio	(Δy of H) ÷ (Δy of S), both upward, over a stated window
Bar-at-knee instant	First frame in the concentric where bar-proxy y is above K y
Velocity	Central difference of smoothed bar-proxy height, scaled to m/s
ROM	Vertical bar-proxy travel from start to lockout (cm)
Depth (squat)	World-landmark y of H minus y of K at the bottom frame (negative = below)
Scale	px/cm from standing pixel height ÷ profile height, measured during framing

All angle computations use world landmarks when every involved landmark is valid; otherwise image landmarks with a flag that perspective may affect the value.

Appendix B — Cue library (authoritative wording; fault id → cues)

Priority order within a lift for tie-breaks: the order listed. "Live" = setup/eccentric cue (≤ 6 words), "Between" = between-rep cue (≤ 12 words), "Tip" = escalation (≤ 25 words), "Drill" = debrief suggestion.

Deadlift
Fault	Live	Between	Tip	Drill
DL-7 Hips rise early	—	"Push the floor away — chest and hips together."	"Think leg press off the floor: chest and hips rise together until the bar passes your knees."	Paused deadlifts 2–3 cm off the floor; 3-second tempo pulls
DL-12 Lumbar flexion (visual)	—	—	"Set your back before you pull: big breath, ribs down, chest up, then take the slack out."	Lighter paused pulls; Romanian deadlifts; bracing drills
DL-2 Shoulders too far ahead	"Drop hips — shoulders over bar."	—	"Drop your hips a touch so your shoulders sit just in front of the bar."	—
DL-3 Shoulders behind the bar	"Shoulders forward over the bar."	—	"Shift forward until your shoulder blades are above the bar."	—
DL-1 Bar not over midfoot	"Bar over midfoot."	—	"Start with the bar about an inch from your shins, over the middle of your foot."	—
DL-4 Hips too high	"Hips a touch lower."	—	"Bend your knees until your shins touch the bar, keeping your chest up."	—
DL-5 Hips too low	"Hips up — hinge, not squat."	—	"Raise your hips until your shoulders are over the bar; it should feel like a hinge."	—
DL-6 Bent arms / slack	—	"Straight arms — pull the slack out first."	"Pull up on the bar until you feel the plates load before you drive."	Slack-pull holds at the start position
DL-8 Bar drifts forward	—	"Keep the bar tight to your legs."	"Squeeze your lats — protect your armpits — so the bar drags up your shins."	Band-resisted pulls (band pulling the bar forward)
DL-9 Soft lockout	—	"Finish it — squeeze your glutes."	"Stand tall and squeeze your glutes to lock the hips; don't lean back."	Lockout holds; hip thrusts
DL-10 Hyperextension	—	"Stand tall, don't lean back."	"Lock out by squeezing glutes to vertical, then stop."	—
DL-11 Knees-first descent	—	"Hips back first on the way down."	"Push your hips back and slide the bar down your thighs; bend your knees after it passes them."	Romanian deadlifts
Clean rep	—	"Good."	—	—
Improved	—	"Better."	—	—
Back squat
Fault	Live	Between	Tip	Drill
SQ-2 Hips shoot up	—	"Chest up out of the hole."	"Drive your upper back into the bar as you stand so hips and shoulders rise together."	Pause squats; tempo squats; front squats
SQ-8 Knee cave (visual)	—	—	"Spread the floor and keep your knees tracking over your toes."	Banded squats; tempo squats
SQ-1 Depth short	—	"Sit deeper — hips below knees."	"Hip crease below the top of the knee; try a slightly wider stance or toes out a touch."	Box or pin squats at depth
SQ-3 Bar forward	—	"Keep your weight centered over mid-foot."	"Keep the weight through your whole foot; don't let the bar drift over your toes."	Tempo squats
SQ-4 Heels rising	"Heels down."	"Heels down — whole foot."	"Spread the floor and keep your heels planted; heeled shoes or a slight toe-out can help."	Heel-elevated squats as a bridge
SQ-5 Uncontrolled descent	"Control the descent."	—	"Take 2 seconds down; own the bottom position."	Tempo squats
SQ-9 Butt wink (visual)	—	—	"Stop just before your lower back tucks under; work on depth with lighter loads."	Goblet squats; stance adjustments
SQ-6 Soft lockout	—	"Stand all the way up."	—	—
SQ-11 Lateral hip shift	—	"Drive evenly through both feet."	"Push through both feet evenly out of the bottom so your hips stay centered."	Tempo squats; unilateral split squats
Clean / Improved	—	"Good." / "Better."	—	—
Bench press
Fault	Live	Between	Tip	Drill
BP-4 Hips off bench	—	"Keep your glutes on the bench."	"Drive your feet into the floor and back toward your shoulders without lifting your hips."	Leg-drive practice with light loads; feet-up bench to feel the difference
BP-1 Touch too high (flare)	—	"Touch lower — elbows about 45."	"Bring the bar to your lower chest with elbows tucked about 45° from your torso."	Close-grip bench; paused bench
BP-2 Forearm not vertical	—	"Stack wrists over elbows."	"At the chest, your forearms should be vertical from the side; adjust grip width."	Grip-width check with an empty bar
BP-6 Wrist extension	"Straight wrists."	"Wrists straight — bar over the forearm."	"Set the bar low in your palm over the forearm bones, not in your fingers."	Empty-bar grip setup
BP-5 Bounce	—	"Touch, don't bounce."	"Pause for a beat on the chest and press."	Paused bench
BP-3 No J-curve	—	"Press back toward the rack."	"From the chest, press up and back so the bar finishes over your shoulders."	Light-load bar-path practice
BP-7 Soft lockout	—	"Lock it out."	—	—
BP-8 Uneven lockout (visual)	—	—	"Press evenly; check grip symmetry on the knurl."	Light-load even pressing
Clean / Improved	—	"Good." / "Better."	—	—
Overhead press
Fault	Live	Between	Tip	Drill
OP-1 Layback	—	"Ribs down, squeeze your glutes."	"Brace abs and glutes before you press; a small lean to clear your face is fine, then get back under the bar."	Z press; seated strict press
OP-2 Bar forward	—	"Bar close — chin back."	"Pull your chin back, press straight up, and push your head through once the bar clears your forehead."	Pin press; press with a wall just behind you (light)
OP-3 Lockout not stacked	—	"Lock out over your ears — head through."	"Finish with the bar over your shoulders and midfoot; shrug up at the top."	Overhead holds
OP-4 Elbows behind bar	"Elbows slightly forward."	—	"Start with your elbows just in front of the bar, bar on your front delts."	—
OP-6 Rack position forward	"Bar on your shoulders."	—	"Rest the bar on your front delts, not out in front."	—
OP-5 Knee dip	—	"Strict press — no knee dip."	"Lock your knees and squeeze your glutes before you press."	Seated press
Clean / Improved	—	"Good." / "Better."	—	—
Appendix C — Gemini debrief output schema (fields)
Field	Type	Constraint
summary	string	≤ 2 sentences, ≤ 240 characters; spoken aloud
overall_quality	enum	clean / minor_issues / needs_work / unsafe
issues	array (0–3)	Ordered by priority
issues[].id	string	Catalog fault id (e.g., DL-7) or "other"
issues[].title	string	≤ 60 characters
issues[].severity	integer	1–3 (3 = injury-relevant)
issues[].source	enum	measured / visual / both
issues[].confidence	number	0–1
issues[].reps	array of integers	Rep indices affected (1-based)
issues[].timestamps	array of {start_s, end_s}	Seconds from clip start; at least one range; each ≤ 6 s
issues[].what_i_see	string	≤ 240 characters, concrete
issues[].why_it_matters	string	≤ 240 characters
issues[].correction_cue	string	≤ 12 words, external cue
issues[].drill	string	≤ 120 characters
positives	array of strings (0–3)	≤ 100 characters each
next_set_focus	string	1–2 actionable points, ≤ 200 characters
progress_vs_previous	string or null	Only when the request described a previous set (S2S-2): what changed since that set; null otherwise. ≤ 200 characters. A sentence returned without a previous set is dropped by the app before the review is stored.
disagreement_with_measurements	string or null	Where the video contradicts the kinematic JSON; ≤ 240 characters
camera_feedback	string or null	Framing improvements for next time; ≤ 160 characters
safety_flag	boolean	True only for acutely unsafe patterns
safety_reason	string or null	Required when safety_flag is true
observed_rep_count	integer or null	REP-AI-1; ≥ 0
false_rep_indices	array of integers	REP-AI-1; 1-based on-device rep numbers
rep_count_note	string or null	REP-AI-1; ≤ 200 characters

Lengths and item counts in this table are targets given to the model, not grounds for rejecting a review (GEM-4, owner decision 2026-11-21). Types, enums, ranges, required fields and the safety_reason rule are enforced.

The post-rep enrichment schema (GEM-12) is the subset: id, confidence, correction_cue, tip (≤ 25 words).

Appendix D — Glossary
Concentric / eccentric: lifting (bar up) / lowering (bar down) phase.
Lockout: fully extended end position of the rep.
Hinge: hips move back with modest knee bend (deadlift pattern) versus squat (knees and hips flex together).
Midfoot: the point under the arch over which the combined center of mass should balance; the bar should travel vertically over it in deadlift, squat and press.
Bar path / J-curve: the trajectory of the bar in the sagittal plane; on bench it typically moves from lower chest up and back over the shoulders.
External cue: instruction about an effect in the environment ("push the floor away") rather than a body part ("extend your knees"); generally learned faster under load.
VBT (velocity-based training): using concentric bar speed as a proxy for effort and fatigue.
Prefill / decode / TTFT: a language-model request runs in two phases. Prefill reads every input token (text, video frames, images) in one parallel pass to build the model's working memory (the key-value cache); its cost grows with input length but it is fast per token. Decode then generates output tokens one at a time, each depending on the previous — this includes hidden thinking tokens — and is measured in tokens per second. Time to first token (TTFT) ≈ prefill plus any thinking that precedes the first visible token. For the debrief, decode (thinking + JSON) dominates, not the size of the video.
Phase stills ("keyframes" in this document): JPEG still images decoded from the set recording at the key instants of each rep — setup, the first ~150 ms of the concentric, the mid-point (bar-at-knee / squat bottom / mid-press) and lockout — and sent to the model as separate image parts at medium media resolution. They exist so the model sees the instants that matter at higher fidelity than the low-resolution sampled video frames, regardless of the sampling rate. Not to be confused with codec keyframes (I-frames / sync frames), which are the self-contained frames a video encoder inserts roughly once per second; decoding "the nearest sync frame" instead of the exact frame can return an image up to a second away from the requested instant.
Implicit context caching: the server reuses the computation for the leading run of tokens that is identical to a recent request (prefix matching), billing those tokens at a reduced rate and skipping their prefill. It only works if the static part of the prompt comes first and the per-request part last (GEM-19).
Appendix E — Cost and latency model for the Gemini debrief
E.1 Prices (Gemini Developer API pricing page, October 2026; re-check at build time)
Model	Input, per 1M tokens	Output incl. thinking, per 1M tokens	Notes
gemini-4-argon	$2.00 through 30 Nov 2026; $4.00 from 1 Dec 2026	$10.00 through 30 Nov 2026; $20.00 from 1 Dec 2026	Paid tier only; Batch tier is half price (not useful for a 1-minute debrief)
gemini-3.8-flash	$0.75 through 31 Dec 2026; $1.50 from 1 Jan 2027	$3.75 through 31 Dec 2026; $7.50 from 1 Jan 2027

"Per 1M tokens" means the price for one million tokens; a token is roughly ¾ of an English word for text, and for media a fixed number of tokens per frame/image (below). A request is billed as (input tokens × input price) + (output tokens × output price), where output includes the model's hidden thinking tokens.

E.2 Tokens per unit of media (Gemini 3 / Gemini 4 generation)
Input	Tokens
Video frame at media_resolution low or medium	70 per sampled frame
Video frame at high	280 per sampled frame
Video audio track	≈ 32 per second (FormCoach records without audio → 0)
Image at low / medium / high	280 / 560 / 1,120
Text	≈ 1.3 tokens per word

Older models (2.x) used 66 / 258 tokens per frame; the app must read the actual usage_metadata after each call and calibrate its estimator rather than trusting constants.

E.3 Worked example — default configuration, 60-second set
Component	Quantity	Tokens
Video, 60 s × 8 fps, low resolution	480 frames × 70	33,600
Per-rep keyframes, 5 reps × 4, medium resolution	20 × 560	11,200
Text: system instruction + context + kinematic JSON + prior summaries		≈ 10,000
Input total		≈ 54,800
Output: JSON report		≈ 1,500
Output: thinking at thinking_level = LOW (allowance, not a guarantee)		≈ 3,000
Output total		≈ 4,500

Cost = 54,800 × price_in + 4,500 × price_out:

Model / period	Input	Output	Per set	15-set workout
Argon, introductory	54,800 × $2/1M = $0.110	4,500 × $10/1M = $0.045	$0.155	$2.32
Argon, standard (from 1 Dec 2026)	$0.219	$0.090	$0.309	$4.64
Flash 3.8, introductory	$0.041	$0.017	$0.058	$0.87
Flash 3.8, standard (from 1 Jan 2027)	$0.082	$0.034	$0.116	$1.74

Sensitivities (Argon introductory unless noted):

Change	Effect on input tokens	Per set
1 fps instead of 8 fps (the API default)	video 4,200 instead of 33,600 → ≈ 25,400 input	≈ $0.10 — but a 1.5 s rep is seen as 1–2 frames
High media resolution for video and keyframes	video 134,400 + keyframes 22,400 → ≈ 166,800 input	≈ $0.38 ($0.76 standard)
thinking_level = MEDIUM (≈ 8k thinking tokens)	output ≈ 9,500	≈ $0.20
90 s set at 5 fps, low	video 31,500 → similar to default	≈ $0.15
Drop the kinematic JSON and keyframes (video only, 8 fps)	≈ 36,000 input	≈ $0.12 — not recommended; the numbers are the ground truth
E.4 Latency model (engineering estimate; replace with measurements)

No end-to-end latency is published for any Gemini model. Third-party monitors (Artificial Analysis / OpenRouter, October 2026) report for Argon a time-to-first-token of roughly 4.5–8.5 s on short text prompts at medium/high thinking and an output speed of roughly 50–115 tokens per second. Component estimate for the default configuration:

Stage	Driver	Estimate
Upload	Default recording (CAM-3): 720p30 at an explicit 2.5 Mbps target → 60 × 2.5 Mbit = 150 Mbit = 18.75 MB; time = 150 Mbit ÷ uplink: 20 Mbps → 7.5 s, 10 Mbps → 15 s, 5 Mbps → 30 s (real throughput is typically 50–70% of the nominal link, so budget toward the high end). A 1080p recording at a typical device-default encoder bitrate of ~16 Mbps would be 120 MB → 48–192 s, which is why GEM-18 records in the upload format rather than transcoding afterwards	8–30 s (starts the moment the set ends; resumable)
Server-side video preprocessing	frame extraction at the requested fps	1–5 s
Prefill of ≈ 55k multimodal tokens + first token	prefill is the parallel pass over all input tokens before any output exists; fast per token on TPUs, so input size is a minor term here; implicit caching of the static prefix (GEM-19) removes part of it	3–8 s
Thinking	LOW ≈ 1–4k tokens at 50–115 tok/s	10–40 s (MEDIUM ≈ 5–10k tokens → 45–200 s)
Output JSON ≈ 1,500 tokens	50–115 tok/s	13–30 s (summary field streams out in the first 2–4 s of output)
Time to spoken summary	upload + preprocessing + prefill + thinking + ≈ 3 s	≈ 25–60 s
Time to complete report	all of the above	≈ 40–90 s

Levers, in order of impact: thinking_level LOW (GEM-16); streaming with the summary first in the schema (GEM-17); upload bitrate/size and no on-phone transcoding (GEM-18); compressing inter-rep rests before upload (GEM-18, P1); fewer output tokens (tight field length limits in Appendix C). Flash is faster on every stage except upload.

E.5 Transcode time estimate for the "High quality" option (engineering estimate; measure on the device)

Work for a 60 s, 1080p30 recording: decode 1,800 frames, scale each on the GPU, encode 1,800 frames at 480p, mux. Internal flash I/O (read ≈ 120 MB, write ≈ 15 MB at hundreds of MB/s) and codec start-up add well under a second, so the time is set by the slowest stage of the decode → scale → encode pipeline:

T ≈ 1,800 frames ÷ min(decoder fps, encoder fps, pipeline hand-off fps) + ≈ 0.5 s

Pipeline throughput	Equivalent to	T for 60 s of video
300 fps (hardware codecs, nothing else running)	10× real time	≈ 6 s
180 fps	6× real time	≈ 10 s
90 fps (typical Media3 Transformer 1080p→SD on a recent Pixel)	3× real time	≈ 20 s
60 fps (thermally throttled after a long session)	2× real time	≈ 30 s

Flagship hardware decoders handle 1080p H.264 at several hundred fps and encoders at 100–250 fps for 1080p (faster for 480p), but a single-pipeline transcoder rarely sustains the codec peak because of per-frame hand-offs, so 3–6× real time is the planning assumption. Energy: codec blocks draw on the order of 1 W, so 10–20 s ≈ 10–20 J ≈ 0.03% of a ~65 kJ phone battery — negligible; the cost is purely the serialized delay before upload can start, plus one more stage that can fail. Trimming alone (cutting at sync frames without re-encoding, which is how the default path trims the set) is a copy operation and takes well under a second.

Appendix F — Pose model selection
Candidate	Keypoints	3D	Feet / heels	Multi-person	Android path	License	Accuracy (indicative)	Verdict
MediaPipe Pose Landmarker (BlazePose GHUM)	33	Yes (inferred world coordinates)	Yes (heel + foot index)	One tracked person	First-party Tasks SDK, GPU delegate, LIVE_STREAM/VIDEO modes, built-in detector→tracker	Apache 2.0	Knee 2–5°, hip 3–7° vs. motion capture in good side-view conditions; jitter under occlusion	Default. Only option with feet, 3D and a supported Android SDK; heel-rise, midfoot and depth checks depend on the foot points
ML Kit Pose Detection	33 (same model family)	Yes (z)	Yes	One	ML Kit SDK	Apache 2.0	Same model family	Substitute if the MediaPipe dependency cannot be added; fewer configuration options
MoveNet (Lightning / Thunder)	17	No	No	One (MultiPose variant exists)	TFLite model, manual pipeline	Apache 2.0	Good 2-D accuracy, very fast	No feet, no 3-D; loses SQ-4/midfoot checks
YOLO11-pose	17	No	No	Yes	TFLite/ExecuTorch export, manual pipeline	AGPL-3.0 (commercial license otherwise)	Strong 2-D, multi-person	License is a blocker for anything beyond a private prototype; no feet
RTMPose (m / l)	17 / 26 / 133	No (RTMW-3D variants are research-grade)	26- and 133-point variants include feet	Two-stage (detector + pose)	ONNX / NCNN / TFLite conversion, manual pipeline	Apache 2.0	Higher than BlazePose on standard benchmarks	Upgrade path if landmark accuracy becomes the limiting factor; costs integration effort and loses first-party support
ViTPose / Sapiens	17–308	Partial	Yes (Sapiens)	Yes	Not viable on-device (0.3B–5B parameters)	Apache 2.0 / Sapiens research license	State of the art	Server-side only; could replace the offline pose pass for the debrief if the corpus is processed in the cloud (backlog)

Reasons MediaPipe is the default, in order: supported Android SDK with GPU delegate and both live and video modes; the 33-point topology includes heels and toes (needed for midfoot, heel-rise and depth logic); inferred 3-D world coordinates for coarse checks; permissive license; the same model runs in the browser if a web build is ever wanted. Its known weaknesses — jitter under plate occlusion, inferred depth, single-person tracking — are handled by POSE-3/5/11/13 rather than by switching models.
# Milestone M_DEPTH2 — "Depth: not measured"

**Date:** 2026-12-17  
**Requirements implemented:** `DPT-1`, `DPT-2`, `DPT-3`, `DPT-4`, `DPT-5` (new, PRD Section 7.2.1), `SQ-1` (amended), `GEM-2`, `GEM-3`, Section 9.4, `CUE-6`, `CUE-7`, `OVL-1`, `FRM-9` / `FRG-10` (the wording of one note), Section 0 #3, Section 15.3  
**Owner approval:** 2026-12-16, 4:21 PM: "not measured is fine" (the rep card until the depth reading is fixed). Plan posted the same evening (`m_depth2_plan.md` in the brain directory: requirement ids, files, tests, mutation check, replay, all eight Section 15.2 gates, a paid check) with six questions; answered 2026-12-16, 11:33 PM: "yes to all" (build it; no "Good." after a squat rep; no depth praise in the review; box squats covered; the Trends depth chart hidden; one paid check).

---

## 1. What was built

- **`DPT-1`: by default the phone does not measure squat depth.**
  - `ThresholdConfig.sq1PhoneDepthEnabled` (new named threshold, default 0, listed in the Threshold Editor under Back Squat) and `phoneMeasuresSquatDepth` (on from 0.5: one press of "+0.5").
  - `RulesEngine.evaluateSquatRep`: with the switch off, `SQ-1` is recorded as not evaluated with the reason `depth_not_measured` (`SquatDepthNotMeasured`, new) on every squat rep, every variation (a box squat's missed touch is the same reading) and every camera view. The rep is neither flagged nor passed.
  - The confidence gate (`CUE-7`) is left as it was: a rep whose hip and knee were not seen at the bottom still records `SQ-1: occlusion`.
  - With the switch on, the rules give what they gave before.
- **`DPT-2`: the rep card.**
  - A counted squat rep stored with the entry shows "Depth: not measured"; with nothing flagged it reads "No flags" in place of "Clean rep" (`RepCardDepthTexts`).
  - Every counted rep of such a set carries the entry, also a plate-measured rep the body tracking has no evaluation for (`OfflinePosePass.storedNotEvaluated`).
- **`DPT-3` / `GEM-2` / Section 9.4: the AI review request.**
  - `KinematicJsonBuilder`: no depth number while depth is not measured (the flag is already gone, and `SQ-1` is in the "not evaluated" list).
  - `SquatDepthContext` (new) and `GeminiDynamicPromptBuilder.squatDepthSection`: a depth section after the kinematic JSON on every squat request. It states the lifter's standard, which never reached the review before. While depth is not measured it also says so, asks for depth to be judged from the video and the bottom keyframes, limits an `SQ-1` issue to reps that clearly miss the standard, carves out the box squat, and rules out depth praise.
  - `DebriefRequest.squatDepth`, set at both places a review request is built (a new recording, a saved set reviewed again).
- **`GEM-3`: each keyframe carries the label of its own moment.**
  - `PhaseTimestamps.keyframes()` (new, `RepKeyframe`): the instants are what they were; each now carries its label. `VideoProcessor.extractPhaseStillsForReps` takes the label from there.
  - Until now the labels went by position after the instants were put in time order. On a lift with a bottom that called the picture taken at the bottom `early_concentric` and the next one `mid_point_or_bottom`.
- **`DPT-4`: nothing else presents the reading.**
  - `squatDepthLineShown` (`SkeletonOverlay.kt`): the knee-height depth line is not drawn, live or in playback.
  - `RepAnnotationBuilder`: for a depth issue nothing is drawn; the Video tab says "The phone does not measure squat depth, so nothing is drawn for this."
  - `FaultEvidenceCalculator`: a depth issue is a visual assessment of the hips and knees; `presentable` reduces a depth drawing stored with a saved set to its title.
  - `FaultDisplayNames.positiveHighlightsForSet(notMeasuredFaultIds)`, `TrendsCoachingSummaryCalculator.buildSummary(phoneMeasuresSquatDepth)`: "Hit solid, consistent squat depth" is not written in the phone's own report, on the set review or in Trends.
  - `LongitudinalTrendsHybridSection(showSquatDepth)`: Trends shows no depth tile, depth chart or depth badge.
  - `FaultEvidenceCalculator.drawingHiddenReason(faultId, view, thresholds)`: the Coach tab's card for a depth issue shows the frame and the same sentence. It draws no line at knee height and no arrow from the phone's hip point, and has no "dashed green parallel line" legend.
  - `SnippetVideoPlayer` (`SQUAT_DEPTH_LINE_LEGEND`): the Video tab's legend lists the depth line only when it is drawn.
  - `LiveCheckNotes.squatFrontRear`, used by `FormCueGate`: the note for a squat filmed from the front or behind reads "Camera was in front or behind: knee cave and hip shift were checked; the side view bar path checks were skipped." It no longer says depth was checked. The note is shown on the review screen and sent to the AI review with the request.
  - `FramingEvaluator.squatFrontRearGuidance`: the framing status's guidance text for that view no longer says "tracking depth". (The text is not shown on the camera screen at present, `FRG-8`.)
  - The last four were found after the first gate run and the paid check, and fixed before the commit (section 3).
- **`DPT-5` / `CUE-6`: the spoken coach.**
  - `CueArbiter.onRepCompleted`: a squat rep that carries the entry and has no flag is not called "Good."; the withheld cue is logged as not spoken with the reason `depth_not_measured`. "Better." is still said.
- **A saved set follows the rule in force when its reps are next written.**
  - Re-measure from Barbell Plate and Pick Barbell Plate Manually: already so.
  - AI re-analysis (`reanalyzeExistingSetUnguarded`, `depthRuleChanged`): the reps of a body-measured squat set are written again when they were stored under the other rule. A plate-measured set is written again by the plate step when it finds the plate; when it does not, the stored reps stay.
  - Installing the build analyses no saved set again by itself: the start-up re-check's version is not raised. A set that has not had its one start-up re-check yet (recorded since the app was last started cold, and not plate-measured) gets it at the next start, by the rule then in force. At the install of 2026-12-18 that was two sets (section 5).

---

## 2. Why

- **The owner's depth calls, against the phone's flags.** He judged twelve of his squat sets (four on 2026-12-15, eight on 2026-12-16; one call per set, applied to every rep): 47 reps, 41 deep enough, 6 too high.
  - The phone flagged 37 of the 41 reps he found deep enough, and all 6 he found too high.
  - Six reps had hip and knee in the phone's view all through the bottom. It flagged all six. He found all six deep enough.
  - Set by set the phone's mean reading runs from 5 to 17 cm above the knee. The two sets he failed read 11.2 cm (Dec 13 10:33 PM) and 17.0 cm (Dec 14 11:46 PM). Four sets he passed read 12.8 to 17.3 cm.
- **Cause** (`M_DEPTH1.md`, section 2): the tracking's hip point sits at the waistband, well above the hip joint in a deep squat; from close at the side the plate hides the hips at the bottom.
- **The AI review repeated the reading.** The stored reviews of Nov 30 9:07 PM (reps 1, 2, 3) and 9:18 PM (rep 1) called depth too high on sets he found at parallel.
- **The depth test** (Step 1 of `depth_fix_plan.md`; results in `depth_test_interim.md`; both in the brain directory). The review was run on the twelve sets without the phone's depth numbers:
  - Of 44 verdicts on deep-enough reps, none was "too high".
  - Of 18 verdicts on too-high reps, 7 were "too high". Dec 14 11:46 PM, sent five times: all three reps twice, one rep once, none twice. Dec 13 10:33 PM, sent once: none, and its depth was praised.
  - No judge passed the test: not the review, not a fast model shown pictures of the bottom, not the phone's reading with a visibility rule.
- So the phone's reading is taken out of everything the lifter sees and hears, and out of the review request. The review judges depth from the video and is told not to praise it.
- **Two faults in the review request, found during the test and fixed here:**
  - The picture taken at the bottom of a squat or bench rep was captioned `early_concentric`, and the one 0.2 s into the way up `mid_point_or_bottom` (since 2026-11-13).
  - The lifter's depth standard (Settings: Parallel or Competition) never reached the review.

---

## 3. Verification & tests

- **Core, new: `SquatDepthNotMeasuredTest`** (17 tests).
  - `DPT-1`: the switch is a named threshold, off by default, listed with the squat's settings and kept through a save. By default no squat rep is flagged for depth and every rep carries the entry. The switch changes nothing but depth, and nothing at all on the other lifts.
  - Section 15.3: with the reading switched on, a set with one deliberately high rep is flagged only on that rep.
  - `CUE-7`: a rep whose hip and knee were hidden at the bottom still records the occlusion.
  - `DPT-3` / `GEM-2`: the kinematic JSON carries no depth flag and no depth number. The request says depth was not measured, states the Parallel standard and rules out depth praise. The Competition standard is stated as clearly below the top of the knee. With the reading on, the request states the standard and nothing else about depth. Nothing is added to the request of another lift.
  - `GEM-3` (2 tests): on a lift with a bottom, the picture taken at the bottom is the one labelled as the bottom; the other lifts are unchanged.
  - `DPT-4` (5 tests): no depth drawing is made from any view; depth is praised only when the phone measured it; the note of a squat filmed from the front or behind names depth only when the phone measured it; so does the framing status's guidance text; the Coach tab draws no depth picture.
- **Core, new in existing classes** (4 tests).
  - `FormCueGateAndViewHoldTest`: `DPT-5`, a squat rep with no flag is not called good, and "Better." is still said.
  - `LiveStartAndNoticesTest` (2): through the live coach, a high squat is not flagged for depth, nothing is said about it, no rep is called good, and the note for the review does not name depth; "Better." is still said on a squat, and a clean rep of another lift is still called good.
  - `TrendsCoachingSummaryCalculatorTest`: `DPT-4`, squat depth is not written as a strength.
- **Core, changed.**
  - The tests of the depth rule itself, of its drawing and of the hold on its spoken cue now run with the reading switched on (`PHONE_DEPTH_ON`, new `DepthSwitchTestSupport.kt`): `RulesEngineAndGeneratorTest`, `SquatVariantAndRulesTest`, `VideoAnnotationAndFaultMomentTest`, `FaultEvidenceCalculatorTest`, two tests of `LiveStartAndNoticesTest`, one of `SquatTrackingRobustnessTest`. What the reading does when it is on stays pinned.
  - `FormCueGateAndViewHoldTest` (1 test): by default the note of a squat from the front does not name depth.
- **App, new: `DepthNotMeasuredRobolectricTest`** (6 tests), through the app's own pipeline (`OfflinePosePass`, Room, Settings):
  - `DPT-3` / `GEM-2`: the request of a new squat set carries no depth reading, states the standard and rules out depth praise; so does the Request Inspector's copy of it.
  - `GEM-3`: in the request the picture taken at the bottom of a squat or bench rep is the one labelled as the bottom.
  - `DPT-1` / `DPT-2` / `DPT-4`: a new squat set is stored with the entry on every rep and no depth flag, number or praise.
  - `DPT-1`: a saved squat set keeps its depth flags until an AI re-analysis, which stores it by the rule now in force.
  - `DPT-1`: the switch is kept by Settings across a restart and goes back to off with Reset to Defaults.
  - `DPT-4` / `OVL-1`: the knee-height depth line is not drawn.
- **App, new in existing classes** (6 tests).
  - `FormCoachUiFlowRobolectricTest`: through the screens, a new squat set says "Depth: not measured" on every rep and shows no depth flag, praise, tile, chart or badge, and no depth line in the Video tab's legend; a saved set keeps its flag, and its depth issue card shows the frame and "The phone does not measure squat depth, so nothing is drawn for this."; in the Threshold Editor one press of "+0.5" switches the reading on.
  - `IssueDrawingGateRobolectricTest` (2): the Coach tab's card for a depth issue shows that sentence and no red/green legend by default; with the reading on, the picture and its legend, as before.
  - `RemeasureFromPlateRobolectricTest` (2): a saved squat set keeps its depth flag until it is measured again from the plate, and then follows the rule in force; an AI re-analysis of a plate-measured saved squat set leaves its reps when the plate is not found again, and writes them by the rule in force when it is.
  - `LiveStartAndNoticesRobolectricTest`: with the reading switched on, the depth cue is still held (`CUE-7`) and the flag stays on the set.
- **App, changed.**
  - `RemeasureFromPlateRobolectricTest` (4 tests): a squat rep now says `SQ-1:depth_not_measured` where it said `SQ-1:oblique_view`; only squat reps carry the entry; a plate-measured rep with no body tracking still carries it; the box-squat test runs with the reading on.
  - `LiveStartAndNoticesRobolectricTest` (1 test): by default, through the camera screen, nothing is said or stored about depth and no squat rep is called good.
  - `PipelineIntegrationTest` (2 tests) and two flows of `FormCoachUiFlowRobolectricTest` that check the depth flag, its drawing and the depth chart run with the reading on. The squat flow now also checks, with the reading on, the depth picture's legend on the Coach tab and the depth line in the Video tab's legend.
- **Found late, fixed before the commit.** The first gate run and the paid check were done when a read-through of the live-coach replay showed the note "…depth, knee cave and hip shift were checked…" on a squat filmed from behind. A search of every text the app shows or sends then found four places that still presented the reading or said it was taken: the Coach tab's depth picture and its legend, the depth line in the Video tab's legend, that note (shown on the review screen and sent to the AI review), and the framing status's guidance text. All four are fixed (section 1, `DPT-4`), with 5 new tests, added checks in 6 existing ones and 13 more deliberate breaks. The gates, the mutation check and both replays were run again on the final source.
- **Mutation check:** `71/71` deliberate breaks caught (`scratch/m_depth2/mutation_summary.txt`), each by a failing test, none by a compile error: 45 in core, 26 run through the app's tests. Among them: the switch on by default; one press of "+0.5" not enough; depth still measured with the switch off; depth dropped without the entry; the occlusion entry dropped; the depth number left in the JSON; the request not saying that depth was not measured, not ruling out praise, or without the section; the two standards swapped; the section sent for another lift; the labels by position again; the depth line, drawing, legend line, tile, chart, badge or praise shown regardless; the note or the guidance text naming depth regardless; "Good." said; "Better." withheld; a re-analysed set keeping its old flags; a plate-measured set's reps replaced for the sake of the rule. Every file was byte-identical afterwards (SHA-256). The first run (58 breaks) was before the late fixes; the run recorded here is of the final source.
- **Replay of all 123 saved sets** (Mac; the app's own request path on a copy of the phone's database and the Mac's copies of the tracking files; nothing sent; `scratch/m_depth2/replay_before`, `replay_after_off`, `replay_after_on`, `compare.py`: 0 problems).
  - 41 squat sets, 153 squat reps in their requests. Depth flags: 51 before, 0 now. Depth numbers: 150 before, 0 now. 149 reps list depth as not measured; the other 4 are sent with no rule results at all, before and after (section 6).
  - Nothing else differs on any squat rep. The 389 reps of the other lifts are identical. The choice of best rep is the same on all 123 sets.
  - With the reading switched on, the rule results and the kinematic JSON are identical to before on all 123 sets (51 flags, 150 numbers).
  - Keyframes: the instants are unchanged. Of 299 pictures taken at the bottom, 15 were labelled as the bottom before and 299 are now.
  - Request text: identical on 63 sets, caption changes only on 19 bench sets, the depth section added on the 41 squat sets.
  - Run again on the final source (`replay_final_off`, `replay_final_on`): every set's output is byte-identical to the run before the late fixes, with the switch off and with it on.
- **Replay of the live coach** (Mac; the saved body-tracking frames of the 68 live sets fed to the coach as the app feeds it; no audio; `scratch/m_depth2/live_replay_final.json` against `scratch/m_depth1/replay_with_hold.json`).
  - Counts, counts spoken, notices, form checks on or off, starts and rests: identical on all 68 sets.
  - Spoken cues differ on one set: on the Dec 12 8:48 PM squat two "Better." are now said (104 cues before, 106 now). Before, the held depth cue on the same rep took their place.
  - "Good." after a squat rep: 0 before, 0 now. (Before, the phone flagged depth on nearly every rep; now it does not claim the rep was clean.)
  - The note for the review changes on the ten squat sets filmed from the front or behind (Nov 30 to Dec 13): it no longer says depth was checked. A "Good." was due after one squat rep in the 68 sets, and was withheld.

---

## 4. Section 15.2 gate results

All eight gates run together with `--rerun-tasks` on the source and tests that were committed (`BUILD SUCCESSFUL in 2m 32s`, 61 tasks executed; `scratch/m_depth2/logs/gates_2.log`). The mutation check ran before them on the same source (a comment was added to one test in between) and left every file byte-identical. The documents were written after the run; no source file changed after it. (A first run of all eight, before the late fixes of section 3, was also green: 374 core and 206 app tests.)

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 377/377 passed in 49 classes (0 failures, 0 skipped); 356 before, 21 new |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.82% (15,134/15,961), INSTRUCTION 91.26% (108,017/118,365), BRANCH 73.24%, METHOD 84.08%, CLASS 99.01% |
| `:core:evalSavedSets` | PASS | No regressions against the baseline (rep count 42/51; AI rep count 27/31; AI lift 13/13; previous set 3/3) |
| `:app:testDebugUnitTest` | PASS | 208/208 passed in 26 classes (0 failures, 0 skipped); 196 before, 12 new |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,931,405 bytes (250.8 MiB), SHA-256 `03b8470755885d8c…`; copy in `scratch/m_depth2/app-debug-m_depth2.apk` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 5. Paid check, Pixel 9 & Not run

### Paid check (2026-12-17, 1:11 AM to 2:05 AM)

- **What was sent.** The built request, six times: the app's own code path (`OfflinePosePass.reanalyzeExistingSet`) on a copy of the phone's database, the Mac's copy of each clip, real stills cut at the exact frame, the app's `RealGeminiClient`, `gemini-4-carbon`, 8 fps, depth standard Parallel. Harness and answers: `scratch/m_depth2/ScratchDepth2PaidCheckTest.kt`, `paid_check_results.jsonl`.
- **More than the plan asked for.** The plan asked for two reviews at about $0.35. A third set (Dec 13 10:33 PM, the set the test's review had praised) and three repeats of Dec 14 11:46 PM were added under the owner's "you can spend a few dollars more on analysis".
- **Sent before the late fixes of section 3.** Those do not change these requests: a re-analysis carries no note from the live coach, and the other three fixes do not touch the request.

| Set | Camera | Owner's call | Depth in the review |
|---|---|---|---|
| Dec 14, 11:46 PM | side | just above parallel, not deep enough | 4 runs. Not mentioned in 3. Flagged on reps 1, 2, 3 in 1 (`visual`: "your hip crease stops clearly above the top of your knees") |
| Dec 14, 11:45 PM | side | barely at parallel, OK | Not mentioned |
| Dec 13, 10:33 PM | behind | above parallel | Not flagged. "Squat depth could not be reliably judged on reps 1–3 because the knees are hidden in front of the thighs from directly behind." |

- **6 of 6:** valid JSON, the right lift, 3 reps. On Dec 14 11:45 PM the request listed 2 reps (the body tracking's); the review counted 3, as the plate did.
- **No depth praise.** In the five reviews without a depth issue, the summary, the positives, the next-set focus and the comparison with the previous set say nothing about depth. In the test, without that instruction, the review praised depth in both of its no-flag runs on Dec 14 11:46 PM and on Dec 13 10:33 PM.
- **A slightly high set is usually missed.** Dec 14 11:46 PM was caught in 1 of 4 runs (3 of 5 with the test's wording; too few runs to tell the two wordings apart). Dec 13 10:33 PM was not caught. The plan said so: "the review will sometimes miss a set that is slightly high".
- **Checked before each call, by assertion:** the depth section is in the request; no depth flag and no depth number in the kinematic JSON; the entry on every rep; every picture labelled as the bottom is at the rep's bottom; an explicit sampling rate (`GEM-3`); `cacheControl: OFF`. Keyframes sent: 12, 8 and 12. The three repeats for Dec 14 11:46 PM had the same request text as the dry run (same SHA-256).
- **Tokens and cost.** 33.8k to 36.1k in, 746 to 1,154 out, 0 thinking. $0.151 to $0.165 a review. The three repeats were billed $0.030 to $0.034: 34.1k of their input tokens were read from Google's cache although the request opts out. Total $0.57, plus $0.30 set aside for one attempt that was retried and may have been billed.
- **Time.** 16.7 to 76.8 s on the four calls made while the Mac was awake (summary after 10.9 to 67.5 s). The Mac went to sleep during the last two calls; their times (991 s, 997 s) mean nothing.
- **The depth work's ledger after the check:** $4.42 of the $5.00 (`scratch/depth_test/ledger.jsonl`).

### Pixel 9: installed 2026-12-18, 12:21 AM

- **Owner's word:** 2026-12-18, 12:19 AM, "yes, install on my phone now".
- **Before.** The app was stopped and its database, settings and file list copied off the phone (`scratch/m_depth2/phone_before_install`): 134 sets, 276 reviews, integrity ok, identical in every table to the copy of Dec 17 10:43 PM.
- **Install.** `adb install --no-streaming -r scratch/m_depth2/app-debug-m_depth2.apk` (SHA-256 `03b8470755885d8cb8d55d175886c9e0088c2ae66756d585c8b596d79eb428fb`, built from `c092164`): `Success`. `lastUpdateTime=2026-12-18 00:21:28`.
- **Launch.** The app started and was still running a minute later, when it was stopped for the copy. Nothing in the phone's crash log since the install, and no crash line in the main log of the launch or of the session that followed (`scratch/m_depth2/logcat_after_install.txt`, `logcat_install_and_tags.txt`; the log was not cleared).
- **After** (`scratch/m_depth2/phone_after_install`). Settings identical; no file added or removed; 12 of the 15 tables identical. `sets`, `reps` and `faults` differ on two sets, and only there:
  - The plan's step 4 expected every table identical. It was not, for this reason: every new live-recorded set that is not plate-measured gets one re-check at the next cold start (`reconcileAndRepairRealWorkoutHistoryLocked`, step 2b; the keys `repair_logic_version_set_135` and `_138` were added to the history-repair file). Two sets of the Dec 17 workout had not had theirs. The re-check is not new in this build; it ran under it.
  - Dec 17 9:38 PM squat (set 138): its five reps were written again with the same rep times, travel, speeds and flags (`SQ-6` on reps 1 and 3, `SQ-11` on reps 2, 3 and 4, the cue marks kept). Each now carries `SQ-1:depth_not_measured`, and the stored depth number is gone. The set had no depth flag before. Trim end 44,103 to 44,100 ms.
  - Dec 17 9:27 PM RDL attempt (set 135, no measured reps): trim end 30,469 to 30,467 ms.
  - Every other saved squat set keeps its stored depth flags and numbers.
- **Right after, at the owner's request** ("Yes, fixup the tags on my phone"): the three squat sets of Dec 17 with a wrong variation (9:38 PM "Box", 9:51 PM and 9:55 PM "SSB") were set to High Bar through the app's Change variation sheet. Copy after: `scratch/dec17_gym/phone_after_tags`. Three `sets` rows changed (`variant`, `variant_user_selected`; trim end of 9:51 and 9:55 PM by 2 and 36 ms); set 138's reps were written again with identical content; no review was added and no AI call was made (usage ledger unchanged). The app was closed afterwards.
- **Not run, needs a new recording:** on the first squat set recorded with the build: every rep card says "Depth: not measured"; the set's stored voice cues hold no spoken "Good." (the withheld ones carry `depth_not_measured`); the review does not praise depth; filmed from behind, the review screen's camera line does not say depth was checked; Trends for the squat shows no depth tile, chart or badge.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 6. Known gaps & Section 19 items encountered

- **The reading itself is not fixed.** This build stops presenting it. Step 1 of `depth_fix_plan.md` goes on with the owner's two planned-depth sets.
- **The lifter is usually told nothing about a slightly high set.** The rep card says "Depth: not measured" and the review mostly stays silent (paid check: 1 of 4 and 0 of 1; depth test: 7 of 18). The owner asked to know when he squats above parallel. This build does not give him that.
- **Found, not fixed: the review gets no keyframes on long clips.**
  - `GeminiRequestPayloadBuilder.buildGenerateContentJson` sends no stills when the clip is over 12 MB (about 39 s), and only the first, middle and last rep's stills when it is over 6 MB with more than 12 stills. The rule dates from 2026-11-13, before clips were uploaded through the Files API.
  - By clip length, about 45 of the 121 reviewed sets got no stills and about 35 got three reps' worth. 7 of the 12 depth-test sets got none.
  - On those sets the depth section's "bottom keyframes" are not there, and depth is judged from the video alone.
  - It needs its own plan: each still adds about 560 input tokens.
- **Found, not fixed: a rep can reach the review without its flags.**
  - `KinematicJsonBuilder` keys the rule results by rep number (`associateBy { repNumber }`). A missed attempt that shares a counted rep's number replaces that rep's results.
  - 5 reps in 5 of the 123 saved sets: four squat sets (Nov 30 9:18 PM, Dec 7 5:51 PM and 6:01 PM, Dec 12 8:55 PM) and one press set (Dec 13 10:46 PM). The four squat reps are the ones sent without the depth entry.
  - The rows stored in the database are right.
- **Saved sets.**
  - Installing the build rewrites nothing. A saved squat set shows its stored depth flags, and its stored review keeps its words about depth, until the set is measured again or re-analysed. Its depth issue card and Video tab show the frame without the depth picture (`DPT-4`).
  - A saved squat set filmed from the front or behind keeps the stored note that says depth was checked.
  - A plate-measured set whose plate is not found again in an AI re-analysis keeps its stored reps and flags. (In that case `analysis_source` becomes `MEASURED` while the plate's reps stay: an older fault, not changed here.)
  - The next raise of the history-repair version would write every saved squat set again, by the rule then in force.
- **Trends.**
  - "What You Did Well" combines stored AI reviews. A compliment on depth written by an earlier review can still appear there.
  - The cue-free share counts an unflagged squat rep as cue-free, though its depth was not judged.
  - The warning shown when two variations are mixed still says "bar speeds and depth aren't comparable between them".
- **The best rep (`BASE-3`) no longer counts depth against a rep.** On the 123 saved sets the choice did not change.
- **"Better." is said more readily on a squat.** A depth flag on the rep no longer stops it (live replay: two more on one set).
- **Nothing on screen says why "Good." was not said.** The reason is stored with the set's cues and shown nowhere.
- **The Competition standard's wording** is pinned by a test and was not sent to the model: the owner's setting is Parallel.
- **The note from the live coach was not in the paid check's requests.** On a new set filmed from the front or behind it is sent with the request, after the depth section. Its new wording is pinned by tests; no paid call carried it.
- **Google's cache answered the repeats although the request opts out** (`cacheControl: OFF`, `M_COST1`). What that means for the cache-write surcharge due on 2027-01-12 is not known.
- **The review is sent before the plate search**, so its request lists the body tracking's reps (Dec 14 11:45 PM: 2 of 3). Not changed.
- No Section 19 experimental items were modified in this milestone.

# Saved-set regression eval (DEV-12)

Replays the landmark streams of real recorded sets through the on-device pipeline (`:core`) and scores the
result against rep counts and variations confirmed by the lifter. A committed baseline makes it a regression
gate: a set that was right before a change and is wrong after it fails the run.

## What is where

| Item | Location | In git? |
|---|---|---|
| Ground truth (rep counts, variations) | `eval/ground_truth.json` | yes |
| Baseline (verdict per set) | `eval/baseline.json` | yes |
| Eval runner | `core/.../core/eval/SavedSetEval.kt`, task `:core:evalSavedSets` | yes |
| Landmark streams, videos, stored AI reports | private Google Cloud Storage bucket, synced to `eval/dataset/` | **no** (OSS-2) |
| Bucket name | `local.properties` | **no** (OSS-1) |

## Setup

1. Add the bucket to `local.properties` (git-ignored). The bucket name must never be committed:

   ```properties
   formcoach.evalDatasetBucket=gs://<your-bucket>
   ```

   Optional: `formcoach.evalDatasetDir=/abs/path` to keep the local copy somewhere other than `eval/dataset`.

2. Sign in (`gcloud auth login`) with an account that can read the bucket, then:

   ```bash
   scripts/sync-eval-dataset.sh                # landmark streams only (enough for the rep-count eval)
   scripts/sync-eval-dataset.sh --with-videos  # also videos and stored AI reports (for comparing Gemini models)
   ```

## Run

```bash
./gradlew :core:evalSavedSets                 # prints the per-set table, fails on a regression
./gradlew :core:evalSavedSets -PwriteBaseline # accept the current results as the new baseline
```

The task is not part of the normal gates: the repository builds and tests with no dataset present. Without
the dataset the task exits with code 2 and says how to sync it.

## Verdicts

- `CORRECT_MEASURED`: rep count right, with measured reps (speeds, bar path).
- `CORRECT_COUNT_ONLY`: rep count right, but only as a count.
- `WRONG_COUNT`: rep count wrong, including no reps found.
- `NOT_SCORED`: the lifter could not confirm the total.

The expected count is `performedReps`: the reps done during the whole recording, which is what the landmark
stream covers. Where the stored clip was cut short, `repsInStoredClip` records what the video shows.
Variation is scored for bench press only (the only lift classified from landmarks alone in the runner).

Missed reps (`failedReps` in the ground truth: reps the lifter attempted and did not complete) are scored
separately in the `failedOk` column. A set whose missed reps were right in the baseline and are wrong now is
a regression, so a movement that is not a rep cannot start showing as a failed rep unnoticed. Leave
`failedReps` out when the lifter does not know.

AI review answers (FB-9): when `reports/` is synced, the runner also prints, for each set's latest stored AI
review, its rep count against the reps visible in the stored clip (`repsInStoredClip`, else `performedReps`)
and the lift it named, when it named one. These two columns are reported only; they are not in the baseline.
Two further checks on the stored reviews are in the baseline (next section). Comparing models on the saved
videos, with a gate, is separate work.

## Wrong lift selected, and comparison with earlier sets

Two ground-truth fields put part of the AI side into the baseline (FB-4, FB-9, GEM-2):

- `filmedAsLift`: the lift that was selected in the app when the set was filmed, when it was not the lift
  performed. Every stored AI review of such a set that names a lift must name the lift performed (`lift`),
  including the reviews made while the wrong lift was still selected. Recorded as
  `aiNamedLiftWhenWrongLiftSelected` in the baseline.
- `expectsProgressNote`: the set's AI review was given reviews of earlier sets and should say how this set
  compares with them. The latest stored review must have a non-empty `progress_vs_previous`. Recorded as
  `aiComparedWithEarlierSets`. The eval checks that the comparison is there, not what it says.

A set that passed in the baseline and fails now is a regression. These checks read the stored reviews under
`reports/`; when those are not on disk the run says which sets were not checked. They score reviews that
already exist: sending a saved video to a model again is the per-model comparison of FB-9, which is not built.

## Which set a set is compared with (S2S-1)

The app compares a set's AI review with the set recorded right before it: same lift and variation, same day,
at most `gemPreviousSetMaxGapMin` minutes earlier (30 by default), same load. Two ground-truth fields hold that
rule to sets where the lifter named the answer:

- `previousSetId`: the set this set is to be compared with.
- `noPreviousSet`: `true` when the rule leaves this set with nothing to compare with (the first set of a lift
  that day, for example).

The runner applies the rule to the sets in the ground truth, using the recording times in `manifest.jsonl`
(`recorded_at_ms`) and the top-level `timeZoneId` of `eval/ground_truth.json` for "the same day". Each set counts
as the lift and variation the lifter confirmed, so a set filmed with the wrong lift selected counts as the lift
performed. The result is recorded as `previousSetPicked` in the baseline; a set that was right and is wrong now
is a regression, and without the manifest on disk the run says which sets were not checked.

Limits:

- Loads are not in the dataset. They are taken as not entered, which the rule treats as the same load; the load
  condition is covered by unit tests, not here.
- Only sets in the ground truth are candidates. Give a set `previousSetId` or `noPreviousSet` only when the set
  recorded right before it on the phone is in the dataset too, or there was none.
- This checks which set is picked. Whether the AI's comparison sentence is right is not scored.

## Combined shown rep count (PLT-21, REP-AI-4)

When `reports/` or `manifest.jsonl` is synced, the runner also scores the rep count the app's combination rules
show for every set with a confirmed `performedReps`:

1. Replay body tracking on the landmark stream (`SetLocalizer`).
2. Reconcile against the latest stored AI review (`RepCountReconciler.reconcile`, including `REP-AI-4`: a phone
   rep covered by one of the review's own `rep_times` is not dropped).
3. For sets that were plate-tracked at capture (`app_analysis_source_at_capture == "PLATE_TRACKED"` or
   `plate_reps_at_capture` in `manifest.jsonl`), apply `PlateCountAgreement.decide` (`PLT-21`): if the plate count
   stands alone while body tracking (> 0 measured reps) and the AI review agree, body tracking's reps are kept.

The result is recorded per set as `shownCountCorrect` in `eval/baseline.json`; a set whose shown count was right
and becomes wrong is a regression.

## Bucket layout

```
<bucket>/formcoach-eval/<datasetVersion>/
  manifest.jsonl          one row per set: lift, file paths, checksums, what the app showed at capture time
  landmarks/set_<id>.json landmark stream (DEV-1 format)
  videos/set_<id>.mp4     stored (trimmed) set video
  reports/set_<id>.json   AI reports stored for the set
```

A dataset version is write-once. A new capture goes to a new version folder, and `datasetVersion` in
`eval/ground_truth.json` selects it.

## Adding sets

1. Capture the new sets into a new version folder in the bucket.
2. Add them to `eval/ground_truth.json` with counts confirmed by the lifter (`confirmedByLifter: true`).
3. Run with `-PwriteBaseline` and commit the ground truth and baseline together.

## Phone count vs AI count

Which count a set shows when the phone and the AI review disagree, and the data behind that rule, is in
`docs/REP_COUNT_RULE.md`. Rerun that comparison when the dataset grows or the model changes.

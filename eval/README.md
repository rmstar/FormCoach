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
and the lift it named, when it named one. This part is reported only; it is not in the baseline. Comparing
models on the saved videos, with a gate, is separate work.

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

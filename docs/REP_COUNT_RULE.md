# Phone count vs AI count: which one a set shows

Requirement ids: REP-AI-1..4, PLT-21, FB-1, FB-5, FB-7 in `docs/PRD.md`. Code: `RepCountReconciler.reconcile`,
`PlateCountAgreement.decide`, and `SetTrustCheck.evaluate` in `core`. Decided by the owner on 2026-11-22 and
extended on 2026-12-18 (`M_CNT1`); this page records the rule and the evidence so it can be revisited when there
is more data.

## The rule

The phone measures reps from pose tracking (count, speed, bar path). The AI review counts reps by watching
the stored clip. When both exist:

| Situation | What the set shows |
|---|---|
| The phone measured reps and the AI agrees | The phone's reps and measurements |
| The phone measured reps and the AI names specific phone reps as not reps (`false_rep_indices`), **none of which is covered by the AI's own `rep_times`**, and its count equals what is left | Those reps are dropped; the rest keep their measurements |
| The phone measured reps and the AI names a phone rep as not a rep (`false_rep_indices`) even though one of the AI's own `rep_times` overlaps it most (`REP-AI-4`, `gemAiKeepRepsItTimed` on) | That rep is **not** dropped; if no other false rep explains the gap, the phone's reps stay and the AI's count is shown as a note |
| The phone measured reps and the AI counts fewer without naming which | The phone's reps and measurements; the AI's count is shown as a note |
| The phone measured reps and the AI counts more | The phone's reps and measurements, with the AI's count as a note, unless the next row applies |
| ... and the AI places at least `gemAiMinRepsOutsidePhoneSpan` (default 2) reps outside the stretch of the recording covered by the phone's reps | The AI's count and rep times ("AI estimate"); nothing measured is shown, because the phone missed part of the set |
| The phone lost the lifter or found no reps | The AI's count and rep times ("AI estimate") |
| The AI counted 0 reps and the phone measured reps | Like any other lower AI count: the phone's reps are kept unless the AI names them as false (and did not time them); naming all of them clears the set |
| The AI counted 0 reps and the phone measured none | 0 reps |
| Automatic plate tracking produces a usable track whose rep count equals neither body tracking's reconciled count nor the AI review's count, while body tracking (> 0 measured reps) and the AI review agree with each other (`PLT-21`, `pltCountNeedsSecondCounter` on) | Body tracking's reps are kept (`MEASURED`, reason `PLATE_COUNT_DIFFERS`) and the review screen states that the plate count differed |
| Automatic plate tracking agrees with body tracking or with the AI review, or body tracking and the AI review do not agree (including offline sets and sets with 0 measured body reps), or the plate was picked by hand (`PLT-17`) | The plate's reps and measurements (`PLATE_TRACKED`) |

"Outside the stretch" means the AI rep ends before the phone's first rep starts, or starts after the phone's
last rep ends. Without usable rep times from the AI (older reviews, or a review whose rep times do not add up
to its count) that row cannot apply and the phone's reps are kept.

## Why (data on 2026-11-22)

27 of the owner's sets had a phone count, an AI count and a lifter-confirmed count. The AI is scored against
the reps visible in the stored clip, the phone against the reps done in the whole recording.

| Situation | Sets | Phone right | AI right |
|---|---|---|---|
| Phone measured reps | 23 | 19 | 19 |
| Phone lost the lifter or found nothing | 4 | 1 | 4 |
| All | 27 | 20 | 23 |

Among the 23 sets where the phone measured reps:

- Phone right, AI wrong: 3 sets. Nov 20 6:41 PM close-grip bench (AI 0, done 8); Nov 20 7:41 PM incline bench
  (AI 8, done 10); Nov 22 1:07 PM bench (AI 7, done 6: the AI most likely counted the re-rack).
- AI right, phone wrong: 3 sets, each a special case. Nov 21 7:24 PM deadlift (the AI named the stand-up
  without the bar as a false rep); Nov 21 6:41 PM deadlift filmed as a squat (handled by FB-4); Nov 21 7:19 PM
  deadlift whose stored clip had been cut.
- Both wrong: Nov 22 1:18 PM bench (phone 3, AI 7, done 6). The AI put four reps before the phone's first rep,
  so the "outside the stretch" row applies and the set shows the AI's count.

So in a plain disagreement, where the phone measured reps and the AI could not say which were wrong, the phone
was right 3 times and the AI none. Before this rule, a higher AI count always replaced the phone's reps, which
discarded six correctly measured reps on the 1:07 PM set.

On 2026-11-22 the "AI counted 0" case was brought under the same rule. Until then a review that said 0 deleted
every measured rep; it had wiped eight correctly measured reps of the Nov 20 6:41 PM close-grip bench. The older
behaviour was meant for recordings with no lift in which the phone counted some movement; those reps are now
removed only when the AI names them as false, which its instructions ask it to do. No such case is on record.

## Later evidence (2026-11-30)

Two back squat sets on Nov 30 (9:07 PM and 9:18 PM, four reps each, confirmed by the lifter) are the first
confirmed plain disagreements in which the AI review was right and the phone was wrong: the AI counted 4 with
at most one rep outside the stretch covered by the phone's reps, so the phone's 3 was shown on both. The cause
was on the phone's side and is fixed there (M_PLT4, `docs/milestones/M_PLT4.md`): on the first set the plate
finder followed the lifter instead of the plate and a timing rule dropped the first rep; on the second, body
tracking lost the lifter at the bottom of a rep. The rule above is unchanged. The tally of confirmed plain
disagreements is now phone right 3, AI right 2. Since M_PLT4 the AI's differing count is shown on
plate-measured sets too; before, it was hidden there.

## Later evidence (2026-12-17 / M_CNT1)

Across the 71 lifter-confirmed sets in saved-set eval dataset `v6` (`eval/ground_truth.json`), including the Dec 13 small-plate study, the Dec 14 side-view squats, and the Dec 17 gym test:

- Before `M_CNT1` (`pltCountNeedsSecondCounter` and `gemAiKeepRepsItTimed` off), the combined rules got **60 of 71** sets right.
- With `PLT-21` and `REP-AI-4` on, the combined rules get **65 of 71** sets right (+5 fixed, 0 worse):
  - `PLT-21` fixes four sets where an automatic plate track stood alone against agreeing body tracking and AI review: set 97 (Nov 30 9:07 PM squat: old plate 3 vs body/AI 4), set 125 (Dec 13 10:45 PM press: cloud far-plate 2 vs body/AI 3), set 137 (Dec 17 9:32 PM deadlift: pre-PLT-20 dark-plate 4 vs body/AI 6; `PLT-20` also fixes the plate track itself to 6), and set 139 (Dec 17 9:42 PM squat from behind: edge-on plate 5 vs body/AI 6).
  - `REP-AI-4` fixes set 138 (Dec 17 9:38 PM squat from behind: body 6, AI said 5 and named rep 4 false while placing one of its own `rep_times` on rep 4).
  - All legitimate false-rep removals still apply: set 43 (Nov 21 7:24 PM deadlift: body 2 -> 1), set 53 (Nov 22 9:18 PM press: body 9 -> 8, trailing re-rack dropped because each AI rep time goes only to the phone rep it overlaps most), and set 137 (body 7 -> 6).
  - Plate tracking still wins whenever body tracking and the AI review do not agree with each other (for example set 143: body 0, AI 5, plate 6 -> 6).

## Limits

- 71 scored sets (`v6`), one lifter, one gym; the `PLT-21` and `REP-AI-4` rules were shaped on these same sets, so the out-of-sample gain may be smaller.
- The AI is shown the phone's numbers in its request, so the two counts are not independent.
- The "two reps outside" exception rests on a single set, where the AI was still one rep over.
- The saved-set eval (`eval/README.md`) now scores and baselines the combined shown rep count (`shownCountCorrect`) alongside the body-tracking table and stored AI review table; rerun when the dataset grows or the model changes.

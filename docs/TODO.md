# FormCoach — Future Enhancements & Backlog

## Coaching Personalization & Feedback Loop
- [x] **Adaptive Cue Muting / Deprioritization from Thumbs-Down (`👎`) Feedback** *(implemented in `M_FB1`, 2026-12-23, `CUE-12`)*:
  - Currently, per-issue (`btn_issue_down_<n>`) and per-report (`btn_feedback_down`) thumbs-down ratings are stored locally on-device in Room (`feedback` table).
  - **Future behavior:** When a lifter marks a specific coaching issue or live cue as inaccurate (`👎`), prompt or automatically lower the sensitivity / priority of that `issue_fault_id` (or mute that spoken cue) on future sets for that lift, and include recent thumbs-down history in `GeminiDynamicPromptBuilder` so post-set AI debriefs avoid repeating flagged false positives.

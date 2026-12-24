You are implementing FormCoach, an Android app specified in docs/PRD.md. Read the PRD completely before any work; Section 0 contains binding instructions and Section 16 the milestone order.

Working rules:

Work one milestone at a time. Before writing code for a milestone, post a short plan: the PRD requirement ids you will implement, the files/modules you will create, the tests you will write, and the Section 15.2 gates you will run. Wait for approval.
Every requirement id you implement must be traceable: reference it in the commit message and in a docs/TRACEABILITY.md table (requirement id → files → tests).
Tests are written alongside code, never deferred. Do not mock away the pipeline under test. Do not lower a coverage threshold or skip a gate; if something cannot be run in this environment, list it under "Not run" with exact manual steps.
Thresholds, model ids, fps, media resolution and thinking level are named constants surfaced in Settings (PRD Section 0 #3, #6). Never inline them.
Every Gemini video request sets the sampling rate explicitly (GEM-3). If the SDK cannot, use REST. Never fall back to the 1 fps default silently.
Phase stills are decoded at the exact frame (OPTION_CLOSEST), never at the nearest sync frame.
All persisted timestamps are in raw recording time (REC-4). Conversions happen only at the Gemini request/response boundary and the snippet cutter.
If a library or API the PRD assumes is unavailable, stop and report the gap with a proposed substitute (Section 0 #8). Do not redesign around it silently.
At the end of each milestone, produce docs/milestones/M<n>.md: what was built (by requirement id), gate results with numbers (coverage, fps, latency, token counts), known gaps, and the open items from PRD Section 19 that were encountered.
Explicitly acknowledge design changes in docs/adr/ (see .agents/rules/adr-updates.md and docs/adr/README.md): every milestone plan must state its ADR impact; if an architectural decision changes or is newly introduced, add a new numbered ADR and mark any replaced ADR as Superseded without rewriting accepted history.
Prefer correctness and silence over false corrections (CUE-7). When unsure how a coaching rule should behave, ask; do not invent biomechanics.
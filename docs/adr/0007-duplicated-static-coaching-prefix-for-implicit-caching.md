# ADR 7: Duplicated Static Coaching Prefix for Implicit Context Caching

Date: 2026-11-10

## Context

Post-set debrief requests to the flagship Gemini reasoning model (`gemini-4-argon`, later `gemini-4-carbon`) carry a large fixed coaching specification (persona, biomechanics rules, lift guides, fault catalog, and JSON output schema) alongside per-set media. At ~160 sets per month, input token costs were a primary operational concern (`GEM-8`, `Section 17 #9`).

Gemini's implicit context caching automatically discounts leading token prefixes that match recent requests (billed at 5% of standard input rate), provided the static prefix appears first and exceeds the model's minimum cacheable token threshold (documented as ≥ 6,144 tokens for the flagship class). Early live smoke checks showed high cache-hit rates when sending repeated test requests against the same prefix.

## Decision

We will structure the debrief request (`GEM-19`) to maximize implicit context-cache eligibility:

1. We will place all static coaching instructions, fault definitions, lift guides, and worked examples at the front of the request, padded with 18 copies of a worked example to guarantee the static prefix clears the 6,144-token caching floor.
2. We will send the static coaching prefix in both `systemInstruction` and the opening text part of `contents[0].parts`, placing variable per-set video, stills, and kinematic JSON last.

## Status

Superseded by [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md) (2026-12-12).

*Rationale for supersession:* Production usage logs across 107 real Carbon reviews and 173 controlled cost-study calls showed implicit caching almost never triggered on distinct workout sets (only 2 of 107 real reviews—both retries of the same set—received cached tokens), while duplicating the prefix and repeating the worked example 18 times inflated every review by ~20,400 unnecessary input tokens. Carbon's 2× price increase on Dec 1, 2026 and Google's announced Jan 12, 2027 1.25× surcharge on implicit cache writes turned this strategy from a net loss into a direct cost penalty.

## Consequences

- **Positive (intended):** Confirmed implicit cache hits during identical-request retries and satisfied the ≥ 6,144-token caching floor on early smoke tests.
- **Negative (observed in production):** Consumed ~29,300 input tokens per review for fixed instructions alone (~48% of total request input) while yielding `0` cached tokens on virtually all normal workout sets.
- **Negative (observed in production):** Exposed every unique workout review to an additional ~25% input-cost surcharge once Gemini 4 implicit cache-write billing takes effect on 2027-01-12.

## References

- [PRD Section 9.1 (`GEM-19`)](../PRD.md)
- [ADR 12: Single-Copy System Prompt and Cache-Write Opt-Out](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)
- Milestone [M_COST1](../milestones/M_COST1.md)

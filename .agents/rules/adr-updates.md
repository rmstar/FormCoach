---
trigger: always_on
---

# Rule: Acknowledge and Record Design Changes in `docs/adr/`

Every architectural or design change in FormCoach must be explicitly acknowledged and recorded in `docs/adr/` so the rationale, trade-offs, and superseded decisions remain traceable alongside the code.

## When an ADR is required

Create a new ADR whenever a change significantly affects a system quality attribute (latency, accuracy, cloud cost, reliability, privacy, security, testability, data persistence/migrations, model or library selection, or module boundaries) or alters/reverses an existing decision in `docs/adr/`.

Do **not** create an ADR for bug fixes that preserve the existing architecture, routine threshold tuning, copy/UI polish, or code-style choices.

## Mandatory workflow

1. **Acknowledge explicitly in the plan:** Before writing code for any milestone or design change, include an **`ADR impact`** line in the plan posted for approval:
   - State `None — preserves existing architecture` if no ADR is needed, **or**
   - Name the new `ADR N` to be added and any existing ADR(s) it will supersede.
2. **Never silently rewrite an `Accepted` ADR:** ADRs are immutable once accepted. When a decision changes:
   - Add a new numbered file `docs/adr/NNNN-short-kebab-title.md` using the portable template in `docs/adr/README.md` (`Context`, `Decision`, `Status`, `Consequences`, `References`). Keep `Context` and `Consequences` value-neutral (including negative trade-offs) and write `Decision` in active voice (`"We will ..."`).
   - Update only the `Status` section of the replaced ADR to `Superseded by [ADR N](./NNNN-....md)` with a brief rationale.
   - Update the index table in `docs/adr/README.md`.
3. **Commit with the change & keep portable (`OSS-1`/`OSS-2`):** Land the ADR updates in the same milestone commit (referencing `ADR N` in the commit message and `docs/milestones/M<n>.md`), using repo-relative links and no secrets, private bucket names, or machine-local paths.

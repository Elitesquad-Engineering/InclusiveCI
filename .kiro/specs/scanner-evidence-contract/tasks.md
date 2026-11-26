# Implementation Plan: Scanner Evidence Contract

Scope: versioned JSON contract in `Source/contracts/` for what the trusted scanner emits, plus automated validation. No scanner, backend, frontend, or GitHub work. Reference: `Source/docs/INCLUSIVECI_ENGINEERING_CONTEXT.md` sections 5, 6, 7, 9, 10. Do not modify `Source/examples/component-harness/`, Git configuration, or `.kiro/project_context/`.

Design decisions (apply in every task):
- JSON Schema draft 2020-12, `additionalProperties: false` everywhere. Supported `schemaVersion` is the single constant `"1.0.0"`; anything else is rejected.
- The scanner emits identity components only; the backend (Finding Evaluation) computes fingerprints later. No `fingerprint` field.
- Stable target identity = `componentId` + `stateId` + `ruleId` (axe) or `scenarioId` (keyboard) + `stableTargetId` (a declared `data-testid`). CSS selectors and accessible names are evidence only, never identity. An axe node that cannot be mapped to a declared stable target is recorded with `targetMapping: "UNMAPPED"` (no `stableTargetId`) so it is reviewed, not silently matched.
- Repeated occurrences stay distinct: each finding carries an `occurrence` ordinal (1-based) within its identity tuple; the semantic validator rejects duplicate identity+occurrence.
- Target execution `status`: `COMPLETED`, `TARGET_MISSING`, `EXECUTION_ERROR`, `NOT_RUN`. A non-COMPLETED target requires `error {code, message}`; a COMPLETED target forbids it. Run-level `runStatus`: `COMPLETE` (every manifest target COMPLETED), `INCOMPLETE`, or `ERROR`. Zero findings on a COMPLETED target means "no detected findings"; it is never inferred from a missing target.
- Findings have `findingType` `AXE_RULE` or `KEYBOARD_SCENARIO`. Keyboard findings record a diagnosed expected-versus-observed interaction failure. Crashes, timeouts, and navigation failures are target `EXECUTION_ERROR`, not findings. Findings may only reference COMPLETED targets.
- Impact enum: `critical`, `serious`, `moderate`, `minor`, `unknown` (axe `null` maps to `unknown` explicitly).
- Correlation and provenance fields: `runId`, `attempt`, `repository {id, fullName}`, `pullRequestNumber`, `side` (`BASE`|`HEAD`), `commitSha` (40 lowercase hex), `comparison {baseSelection, baseSha, headSha}` with `baseSelection` enum `TARGET_BRANCH_TIP`|`MERGE_BASE`|`ACCEPTED_BASELINE` (records the still-open decision 10.1; `commitSha` must equal `baseSha` or `headSha` for its side), `scanner {name, version, revision}`, `manifest {manifestId, manifestVersion, sha256}`, `configurationHash` (sha256), `toolchain {node, playwright, axeCore, browser {name, version}, lockfileSha256, executableOverride}`, `environment {viewport, locale}`, `startedAt`, `completedAt`.
- Manifest and scanner are pinned independently of the candidate revision: the result records the manifest's sha256 and the scanner revision; the semantic validator checks the result against the supplied trusted manifest.
- Preserve existing harness fixture URLs, component IDs (`payment-button`, `email-field`, `help-tooltip`, `confirmation-modal`, `legacy-debt`), test IDs (`payment-button`, `payment-status`, `email-input`, `tooltip-trigger`, `modal-trigger`, `outside-dialog`, `legacy-input`), and readiness selector `html[data-harness-ready="true"]`.
- Fixture query URLs simulate revisions for scanner self-tests. Real comparisons scan the same manifest states on both commits. The manifest keeps the fixture URLs in a `selfTests` list mapping each fixture to its expected scanner outcome.

- [x] 1. Create schemas, harness manifest, and example records
  - Create `Source/contracts/scan-result.schema.json` and `Source/contracts/target-manifest.schema.json` per the design decisions
  - Create `Source/contracts/target-manifest.json` for the component harness: environment (Chromium, 1280x800, `en-US`), readiness selector, components with stable targets and states (route plus any authored keyboard scenario IDs, e.g. `tooltip-keyboard-open`, `modal-focus-contained`), and `selfTests` for every existing fixture URL (`baseline`, `button-name`, `field-label`, `tooltip-keyboard`, `modal-focus`, `wrapper`, `missing-target`, `legacy=1`, `button-name&legacy=1`)
  - Create `Source/contracts/examples/`: `valid-clean-base.json`, `valid-button-regression.json` (HEAD, axe `button-name` on `payment-button`), `valid-keyboard-failure.json` (HEAD, `KEYBOARD_SCENARIO` on `tooltip-trigger`), `valid-incomplete-missing-target.json` (INCOMPLETE, `TARGET_MISSING`), and invalid records under `examples/invalid/`: missing coverage claimed COMPLETE, unsupported `schemaVersion`, malformed SHA, missing `side`, finding on a non-COMPLETED target, duplicate occurrence, error on a COMPLETED target, and an unknown extra property
  - Use placeholder but well-formed SHAs, UUIDs, and timestamps; no real secrets or URLs requiring access
  - _Context: engineering context sections 5, 6, 10.1-10.4_

- [x] 2. Add contract validation package and automated tests
  - Create `Source/contracts/package.json` (private, ESM) with exactly pinned current stable `ajv` and `ajv-formats` devDependencies (verify versions against the npm registry) and a committed-intended `package-lock.json` from `npm install`; reuse TypeScript `7.0.2` if TypeScript is used. Rely on the root `.gitignore` for `node_modules/`
  - Implement a small validator module: schema validation (Ajv 2020, strict mode, formats) plus semantic checks the schema cannot express: every manifest target/state has exactly one execution record and no undeclared targets, `runStatus` consistent with target statuses, findings reference declared COMPLETED targets and declared stable targets or scenarios, unique identity+occurrence, `commitSha` matches the side's comparison SHA, and manifest sha256/version match the supplied manifest
  - Tests (`node --test`): every valid example passes; every invalid example fails with the expected error; the manifest validates against its schema; the manifest preserves every existing fixture URL, component ID, and test ID found in `Source/examples/component-harness/src/main.tsx` and README; the manifest sha256 recorded in the valid examples matches the actual manifest file
  - Run `npm test` (and `tsc --noEmit` if TypeScript is used) and record exact results
  - _Context: engineering context sections 6, 7_

- [x] 3. Document the contract
  - Create `Source/contracts/README.md`: purpose, files, how to validate (`npm ci`, `npm test`), status and finding semantics (zero findings versus missing or failed targets, never Resolved from missing coverage), identity rules, occurrences, versioning policy (new `schemaVersion` for breaking changes), the pinning rule for manifest and scanner, fixture self-tests versus real revision comparison, open decisions still pending (10.1-10.5), and verified test results
  - Keep it concise and factual; no unverified claims
  - _Context: engineering context sections 7, 9, 10_

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1"] },
    { "id": 1, "tasks": ["2"] },
    { "id": 2, "tasks": ["3"] }
  ]
}
```

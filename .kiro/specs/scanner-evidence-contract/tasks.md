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

- [x] 4. Harden the semantic validator (validator, tests, and README only; no schema or example-file changes)
  - Constraints: inspect `git status` first and preserve team work; modify only files under `Source/contracts/` plus this task's checkbox. Do not modify `target-manifest.json` (sha256 `80fe7a01...f2ac` must stay unchanged), stable IDs, fixture URLs, `Source/examples/component-harness/`, `.github`, `.kiro/project_context/`, dependencies, or Git (no staging, commit, or push). No scanner, backend, frontend, or Actions work
  - In `validateScanResult` (`Source/contracts/src/validate.ts`), emit `ENVIRONMENT_MISMATCH` once per field that differs from the trusted manifest's `environment`, at its JSON Pointer: `/environment/viewport/width`, `/environment/viewport/height`, `/environment/locale`, `/toolchain/browser/name` (compared with manifest `environment.browser.name`)
  - Add `axe: boolean` to the `ManifestState` interface. Emit `FINDING_AXE_DISABLED` at `/findings/i` for an `AXE_RULE` finding on a state with `axe: false`
  - In the `validateManifest` self-test loop: emit `SELF_TEST_SCENARIO_TARGET_MISMATCH` when a `KEYBOARD_SCENARIO` expected finding's `stableTargetId` differs from the referenced scenario's `stableTargetId`; emit `SELF_TEST_AXE_DISABLED` when an `AXE_RULE` expected finding references a state with `axe: false`
  - Canonical-comparison eligibility (approved decision): add optional 4th parameter `options?: { canonical?: boolean }` to `validateScanResult`, defaulting to `canonical: true` (secure default). When canonical and `toolchain.executableOverride === true`, emit `NON_CANONICAL_TOOLCHAIN` at `/toolchain/executableOverride`. With `{ canonical: false }` (local diagnostic scans) the same record is valid. The value is always preserved in evidence; the schema is unchanged
  - Tests in `test/contract.test.ts` use in-memory mutations of existing examples. For axe-disabled cases, clone the manifest, set `axe: false` on `confirmation-modal/modal-open` (it has keyboard scenario `modal-focus-contained`, so the clone stays schema-valid), and pass the sha256 of `JSON.stringify(clone)` both as the trusted hash and as the scan record's `manifest.sha256`. For the `SELF_TEST_AXE_DISABLED` case, add the `AXE_RULE` expectation to a self-test whose `scope` already contains `modal-open` (for example `modal-focus`) so no `SELF_TEST_OUT_OF_SCOPE` error is also raised
  - README: add the new codes to the scan-result and manifest rule tables, document the `canonical` option, remove the "An `AXE_RULE` finding on a state with `axe: false` is not flagged" known limitation, and update Verified results with exact counts
  - Acceptance checks:
    - All 24 existing tests still pass; the real manifest and the 4 valid examples return `{ valid: true, errors: [] }`
    - Each of the viewport width, viewport height, locale, and browser-name mutations yields exactly `['ENVIRONMENT_MISMATCH']` at the expected path
    - Changing self-test `modal-focus` expected `stableTargetId` to `outside-dialog` yields exactly `['SELF_TEST_SCENARIO_TARGET_MISMATCH']`
    - An `AXE_RULE` self-test expectation on the axe-disabled state yields exactly `['SELF_TEST_AXE_DISABLED']`
    - An `AXE_RULE` finding on the axe-disabled state yields exactly `['FINDING_AXE_DISABLED']`; a valid `KEYBOARD_SCENARIO` finding on that state remains valid
    - `executableOverride: true` yields exactly `['NON_CANONICAL_TOOLCHAIN']` by default and is valid with `{ canonical: false }`
    - The 8 invalid examples still fail at their expected layer and code
    - `npm test` and `npm run typecheck` in `Source/contracts` pass (typecheck exit 0); report exact test counts; manifest sha256 unchanged
  - _Context: engineering context sections 6, 7, 10.2_

- [x] 5. Add per-check execution coverage (scan-result schema 2.0.0)
  - Constraints: inspect `git status` first and preserve team work; modify only files under `Source/contracts/` plus this task's checkbox. Do not modify `target-manifest.json` (sha256 `80fe7a01...f2ac` must stay unchanged), stable IDs, fixture URLs, `Source/examples/component-harness/`, `.github`, `.kiro/project_context/`, dependencies, or Git (no staging, commit, or push). No scanner, backend, frontend, or Actions work
  - Versioning decision: adding a required field is breaking and 1.0.0 is committed. Bump the scan-result contract to `schemaVersion` const `"2.0.0"` and `$id` `urn:inclusiveci:contracts:scan-result:2.0.0`, keeping file name `scan-result.schema.json`. Only 2.0.0 is supported; 1.0.0 scan results are rejected. The target manifest schema and `target-manifest.json` stay at 1.0.0 and unchanged
  - `examples/invalid/invalid-unsupported-schema-version.json` currently uses `"2.0.0"`, which becomes supported: change it to an unsupported value (for example `"1.0.0"`) and update `expectations.json` if needed so it still fails only on `schemaVersion`
  - Schema: `targetExecution` gains required `checks` array (`maxItems` 100). Each check (`additionalProperties: false`): `checkType` enum `AXE` | `KEYBOARD_SCENARIO`; `scenarioId` (`kebabId`) required for `KEYBOARD_SCENARIO`, forbidden for `AXE`; `status` enum `PASSED` | `FAILED` | `ERROR` | `NOT_RUN`; `error` (existing `$defs/error`) required for `ERROR` and `NOT_RUN`, forbidden for `PASSED` and `FAILED`. PASSED = ran, no diagnosed failure; FAILED = ran and diagnosed a failure; ERROR = execution error without diagnosis; NOT_RUN = skipped. Non-COMPLETED targets may have a partial or empty `checks` array
  - Semantic rules in `validateScanResult`:
    - `CHECK_UNDECLARED`: `AXE` check on an `axe: false` state, or a keyboard `scenarioId` not declared for that state
    - `CHECK_DUPLICATE`: same `checkType` + `scenarioId` twice in one target
    - `CHECK_MISSING`: a COMPLETED target lacks a required check (`AXE` when `axe: true`; one per declared keyboard scenario)
    - `CHECK_NOT_TERMINAL`: a COMPLETED target has an `ERROR` or `NOT_RUN` check
    - `CHECK_FINDING_MISMATCH`: keyboard check FAILED with no `KEYBOARD_SCENARIO` finding for that component/state/scenario, PASSED with one, or such a finding with no FAILED check; `AXE` check FAILED with no `AXE_RULE` finding in that state, PASSED with one, or an `AXE_RULE` finding with no FAILED `AXE` check
    - Existing `runStatus` rules stay, so COMPLETE implies every required check is PASSED or FAILED
  - Examples: update all 4 valid and 8 invalid examples to `schemaVersion` `"2.0.0"` (except the unsupported-version example) with correct `checks` per target, consistent with their findings (note `payment-button/default` declares `payment-button-keyboard-activation`), so each invalid example still fails only for its original reason. Add exactly 3 invalid examples with `expectations.json` entries: `invalid-missing-keyboard-check.json` (COMPLETED `help-tooltip/tooltip-open` without its keyboard check → `CHECK_MISSING`), `invalid-check-error-on-completed-target.json` (COMPLETED target with an ERROR check → `CHECK_NOT_TERMINAL`), `invalid-failed-check-without-finding.json` (KEYBOARD FAILED check with no finding → `CHECK_FINDING_MISMATCH`). Update the example-count test to 4 valid and 11 invalid
  - Tests: targeted mutations for `CHECK_UNDECLARED`, `CHECK_DUPLICATE`, PASSED-with-finding and finding-without-FAILED-check mismatches, schema rejection of `error` on a PASSED check and of a missing `error` on an ERROR check, and rejection of a 1.0.0 record
  - README: document check semantics, the new codes, and the versioning decision (1.0.0 was committed in `324a18f` but never consumed by a scanner or backend; it is superseded and not supported; no multi-version negotiation is implemented). State that check records are a reporting contract and do not prove execution or authenticity; provenance remains open decision 10.2. Update file table, test list, and Verified results
  - Acceptance checks:
    - `npm test` all pass with exact count reported; `npm run typecheck` exit 0
    - `target-manifest.json` sha256 unchanged and recorded by every example
    - All Task 4 tests still pass; the 4 valid examples return `{ valid: true, errors: [] }`
    - Each of the 11 invalid examples fails only at its expected layer and code or keyword
    - A 1.0.0 scan result is rejected at the schema layer on `/schemaVersion`
    - README contains the check semantics, new codes, versioning decision, provenance statement, and updated results
  - _Context: engineering context sections 5, 6, 7, 10.2, 10.4_

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1"] },
    { "id": 1, "tasks": ["2"] },
    { "id": 2, "tasks": ["3"] },
    { "id": 3, "tasks": ["4"] },
    { "id": 4, "tasks": ["5"] }
  ]
}
```

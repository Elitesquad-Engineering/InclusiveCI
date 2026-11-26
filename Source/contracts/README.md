# InclusiveCI scanner evidence contract

Versioned JSON contract for the evidence the trusted scanner emits for one side (`BASE` or `HEAD`) of one comparison run, the trusted target manifest it scans against, and a validator with automated tests.

This package is separate from the component harness tests in `Source/examples/component-harness/`. Those 11 Playwright tests check that the harness fixtures behave as documented. This package checks that scan-result records and the manifest conform to the contract. No scanner exists yet, so no record here was produced by a real scan.

## Files

| Path | Purpose |
| --- | --- |
| `scan-result.schema.json` | JSON Schema (draft 2020-12), `$id` `urn:inclusiveci:contracts:scan-result:2.0.0`, `schemaVersion` `2.0.0`. One scan result for one side, with per-check execution records. |
| `target-manifest.schema.json` | JSON Schema (draft 2020-12), `$id` `urn:inclusiveci:contracts:target-manifest:1.0.0`. The trusted manifest. |
| `target-manifest.json` | Manifest `component-harness` 1.0.0: environment (Chromium, 1280x800, `en-US`), readiness selector, 5 components, 7 component states, 3 keyboard scenarios, 9 fixture self-tests. |
| `examples/valid-*.json` | 4 valid scan results (`schemaVersion` `2.0.0`): clean BASE, HEAD `button-name` regression, HEAD keyboard failure, INCOMPLETE run with `TARGET_MISSING`. |
| `examples/invalid/invalid-*.json` | 11 invalid scan results, each expected to fail for one reason. All use `schemaVersion` `2.0.0` except `invalid-unsupported-schema-version.json`, which uses the superseded `1.0.0`. |
| `examples/invalid/expectations.json` | Expected failing layer and rule code (semantic) or keyword and path (schema) for each invalid example. |
| `src/validate.ts` | Validator: `validateManifest`, `validateScanResult`. |
| `test/contract.test.ts` | `node:test` suite. |
| `package.json`, `package-lock.json`, `tsconfig.json` | Exact-pinned devDependencies: `ajv` 8.20.0, `ajv-formats` 3.0.1, `typescript` 7.0.2, `@types/node` 26.6.10. |

## How to validate

```sh
cd Source/contracts
npm ci
npm test            # node --test "test/**/*.test.ts"
npm run typecheck   # tsc --noEmit
```

`engines.node` is `>=22.18.0`. The tests and validator are `.ts` files run directly by Node through native type stripping, with no build step. Node 22.18.0 is the first 22.x release where that is enabled by default. The suite has only been run on the Node version listed under [Verified results](#verified-results), not on 22.18.0 itself.

## Using the validator

```ts
import { validateManifest, validateScanResult } from './src/validate.ts';

validateManifest(manifest);                                                  // { valid, errors }
validateScanResult(result, manifest, manifestSha256);                        // canonical (default)
validateScanResult(result, manifest, manifestSha256, { canonical: false });  // local diagnostic scan
```

- `manifestSha256` is the caller-computed SHA-256 (lowercase hex) of the exact trusted manifest file bytes.
- `options.canonical` defaults to `true`, which requires the record to be eligible for a canonical comparison: `toolchain.executableOverride: true` is rejected with `NON_CANONICAL_TOOLCHAIN`. Pass `{ canonical: false }` for local diagnostic scans, where the same record is valid. The `executableOverride` value is always preserved in the record; the option only changes validation.
- `validateScanResult` first validates the supplied manifest and throws if it is invalid. An invalid trusted manifest is a configuration error, not evidence.
- Validation has two layers. Layer 1 is JSON Schema (Ajv 2020, `strict: true`, `allErrors: true`, `ajv-formats`). Layer 2 is the semantic checks below, which run only if layer 1 passes.

Each error has this shape:

```ts
{
  layer: 'schema' | 'semantic';
  code?: string;      // semantic rule code
  keyword?: string;   // Ajv keyword (schema layer)
  path: string;       // JSON Pointer into the validated document
  message: string;
  params?: object;    // Ajv params (schema layer), e.g. missingProperty
}
```

Semantic rule codes for scan results:

| Code | Rule |
| --- | --- |
| `COMMIT_SHA_MISMATCH` | `commitSha` must equal `comparison.baseSha` for BASE and `comparison.headSha` for HEAD. |
| `MANIFEST_MISMATCH` | `manifest.manifestId`, `manifestVersion`, and `sha256` must match the supplied trusted manifest and hash. |
| `TIMESTAMP_ORDER` | `startedAt` must not be later than `completedAt`, for the run and for each target. |
| `COVERAGE_UNDECLARED_TARGET` | A target record references a component state not in the manifest. |
| `COVERAGE_DUPLICATE_TARGET` | A manifest state has more than one execution record. |
| `COVERAGE_MISSING_TARGET` | A manifest state has no execution record. |
| `FINDING_UNDECLARED_TARGET` | A finding references a state not in the manifest. |
| `FINDING_ON_NON_COMPLETED_TARGET` | A finding references a state whose record is not `COMPLETED`. |
| `FINDING_UNDECLARED_STABLE_TARGET` | A `DECLARED` finding's `stableTargetId` is not in the component's `stableTargets`. |
| `FINDING_UNDECLARED_SCENARIO` | A keyboard finding's `scenarioId` is not declared for its state. |
| `FINDING_SCENARIO_TARGET_MISMATCH` | A keyboard finding's `stableTargetId` differs from the target its scenario drives. |
| `DUPLICATE_FINDING_OCCURRENCE` | Two findings share identity and `occurrence`. |
| `ENVIRONMENT_MISMATCH` | `environment.viewport.width`, `environment.viewport.height`, `environment.locale`, or `toolchain.browser.name` differs from the manifest's `environment` (browser name is compared with `environment.browser.name`). One error per differing field, at that field's path. |
| `FINDING_AXE_DISABLED` | An `AXE_RULE` finding references a state with `axe: false`. |
| `NON_CANONICAL_TOOLCHAIN` | `toolchain.executableOverride` is `true` and the record is validated as canonical (the default). |
| `CHECK_UNDECLARED` | An `AXE` check on a state with `axe: false`, or a `KEYBOARD_SCENARIO` check whose `scenarioId` is not declared for that state. Applies to every target. |
| `CHECK_DUPLICATE` | The same `checkType` + `scenarioId` appears more than once in one target. Applies to every target. |
| `CHECK_MISSING` | A `COMPLETED` target lacks a required check: `AXE` when the state has `axe: true`, and one `KEYBOARD_SCENARIO` check per declared keyboard scenario. |
| `CHECK_NOT_TERMINAL` | A `COMPLETED` target has a check with status `ERROR` or `NOT_RUN`. |
| `CHECK_FINDING_MISMATCH` | On a `COMPLETED` target: a check is `FAILED` with no matching finding, or `PASSED` with one (reported at the check's `status`); or a finding has no `FAILED` check of its type (reported at the finding, only when the check is absent or non-terminal, since `PASSED` is already reported at the check). A keyboard check matches `KEYBOARD_SCENARIO` findings with the same component, state, and `scenarioId`; an `AXE` check matches any `AXE_RULE` finding in that state. |

Semantic rule codes for the manifest:

| Code | Rule |
| --- | --- |
| `DUPLICATE_ID` | Duplicate componentId, stateId within a component, scenarioId within a state, or selfTestId. |
| `SCENARIO_UNDECLARED_TARGET` | A keyboard scenario drives a target not in the component's `stableTargets`. |
| `SELF_TEST_UNDECLARED_STATE` | A self-test scope entry references an undeclared state. |
| `SELF_TEST_OUT_OF_SCOPE` | An expected finding or target status references a state outside the self-test's scope. |
| `SELF_TEST_UNDECLARED_TARGET` | An expected finding references an undeclared stable target or keyboard scenario. |
| `SELF_TEST_SCENARIO_TARGET_MISMATCH` | A `KEYBOARD_SCENARIO` expected finding's `stableTargetId` differs from the target its scenario drives. |
| `SELF_TEST_AXE_DISABLED` | An `AXE_RULE` expected finding references a state with `axe: false`. |

The schema enforces the rest, including: `schemaVersion` const `2.0.0`, a required `checks` array (at most 100) on every target, per-check `scenarioId` and `error` rules, `additionalProperties: false` on every object, 40-character lowercase hex SHAs, 64-character hex SHA-256 values, kebab-case IDs, `runStatus` consistency with target statuses, `error` required on non-`COMPLETED` targets and forbidden on `COMPLETED` ones, and the per-`findingType` field rules.

## Status semantics

Each manifest component state gets exactly one target record with a `status`:

| Status | Meaning | `error` | Target timestamps |
| --- | --- | --- | --- |
| `COMPLETED` | State reached and all configured checks ran | forbidden | required |
| `TARGET_MISSING` | A declared stable target was absent | required | required |
| `EXECUTION_ERROR` | Crash, timeout, or navigation failure with no diagnosis | required | required |
| `NOT_RUN` | Not attempted | required | forbidden |

- A `COMPLETED` target with zero findings means no findings were detected. That is different from a missing, failed, or not-run target. A missing target record is a validation error (`COVERAGE_MISSING_TARGET`); absence is never read as "no findings".
- Findings may only reference `COMPLETED` targets.
- `runStatus` `COMPLETE` requires every target to be `COMPLETED`. `INCOMPLETE` and `ERROR` each require at least one non-`COMPLETED` target. Which situations map to `INCOMPLETE` versus `ERROR` is not decided (open decision 10.4).
- A finding that disappears because its target is missing or failed must never be classified as Resolved by later stages. The contract makes this detectable: the target is recorded as non-`COMPLETED` instead of as `COMPLETED` with no findings. The classification itself is backend work that does not exist yet.
- A keyboard scenario that runs and diagnoses an expected-versus-observed interaction failure is a `KEYBOARD_SCENARIO` finding with required `expected` and `observed`. A crash, timeout, or navigation failure is a target `EXECUTION_ERROR`, not a finding.

## Check semantics

Each target record has a required `checks` array with one record per check the scanner ran or skipped for that state. A check has `checkType` `AXE` or `KEYBOARD_SCENARIO`; `scenarioId` is required for `KEYBOARD_SCENARIO` and forbidden for `AXE`.

| Check status | Meaning | `error` |
| --- | --- | --- |
| `PASSED` | Ran, no diagnosed failure | forbidden |
| `FAILED` | Ran and diagnosed a failure; must be backed by findings | forbidden |
| `ERROR` | Execution error without a diagnosis | required |
| `NOT_RUN` | Skipped | required |

- A `COMPLETED` target must have every required check (`AXE` when `axe: true`, one per declared keyboard scenario), each `PASSED` or `FAILED`. Combined with the `runStatus` rules, `COMPLETE` therefore implies every required check of every manifest state is `PASSED` or `FAILED`.
- A non-`COMPLETED` target may have a partial or empty `checks` array, and its checks may be `ERROR` or `NOT_RUN`. Undeclared and duplicate checks are rejected on every target. Check-versus-finding consistency (`CHECK_FINDING_MISMATCH`) is only evaluated on `COMPLETED` targets, because findings on other targets are already rejected (`FINDING_ON_NON_COMPLETED_TARGET`).
- A finding already rejected as `FINDING_AXE_DISABLED` or `FINDING_UNDECLARED_SCENARIO` is not reported again as `CHECK_FINDING_MISMATCH`.
- Zero findings on a `COMPLETED` target now carries an explicit `PASSED` record for each required check, instead of being inferred from the target status alone.
- Check records are a reporting contract. They state what the scanner claims it ran; they do not prove that a check executed or that the record is authentic. Provenance of scanner output remains open decision 10.2.

## Finding identity

- Identity is `componentId` + `stateId` + `ruleId` (for `AXE_RULE`) or `scenarioId` (for `KEYBOARD_SCENARIO`) + `stableTargetId`, plus `occurrence`. The validator's duplicate check also includes `findingType` and `targetMapping` in the key.
- `stableTargetId` is a declared `data-testid` value from the component's `stableTargets` in the manifest.
- `selector` and `message` are evidence only and never part of identity. Accessible names are not identity either; losing a name can itself be the regression.
- An axe node that cannot be mapped to a declared stable target is recorded with `targetMapping: "UNMAPPED"`, no `stableTargetId`, and a required `selector`, so it is reviewed instead of silently matched. Keyboard findings must be `DECLARED`.
- `occurrence` is a 1-based ordinal that keeps repeated occurrences of the same identity distinct.
- The scanner emits identity components only. There is no `fingerprint` field; an extra property such as `fingerprint` is rejected (`invalid-unknown-property.json`). Fingerprints are to be computed later by the backend's Finding Evaluation, which does not exist yet.

## Impact

`impact` is one of `critical`, `serious`, `moderate`, `minor`, `unknown`. An axe `null` impact must be emitted as `unknown`; `null` is rejected. The schema description says keyboard findings use `unknown`, but the validator does not enforce it.

## Provenance and pinning

Each result records:

- `scanner {name, version, revision}`: the trusted scanner source commit that produced the result.
- `manifest {manifestId, manifestVersion, sha256}`: the sha256 of the exact manifest file bytes, checked against the supplied manifest.
- `configurationHash`: sha256 of the effective scanner configuration.
- `toolchain {node, playwright, axeCore, browser {name, version}, lockfileSha256, executableOverride}`. `browser.version` is the version reported by the launched browser. `executableOverride: true` means a local browser executable override was used (the path is not recorded); such a result is not valid for a canonical comparison and is rejected unless validated with `{ canonical: false }`.
- `environment {viewport, locale}`, `runId`, `attempt`, `repository {id, fullName}`, `pullRequestNumber`, `side`, `commitSha`, `comparison {baseSelection, baseSha, headSha}`, `startedAt`, `completedAt`.

The manifest and scanner must come from a trusted pinned revision, not from the candidate revision being scanned. Nothing enforces this yet: there is no workflow, no scanner, and no backend verification of upload provenance (open decision 10.2). The validator only checks that a result matches the manifest and hash the caller supplies.

Editing `target-manifest.json` in any way, including whitespace, changes its sha256. Every example records the current hash, so after an edit the examples' `manifest.sha256` must be updated. The test "every example records the sha256 of the actual manifest bytes" fails until they are.

## Fixture self-tests versus real comparisons

`selfTests` in the manifest maps each harness fixture URL (`/?fixture=baseline`, `button-name`, `field-label`, `tooltip-keyboard`, `modal-focus`, `wrapper`, `missing-target`, `/?legacy=1`, `/?fixture=button-name&legacy=1`) to the findings and target statuses a correct scanner must produce. Fixture URLs simulate revisions so the scanner can be tested against known outcomes. The validator checks that self-test declarations are consistent with the manifest; it does not run them.

A real comparison scans the same manifest states, by their `route`, on both the base and head commits. The `legacy-debt` state's route is `/?legacy=1`, so it is scanned on both sides. As a result, a "clean" base still contains the legacy `label` finding on `legacy-input` (see `valid-clean-base.json`), which later stages are expected to classify as Existing.

## Versioning

- Scan result: the only supported `schemaVersion` is `"2.0.0"` (`$id` `urn:inclusiveci:contracts:scan-result:2.0.0`). Any other value is rejected at the schema layer on `/schemaVersion`, including `"1.0.0"` (`invalid-unsupported-schema-version.json`).
- Target manifest: `target-manifest.schema.json` and `target-manifest.json` stay at `1.0.0`, unchanged.
- Why 2.0.0: adding the required `checks` array is a breaking change. Scan result 1.0.0 was committed in `324a18f` but never consumed by a scanner or backend. It is superseded and not supported.
- The schema file name stays `scan-result.schema.json`; the version is carried by `schemaVersion` and `$id`. No multi-version negotiation is implemented: the validator accepts exactly one scan-result version.
- A future breaking change requires a new `schemaVersion` and a new `$id`.

## Open decisions

From `Source/docs/INCLUSIVECI_ENGINEERING_CONTEXT.md` section 10. None are decided.

- **10.1 Comparison base.** `comparison.baseSelection` (`TARGET_BRANCH_TIP`, `MERGE_BASE`, `ACCEPTED_BASELINE`) records the strategy used. The strategy itself is not chosen.
- **10.2 Trusted scanner provenance.** How the scanner and manifest are pinned, and how the backend verifies an upload came from the trusted scanner. Check records do not address this.
- **10.3 Fingerprint stability.** The fingerprint scheme, ambiguous-match handling, and whether a worsened impact on an Existing finding blocks.
- **10.4 Incomplete evidence.** Which situations map to `INCOMPLETE` versus `ERROR`, and to which domain outcome. Per-check `ERROR` and `NOT_RUN` records make partial evidence on non-`COMPLETED` targets visible, but do not decide this mapping.
- **10.5 GitHub Check semantics.** Mapping of results to Check conclusions.

## Known limitations

- Example SHAs, UUIDs, repository IDs, scanner revision, hashes other than `manifest.sha256`, and toolchain versions are placeholders. For example, `node` `24.11.1`, `playwright` `1.65.1`, `axeCore` `4.14.0`, and Chromium `159.0.8154.6` are illustrative values, not measurements.
- `toolchain` has no npm version field.
- Target timestamps are only checked for start-before-end order, not against the run's `startedAt`/`completedAt` window.
- Validation covers one record at a time. Cross-side checks are not implemented, such as BASE and HEAD sharing `runId`, `comparison`, and `configurationHash`.
- No scanner exists yet in `Source/scanner/`. The contract has not been exercised by real scan output.

## Verified results

Run on November 25, 2026 in `Source/contracts` with Node v26.12.1, npm 11.20.0, and TypeScript 7.0.2 on macOS:

| Command | Result |
| --- | --- |
| `npm ci` | Succeeded, 0 vulnerabilities. `package-lock.json` sha256 was identical before and after (`5f7bf426…101228f`). |
| `npm test` | 39 tests, 39 pass, 0 fail, 0 cancelled, 0 skipped. |
| `npx tsc --noEmit` | Exit 0, no diagnostics. |
| `npm run typecheck` | Exit 0, no diagnostics. |

The 39 tests are: manifest validity, example-set presence (4 valid, 11 invalid), 4 valid examples, 11 invalid examples, harness ID and fixture URL preservation, manifest sha256 in all examples, and 20 targeted rule tests (commitSha mismatch, manifest mismatch, UNMAPPED selector requirement, keyboard expected/observed, null impact, COMPLETED versus TARGET_MISSING, coverage undeclared/duplicate, manifest semantic rules, environment mismatch per field, non-canonical toolchain and `canonical: false`, self-test scenario target mismatch, self-test AXE_RULE on an axe-disabled state, AXE_RULE finding on an axe-disabled state, `CHECK_UNDECLARED` for an axe-disabled state and an undeclared scenario, `CHECK_DUPLICATE`, PASSED check with a finding, finding without a FAILED check, partial checks on a non-COMPLETED target, schema `error` rules on PASSED and ERROR checks, and rejection of a 1.0.0 record on `/schemaVersion`).

`target-manifest.json` sha256 is `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`, unchanged by the 2.0.0 change and recorded by all 15 examples.

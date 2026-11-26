# InclusiveCI scanner evidence contract

Versioned JSON contract for the evidence the trusted scanner emits for one side (`BASE` or `HEAD`) of one comparison run, the trusted target manifest it scans against, and a validator with automated tests.

This package is separate from the component harness tests in `Source/examples/component-harness/`. Those 11 Playwright tests check that the harness fixtures behave as documented. This package checks that scan-result records and the manifest conform to the contract. No scanner exists yet, so no record here was produced by a real scan.

## Files

| Path | Purpose |
| --- | --- |
| `scan-result.schema.json` | JSON Schema (draft 2020-12), `$id` `urn:inclusiveci:contracts:scan-result:1.0.0`. One scan result for one side. |
| `target-manifest.schema.json` | JSON Schema (draft 2020-12), `$id` `urn:inclusiveci:contracts:target-manifest:1.0.0`. The trusted manifest. |
| `target-manifest.json` | Manifest `component-harness` 1.0.0: environment (Chromium, 1280x800, `en-US`), readiness selector, 5 components, 7 component states, 3 keyboard scenarios, 9 fixture self-tests. |
| `examples/valid-*.json` | 4 valid scan results: clean BASE, HEAD `button-name` regression, HEAD keyboard failure, INCOMPLETE run with `TARGET_MISSING`. |
| `examples/invalid/invalid-*.json` | 8 invalid scan results, each expected to fail for one reason. |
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

validateManifest(manifest);                              // { valid, errors }
validateScanResult(result, manifest, manifestSha256);    // { valid, errors }
```

- `manifestSha256` is the caller-computed SHA-256 (lowercase hex) of the exact trusted manifest file bytes.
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

Semantic rule codes for the manifest: `DUPLICATE_ID` (componentId, stateId within a component, scenarioId within a state, selfTestId), `SCENARIO_UNDECLARED_TARGET`, `SELF_TEST_UNDECLARED_STATE`, `SELF_TEST_OUT_OF_SCOPE`, `SELF_TEST_UNDECLARED_TARGET`.

The schema enforces the rest, including: `schemaVersion` const `1.0.0`, `additionalProperties: false` on every object, 40-character lowercase hex SHAs, 64-character hex SHA-256 values, kebab-case IDs, `runStatus` consistency with target statuses, `error` required on non-`COMPLETED` targets and forbidden on `COMPLETED` ones, and the per-`findingType` field rules.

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
- `toolchain {node, playwright, axeCore, browser {name, version}, lockfileSha256, executableOverride}`. `browser.version` is the version reported by the launched browser. `executableOverride: true` means a local browser executable override was used (the path is not recorded); such a result is not valid for a canonical comparison.
- `environment {viewport, locale}`, `runId`, `attempt`, `repository {id, fullName}`, `pullRequestNumber`, `side`, `commitSha`, `comparison {baseSelection, baseSha, headSha}`, `startedAt`, `completedAt`.

The manifest and scanner must come from a trusted pinned revision, not from the candidate revision being scanned. Nothing enforces this yet: there is no workflow, no scanner, and no backend verification of upload provenance (open decision 10.2). The validator only checks that a result matches the manifest and hash the caller supplies.

Editing `target-manifest.json` in any way, including whitespace, changes its sha256. Every example records the current hash, so after an edit the examples' `manifest.sha256` must be updated. The test "every example records the sha256 of the actual manifest bytes" fails until they are.

## Fixture self-tests versus real comparisons

`selfTests` in the manifest maps each harness fixture URL (`/?fixture=baseline`, `button-name`, `field-label`, `tooltip-keyboard`, `modal-focus`, `wrapper`, `missing-target`, `/?legacy=1`, `/?fixture=button-name&legacy=1`) to the findings and target statuses a correct scanner must produce. Fixture URLs simulate revisions so the scanner can be tested against known outcomes. The validator checks that self-test declarations are consistent with the manifest; it does not run them.

A real comparison scans the same manifest states, by their `route`, on both the base and head commits. The `legacy-debt` state's route is `/?legacy=1`, so it is scanned on both sides. As a result, a "clean" base still contains the legacy `label` finding on `legacy-input` (see `valid-clean-base.json`), which later stages are expected to classify as Existing.

## Versioning

The only supported `schemaVersion` is `"1.0.0"` for both schemas; the validator rejects any other value (`invalid-unsupported-schema-version.json`). A breaking change requires a new `schemaVersion`, a new schema file, and a new `$id`. Version negotiation across multiple versions is not implemented.

## Open decisions

From `Source/docs/INCLUSIVECI_ENGINEERING_CONTEXT.md` section 10. None are decided.

- **10.1 Comparison base.** `comparison.baseSelection` (`TARGET_BRANCH_TIP`, `MERGE_BASE`, `ACCEPTED_BASELINE`) records the strategy used. The strategy itself is not chosen.
- **10.2 Trusted scanner provenance.** How the scanner and manifest are pinned, and how the backend verifies an upload came from the trusted scanner.
- **10.3 Fingerprint stability.** The fingerprint scheme, ambiguous-match handling, and whether a worsened impact on an Existing finding blocks.
- **10.4 Incomplete evidence.** Which situations map to `INCOMPLETE` versus `ERROR`, and to which domain outcome.
- **10.5 GitHub Check semantics.** Mapping of results to Check conclusions.

## Known limitations

- Example SHAs, UUIDs, repository IDs, scanner revision, hashes other than `manifest.sha256`, and toolchain versions are placeholders. For example, `node` `24.11.1`, `playwright` `1.65.1`, `axeCore` `4.14.0`, and Chromium `159.0.8154.6` are illustrative values, not measurements.
- `toolchain` has no npm version field.
- An `AXE_RULE` finding on a state with `axe: false` is not flagged. All current manifest states have `axe: true`.
- Target timestamps are only checked for start-before-end order, not against the run's `startedAt`/`completedAt` window.
- Validation covers one record at a time. Cross-side checks are not implemented, such as BASE and HEAD sharing `runId`, `comparison`, and `configurationHash`.
- No scanner exists yet in `Source/scanner/`. The contract has not been exercised by real scan output.

## Verified results

Run on November 25, 2026 in `Source/contracts` with Node v26.12.1, npm 11.20.0, and TypeScript 7.0.2 on macOS:

| Command | Result |
| --- | --- |
| `npm ci` | Succeeded, 0 vulnerabilities. `package-lock.json` sha256 was identical before and after (`5f7bf426…101228f`). |
| `npm test` | 24 tests, 24 pass, 0 fail, 0 cancelled, 0 skipped. |
| `npx tsc --noEmit` | Exit 0, no diagnostics. |
| `npm run typecheck` | Exit 0, no diagnostics. |

The 24 tests are: manifest validity, example-set presence, 4 valid examples, 8 invalid examples, harness ID and fixture URL preservation, manifest sha256 in all examples, and 8 targeted rule tests (commitSha mismatch, manifest mismatch, UNMAPPED selector requirement, keyboard expected/observed, null impact, COMPLETED versus TARGET_MISSING, coverage undeclared/duplicate, manifest semantic rules).

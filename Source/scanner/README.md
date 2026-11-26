# InclusiveCI one-revision scanner

Local-first Playwright and axe-core scanner. It builds one revision of the component harness, scans every state of the trusted target manifest in Chromium, and writes one scan result (`schemaVersion` `2.0.0`) that passes the contract validator in `Source/contracts/`.

Limits:

- A scan covers one side (`BASE` or `HEAD`) of one revision. There is no comparison, no fingerprinting, no policy, and no upload to a backend.
- A passing scan, or a scan with zero findings, is not a WCAG conformance claim. It means the configured axe rules and the three authored keyboard scenarios found nothing on the declared states, in one browser and viewport.

## Prerequisites

- Node `>=22.18.0` (`.ts` files run through Node's native type stripping, no build step). Verified only on Node 26.12.1.
- Git, and a checkout of this repository. The candidate commit must exist locally.
- Dependencies, installed from the committed lockfiles. The scanner loads the contract validator from `Source/contracts/src/validate.ts`, which resolves `ajv` from `Source/contracts/node_modules`, so both installs are required:

```sh
cd Source/contracts && npm ci
cd Source/scanner && npm ci
```

- Chromium for the pinned Playwright (1.65.1), installed with the pinned CLI. No system browser is used.

```sh
cd Source/scanner && npx playwright install chromium
```

Pinned devDependencies: `playwright` 1.65.1, `@axe-core/playwright` 4.14.0, `axe-core` 4.14.1, `typescript` 7.0.2, `@types/node` 26.6.10.

## Commands

All commands run in `Source/scanner`.

| Command | Purpose |
| --- | --- |
| `npm test` | Unit tests (no browser). |
| `npm run test:browser` | Browser tests, one file at a time (`--test-concurrency=1`). Build the harness from `HEAD`. |
| `npm run typecheck` | `tsc --noEmit`. |
| `npm run scan -- <flags>` | One scan (`node src/cli.ts scan`). |
| `npm run self-test -- <flags>` | Fixture self-test suite (`node src/self-test.ts`). |

### `scan` flags

| Flag | Meaning |
| --- | --- |
| `--context <file>` | Required. Run context JSON (below). |
| `--out <dir>` | Output directory. Default `Source/scanner/out`. Inside the repository only `Source/scanner/out/` and its subdirectories are accepted. |
| `--expect-manifest-sha256 <hex>` | Abort with exit 1 if the trusted manifest's sha256 differs. |
| `--diagnostic` | Diagnostic mode (below). |
| `--app-dist <dir>` | Diagnostic only. Serve an existing build directory containing `index.html`. |
| `--base-url <url>` | Diagnostic only. Scan an already running `http` or `https` server. Mutually exclusive with `--app-dist`. |

### `self-test` flags

| Flag | Meaning |
| --- | --- |
| `--out <dir>` | Parent output directory. Default `Source/scanner/out`. |
| `--commit <sha>` | Full 40-character commit to build. Default `HEAD`. |
| `--expect-manifest-sha256 <hex>` | As for `scan`. |
| `--diagnostic` | Diagnostic mode. |

## Run context

`--context` supplies run identity, which the scanner never fabricates. Unknown fields, a missing field, or a malformed value abort before anything is built or written (`CONTEXT_INVALID`, `CONTEXT_UNREADABLE`, `CONTEXT_UNPARSABLE`, exit 1).

```json
{
  "runId": "3f1c2a6e-8b4d-4e2f-9a1b-7c5d6e8f9a0b",
  "attempt": 1,
  "repository": { "id": 1, "fullName": "inclusiveci/inclusiveci" },
  "pullRequestNumber": 1,
  "side": "HEAD",
  "comparison": {
    "baseSelection": "MERGE_BASE",
    "baseSha": "ea6fe348cc36d41c4ce15ae36387255121fbd566",
    "headSha": "3b868819e6707386cbe3fcd1ad39375bd7379329"
  }
}
```

- `runId` is a UUID, `attempt` an integer from 1 to 100, `pullRequestNumber` and `repository.id` positive integers, `repository.fullName` `owner/name`, `side` `BASE` or `HEAD`, `baseSelection` one of `TARGET_BRANCH_TIP`, `MERGE_BASE`, `ACCEPTED_BASELINE`, and both SHAs 40-character lowercase hex.
- The scanned commit is `baseSha` for `BASE` and `headSha` for `HEAD`, so `commitSha` equals the comparison SHA by construction.
- The values in this example are placeholders except the SHAs. Keep context files outside the trusted directories: an untracked file under `Source/scanner` or `Source/contracts` makes the trusted tree dirty.

## Trusted manifest

The manifest is always `Source/contracts/target-manifest.json` in the scanner's own checkout, resolved relative to the scanner module. It is never read from the candidate revision, and there is no flag to change it. The file is read once; the same bytes are hashed, parsed, and checked with `validateManifest` before any build or browser starts. Current sha256: `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`.

Before any build, the scanner also fails closed (exit 1) unless every manifest state has a registered state preparation, every declared keyboard scenario has an implementation, and the manifest browser is `chromium`.

## Canonical and diagnostic mode

| | Canonical (default) | Diagnostic (`--diagnostic`) |
| --- | --- | --- |
| Trusted tree (`Source/scanner`, `Source/contracts`) | must be clean | may be dirty |
| `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` | must be unset | allowed, recorded as `executableOverride: true` |
| Application input | scanner build from the commit | scanner build, `--app-dist`, or `--base-url` |
| Validation | `validateScanResult(..., { canonical: true })` | `{ canonical: false }` |
| Result file | `scan-result.json` | `diagnostic-scan-result.json` |

An unmet canonical precondition gives `CANONICAL_PRECONDITION_FAILED` and exit 1, naming each problem (for example each untracked file). The scanner never writes a diagnostic result as `scan-result.json`. The contract has no mode field; the mode and every relaxed precondition are recorded in `provenance.json`.

Trusted-tree inspection does not trust Git ignore configuration. It runs Git with `GIT_*` variables removed and fsmonitor and the untracked cache disabled, and treats as dirty:

- tracked changes under the trusted directories, and in `.gitignore` or `.gitattributes` in the repository root or `Source/`;
- any untracked entry under the trusted directories, listed with all ignore rules disabled, unless it is inside the fixed allowlist `Source/scanner/{node_modules,out,test-results,playwright-report}/` or `Source/contracts/node_modules/`;
- assume-unchanged or skip-worktree flags on trusted files.

A clean tree is source identity only: `scanner.revision` (`git rev-parse HEAD`) names the scanner and contract code that ran. It is not authentication, and it does not verify `node_modules`. `provenance.json` records the lockfile sha256 with `installedTreeVerified: false`.

In canonical mode the trusted tree is inspected again after the build and scan, before publication. If it is no longer clean or `HEAD` moved, the run fails with `TRUSTED_TREE_CHANGED` (exit 1, nothing published). This detects modification of the trusted checkout during the run. It is neither sandboxing nor authentication.

## Source-to-build binding

A Git SHA alone does not identify a build. For a scanner build, the scanner:

1. checks that the commit exists locally (`git cat-file -e <sha>^{commit}`);
2. exports the manifest's `application.path` at that commit with `git archive` into a fresh temporary directory outside the checkout (`<tmp>/Source/examples/component-harness`);
3. runs `npm ci --no-audit --no-fund` and `npm run build` there, with argument arrays (no shell), timeouts, and an allowlisted environment: `PATH` (with the running Node first), `HOME`, `TMPDIR`/`TMP`/`TEMP` and npm cache and config paths inside the work directory, `LANG`, `TZ=UTC`, `CI=1`, and `npm_config_update_notifier=false`. `~/.npmrc` and other parent variables are not passed;
4. hashes `dist/` (sha256 over sorted `relative-path NUL file-sha256` lines), serves only `dist/` from `127.0.0.1` on an ephemeral port (GET and HEAD only, no traversal), and re-hashes it after the scan. A change gives `DIST_MODIFIED` (exit 1).

**The build executes candidate code on your machine** (npm lifecycle scripts and the Vite build) with your user account, file system, and network. The scrubbed environment is not a sandbox. Locally, build only reviewed, trusted commits. Isolation for untrusted pull-request code is open decision 10.2.

`--app-dist` and `--base-url` are unverified inputs: their build identity is recorded as `distTreeHash: "unverified"`. `--base-url` makes Chromium load any `http` or `https` host it is given; never pass untrusted input to it.

## Output directory and ownership

The scanner owns only these names inside `--out`: `scan-result.json`, `diagnostic-scan-result.json`, `provenance.json`, `evidence/`, and its temporary files. Nothing else is deleted, and nothing outside `--out` is touched.

- **Location.** Refused (`OUTPUT_DIR_REFUSED`): the repository root, any ancestor of it, a symbolic link, a non-directory, and any in-repository path outside `Source/scanner/out/`.
- **Ownership marker.** `.inclusiveci-output`, a regular file containing exactly `{"owner":"inclusiveci-scanner","markerVersion":1}` and a newline. A new or empty directory is marked. A non-empty directory is reused only if it holds a valid marker; otherwise the scanner refuses with `OUTPUT_DIR_NOT_OWNED` before deleting or creating anything.
- **Exclusive lock.** `.inclusiveci-lock` (pid and a random per-session token) is created exclusively after the ownership check and before any cleanup. An existing lock of any type gives `OUTPUT_DIR_LOCKED` and nothing is touched. The lock is released last, on success, error, SIGINT, and SIGTERM, and only if it still holds this session's token. Stale locks are never stolen: after a SIGKILL or crash the lock remains, and you must delete `.inclusiveci-lock` manually, only after confirming no scanner is running.
- **Order.** Arguments, the run context, the trusted manifest, and the output path are validated before any destructive step, so an invalid context leaves `--out` unchanged. Then the lock is acquired and previous owned outputs are removed, so a failed run never leaves an older result behind.
- **Publication.** The result is validated through `src/contract.ts` (no copy of contract rules in the scanner), every evidence file is re-checked against the sha256 recorded when it was written, and then `provenance.json` and the result file are written atomically (temporary file, fsync, rename).
- **Isolation.** Use one `--out` per run, attempt, and side. The scanner does not invent per-run directories; reusing a directory replaces its previous outputs.

Evidence layout:

```
<out>/evidence/<componentId>/<stateId>/axe.json                       raw axe results, every completed axe analysis
<out>/evidence/<componentId>/<stateId>/keyboard-<scenarioId>.json     FAILED or ERROR keyboard scenario
<out>/evidence/<componentId>/<stateId>/keyboard-<scenarioId>.png      screenshot, when the page was still usable
```

`evidenceRefs` in findings are these relative paths.

## provenance.json

A sidecar, not part of the contract. `provenanceVersion` is `1.1.0`.

| Field | Content and how it is measured |
| --- | --- |
| `mode`, `relaxedCanonicalPreconditions` | Execution mode and the canonical preconditions that diagnostic mode allowed (empty in canonical mode). |
| `scanner` | `name` `inclusiveci-scanner`, `version` from `package.json`, `revision` (`git rev-parse HEAD`), `trustedTreeClean`, `trustedTreeProblems`. |
| `dependencies` | `lockfileSha256` of `Source/scanner/package-lock.json`, `installedTreeVerified: false`, and the requirement `npm ci from committed lockfile in a trusted environment`. |
| `build` | Scanner build: `commitSha`, `applicationPath`, `treeId` (`git rev-parse <sha>:<path>`), `commands`, `distTreeHashBefore`, `distTreeHashAfter`. `--app-dist` or `--base-url`: `kind` and `distTreeHash: "unverified"`. |
| `npmVersion` | `npm --version` (the contract has no npm field). |
| `axeCoreVersionSource` | `testEngine` when at least one axe analysis completed, otherwise `installed-package`. |
| `configuration`, `configurationHash` | The effective configuration and its sha256 (below). |
| `withheldDiagnoses` | Diagnoses on non-`COMPLETED` targets, with their evidence paths. |
| `evidenceFiles`, `evidenceDigests` | Every evidence file this run wrote, and for each `{ path, sha256 }` of the bytes written, sorted by path. Publication fails with `EVIDENCE_REF_INVALID` if they differ from the writer's records. |

Contract `toolchain` values are measured: `node` from `process.versions.node`, `playwright` from the installed package, `browser.version` from the launched browser, `axeCore` from axe `testEngine.version` (every analysis must report the installed `axe-core` version, otherwise `AXE_VERSION_MISMATCH`, exit 1), `executableOverride` from the environment (the path is not recorded).

`configurationHash` is the sha256 of sorted-key JSON of: scanner name and version, manifest sha256, browser, viewport, locale, axe options (violations only, scoped to the component root), timeouts (navigation 30 s, readiness 10 s, observe 2 s, check 60 s), the Tab bound (focusable elements + 2, capped at 100), and the registered preparations and scenarios. Run identity, revisions, mode, and timestamps are excluded, so BASE and HEAD scans by the same scanner share the hash.

## How a state is scanned

States run sequentially in one Chromium (viewport and locale from the manifest). Every check runs in its own fresh browser context and page.

1. **Page preparation.** Navigate to the state route, wait (bounded) for the manifest `readinessSelector`, then check once that the component root and every declared stable target are present. Failures: `NAVIGATION_FAILED`, `READINESS_TIMEOUT`, `TARGET_MISSING`.
2. **Axe state preparation** (not a diagnosis). `default`: no action. `help-tooltip/tooltip-open`: hover `tooltip-trigger`, then require a visible `role=tooltip` inside the component. `confirmation-modal/modal-open`: click `modal-trigger`, then require the dialog's `open` attribute. An unmet postcondition is `STATE_NOT_REACHED` (check `ERROR`), never a pass. Axe then runs scoped to `[data-component-id="<componentId>"]`.
3. **Keyboard scenarios** (diagnosis). Keyboard input only, bounded loops and waits: `payment-button-keyboard-activation` (Tab to the button; Enter and Space each add 1 to the count), `tooltip-keyboard-open` (Tab to the trigger; tooltip visible; Escape hides it), `modal-focus-contained` (Tab to the trigger and Enter; Tab and Shift+Tab stay inside the dialog and never reach `outside-dialog`; Escape closes and focus returns to the trigger).

An expectation that is not met within its bounded wait is a `FAILED` check plus a `KEYBOARD_SCENARIO` finding with `expected` and `observed`. Anything else (navigation failure, timeout outside the expectation helper, crash, closed page, axe exception, browser disconnect) is a check `ERROR` with an error code and no finding.

## Status semantics

| Level | Values |
| --- | --- |
| Check | `PASSED`, `FAILED` (backed by findings), `ERROR` (execution error, `error` required), `NOT_RUN` (skipped, for example `SKIPPED_AFTER_FAILURE` or `NOT_IN_SELF_TEST_SCOPE`). After a preparation failure or an `ERROR` check, the remaining checks of the state are `NOT_RUN`. |
| Target | `COMPLETED` only when every required check is `PASSED` or `FAILED`; `TARGET_MISSING` when a declared target is absent; `EXECUTION_ERROR` when any check is `ERROR`; `NOT_RUN` when not attempted. |
| Run (provisional, open decision 10.4) | `COMPLETE` when every target is `COMPLETED`; otherwise `ERROR` if any target is `EXECUTION_ERROR`, else `INCOMPLETE`. |

A `COMPLETED` target with zero findings means nothing was detected. A missing or failed target is never reported as `COMPLETED` with zero findings.

**Withheld findings.** The contract forbids findings on non-`COMPLETED` targets. Diagnoses made on such targets are left out of `findings`, kept as evidence files, and listed in `provenance.json` `withheldDiagnoses`.

**Finding identity.** One axe finding per violation node. Its `stableTargetId` is the nearest self-or-ancestor `data-testid` declared for the component (`DECLARED`); otherwise `UNMAPPED` with a `selector`. Null axe impact becomes `unknown`; keyboard findings use `unknown`. `occurrence` is a 1-based ordinal per identity in DOM order.

## Exit codes

Every nonzero exit is unsuccessful.

| Command | 0 | 1 | 2 | 3 |
| --- | --- | --- | --- | --- |
| `scan` | Valid result, `runStatus` `COMPLETE` (findings do not change the exit code) | Configuration, provenance, build, launch, output, or validation failure; no result written | Valid result, `runStatus` `INCOMPLETE` or `ERROR` | not used |
| `self-test` | Every self-test `PASSED` | Fatal scanner or infrastructure error; no report | Report written; every non-passing self-test is `EXPECTATION_FAILED` | Report written; at least one `SCANNER_ERROR` |

## Self-tests

`self-test` builds the harness once at `--commit` (default `HEAD`) through the scanner build path, then runs every manifest `selfTests` entry against that build, in one browser. Its run context is `test/fixtures/self-test-context.json`: `runId`, `repository`, and `pullRequestNumber` are placeholders, and both SHAs are set at runtime to the built commit.

- States in a self-test's `scope` load the self-test `url` instead of their route. Other states are `NOT_RUN` with `NOT_IN_SELF_TEST_SCOPE`, so a self-test result is normally `INCOMPLETE`.
- Expectations come from the manifest only. A self-test passes when every `expectedFindings` entry is present (matching `findingType`, `componentId`, `stateId`, `ruleId` or `scenarioId`, `stableTargetId`), scoped states listed in `expectedTargetStatuses` have that status, other scoped states are `COMPLETED`, out-of-scope states are `NOT_RUN` with `NOT_IN_SELF_TEST_SCOPE`, and the run is not `ERROR`.
- `expectNoOtherFindings: true`: any other finding fails the self-test. `false`: other findings are allowed and listed in the report as `additionalFindings`.
- Each child result is read back and verified: contract validation in the run's mode, every evidence reference listed in `evidenceFiles`, and every evidence file a regular file inside the child directory whose bytes match the persisted `evidenceDigests`. A verification failure is fatal.

Outcomes per self-test: `PASSED`; `EXPECTATION_FAILED` (verified result, a manifest expectation not met); `SCANNER_ERROR` (no result for that child). Classification fails closed. The only recoverable child error is `RESULT_INVALID` (the contract validator rejected the assembled record before anything was written), and only if the child's cleanup succeeded, the child directory then holds only the ownership marker, and the shared browser is connected and the shared server serves `index.html`. Every other error, including any unexpected exception (`CHILD_UNEXPECTED_ERROR`), is fatal: exit 1, no report. Scanner errors are never turned into findings or expectation failures.

Layout:

```
<out>/self-tests/<suiteId>/                 suiteId = UTC timestamp + random hex, e.g. 20261126-085549-405-4c7c6ad9
<out>/self-tests/<suiteId>/report.json      written atomically after every self-test was evaluated
<out>/self-tests/<suiteId>/<selfTestId>/    one owned, locked output session per self-test (result, provenance, evidence)
```

Each invocation creates a new suite directory exclusively. The suite and each child get the ownership marker and lock (suite first, then child; children are released before the suite). Previous suites are never reused or deleted automatically; remove old suites yourself when they are no longer needed.

`report.json` (`reportVersion` `1.0.0`) records per self-test the id, url, outcome, reasons, `runStatus`, target and check statuses, findings, `additionalFindings`, and evidence verification, plus suite totals (`selfTests`, `passed`, `failed`, `expectationFailed`, `scannerErrors`), mode, scanner revision, candidate commit, tree ID, dist tree hash, and measured versions.

## Repeatability projection

Repeated scans are compared on a normalized projection (`src/projection.ts`), never on raw files: `configurationHash`, `manifest`, `toolchain`, `environment`, `commitSha`, `runStatus`; per target `componentId`, `stateId`, `status`, error code; per check `checkType`, `scenarioId`, `status`, error code; per finding `findingType`, `componentId`, `stateId`, `ruleId`, `scenarioId`, `targetMapping`, `stableTargetId`, `occurrence`, `impact`. Timestamps, messages, selectors, and `evidenceRefs` are excluded. The browser test suite checks that two route scans of the same build have identical projections.

## Trust boundaries and known limitations

- No upload, no backend, no GitHub or Actions integration, no BASE/HEAD comparison, no fingerprints, and no policy.
- No CI isolation. Candidate builds run locally with your account (see [Source-to-build binding](#source-to-build-binding)).
- Provenance is not authenticated. A clean trusted tree and `provenance.json` describe what ran; they do not prove it to a third party, and installed dependencies are not verified. How the backend verifies scanner provenance is open decision 10.2.
- The contract has no field for mode, build identity, or npm version. These are only in `provenance.json`.
- Diagnostic `--base-url` can reach any `http` or `https` host. Never expose it to untrusted input.
- Axe `incomplete` (needs review) results are not reported; only violations are.
- Only three authored keyboard scenarios run. Accessibility issues outside the axe rules and those scenarios are not detected.
- The mapping of incomplete evidence to `INCOMPLETE` versus `ERROR` is provisional (open decision 10.4).
- A passing scan is not WCAG conformance.
- Unresolved test issue: `test/server.test.ts` "close() is idempotent…" failed once with `ECONNRESET` and has not been reproduced or fixed (see [Verified results](#verified-results)).

## Verified results

Run on 2026-11-26 (UTC) on macOS with Node v26.12.1, npm 11.20.0, Playwright 1.65.1, Chromium 159.0.8154.6 (Playwright `chromium-1255`), and axe-core 4.14.1 (`testEngine.version`). The run context was the example above, saved as `/tmp/inclusiveci-readme/head-context.json`. Its repository id, full name, run id, and pull request number are placeholders, and `baseSha` (`origin/main`, `ea6fe348…`) is for illustration only: these are one-revision `HEAD` scans, not comparisons.

### Canonical, at commit `3b868819e6707386cbe3fcd1ad39375bd7379329`

Run before this README existed, while `git status` showed changes only to `.kiro/specs/one-revision-scanner/tasks.md` and `tasks.meta.json` (outside the trusted tree), so the trusted tree was clean.

```sh
npm run scan -- --context /tmp/inclusiveci-readme/head-context.json --out out/readme-canonical-scan --expect-manifest-sha256 80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac
```

- Exit 0. `scan-result.json`, `runStatus` `COMPLETE`, 7 of 7 targets `COMPLETED`, all 3 keyboard checks `PASSED`, 6 `AXE` checks `PASSED` and 1 `FAILED`.
- Exactly one finding: `AXE_RULE` `label` on `legacy-debt/default`, `DECLARED` `legacy-input`, occurrence 1, impact `critical`.
- `validateScanResult(..., { canonical: true })`: valid, 0 errors. `toolchain.executableOverride` `false`.
- `configurationHash` `a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd`; `lockfileSha256` `d2f3e92d58502da880a818dd5c13dd821fb4665c2eeaa48ce5d94c0089b61914`.
- `provenance.json`: `provenanceVersion` `1.1.0`, `mode` `canonical`, `relaxedCanonicalPreconditions` `[]`, `trustedTreeClean` `true`, `axeCoreVersionSource` `testEngine`, 0 withheld diagnoses, 7 evidence files, 7 digests, 0 digest mismatches on re-hash.
- Build: `treeId` `f2332c933681ea38cb1a7a0e8a7bc96a6979fc25`, commands `(cd Source/examples/component-harness && npm ci --no-audit --no-fund)` and `(cd Source/examples/component-harness && npm run build)`, `distTreeHash` `8850857849ae16c2e87c040fd30116200db24ccc289bd1282365a1e4039eabe0` before and after.

```sh
npm run self-test -- --expect-manifest-sha256 80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac
```

- Exit 0. Suite `out/self-tests/20261126-085549-405-4c7c6ad9`, `mode` `canonical`, `trustedTreeClean` `true`, totals 9 self-tests, 9 passed, 0 `EXPECTATION_FAILED`, 0 `SCANNER_ERROR`. Same commit, tree ID, dist tree hash, and versions as the scan.
- Every child result `INCOMPLETE` (out-of-scope states), contract-valid in canonical mode, every out-of-scope target `NOT_RUN` with `NOT_IN_SELF_TEST_SCOPE`, every evidence file matching its persisted digest, every child marker valid, no lock left.

| Self-test | In-scope targets | Findings |
| --- | --- | --- |
| `baseline` | 6 `COMPLETED`, all checks `PASSED` | none |
| `button-name` | `payment-button/default` `COMPLETED` | `button-name` on `payment-button` |
| `field-label` | `email-field/default` `COMPLETED` | `label` on `email-input`; additional `label-title-only` on `email-input` (allowed, `expectNoOtherFindings` `false`) |
| `tooltip-keyboard` | `help-tooltip/tooltip-open` `COMPLETED` (`AXE` `PASSED`, keyboard `FAILED`) | `tooltip-keyboard-open` on `tooltip-trigger` |
| `modal-focus` | `confirmation-modal/modal-open` `COMPLETED` (`AXE` `PASSED`, keyboard `FAILED`) | `modal-focus-contained` on `modal-trigger` |
| `wrapper` | `payment-button/default` `COMPLETED`, all checks `PASSED` | none |
| `missing-target` | `payment-button/default` `TARGET_MISSING`, checks `NOT_RUN` | none |
| `legacy` | `legacy-debt/default` `COMPLETED` | `label` on `legacy-input` |
| `button-name-and-legacy` | both `COMPLETED` | `button-name` on `payment-button`, `label` on `legacy-input` |

The 8 earlier suites and the earlier scan under `out/` (387 files) were byte-identical before and after all runs in this section and the next.

### After this README was added (trusted tree dirty)

`Source/scanner/README.md` is untracked until committed, so the trusted tree was dirty for these runs.

| Command | Result |
| --- | --- |
| `npm ci` in `Source/contracts` | Exit 0, 10 packages added, 0 vulnerabilities. Lockfile sha256 `5f7bf426…d101228f` unchanged. |
| `npm ci` in `Source/scanner` | Exit 0, 8 packages added, 0 vulnerabilities. Lockfile sha256 `d2f3e92d…c0089b61914` unchanged. `npm ls` shows `playwright` 1.65.1, `@axe-core/playwright` 4.14.0, a single `axe-core` 4.14.1. |
| `npx playwright install chromium` | Exit 0, nothing downloaded (`chromium-1255` and `chromium_headless_shell-1255` already cached). |
| `npm test` | First run: exit 1; one test, `test/server.test.ts` "close() is idempotent…", failed with `ECONNRESET` (totals for that run were not captured). Rerun: 162 tests, 162 pass, 0 fail (37 suites). `node --test test/server.test.ts` then passed 20 of 20 times. The failure was not reproduced and its cause is not identified: this is an unresolved intermittent test issue. |
| `npm run test:browser` | Exit 0. 45 tests, 45 pass, 0 fail (10 suites), about 120 s. |
| `npm run typecheck` | Exit 0, no diagnostics. |
| `npm run scan -- --diagnostic --context /tmp/inclusiveci-readme/head-context.json --out out/readme-diagnostic-scan --expect-manifest-sha256 80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac` | Exit 0. `diagnostic-scan-result.json` (no `scan-result.json`), `COMPLETE`, 7 `COMPLETED`, the same single `label` finding, valid with `{ canonical: false }`. Same `configurationHash` and dist tree hash as the canonical scan. `provenance.json` `mode` `diagnostic`, `trustedTreeClean` `false`, one relaxed precondition naming `Source/scanner/README.md`. |
| `npm run self-test -- --diagnostic` | Exit 0. Suite `out/self-tests/20261126-090612-949-a2043edd`, 9 of 9 `PASSED`. |
| `npm run scan -- --context /tmp/inclusiveci-readme/head-context.json --out out/readme-canonical-refused --expect-manifest-sha256 80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac` | Exit 1, `CANONICAL_PRECONDITION_FAILED` naming `Source/scanner/README.md`, "No result was written." The directory holds only the ownership marker. |
| `npm run self-test -- --expect-manifest-sha256 80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac` | Exit 1, `CANONICAL_PRECONDITION_FAILED` naming `Source/scanner/README.md`, "No self-test report was written." No suite directory was created. |

`Source/contracts/target-manifest.json` sha256 was `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac` throughout.

# Implementation Plan

- [ ] 1. Write bug condition exploration test
  - **Property 1: Bug Condition** - Modal Focus Wrap and Project File Accuracy
  - **CRITICAL**: This test MUST FAIL on unfixed code - failure confirms the bug exists
  - **DO NOT attempt to fix the test or the code when it fails**
  - **NOTE**: This test encodes the expected behavior - it will validate the fix when it passes after implementation
  - **GOAL**: Surface counterexamples that demonstrate the bug exists
  - **Scoped PBT Approach**: The bug is deterministic, so scope the property to the concrete failing cases: baseline modal with Cancel focused and Shift+Tab, and Confirm focused and Tab
  - Bug Condition (isBugCondition): keypress with fixture != "modal-focus", dialog open, (Shift+Tab on first focusable OR Tab on last focusable), and focus not wrapped
  - Expected behavior: Shift+Tab from Cancel focuses Confirm, Tab from Confirm focuses Cancel, and `document.activeElement` stays inside the dialog
  - Run the existing test "modal contains keyboard focus and restores it after Escape" (`tests/harness.spec.ts`, line 57) with `npm test` in `Source/examples/component-harness`, plus a temporary trace of `document.activeElement` after each edge key press
  - Also confirm the file-level conditions on unfixed code: `npm ci` fails with no `package-lock.json`, README contains `cd examples/component-harness` and "Node.js 24 LTS", and the README status says tests were not run
  - **EXPECTED OUTCOME**: Test FAILS (this is correct - it proves the bug exists)
  - Document counterexamples (e.g., "after Shift+Tab from Cancel, activeElement is body or outside the dialog, Confirm stays inactive")
  - Mark task complete when the test is run and the failure is documented
  - _Requirements: 1.1, 1.2, 1.3, 1.4, 1.5_

- [ ] 2. Write preservation property tests (BEFORE implementing fix)
  - **Property 2: Preservation** - Unaffected Harness Behavior
  - **IMPORTANT**: Follow observation-first methodology
  - Observe on UNFIXED code: the 10 passing Playwright tests pass; `?fixture=modal-focus` with two Tabs reaches `outside-dialog`; Escape closes the baseline dialog and focuses `modal-trigger`; Tab from Cancel to Confirm works; `npx tsc --noEmit` and `npm run build` succeed
  - Write property-based tests (looped randomized Playwright test with a fixed seed, or `fast-check` only if added as a dev dependency) for non-bug-condition inputs:
    - For random sequences of interior Tab/Shift+Tab/Escape that do not press an edge key on the baseline dialog, behavior matches the observed baseline
    - For random fixture and `legacy` combinations, `html[data-harness-ready="true"]` and the stable `data-component-id` and `data-testid` values are present
    - `modal-focus` fixture still lets focus escape the dialog
  - Check that `playwright.config.ts` still uses port 4173 with `--strictPort` and no server reuse
  - Run tests on UNFIXED code
  - **EXPECTED OUTCOME**: Tests PASS (this confirms baseline behavior to preserve)
  - Mark task complete when tests are written, run, and passing on unfixed code
  - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5, 3.6_

- [ ] 3. Fix for modal focus wrap, missing lockfile, and README inaccuracies

  - [ ] 3.1 Add focus wrap handler to `ConfirmationModal` in `src/main.tsx`
    - Add an `onKeyDown` on the `<dialog>` that handles `Tab` only
    - Query focusable elements in the dialog (`button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])`, excluding disabled)
    - Shift+Tab on the first element: `preventDefault()` and focus the last; Tab on the last element: `preventDefault()` and focus the first
    - Attach the handler only when `fixture !== 'modal-focus'`
    - Leave `showModal()`, `autoFocus` on Cancel, `onClose` focus restoration, and all IDs untouched
    - _Bug_Condition: isBugCondition(X) where X.kind = "keypress", X.fixture != "modal-focus", X.dialogOpen, and (Shift+Tab on first focusable or Tab on last focusable) and NOT focusWrapped(X)_
    - _Expected_Behavior: focus wraps to the other end of the dialog and stays inside it_
    - _Preservation: modal-focus fixture stays broken, native dialog behavior, Escape restoration, stable IDs_
    - _Requirements: 1.1, 2.1, 3.2, 3.4, 3.5_

  - [ ] 3.2 Generate and track `package-lock.json`
    - Run `npm install --package-lock-only` in `Source/examples/component-harness`
    - Check `.gitignore` in the harness folder and the repository root for rules that exclude the lockfile, and remove any such rule
    - Confirm `npm ci` succeeds, then stage the file with `git add`; do NOT commit without the user's go-ahead
    - _Bug_Condition: isBugCondition(X) where X.kind = "npm-ci" and NOT exists("package-lock.json")_
    - _Expected_Behavior: npm ci installs from a committed lockfile matching package.json_
    - _Preservation: package.json dependencies and scripts unchanged_
    - _Requirements: 1.2, 2.2, 3.3_

  - [ ] 3.3 Fix README path and Node version
    - Change `cd examples/component-harness` to `cd Source/examples/component-harness`
    - Reword "Place this entire folder at `examples/component-harness`" to the real location
    - Change the Node requirement to "Node.js 22.12 or newer (Node 24 LTS recommended)" so it matches `package.json` `engines` (`>=22.12.0`); do not change `engines`
    - _Bug_Condition: isBugCondition(X) where X.kind = "readme-startup-cd" or "node-version-read" with readmeNodeVersion != packageEnginesNode_
    - _Expected_Behavior: correct path and one consistent Node version_
    - _Preservation: other README content and install constraints unchanged_
    - _Requirements: 1.3, 1.4, 2.3, 2.4_

  - [ ] 3.4 Update README verification status (only after the full suite passes)
    - Replace the "blocked" paragraph with the verified state: type check, build, and 11 Playwright tests pass in Chromium
    - Keep the `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` note
    - _Bug_Condition: isBugCondition(X) where X.kind = "readme-status-read" and readmeStatusClaimsNotVerified_
    - _Expected_Behavior: README status describes the real verified state_
    - _Requirements: 1.5, 2.5_

  - [ ] 3.5 Verify bug condition exploration test now passes
    - **Property 1: Expected Behavior** - Modal Focus Wrap and Project File Accuracy
    - **IMPORTANT**: Re-run the SAME test from task 1 - do NOT write a new test
    - The test from task 1 encodes the expected behavior
    - Run `npm test`, `npm ci`, and the README greps from task 1
    - **EXPECTED OUTCOME**: Test PASSES, 11 of 11 tests pass, `npm ci` succeeds, README path and Node version are correct (confirms bug is fixed)
    - _Requirements: 2.1, 2.2, 2.3, 2.4, 2.5_

  - [ ] 3.6 Verify preservation tests still pass
    - **Property 2: Preservation** - Unaffected Harness Behavior
    - **IMPORTANT**: Re-run the SAME tests from task 2 - do NOT write new tests
    - Run preservation property tests from task 2, `npx tsc --noEmit`, and `npm run build`
    - **EXPECTED OUTCOME**: Tests PASS (confirms no regressions)
    - Confirm all tests still pass after the fix

- [ ] 4. Checkpoint - Ensure all tests pass
  - Ensure all tests pass, ask the user if questions arise.

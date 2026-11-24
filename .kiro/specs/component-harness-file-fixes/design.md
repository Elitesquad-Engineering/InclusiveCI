# Component Harness File Fixes Bugfix Design

## Overview

The component harness at `Source/examples/component-harness` has five defects: one failing Playwright test (modal focus containment), a missing `package-lock.json`, a wrong README path, a Node version mismatch between README and `package.json`, and a stale README verification status.

Decision on the failing test: **fix the component, not the test.** The README, the manual keyboard check, and the test all state that Tab and Shift+Tab stay inside the baseline dialog. The native `showModal()` makes the rest of the page inert, but Chromium lets Tab and Shift+Tab leave the dialog's first and last focusable elements for browser UI, so focus does not wrap. The test expresses the documented contract, and the `modal-focus` fixture is defined as the broken version of that contract. Weakening the test would remove the contrast between the baseline and the broken fixture. The fix adds a small keydown handler that wraps focus at the dialog edges, applied only when the fixture is not `modal-focus`.

The other four defects are file and documentation fixes: generate and commit `package-lock.json`, correct the path, align the Node version, and rewrite the verification status.

## Glossary

- **Bug_Condition (C)**: An input or reader action that hits one of the five defects (see Bug Details).
- **Property (P)**: The desired result for those inputs: the modal test passes, `npm ci` succeeds, and the README is accurate and consistent with `package.json`.
- **Preservation**: Behavior that must not change: the 10 passing tests, the deliberate defects in broken fixtures, native `<dialog>` use, stable IDs, and the port 4173 test server.
- **ConfirmationModal**: Component in `src/main.tsx` that renders the native `<dialog>` with Cancel and Confirm buttons.
- **fixture**: The module constant in `src/main.tsx` derived from the `?fixture=` query parameter. `modal-focus` selects the intentionally broken non-modal dialog.
- **focus wrap**: Moving focus from the last focusable element to the first on Tab, and from the first to the last on Shift+Tab.

## Bug Details

### Bug Condition

The defects occur in five situations: (a) Shift+Tab or Tab is pressed on the first or last control of the open baseline dialog; (b) `npm ci` runs in the harness folder; (c) the README `cd` command is followed from the repository root; (d) the Node version is read from the README and `package.json`; (e) the README verification status is read.

**Formal Specification:**
```
FUNCTION isBugCondition(X)
  INPUT: X of type HarnessInteraction
  OUTPUT: boolean

  RETURN (X.kind = "keypress"
            AND X.fixture != "modal-focus"
            AND X.dialogOpen
            AND ((X.key = "Shift+Tab" AND X.focused = firstFocusable(dialog))
                 OR (X.key = "Tab" AND X.focused = lastFocusable(dialog)))
            AND NOT focusWrapped(X))
      OR (X.kind = "npm-ci" AND NOT exists("package-lock.json"))
      OR (X.kind = "readme-startup-cd" AND X.path = "examples/component-harness")
      OR (X.kind = "node-version-read" AND readmeNodeVersion != packageEnginesNode)
      OR (X.kind = "readme-status-read" AND readmeStatusClaimsNotVerified)
END FUNCTION
```

### Examples

- Open the baseline modal, Cancel is focused, press Shift+Tab. Expected: Confirm focused. Actual: focus leaves the dialog and Confirm stays inactive (test fails at `tests/harness.spec.ts:57`).
- With Confirm focused, press Tab. Expected: Cancel focused. Actual: focus leaves the dialog.
- Run `npm ci` in `Source/examples/component-harness`. Expected: install succeeds. Actual: fails, no lockfile.
- Run `cd examples/component-harness` from the repo root. Expected: enters the folder. Actual: "no such file or directory".
- README says Node.js 24 LTS; `package.json` engines says `>=22.12.0`. Expected: one version.
- README says tests could not be run. Actual: tests run in Chromium. Expected: an accurate status.
- Edge case: `?fixture=modal-focus` Tab twice still reaches `outside-dialog`. Expected: unchanged.

## Expected Behavior

### Preservation Requirements

**Unchanged Behaviors:**
- The 10 currently passing Playwright tests keep passing.
- Broken fixtures `button-name`, `field-label`, `tooltip-keyboard`, and `modal-focus` keep their deliberate defects.
- The baseline modal remains a native `<dialog>` opened with `showModal()`, Cancel focused first, Escape closes it, and focus returns to the "Review payment" trigger.
- `data-component-id`, `data-testid`, and `html[data-harness-ready="true"]` stay unchanged.
- `tsc --noEmit` and `npm run build` keep succeeding.
- The test server keeps port 4173 with `--strictPort` and no server reuse.

**Scope:**
All inputs that do NOT involve Tab or Shift+Tab at the dialog edges of the baseline modal are unaffected. This includes:
- Tab and Shift+Tab between Cancel and Confirm (interior movement)
- Escape, Enter, and Space inside the dialog
- Every interaction on the non-modal fixtures and all other components
- Mouse clicks

## Hypothesized Root Cause

1. **Native modal dialogs do not wrap focus (modal test failure)**: `showModal()` makes the background inert, but in Chromium Tab past the last element or Shift+Tab before the first moves focus to browser UI (or leaves nothing focused in headless). The component relies on behavior the platform does not guarantee, and the test asserts wrapping.
   - Test fails at Shift+Tab from Cancel, the first focusable element.
   - The following `Tab` from Confirm to Cancel would fail for the same reason.
2. **Lockfile never committed**: `package-lock.json` is absent from the workspace although the README says to commit it. Check `.gitignore` in the harness folder and repo root for an ignore rule.
3. **README written for a different layout**: it assumed the folder is placed at `examples/component-harness` in the repository root, but the repo uses `Source/examples/component-harness`.
4. **README and `package.json` edited independently**: the README says Node 24 LTS, `engines` says `>=22.12.0`.
5. **Verification status not updated after the first real run**: the README still describes the preparation environment.

## Correctness Properties

Property 1: Bug Condition - Modal focus wraps and project files are accurate

_For any_ input where the bug condition holds (isBugCondition returns true), the fixed harness SHALL behave correctly: Shift+Tab on the first and Tab on the last control of the open baseline dialog wrap focus to the other end and keep it inside the dialog; `npm ci` installs from a committed `package-lock.json` that matches `package.json`; the README startup path is `Source/examples/component-harness`; the README and `package.json` state the same Node version; and the README verification status describes the real state of type check, build, and the 11 Playwright tests.

**Validates: Requirements 2.1, 2.2, 2.3, 2.4, 2.5**

Property 2: Preservation - Unaffected behavior is unchanged

_For any_ input where the bug condition does NOT hold (isBugCondition returns false), the fixed harness SHALL produce the same result as the original, preserving the 10 passing tests, the defects in broken fixtures (including that `modal-focus` still lets focus escape), native modal dialog behavior, stable identifiers, build and type-check success, and the port 4173 test server configuration.

**Validates: Requirements 3.1, 3.2, 3.3, 3.4, 3.5, 3.6**

## Fix Implementation

### Changes Required

Assuming our root cause analysis is correct:

**File**: `Source/examples/component-harness/src/main.tsx`

**Function**: `ConfirmationModal`

**Specific Changes**:
1. **Add focus wrap handler**: add an `onKeyDown` on the `<dialog>` that handles `Tab` only.
   - Query focusable elements inside the dialog (`button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])`, excluding disabled).
   - If Shift+Tab and `document.activeElement` is the first element, `preventDefault()` and focus the last.
   - If Tab (no Shift) and the active element is the last, `preventDefault()` and focus the first.
2. **Keep the broken fixture broken**: attach the handler only when `fixture !== 'modal-focus'`.
3. **Leave the rest untouched**: `showModal()`, `autoFocus` on Cancel, `onClose` focus restoration, and all IDs.

**File**: `Source/examples/component-harness/package-lock.json`

4. **Generate and track the lockfile**: run `npm install --package-lock-only` in the harness folder, confirm `npm ci` succeeds, and make sure no `.gitignore` rule excludes it. Stage it for commit (do not commit without the user's go-ahead).

**File**: `Source/examples/component-harness/README.md`

5. **Path**: change `cd examples/component-harness` to `cd Source/examples/component-harness`, and reword "Place this entire folder at `examples/component-harness`" to the real location.
6. **Node version**: make README match `package.json` `engines` (state "Node.js 22.12 or newer (Node 24 LTS recommended)" or change `engines`; choose the README wording to avoid altering install constraints).
7. **Verification status**: replace the "blocked" paragraph with the verified state (type check, build, and 11 Playwright tests pass in Chromium), and keep the `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` note. Update this only after the full suite actually passes.

## Testing Strategy

### Validation Approach

First surface the failure on unfixed code, then verify the fix and preservation.

### Exploratory Bug Condition Checking

**Goal**: Confirm the root cause (native dialog does not wrap focus) before changing the component.

**Test Plan**: Run `npm test` on unfixed code and add temporary assertions or a trace to record `document.activeElement` after Shift+Tab and Tab at the dialog edges.

**Test Cases**:
1. **Shift+Tab from first control**: Cancel focused, press Shift+Tab, expect Confirm (fails on unfixed code).
2. **Tab from last control**: Confirm focused, press Tab, expect Cancel (fails on unfixed code).
3. **Lockfile check**: `npm ci` in a clean copy (fails on unfixed code).
4. **README check**: grep for `cd examples/component-harness` and Node 24 (matches on unfixed code).

**Expected Counterexamples**:
- `document.activeElement` is `body` or outside the dialog after the edge key press.
- Possible causes: platform focus handoff to browser UI, or the dialog not being modal. The second is ruled out because `showModal()` is used.

### Fix Checking

**Goal**: Verify that for all inputs where the bug condition holds, the fixed harness behaves correctly.

**Pseudocode:**
```
FOR ALL X WHERE isBugCondition(X) DO
  result := fixedHarness(X)
  ASSERT expectedBehavior(result)
END FOR
```

### Preservation Checking

**Goal**: Verify that for all inputs where the bug condition does NOT hold, the fixed harness matches the original.

**Pseudocode:**
```
FOR ALL X WHERE NOT isBugCondition(X) DO
  ASSERT originalHarness(X) = fixedHarness(X)
END FOR
```

**Testing Approach**: Property-based testing suits the dialog keyboard behavior because the key sequence space (Tab, Shift+Tab, Escape) is easy to generate and compare.

**Test Plan**: Observe on unfixed code that the 10 passing tests, the `modal-focus` escape behavior, and Escape focus restoration work, then confirm they hold after the fix.

**Test Cases**:
1. **Broken modal preserved**: `?fixture=modal-focus`, two Tabs still reach `outside-dialog`.
2. **Escape restoration**: Escape closes the baseline dialog and focuses `modal-trigger`.
3. **Other fixtures**: all remaining Playwright tests pass unchanged.
4. **Build and types**: `npx tsc --noEmit` and `npm run build` succeed.

### Unit Tests

- Tab and Shift+Tab wrapping at both dialog edges (the existing modal test covers this)
- Interior movement (Cancel to Confirm via Tab) still works
- Handler is not attached for `modal-focus`

### Property-Based Tests

- Generate random sequences of Tab, Shift+Tab in the open baseline dialog and assert the active element is always inside the dialog (use `fast-check` only if added as a dev dependency; otherwise a looped randomized Playwright test with a fixed seed)
- Generate random fixture and `legacy` combinations and assert the ready attribute and stable test IDs remain

### Integration Tests

- Full `npm test` run: 11 of 11 pass
- `npm ci` then `npm run build` in a clean checkout of the folder
- Manual keyboard check from the README against the baseline and `modal-focus` fixtures

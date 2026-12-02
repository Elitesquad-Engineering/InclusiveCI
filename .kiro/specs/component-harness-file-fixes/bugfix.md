# Bugfix Requirements Document

## Introduction

The component harness at `Source/examples/component-harness` is meant to be a standalone React + TypeScript app whose documentation and Playwright suite all pass. Investigation (`npm install`, `tsc --noEmit`, `npm run build`, `npm test`) found that type checking and the production build succeed, and that the copies in `~/Downloads/component-harness` are byte-identical to the workspace files, so they are not a newer reference. The concrete problems are one failing Playwright test, a missing `package-lock.json` that the README tells users to commit and use with `npm ci`, and README statements that do not match the repository layout or the project's actual state.

## Bug Analysis

### Current Behavior (Defect)

1.1 WHEN `npm test` runs the test "modal contains keyboard focus and restores it after Escape" (`tests/harness.spec.ts`, line 57) THEN the system fails: after Shift+Tab from the Cancel button, the Confirm button is never focused (it stays "inactive"), so 10 of 11 tests pass and 1 fails, contradicting the README claim "All tests are expected to pass".

1.2 WHEN a user follows the README startup steps and runs `npm ci` THEN the system fails because `package-lock.json` is absent from the workspace folder, even though the README lists it as a committed file ("exact resolved dependency graph; commit it").

1.3 WHEN a user follows the README instruction `cd examples/component-harness` from the repository root THEN the system fails because the folder is located at `Source/examples/component-harness`.

1.4 WHEN a user reads the README requirements THEN the system states "Node.js 24 LTS" while `package.json` `engines` allows `>=22.12.0`, so the two sources disagree about the supported Node version.

1.5 WHEN a user reads the README "Starter verification status" section THEN the system says browser execution was blocked and tests were never verified, which no longer describes the actual state (the suite runs in Chromium, with the result described in 1.1).

### Expected Behavior (Correct)

2.1 WHEN `npm test` runs the modal focus test THEN the system SHALL pass it, verifying that focus is contained in the open dialog and returns to the "Review payment" trigger after Escape, and all 11 tests SHALL pass.

2.2 WHEN a user runs `npm ci` in the component-harness folder THEN the system SHALL install successfully from a committed `package-lock.json` that matches `package.json`.

2.3 WHEN a user follows the README startup steps from the repository root THEN the system SHALL use the correct path `Source/examples/component-harness`.

2.4 WHEN a user reads the Node version in the README and in `package.json` THEN the system SHALL present one consistent supported Node version.

2.5 WHEN a user reads the README verification status THEN the system SHALL describe the current, accurately verified state of type checking, build, and the Playwright suite.

### Unchanged Behavior (Regression Prevention)

3.1 WHEN the 10 currently passing Playwright tests run THEN the system SHALL CONTINUE TO pass them, including the axe baseline scan, button Enter/Space activation, tab reachability, tooltip keyboard behavior, broken-fixture detection, legacy debt, and wrapper/missing-target checks.

3.2 WHEN a broken fixture (`button-name`, `field-label`, `tooltip-keyboard`, `modal-focus`) is loaded THEN the system SHALL CONTINUE TO contain its deliberate, documented defect.

3.3 WHEN `npx tsc --noEmit` and `npm run build` run THEN the system SHALL CONTINUE TO succeed.

3.4 WHEN the baseline modal is opened THEN the system SHALL CONTINUE TO use a native modal `<dialog>` with Cancel focused first, Escape closing it, and focus restored to the trigger.

3.5 WHEN the stable `data-component-id` and `data-testid` values and the `html[data-harness-ready="true"]` attribute are used by a scanner THEN the system SHALL CONTINUE TO expose them unchanged.

3.6 WHEN the dev server is started for tests THEN the system SHALL CONTINUE TO use port 4173 with `--strictPort` and no reused server.

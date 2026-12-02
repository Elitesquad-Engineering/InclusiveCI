# InclusiveCI component harness

A standalone React + TypeScript application providing controlled accessibility fixtures. This folder lives at `Source/examples/component-harness/` in the InclusiveCI repository. It is the application under test, not the InclusiveCI dashboard or scanner service.

## Requirements and startup

Use Node.js 22.12 or newer (Node 24 LTS recommended) and npm. No API keys, external services, database, or paid subscription are needed.

From the repository root:

```bash
cd Source/examples/component-harness
npm ci
npm run dev
```

Open the local URL printed by Vite, normally http://127.0.0.1:5173. Stop it with Ctrl+C.

```bash
npm run build
npm run preview
```

Build first, then preview the production build at the printed URL.

## Fixture URLs

Append these to the development URL. The fixture picker provides the same choices.

| URL | Expected behavior |
| --- | --- |
| `/?fixture=baseline` | Working button, field, tooltip, and modal |
| `/?fixture=button-name` | Payment button intentionally lacks an accessible name |
| `/?fixture=field-label` | Email field intentionally lacks an associated label |
| `/?fixture=tooltip-keyboard` | Tooltip opens on mouse hover but not keyboard focus |
| `/?fixture=modal-focus` | Dialog is non-modal, so focus can escape |
| `/?fixture=wrapper` | Harmless wrapper around the same stable payment target |
| `/?fixture=missing-target` | Payment button deliberately absent |
| `/?legacy=1` | Additional known unlabeled input |
| `/?fixture=button-name&legacy=1` | Existing debt plus a new button defect |

Fixtures are explicit URL choices, not randomness. Loading an unknown fixture falls back to baseline. Component state resets on full reload. No real payment occurs; the button increments a local counter. Inputs are not submitted or persisted.

## Verification

Install the Chromium browser once:

```bash
npx playwright install chromium
npm test
```

On Linux, if browser system dependencies are missing, install them with your system administrator or use Playwright's documented `install --with-deps chromium` command. This can require administrator permissions.

Tests start their own development server on port 4173; keep that port free. They cover automated axe checks, button activation and tab reachability, tooltip keyboard behavior, modal containment and focus restoration, legacy debt, and stable/missing targets.

**All tests are expected to pass.** Tests of broken fixtures assert the presence of their deliberate defects. These tests establish that fixtures behave as documented; they do not yet implement InclusiveCI's regression comparison. Normal application acceptance tests should require accessible behavior and fail on these broken fixtures.

The production build is separately checked by `npm run build`. The browser suite runs against the development server.

### Manual keyboard check

1. Open the baseline and navigate using Tab only.
2. Reach the payment button; Enter and Space each increment the counter.
3. Focus Payment help: its tooltip appears. Escape dismisses it.
4. Activate Review payment: Cancel receives focus. Tab and Shift+Tab remain inside the dialog.
5. Escape closes the modal and returns focus to Review payment.
6. Compare the intentionally broken tooltip and modal fixture URLs.

## Integration contract

Stable component IDs: `payment-button`, `email-field`, `help-tooltip`, `confirmation-modal`, and optional `legacy-debt` via `data-component-id`.

Stable test IDs: `payment-button`, `payment-status`, `email-input`, `tooltip-trigger`, `modal-trigger`, `outside-dialog`, and `legacy-input`.

Wait for `html[data-harness-ready="true"]` before scanning. Component states such as tooltip-open and modal-open must be exercised by the scanner and identified in its own manifest. The ready attribute only indicates the application mounted; it is not a scan outcome.

Baseline/failure query parameters are development fixtures. The next implementation stage must compare real Git commits with one pinned, trusted scanner/configuration. A missing target must be recorded as incomplete coverage, not silently classified as fixed.

## Files and boundaries

- `src/main.tsx`: four demo components and deterministic fixture selection.
- `src/styles.css`: responsive layout and visible keyboard focus.
- `tests/harness.spec.ts`: fixture verification with Playwright and axe.
- `playwright.config.ts`: one Chromium viewport and isolated local test server.
- `package-lock.json`: exact resolved dependency graph; commit it.

Verification dependencies live here temporarily so this folder is independently runnable. The future scanner in `scanner/` will consume this application rather than import its implementation. Do not add backend, database, GitHub credentials, or dashboard logic here.

## Limitations

Automated scans detect selected supported rules. Keyboard coverage comes from authored assertions. Passing these tests does not certify complete accessibility or replace screen-reader testing, manual evaluation, or inclusive user testing. The native dialog is exercised in Chromium; other browsers are outside this starter's verified scope. Intentional broken fixtures must remain clearly labeled and must not be used as production components.

Project source licensing will follow the team's repository licensing decision; no project-wide license is selected by this starter. Dependencies retain their own licenses.

## Starter verification status

Verified locally on November 25, 2026 with Node v26.12.1, npm 11.20.0, Playwright 1.65.1, and Playwright-managed Chromium 159.0.8154.6:

- `npx tsc --noEmit` and `npm run build` passed.
- `npm test` passed 11 of 11 fixture tests against the Vite development server.
- A temporary, uncommitted smoke test against `npm run build` plus `vite preview` passed 6 of 6 checks: readiness attribute, zero baseline axe violations, button-name detection, baseline modal focus wrap and Escape restoration, modal-focus escape, and tooltip keyboard behavior. The committed suite does not cover the production bundle.

Not verified: browsers other than Chromium, Node 22.12 and Node 24, and any CI environment. A passing suite means the fixtures behave as documented, including their deliberate defects. It does not mean the broken fixtures are accessible. The optional `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` environment variable can select an already-installed compatible Chromium; leave it unset for the standard managed browser.

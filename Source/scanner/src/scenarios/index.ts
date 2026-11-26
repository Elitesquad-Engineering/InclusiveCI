// Keyboard scenario registry and the check runner that classifies one scenario run.
// passed -> PASSED; failed (unmet expectation, diagnosed via observe or a bounded read) -> FAILED with
// expected/observed; anything thrown, a per-check timeout, or an unhealthy page -> ERROR. A crashed or closed page
// wins over any diagnosis.
import type { CheckPage } from '../browser.ts';
import { classifyCheckError, pageGoneError, runWithinCheckTimeout } from '../checks.ts';
import type { CheckError } from '../checks.ts';
import type { KeyboardScenario, ScenarioContext, ScenarioOutcome } from '../registry.ts';
import { modalFocusContained } from './modal-focus-contained.ts';
import { paymentButtonKeyboardActivation } from './payment-button-keyboard-activation.ts';
import { tooltipKeyboardOpen } from './tooltip-keyboard-open.ts';

/** Scenario registry, keyed by scenarioId. */
export const SCENARIOS: ReadonlyMap<string, KeyboardScenario> = new Map(
  [paymentButtonKeyboardActivation, tooltipKeyboardOpen, modalFocusContained].map(s => [s.scenarioId, s]));

export type ScenarioCheckOutcome =
  | { status: 'PASSED' }
  | { status: 'FAILED'; expected: string; observed: string }
  | { status: 'ERROR'; error: CheckError };

/** Runs one scenario on a page already prepared by preparePage (fresh context, focus on the document). */
export async function runScenarioCheck(checkPage: CheckPage, scenario: KeyboardScenario, ctx: ScenarioContext): Promise<ScenarioCheckOutcome> {
  const before = pageGoneError(checkPage.health());
  if (before !== null) return { status: 'ERROR', error: before };
  let outcome: ScenarioOutcome;
  try {
    outcome = await runWithinCheckTimeout(() => scenario.run(checkPage.page, ctx), ctx.timeouts.checkMs);
  } catch (error) {
    return { status: 'ERROR', error: classifyCheckError(error, checkPage.health()) };
  }
  const after = pageGoneError(checkPage.health());
  if (after !== null) return { status: 'ERROR', error: after };
  if (outcome.status === 'passed') return { status: 'PASSED' };
  if (outcome.expected === '' || outcome.observed === '') {
    return { status: 'ERROR', error: { code: 'CHECK_EXCEPTION', message: 'The scenario returned an empty diagnosis.' } };
  }
  return { status: 'FAILED', expected: outcome.expected, observed: outcome.observed };
}

// payment-button-keyboard-activation: Tab from the document until payment-button is focused; Enter, then Space,
// each increase the count in payment-status by exactly 1 relative to its initial value. Keyboard input only.
import { observe } from '../observe.ts';
import type { KeyboardScenario, ScenarioContext, ScenarioOutcome } from '../registry.ts';
import type { Page } from 'playwright';
import { PASSED, computeTabBound, failed, paymentCountIs, readPaymentCount, tabUntil, unreachedDiagnosis } from './keyboard.ts';

async function run(page: Page, ctx: ScenarioContext): Promise<ScenarioOutcome> {
  const root = ctx.componentSelector;
  const bound = await computeTabBound(page, ctx.tabBound);
  const reached = await tabUntil(page, root, 'payment-button', bound);
  if (!reached.reached) return unreachedDiagnosis('payment-button', reached);
  const initial = await readPaymentCount(page, root);
  if (initial === null) return failed('payment-status shows a numeric payment count.', 'payment-status contains no numeric count.');
  for (const [step, key] of [[1, 'Enter'], [2, 'Space']] as const) {
    await page.keyboard.press(key);
    const target = initial + step;
    const ok = await observe({ kind: 'function', page, predicate: paymentCountIs, arg: { rootSelector: root, count: target } },
      ctx.timeouts.observeMs);
    if (!ok) {
      const now = await readPaymentCount(page, root);
      return failed(`${key} on the focused payment-button increases payment-status by exactly 1 (from ${target - 1} to ${target}).`,
        `payment-status shows ${now ?? 'no number'} ${ctx.timeouts.observeMs} ms after ${key} (initial ${initial}).`);
    }
  }
  return PASSED;
}

export const paymentButtonKeyboardActivation: KeyboardScenario = Object.freeze({
  scenarioId: 'payment-button-keyboard-activation',
  description: 'Tab until payment-button is focused; Enter, then Space, each increase payment-status by exactly 1.',
  run,
});

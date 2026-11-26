// tooltip-keyboard-open: Tab from the document until tooltip-trigger is focused; an element with role tooltip
// inside the component becomes visible; Escape removes it. Keyboard input only (no hover).
import type { Page } from 'playwright';
import { observe } from '../observe.ts';
import type { KeyboardScenario, ScenarioContext, ScenarioOutcome } from '../registry.ts';
import { PASSED, computeTabBound, failed, tabUntil, unreachedDiagnosis } from './keyboard.ts';

async function run(page: Page, ctx: ScenarioContext): Promise<ScenarioOutcome> {
  const bound = await computeTabBound(page, ctx.tabBound);
  const reached = await tabUntil(page, ctx.componentSelector, 'tooltip-trigger', bound);
  if (!reached.reached) return unreachedDiagnosis('tooltip-trigger', reached);
  const tooltip = page.locator(ctx.componentSelector).locator('[role="tooltip"]').first();
  if (!await observe({ kind: 'locator', locator: tooltip, state: 'visible' }, ctx.timeouts.observeMs)) {
    return failed('Keyboard focus on tooltip-trigger shows a visible element with role tooltip inside help-tooltip.',
      `tooltip-trigger was focused after ${reached.presses} Tab presses, but no visible role=tooltip element appeared within ${ctx.timeouts.observeMs} ms.`);
  }
  await page.keyboard.press('Escape');
  if (!await observe({ kind: 'locator', locator: tooltip, state: 'hidden' }, ctx.timeouts.observeMs)) {
    return failed('Escape removes the tooltip opened by keyboard focus.',
      `The role=tooltip element was still visible ${ctx.timeouts.observeMs} ms after Escape.`);
  }
  return PASSED;
}

export const tooltipKeyboardOpen: KeyboardScenario = Object.freeze({
  scenarioId: 'tooltip-keyboard-open',
  description: 'Tab until tooltip-trigger is focused; a role=tooltip element inside the component becomes visible; Escape removes it.',
  run,
});

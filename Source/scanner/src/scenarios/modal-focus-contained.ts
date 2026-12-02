// modal-focus-contained: Tab from the document until modal-trigger is focused and press Enter (Space activates on
// key release, which can land on the dialog's autofocused button). First the dialog must open ("dialog opened"),
// then focus must stay inside it for n Tab and n Shift+Tab presses, n = focusable controls in the dialog + 1
// ("dialog traps focus"); Escape closes it and focus returns to modal-trigger. Keyboard input only.
import type { Page } from 'playwright';
import { observe } from '../observe.ts';
import type { KeyboardScenario, ScenarioContext, ScenarioOutcome } from '../registry.ts';
import {
  PASSED, activeElement, computeTabBound, failed, focusInsideOpenDialog, focusOnTestId, openDialogFocusableCount, tabUntil,
  unreachedDiagnosis,
} from './keyboard.ts';

const CONTAINED = 'Tab and Shift+Tab keep focus inside the open dialog and never reach outside-dialog.';

async function run(page: Page, ctx: ScenarioContext): Promise<ScenarioOutcome> {
  const root = ctx.componentSelector;
  const wait = ctx.timeouts.observeMs;
  const bound = await computeTabBound(page, ctx.tabBound);
  const reached = await tabUntil(page, root, 'modal-trigger', bound);
  if (!reached.reached) return unreachedDiagnosis('modal-trigger', reached);

  await page.keyboard.press('Enter');
  const dialog = page.locator(root).locator('dialog[open]').first();
  if (!await observe({ kind: 'locator', locator: dialog, state: 'attached' }, wait)) {
    return failed('Enter on the focused modal-trigger opens the confirmation dialog.',
      `No open dialog appeared inside confirmation-modal within ${wait} ms after Enter.`);
  }
  if (!await observe({ kind: 'function', page, predicate: focusInsideOpenDialog, arg: root }, wait)) {
    const active = await activeElement(page, root);
    return failed('Focus moves into the dialog when it opens.', `Focus is on ${active.description} ${wait} ms after the dialog opened.`);
  }

  const n = (await openDialogFocusableCount(page, root)) + 1;
  for (const key of ['Tab', 'Shift+Tab'] as const) {
    for (let i = 1; i <= n; i++) {
      await page.keyboard.press(key);
      const active = await activeElement(page, root);
      if (!active.inOpenDialog || active.testId === 'outside-dialog') {
        return failed(CONTAINED, `After ${i} ${key} press${i === 1 ? '' : 'es'} focus is on ${active.description}, outside the dialog.`);
      }
    }
  }

  await page.keyboard.press('Escape');
  if (!await observe({ kind: 'locator', locator: dialog, state: 'detached' }, wait)) {
    return failed('Escape closes the dialog.', `The dialog was still open ${wait} ms after Escape.`);
  }
  if (!await observe({ kind: 'function', page, predicate: focusOnTestId, arg: { rootSelector: root, testId: 'modal-trigger' } }, wait)) {
    const active = await activeElement(page, root);
    return failed('Focus returns to modal-trigger after the dialog closes.', `Focus is on ${active.description} after the dialog closed.`);
  }
  return PASSED;
}

export const modalFocusContained: KeyboardScenario = Object.freeze({
  scenarioId: 'modal-focus-contained',
  description: 'Enter opens the dialog; n Tab and n Shift+Tab keep focus inside it; Escape closes it and restores focus to modal-trigger.',
  run,
});

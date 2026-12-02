// Axe state preparation: deterministic, non-diagnostic actions that put a prepared page into a manifest state
// before axe runs. Preparation is independent of the authored keyboard scenarios: it may use the working mouse
// interaction (hover, click) and never asserts the keyboard behavior under test. An unmet postcondition means the
// state was not reached (the AXE check becomes ERROR STATE_NOT_REACHED), never a pass.
import type { Page } from 'playwright';
import { observe } from './observe.ts';
import { stateKey } from './registry.ts';
import type { PreparationContext, PreparationOutcome, StatePreparation } from './registry.ts';

function testIdSelector(testId: string): string {
  return `[data-testid="${testId}"]`;
}

function noAction(componentId: string, stateId: string): StatePreparation {
  return {
    componentId,
    stateId,
    description: 'No action; the page is scanned as loaded.',
    prepare: async (): Promise<PreparationOutcome> => ({ reached: true }),
  };
}

const tooltipOpen: StatePreparation = {
  componentId: 'help-tooltip',
  stateId: 'tooltip-open',
  description: 'hover() on tooltip-trigger; postcondition: an element with role tooltip inside the component is visible.',
  async prepare(page: Page, ctx: PreparationContext): Promise<PreparationOutcome> {
    const root = page.locator(ctx.componentSelector);
    await root.locator(testIdSelector('tooltip-trigger')).hover({ timeout: ctx.timeouts.observeMs });
    const visible = await observe({ kind: 'locator', locator: root.locator('[role="tooltip"]').first(), state: 'visible' },
      ctx.timeouts.observeMs);
    return visible ? { reached: true } : { reached: false, reason: 'No visible role=tooltip element inside help-tooltip after hover.' };
  },
};

const modalOpen: StatePreparation = {
  componentId: 'confirmation-modal',
  stateId: 'modal-open',
  description: 'click() on modal-trigger; postcondition: the component dialog element has the open attribute.',
  async prepare(page: Page, ctx: PreparationContext): Promise<PreparationOutcome> {
    const root = page.locator(ctx.componentSelector);
    await root.locator(testIdSelector('modal-trigger')).click({ timeout: ctx.timeouts.observeMs });
    const open = await observe({ kind: 'locator', locator: root.locator('dialog[open]').first(), state: 'attached' },
      ctx.timeouts.observeMs);
    return open ? { reached: true } : { reached: false, reason: 'The confirmation-modal dialog has no open attribute after click.' };
  },
};

const ALL: readonly StatePreparation[] = [
  noAction('payment-button', 'default'),
  noAction('email-field', 'default'),
  noAction('help-tooltip', 'default'),
  tooltipOpen,
  noAction('confirmation-modal', 'default'),
  modalOpen,
  noAction('legacy-debt', 'default'),
];

/** Preparation registry, keyed by stateKey(componentId, stateId). */
export const PREPARATIONS: ReadonlyMap<string, StatePreparation> =
  new Map(ALL.map(p => [stateKey(p.componentId, p.stateId), Object.freeze(p)]));

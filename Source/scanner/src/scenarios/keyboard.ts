// Shared keyboard-only helpers for the authored scenarios. Input is page.keyboard only; reads are side-effect-free
// page evaluations. Every loop is bounded by the Tab bound. Scenario modules use no pointer or programmatic-focus
// input and no throwing assertion library (enforced by test/checks.test.ts, which scans this folder).
import type { Page } from 'playwright';
import type { ScenarioContext, ScenarioOutcome } from '../registry.ts';

const MAX_DIAGNOSIS = 1000;

export function failed(expected: string, observed: string): ScenarioOutcome {
  return { status: 'failed', expected: expected.slice(0, MAX_DIAGNOSIS), observed: observed.slice(0, MAX_DIAGNOSIS) };
}

export const PASSED: ScenarioOutcome = Object.freeze({ status: 'passed' });

// Minimal DOM surface for in-page functions (the scanner's tsconfig has no DOM lib).
interface El {
  tagName: string;
  parentElement: El | null;
  getAttribute(name: string): string | null;
  hasAttribute(name: string): boolean;
  matches(selector: string): boolean;
  closest(selector: string): El | null;
  contains(other: El): boolean;
  querySelector(selector: string): El | null;
  querySelectorAll(selector: string): ArrayLike<El>;
  textContent: string | null;
}
interface Doc extends El { activeElement: El | null; body: El | null }

export const FOCUSABLE = 'a[href], button, input, select, textarea, [tabindex]';

/** Tab bound = focusable elements in the document at start + extra, capped at cap. */
export async function computeTabBound(page: Page, bound: ScenarioContext['tabBound']): Promise<number> {
  const count = await page.evaluate(selector => {
    const doc = (globalThis as unknown as { document: Doc }).document;
    return Array.from(doc.querySelectorAll(selector))
      .filter(el => !el.matches(':disabled') && el.getAttribute('tabindex') !== '-1').length;
  }, FOCUSABLE);
  return Math.min(count + bound.extra, bound.cap);
}

export interface ActiveElement {
  /** data-testid of the focused element, or null. */
  testId: string | null;
  /** Short description for diagnoses: the data-testid, a dialog control, or the tag name. Never page content. */
  description: string;
  inComponent: boolean;
  /** Focus is inside an open dialog of the component. */
  inOpenDialog: boolean;
}

export async function activeElement(page: Page, componentSelector: string): Promise<ActiveElement> {
  return page.evaluate(rootSelector => {
    const doc = (globalThis as unknown as { document: Doc }).document;
    const active = doc.activeElement;
    const root = doc.querySelector(rootSelector);
    if (active === null || active === doc.body) {
      return { testId: null, description: 'the document body', inComponent: false, inOpenDialog: false };
    }
    const testId = active.getAttribute('data-testid');
    const inComponent = root !== null && root.contains(active);
    const dialog = active.closest('dialog[open]');
    const inOpenDialog = inComponent && dialog !== null && root !== null && root.contains(dialog);
    const tag = active.tagName.toLowerCase();
    const description = testId ?? (inOpenDialog ? `a ${tag} inside the dialog` : `a ${tag} element without data-testid`);
    return { testId, description, inComponent, inOpenDialog };
  }, componentSelector);
}

export type TabResult = { reached: true; presses: number } | { reached: false; presses: number; last: string };

/** Presses Tab until the stable target inside the component is focused, at most `bound` times. */
export async function tabUntil(page: Page, componentSelector: string, testId: string, bound: number): Promise<TabResult> {
  let last = 'the document body';
  for (let presses = 1; presses <= bound; presses++) {
    await page.keyboard.press('Tab');
    const active = await activeElement(page, componentSelector);
    if (active.inComponent && active.testId === testId) return { reached: true, presses };
    last = active.description;
  }
  return { reached: false, presses: bound, last };
}

export function unreachedDiagnosis(testId: string, result: Extract<TabResult, { reached: false }>): ScenarioOutcome {
  return failed(`Sequential Tab navigation from the document reaches ${testId} within ${result.presses} presses.`,
    `${testId} was not focused after ${result.presses} Tab presses; focus ended on ${result.last}.`);
}

/** Number of focusable controls inside the component's open dialog. */
export async function openDialogFocusableCount(page: Page, componentSelector: string): Promise<number> {
  return page.evaluate(({ rootSelector, selector }) => {
    const doc = (globalThis as unknown as { document: Doc }).document;
    const dialog = doc.querySelector(rootSelector)?.querySelector('dialog[open]') ?? null;
    if (dialog === null) return 0;
    return Array.from(dialog.querySelectorAll(selector))
      .filter(el => !el.matches(':disabled') && el.getAttribute('tabindex') !== '-1').length;
  }, { rootSelector: componentSelector, selector: FOCUSABLE });
}

/** Payment count shown in payment-status (first integer in its text), or null when absent. */
export async function readPaymentCount(page: Page, componentSelector: string): Promise<number | null> {
  return page.evaluate(rootSelector => {
    const doc = (globalThis as unknown as { document: Doc }).document;
    const text = doc.querySelector(rootSelector)?.querySelector('[data-testid="payment-status"]')?.textContent ?? '';
    const match = /\d+/.exec(text);
    return match === null ? null : Number(match[0]);
  }, componentSelector);
}

/** In-page predicate: payment-status shows exactly `count`. */
export function paymentCountIs(arg: { rootSelector: string; count: number }): boolean {
  const doc = (globalThis as unknown as { document: Doc }).document;
  const text = doc.querySelector(arg.rootSelector)?.querySelector('[data-testid="payment-status"]')?.textContent ?? '';
  const match = /\d+/.exec(text);
  return match !== null && Number(match[0]) === arg.count;
}

/** In-page predicate: the focused element is inside the component's open dialog. */
export function focusInsideOpenDialog(rootSelector: string): boolean {
  const doc = (globalThis as unknown as { document: Doc }).document;
  const root = doc.querySelector(rootSelector);
  const active = doc.activeElement;
  const dialog = active?.closest('dialog[open]') ?? null;
  return root !== null && dialog !== null && root.contains(dialog);
}

/** In-page predicate: the focused element is the stable target inside the component. */
export function focusOnTestId(arg: { rootSelector: string; testId: string }): boolean {
  const doc = (globalThis as unknown as { document: Doc }).document;
  const root = doc.querySelector(arg.rootSelector);
  const active = doc.activeElement;
  return root !== null && active !== null && root.contains(active) && active.getAttribute('data-testid') === arg.testId;
}

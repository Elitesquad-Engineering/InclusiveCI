// AXE check: state preparation, then axe scoped to the component root with the fixed recorded options, capture of
// results.testEngine.version, in-page location of each violation node (before the context closes), and
// normalization into AXE_RULE findings with DECLARED / UNMAPPED mapping, impact mapping, and occurrences.
import { AxeBuilder } from '@axe-core/playwright';
import type { AxeResults, ImpactValue, Result, RunOptions } from 'axe-core';
import type { Page } from 'playwright';
import type { CheckPage } from './browser.ts';
import { classifyCheckError, pageGoneError, runWithinCheckTimeout } from './checks.ts';
import type { CheckError } from './checks.ts';
import { AXE_OPTIONS } from './config.ts';
import type { AxeFinding, Impact } from './finding.ts';
import { componentSelector } from './prepare.ts';
import type { StatePreparation, Timeouts } from './registry.ts';

/** Deterministic evidence path for the raw axe results of a state (written by the executor). */
export function axeEvidencePath(componentId: string, stateId: string): string {
  return `evidence/${componentId}/${stateId}/axe.json`;
}

/**
 * Where a violation node sits inside the component root, resolved in the page.
 * chain: data-testid of the node, then of each ancestor up to and including the component root (null when absent).
 * domIndex: position in document order among the root's descendants (-1 for the root itself).
 */
export interface NodeLocation {
  chain: Array<string | null>;
  domIndex: number;
}

const IMPACTS: ReadonlySet<string> = new Set(['critical', 'serious', 'moderate', 'minor']);
const MAX_TEXT = 2000;

export function mapImpact(impact: ImpactValue | undefined): Impact {
  return typeof impact === 'string' && IMPACTS.has(impact) ? (impact as Impact) : 'unknown';
}

/** Nearest self-or-ancestor data-testid that is a declared stable target of the component, or null. */
export function nearestStableTarget(chain: ReadonlyArray<string | null>, stableTargets: readonly string[]): string | null {
  for (const testId of chain) if (testId !== null && stableTargets.includes(testId)) return testId;
  return null;
}

/** A single-document CSS selector for the node, or null for frame or shadow-DOM paths (those stay UNMAPPED). */
export function documentSelector(target: Result['nodes'][number]['target']): string | null {
  return target.length === 1 && typeof target[0] === 'string' ? target[0] : null;
}

/** Selector evidence string (never identity). Nested shadow paths are joined for display only. */
function selectorEvidence(target: Result['nodes'][number]['target']): string {
  const text = target.map(part => (Array.isArray(part) ? part.join(' >>> ') : String(part))).join(' | ');
  return (text === '' ? '(no selector)' : text).slice(0, MAX_TEXT);
}

/** AxeFinding without occurrence, distributed over the DECLARED / UNMAPPED union. */
type WithoutOccurrence<T> = T extends unknown ? Omit<T, 'occurrence'> : never;
type PendingAxeFinding = WithoutOccurrence<AxeFinding>;

export interface NormalizeInput {
  componentId: string;
  stateId: string;
  stableTargets: readonly string[];
  violations: readonly Result[];
  /** One entry per violation node, in violation-then-node order; null when the node was not found inside the root. */
  locations: ReadonlyArray<NodeLocation | null>;
  evidenceRefs: readonly string[];
}

/**
 * Pure normalization. One finding per violation node. Output order: ruleId, then DOM order, then selector.
 * occurrence counts per identity (ruleId, targetMapping, stableTargetId) in that order, starting at 1.
 */
export function normalizeAxeViolations(input: NormalizeInput): AxeFinding[] {
  const nodeCount = input.violations.reduce((n, v) => n + v.nodes.length, 0);
  if (input.locations.length !== nodeCount) throw new RangeError('locations must have one entry per violation node.');
  const rows: Array<{ finding: PendingAxeFinding; domIndex: number; selector: string; seq: number }> = [];
  let seq = 0;
  for (const violation of input.violations) {
    const helpUrl = typeof violation.helpUrl === 'string' && /^https:\/\//.test(violation.helpUrl) && violation.helpUrl.length <= MAX_TEXT
      ? violation.helpUrl : undefined;
    const message = (violation.help || violation.description || violation.id).slice(0, MAX_TEXT);
    for (const node of violation.nodes) {
      const location = input.locations[seq];
      const selector = selectorEvidence(node.target);
      const stableTargetId = location ? nearestStableTarget(location.chain, input.stableTargets) : null;
      const base = {
        findingType: 'AXE_RULE' as const,
        componentId: input.componentId,
        stateId: input.stateId,
        ruleId: violation.id,
        impact: mapImpact(node.impact ?? violation.impact),
        message,
        ...(helpUrl !== undefined ? { helpUrl } : {}),
        evidenceRefs: [...input.evidenceRefs],
      };
      const finding: PendingAxeFinding = stableTargetId !== null
        ? { ...base, targetMapping: 'DECLARED', stableTargetId, selector }
        : { ...base, targetMapping: 'UNMAPPED', selector };
      rows.push({ finding, domIndex: location?.domIndex ?? Number.MAX_SAFE_INTEGER, selector, seq });
      seq += 1;
    }
  }
  rows.sort((a, b) =>
    (a.finding.ruleId < b.finding.ruleId ? -1 : a.finding.ruleId > b.finding.ruleId ? 1 : 0)
    || a.domIndex - b.domIndex
    || (a.selector < b.selector ? -1 : a.selector > b.selector ? 1 : 0)
    || a.seq - b.seq);
  const counters = new Map<string, number>();
  return rows.map(({ finding }) => {
    const key = JSON.stringify([finding.ruleId, finding.targetMapping, finding.targetMapping === 'DECLARED' ? finding.stableTargetId : null]);
    const occurrence = (counters.get(key) ?? 0) + 1;
    counters.set(key, occurrence);
    return { ...finding, occurrence } as AxeFinding;
  });
}

/** Resolves each selector inside the component root in the page. Must run before the check's context closes. */
export async function locateNodes(page: Page, componentId: string, selectors: ReadonlyArray<string | null>): Promise<Array<NodeLocation | null>> {
  return page.evaluate(({ rootSelector, selectors: list }) => {
    // Runs in the page. The scanner's tsconfig has no DOM lib, so the DOM surface used is typed minimally here.
    interface El {
      parentElement: El | null;
      getAttribute(name: string): string | null;
      contains(other: El): boolean;
      querySelector(selector: string): El | null;
      querySelectorAll(selector: string): ArrayLike<El>;
    }
    const doc = (globalThis as unknown as { document: El }).document;
    const root = doc.querySelector(rootSelector);
    if (root === null) return list.map(() => null);
    const all = Array.from(root.querySelectorAll('*'));
    return list.map(selector => {
      if (selector === null) return null;
      let element: El | null;
      try {
        element = doc.querySelector(selector);
      } catch {
        return null;
      }
      if (element === null || !root.contains(element)) return null;
      const chain: Array<string | null> = [];
      for (let current: El | null = element; current !== null; current = current === root ? null : current.parentElement) {
        chain.push(current.getAttribute('data-testid'));
      }
      return { chain, domIndex: element === root ? -1 : all.indexOf(element) };
    });
  }, { rootSelector: componentSelector(componentId), selectors: [...selectors] });
}

export interface AxeCheckRequest {
  componentId: string;
  stateId: string;
  stableTargets: readonly string[];
  preparation: StatePreparation;
  timeouts: Timeouts;
}

export type AxeCheckOutcome =
  | { status: 'PASSED' | 'FAILED'; findings: AxeFinding[]; testEngineVersion: string; results: AxeResults }
  | { status: 'ERROR'; error: CheckError };

function axeRunOptions(): RunOptions {
  return { resultTypes: [...AXE_OPTIONS.resultTypes] as RunOptions['resultTypes'] };
}

/**
 * Runs one AXE check on a page already prepared by preparePage (navigation, readiness, presence).
 * FAILED means axe reported at least one violation inside the component root. Every other problem is ERROR.
 */
export async function runAxeCheck(checkPage: CheckPage, request: AxeCheckRequest): Promise<AxeCheckOutcome> {
  const { page } = checkPage;
  const before = pageGoneError(checkPage.health());
  if (before !== null) return { status: 'ERROR', error: before };
  let outcome: AxeCheckOutcome;
  try {
    outcome = await runWithinCheckTimeout(async (): Promise<AxeCheckOutcome> => {
      const selector = componentSelector(request.componentId);
      const prepared = await request.preparation.prepare(page, {
        componentId: request.componentId, stateId: request.stateId, componentSelector: selector, timeouts: request.timeouts,
      });
      if (!prepared.reached) return { status: 'ERROR', error: { code: 'STATE_NOT_REACHED', message: prepared.reason } };
      const results = await new AxeBuilder({ page }).include(selector).options(axeRunOptions()).analyze();
      const testEngineVersion = results.testEngine.version;
      const selectors = results.violations.flatMap(v => v.nodes.map(n => documentSelector(n.target)));
      const locations = await locateNodes(page, request.componentId, selectors);
      const findings = normalizeAxeViolations({
        componentId: request.componentId, stateId: request.stateId, stableTargets: request.stableTargets,
        violations: results.violations, locations, evidenceRefs: [axeEvidencePath(request.componentId, request.stateId)],
      });
      return { status: findings.length > 0 ? 'FAILED' : 'PASSED', findings, testEngineVersion, results };
    }, request.timeouts.checkMs);
  } catch (error) {
    return { status: 'ERROR', error: classifyCheckError(error, checkPage.health()) };
  }
  const after = pageGoneError(checkPage.health());
  return after !== null ? { status: 'ERROR', error: after } : outcome;
}

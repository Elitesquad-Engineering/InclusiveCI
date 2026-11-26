// Unit tests for task 4 logic that needs no browser: axe normalization, observe classification, per-check time
// bound and error classification, registry completeness against the real manifest, and the keyboard-only rule.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { errors } from 'playwright';
import type { Result } from 'axe-core';
import { mapImpact, nearestStableTarget, normalizeAxeViolations } from '../src/axe.ts';
import type { NodeLocation } from '../src/axe.ts';
import { CheckTimeoutError, classifyCheckError, runWithinCheckTimeout } from '../src/checks.ts';
import { validateScanResult } from '../src/contract.ts';
import { DEFAULT_REGISTRIES } from '../src/default-registries.ts';
import { loadTrustedManifest, manifestStates } from '../src/manifest.ts';
import { observe } from '../src/observe.ts';
import { assertRegistriesComplete, stateKey } from '../src/registry.ts';

const { manifest, sha256 } = loadTrustedManifest();

// Recorded-shape axe violations (fields as axe-core 4.14 reports them; check details trimmed to what is read).
function violation(id: string, impact: Result['impact'], targets: string[][], nodeImpacts?: Array<Result['impact']>): Result {
  return {
    id, impact, tags: ['wcag2a'], description: `${id} description`, help: `${id} help`,
    helpUrl: `https://dequeuniversity.com/rules/axe/4.14/${id}?application=playwright`,
    nodes: targets.map((target, i) => ({ html: '<x>', target, impact: nodeImpacts?.[i] ?? impact, any: [], all: [], none: [] })),
  };
}
const loc = (chain: Array<string | null>, domIndex: number): NodeLocation => ({ chain, domIndex });

describe('axe normalization', () => {
  const base = { componentId: 'payment-button', stateId: 'default', stableTargets: ['payment-button', 'payment-status'],
    evidenceRefs: ['evidence/payment-button/default/axe.json'] };

  test('null impact maps to unknown; known impacts are kept', () => {
    assert.equal(mapImpact(null), 'unknown');
    assert.equal(mapImpact(undefined), 'unknown');
    assert.equal(mapImpact('critical'), 'critical');
    const [finding] = normalizeAxeViolations({ ...base, violations: [violation('button-name', null, [['button']])],
      locations: [loc(['payment-button'], 3)] });
    assert.equal(finding.impact, 'unknown');
  });

  test('a node maps to its nearest declared self-or-ancestor data-testid', () => {
    assert.equal(nearestStableTarget([null, 'not-declared', 'payment-button', 'payment-status'], base.stableTargets), 'payment-button');
    const [finding] = normalizeAxeViolations({ ...base, violations: [violation('svg-img-alt', 'serious', [['svg']])],
      locations: [loc([null, 'payment-button', null], 4)] });
    assert.equal(finding.targetMapping, 'DECLARED');
    assert.equal(finding.targetMapping === 'DECLARED' && finding.stableTargetId, 'payment-button');
    assert.equal(finding.selector, 'svg');
  });

  test('an unlocated node or one without a declared ancestor is UNMAPPED with its selector', () => {
    const findings = normalizeAxeViolations({ ...base,
      violations: [violation('region', 'moderate', [['#a'], ['#b'], ['iframe', '#c']])],
      locations: [loc([null, null], 1), null, null] });
    assert.deepEqual(findings.map(f => [f.targetMapping, f.selector, 'stableTargetId' in f]),
      [['UNMAPPED', '#a', false], ['UNMAPPED', '#b', false], ['UNMAPPED', 'iframe | #c', false]]);
    assert.deepEqual(findings.map(f => f.occurrence), [1, 2, 3]);
  });

  test('occurrences are 1-based per identity in DOM order, independent of axe node order', () => {
    const findings = normalizeAxeViolations({ ...base,
      violations: [violation('label', 'critical', [['#late'], ['#early'], ['#other']]), violation('button-name', 'critical', [['#btn']])],
      locations: [loc(['payment-status'], 9), loc(['payment-status'], 2), loc(['payment-button'], 5), loc(['payment-button'], 1)] });
    assert.deepEqual(findings.map(f => [f.ruleId, f.selector, f.occurrence]),
      [['button-name', '#btn', 1], ['label', '#early', 1], ['label', '#other', 1], ['label', '#late', 2]]);
  });

  test('normalization is deterministic: the same input gives identical findings', () => {
    const input = { ...base, violations: [violation('label', 'critical', [['#x'], ['#y']])], locations: [loc(['payment-status'], 2), null] };
    assert.deepEqual(normalizeAxeViolations(input), normalizeAxeViolations(structuredClone(input)));
  });

  test('a locations array that does not match the node count is rejected', () => {
    assert.throws(() => normalizeAxeViolations({ ...base, violations: [violation('label', 'critical', [['#x']])], locations: [] }), RangeError);
  });

  test('normalized DECLARED and UNMAPPED findings are accepted by the contract validator', () => {
    const record = JSON.parse(readFileSync(new URL('../../contracts/examples/valid-button-regression.json', import.meta.url), 'utf8')) as
      { findings: Array<{ componentId: string }> };
    const findings = normalizeAxeViolations({ ...base,
      violations: [violation('button-name', 'critical', [['[data-testid="payment-button"]'], ['#stray']])],
      locations: [loc(['payment-button'], 3), loc([null], 7)] });
    assert.deepEqual(findings.map(f => f.targetMapping), ['DECLARED', 'UNMAPPED']);
    record.findings = [...record.findings.filter(f => f.componentId !== 'payment-button'), ...findings];
    assert.deepEqual(validateScanResult(record, manifest, sha256), { valid: true, errors: [] });
  });
});

describe('observe', () => {
  const timeout = new errors.TimeoutError('Timeout 5ms exceeded.');
  test('its own TimeoutError becomes unsatisfied; success is satisfied', async () => {
    assert.equal(await observe({ kind: 'locator', locator: { waitFor: async () => { throw timeout; } }, state: 'visible' }, 5), false);
    assert.equal(await observe({ kind: 'locator', locator: { waitFor: async () => undefined }, state: 'visible' }, 5), true);
    const page = { waitForFunction: async () => { throw timeout; } } as never;
    assert.equal(await observe({ kind: 'function', page, predicate: () => true, arg: null }, 5), false);
  });
  test('any other error is rethrown unchanged', async () => {
    const closed = new Error('Target page, context or browser has been closed');
    await assert.rejects(observe({ kind: 'locator', locator: { waitFor: async () => { throw closed; } }, state: 'visible' }, 5),
      err => err === closed);
    await assert.rejects(observe({ kind: 'locator', locator: { waitFor: async () => { throw new CheckTimeoutError(5); } }, state: 'visible' }, 5),
      CheckTimeoutError);
  });
  test('unbounded or invalid timeouts are rejected (Playwright treats 0 as no timeout)', async () => {
    const locator = { waitFor: async () => undefined };
    for (const t of [0, -1, 1.5, Number.POSITIVE_INFINITY, 60_001]) {
      await assert.rejects(observe({ kind: 'locator', locator, state: 'visible' }, t), RangeError);
    }
  });
});

describe('check time bound and error classification', () => {
  test('work exceeding the check timeout rejects with CheckTimeoutError, classified CHECK_TIMEOUT', async () => {
    const error = await runWithinCheckTimeout(() => new Promise(() => undefined), 20).catch((e: unknown) => e);
    assert.ok(error instanceof CheckTimeoutError);
    assert.equal(classifyCheckError(error, 'ok').code, 'CHECK_TIMEOUT');
  });
  test('page health wins over the thrown error; messages carry only the error class name', () => {
    assert.deepEqual(classifyCheckError(new Error('x'), 'closed'), { code: 'PAGE_CRASHED', message: 'The page is closed.' });
    assert.equal(classifyCheckError(new Error('x'), 'crashed').code, 'PAGE_CRASHED');
    const leaked = classifyCheckError(new TypeError('/Users/someone/secret <html>dump</html>'), 'ok');
    assert.deepEqual(leaked, { code: 'CHECK_EXCEPTION', message: 'Unexpected TypeError during the check.' });
  });
});

describe('registries', () => {
  test('the default registries cover the real manifest exactly', () => {
    assert.doesNotThrow(() => assertRegistriesComplete(manifest, DEFAULT_REGISTRIES));
    const states = manifestStates(manifest);
    assert.deepEqual([...DEFAULT_REGISTRIES.preparations.keys()].sort(),
      states.map(({ component, state }) => stateKey(component.componentId, state.stateId)).sort());
    assert.deepEqual([...DEFAULT_REGISTRIES.scenarios.keys()].sort(),
      states.flatMap(({ state }) => state.keyboardScenarios.map(s => s.scenarioId)).sort());
    assert.equal(DEFAULT_REGISTRIES.preparations.size, 7);
    assert.equal(DEFAULT_REGISTRIES.scenarios.size, 3);
  });
});

describe('keyboard-only scenario sources', () => {
  test('no scenario module uses click, hover, focus, mouse, tap, dispatchEvent, or @playwright/test', () => {
    const dir = new URL('../src/scenarios/', import.meta.url);
    const files = readdirSync(dir).filter(f => f.endsWith('.ts')).sort();
    assert.deepEqual(files, ['index.ts', 'keyboard.ts', 'modal-focus-contained.ts', 'payment-button-keyboard-activation.ts',
      'tooltip-keyboard-open.ts']);
    const forbidden = /\.(click|dblclick|hover|focus|tap|check|uncheck|selectOption|dispatchEvent|setChecked)\s*\(|\bmouse\b|\btouchscreen\b|@playwright\/test/;
    const hits = files.flatMap(f => readFileSync(new URL(f, dir), 'utf8').split('\n')
      .map((line, i) => ({ f, line: i + 1, text: line })).filter(l => forbidden.test(l.text)));
    assert.deepEqual(hits, []);
  });
});

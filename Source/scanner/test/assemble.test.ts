// Unit tests for the pure assembly of the 2.0.0 scan result from synthetic execution records (no browser).
// Every assembled record is checked with the contract validator through src/contract.ts.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { assembleScanResult, deriveRunStatus, requiredChecks } from '../src/assemble.ts';
import type { Assembled, CheckRun, TargetRun } from '../src/assemble.ts';
import { validateScanResult } from '../src/contract.ts';
import { ConfigurationError } from '../src/errors.ts';
import { manifestStates } from '../src/manifest.ts';
import { axeFinding, input, keyboardFinding, manifest, manifestSha256, runs } from './synthetic.ts';

function assemble(targets: TargetRun[]): Assembled {
  const assembled = assembleScanResult(input(targets));
  const validation = validateScanResult(assembled.result, manifest, manifestSha256, { canonical: true });
  assert.deepEqual(validation, { valid: true, errors: [] }, 'assembled record passes validateScanResult');
  return assembled;
}

const statusOf = (a: Assembled, key: string) => a.result.targets.find(t => `${t.componentId}/${t.stateId}` === key)!;

describe('assemble', () => {
  test('all healthy checks: COMPLETE, 7 COMPLETED targets, exactly the required checks in manifest order', () => {
    const { result, withheld } = assemble(runs());
    assert.equal(result.runStatus, 'COMPLETE');
    assert.equal(result.targets.length, 7);
    const states = manifestStates(manifest);
    result.targets.forEach((t, i) => {
      const { component, state } = states[i]!;
      assert.equal(`${t.componentId}/${t.stateId}`, `${component.componentId}/${state.stateId}`);
      assert.equal(t.status, 'COMPLETED');
      assert.deepEqual(t.checks, requiredChecks(state).map(c => ({ ...c, status: 'PASSED' })));
    });
    assert.deepEqual(result.findings, []);
    assert.deepEqual(withheld, []);
    assert.equal(result.commitSha, result.comparison.headSha);
  });

  test('check order is the manifest order even when execution records arrive shuffled', () => {
    const shuffled = runs({
      'payment-button/default': b => ({ ...b, checks: [...b.checks].reverse() }),
    }).reverse();
    const { result } = assemble(shuffled);
    assert.deepEqual(result.targets[0]!.checks.map(c => c.checkType), ['AXE', 'KEYBOARD_SCENARIO']);
    assert.equal(result.targets[0]!.componentId, 'payment-button');
  });

  test('multiple axe findings from one FAILED axe check (label and label-title-only), occurrences per identity', () => {
    const findings = [
      axeFinding('email-field', 'default', 'label', 'email-input', 7),
      axeFinding('email-field', 'default', 'label', 'email-input', 7),
      axeFinding('email-field', 'default', 'label-title-only', 'email-input', 3),
    ];
    const { result } = assemble(runs({
      'email-field/default': b => ({ ...b, checks: [{ checkType: 'AXE', status: 'FAILED', findings }] }),
    }));
    assert.equal(result.runStatus, 'COMPLETE');
    assert.equal(statusOf({ result, withheld: [] }, 'email-field/default').checks[0]!.status, 'FAILED');
    assert.deepEqual(result.findings.map(f => [f.findingType === 'AXE_RULE' ? f.ruleId : '', f.occurrence]),
      [['label', 1], ['label', 2], ['label-title-only', 1]]);
  });

  test('a diagnosed keyboard failure is a FAILED check with one KEYBOARD_SCENARIO finding on a COMPLETED target', () => {
    const { result } = assemble(runs({
      'help-tooltip/tooltip-open': b => ({ ...b, checks: [
        { checkType: 'AXE', status: 'PASSED' },
        { checkType: 'KEYBOARD_SCENARIO', scenarioId: 'tooltip-keyboard-open', status: 'FAILED',
          findings: [keyboardFinding('help-tooltip', 'tooltip-open', 'tooltip-keyboard-open', 'tooltip-trigger')] },
      ] }),
    }));
    assert.equal(result.runStatus, 'COMPLETE');
    const target = statusOf({ result, withheld: [] }, 'help-tooltip/tooltip-open');
    assert.equal(target.status, 'COMPLETED');
    assert.deepEqual(target.checks.map(c => c.status), ['PASSED', 'FAILED']);
    assert.equal(result.findings.length, 1);
    assert.equal(result.findings[0]!.findingType, 'KEYBOARD_SCENARIO');
  });

  test('a missing target: TARGET_MISSING with NOT_RUN checks and run INCOMPLETE', () => {
    const { result } = assemble(runs({
      'payment-button/default': b => ({
        ...b,
        attempt: { ...b.attempt!, prepareFailure: { code: 'TARGET_MISSING', message: 'Stable targets missing: payment-button.' } },
        checks: [
          { checkType: 'AXE', status: 'NOT_RUN', error: { code: 'TARGET_MISSING', message: 'Stable targets missing: payment-button.' } },
          { checkType: 'KEYBOARD_SCENARIO', scenarioId: 'payment-button-keyboard-activation', status: 'NOT_RUN',
            error: { code: 'SKIPPED_AFTER_FAILURE', message: 'Skipped.' } },
        ],
      }),
    }));
    assert.equal(result.runStatus, 'INCOMPLETE');
    const target = statusOf({ result, withheld: [] }, 'payment-button/default');
    assert.equal(target.status, 'TARGET_MISSING');
    assert.equal(target.error!.code, 'TARGET_MISSING');
    assert.deepEqual(target.checks.map(c => c.status), ['NOT_RUN', 'NOT_RUN']);
  });

  test('a check execution error: EXECUTION_ERROR target and ERROR run, no finding', () => {
    const { result } = assemble(runs({
      'legacy-debt/default': b => ({ ...b, checks: [{ checkType: 'AXE', status: 'ERROR', error: { code: 'CHECK_TIMEOUT', message: 'The check did not finish within 60000 ms.' } }] }),
    }));
    assert.equal(result.runStatus, 'ERROR');
    const target = statusOf({ result, withheld: [] }, 'legacy-debt/default');
    assert.equal(target.status, 'EXECUTION_ERROR');
    assert.deepEqual(target.error, { code: 'CHECK_TIMEOUT', message: 'The check did not finish within 60000 ms.' });
    assert.deepEqual(result.findings, []);
  });

  test('FAILED then ERROR on one target: EXECUTION_ERROR, finding withheld and returned for provenance', () => {
    const finding = axeFinding('payment-button', 'default', 'button-name', 'payment-button');
    const { result, withheld } = assemble(runs({
      'payment-button/default': b => ({ ...b, checks: [
        { checkType: 'AXE', status: 'FAILED', findings: [finding] },
        { checkType: 'KEYBOARD_SCENARIO', scenarioId: 'payment-button-keyboard-activation', status: 'ERROR',
          error: { code: 'PAGE_CRASHED', message: 'The page is crashed.' } },
      ] }),
    }));
    assert.equal(result.runStatus, 'ERROR');
    const target = statusOf({ result, withheld }, 'payment-button/default');
    assert.equal(target.status, 'EXECUTION_ERROR');
    assert.deepEqual(target.checks.map(c => c.status), ['FAILED', 'ERROR']);
    assert.deepEqual(result.findings, []);
    assert.deepEqual(withheld, [{
      componentId: 'payment-button', stateId: 'default', checkType: 'AXE', ruleId: 'button-name',
      targetMapping: 'DECLARED', stableTargetId: 'payment-button', occurrence: 1, targetStatus: 'EXECUTION_ERROR',
      evidenceRefs: ['evidence/payment-button/default/axe.json'],
    }]);
  });

  test('a state that was not attempted is NOT_RUN without timestamps', () => {
    const { result } = assemble(runs({
      'legacy-debt/default': b => ({ ...b, attempt: null, notRunReason: { code: 'NOT_IN_SELF_TEST_SCOPE', message: 'Out of scope.' },
        checks: [{ checkType: 'AXE', status: 'NOT_RUN', error: { code: 'NOT_IN_SELF_TEST_SCOPE', message: 'Out of scope.' } }] }),
    }));
    const target = statusOf({ result, withheld: [] }, 'legacy-debt/default');
    assert.equal(target.status, 'NOT_RUN');
    assert.equal(target.startedAt, undefined);
    assert.equal(result.runStatus, 'INCOMPLETE');
  });

  test('inconsistent execution records are rejected before publication', () => {
    const cases: Array<[string, TargetRun[]]> = [
      ['missing record', runs().slice(1)],
      ['duplicate record', [...runs(), runs()[0]!]],
      ['missing check', runs({ 'payment-button/default': b => ({ ...b, checks: b.checks.slice(0, 1) }) })],
      ['duplicate check', runs({ 'email-field/default': b => ({ ...b, checks: [...b.checks, ...b.checks] }) })],
      ['undeclared check', runs({ 'email-field/default': b => ({ ...b, checks: [...b.checks,
        { checkType: 'KEYBOARD_SCENARIO', scenarioId: 'tooltip-keyboard-open', status: 'PASSED' } as CheckRun] }) })],
    ];
    for (const [name, targets] of cases) {
      assert.throws(() => assembleScanResult(input(targets)),
        (e: unknown) => e instanceof ConfigurationError && e.code === 'EXECUTION_RECORD_INCONSISTENT', name);
    }
  });

  test('runStatus derivation (provisional, open decision 10.4)', () => {
    assert.equal(deriveRunStatus(['COMPLETED', 'COMPLETED']), 'COMPLETE');
    assert.equal(deriveRunStatus(['COMPLETED', 'TARGET_MISSING']), 'INCOMPLETE');
    assert.equal(deriveRunStatus(['COMPLETED', 'NOT_RUN']), 'INCOMPLETE');
    assert.equal(deriveRunStatus(['TARGET_MISSING', 'EXECUTION_ERROR']), 'ERROR');
  });

  test('CHECK_TIMEOUT and the other scanner error codes are accepted by the contract', () => {
    for (const code of ['CHECK_TIMEOUT', 'CHECK_EXCEPTION', 'PAGE_CRASHED', 'STATE_NOT_REACHED', 'NAVIGATION_FAILED', 'READINESS_TIMEOUT']) {
      assemble(runs({ 'email-field/default': b => ({ ...b, checks: [{ checkType: 'AXE', status: 'ERROR', error: { code, message: 'x' } }] }) }));
    }
  });
});

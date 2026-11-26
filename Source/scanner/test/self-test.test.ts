// Self-test command units (no browser): suite ids, the run context, the per-state plan, evaluation against the
// manifest expectations, the repeatability projection, and the canonical refusal of a dirty trusted tree.
// Also the fail-closed scan cases that exit 1 before any browser runs.
import { after, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { assembleScanResult, requiredChecks } from '../src/assemble.ts';
import type { ScanResult, TargetRun } from '../src/assemble.ts';
import { formatError, runScan } from '../src/cli.ts';
import { validateScanResult } from '../src/contract.ts';
import { ConfigurationError } from '../src/errors.ts';
import type { SelfTest } from '../src/manifest.ts';
import { CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, MARKER_CONTENT, MARKER_FILE, PROVENANCE_FILE } from '../src/output.ts';
import { normalizedProjection } from '../src/projection.ts';
import type { TrustedTreeState } from '../src/provenance.ts';
import {
  assertSharedResourcesHealthy, childDirHoldsOnlyMarker, classifyChildError, evaluateSelfTest, fatalChildError, loadSelfTestContext,
  newSuiteId, NOT_IN_SELF_TEST_SCOPE,
  parseSelfTestArgs, RECOVERABLE_CHILD_ERROR_CODES, REPORT_FILE, runSelfTest, selfTestPlan, SELF_TESTS_DIR, suiteExitCode,
} from '../src/self-test.ts';
import { startStaticServer } from '../src/server.ts';
import { axeFinding, CONTEXT, input, keyboardFinding, manifest, manifestSha256, runs } from './synthetic.ts';

const CLI = fileURLToPath(new URL('../src/cli.ts', import.meta.url));
const NEVER_READY = fileURLToPath(new URL('./fixtures/pages/never-ready/', import.meta.url));
const temps: string[] = [];
after(() => {
  for (const dir of temps) rmSync(dir, { recursive: true, force: true });
});
function tempDir(): string {
  const dir = mkdtempSync(join(tmpdir(), 'inclusiveci-self-test-unit-'));
  temps.push(dir);
  return dir;
}
const selfTest = (id: string): SelfTest => manifest.selfTests.find(s => s.selfTestId === id)!;
const DIRTY: TrustedTreeState = { revision: 'c'.repeat(40), clean: false, problems: ['changed (M): Source/scanner/src/cli.ts'] };

async function rejectsCode(promise: Promise<unknown>, code: string): Promise<void> {
  await assert.rejects(promise, (error: unknown) => {
    assert.ok(error instanceof ConfigurationError, String(error));
    assert.equal(error.code, code, error.message);
    return true;
  });
}

/** A synthetic execution record set shaped like a self-test run: out-of-scope states NOT_RUN. */
function selfTestResult(st: SelfTest, overrides: Record<string, (base: TargetRun) => TargetRun> = {}): ScanResult {
  const plan = selfTestPlan(st);
  const targets = runs(overrides).map(run => {
    const component = manifest.components.find(c => c.componentId === run.componentId)!;
    const state = component.states.find(s => s.stateId === run.stateId)!;
    const decision = plan(component, state);
    if (decision.run) return run;
    return { componentId: run.componentId, stateId: run.stateId, attempt: null, notRunReason: decision.reason,
      checks: requiredChecks(state).map(c => ({ ...c, status: 'NOT_RUN' as const, error: decision.reason })) };
  });
  const { result } = assembleScanResult(input(targets));
  assert.deepEqual(validateScanResult(result, manifest, manifestSha256, { canonical: false }), { valid: true, errors: [] });
  return result;
}

describe('suite id, arguments, and context', () => {
  test('suite ids are a UTC timestamp plus a random suffix, lowercase letters, digits, and hyphens only', () => {
    assert.equal(newSuiteId(new Date('2026-03-04T05:06:07.089Z'), 'abcdef01'), '20260304-050607-089-abcdef01');
    const a = newSuiteId();
    const b = newSuiteId();
    assert.match(a, /^[0-9]{8}-[0-9]{6}-[0-9]{3}-[0-9a-f]{8}$/);
    assert.notEqual(a, b);
  });
  test('arguments: --out, --diagnostic, --commit; unknown flags and positionals are rejected', () => {
    assert.deepEqual(parseSelfTestArgs(['--diagnostic', '--out', 'o', '--commit', 'a'.repeat(40)]),
      { out: 'o', diagnostic: true, commit: 'a'.repeat(40) });
    for (const argv of [['--x'], ['extra']]) {
      assert.throws(() => parseSelfTestArgs(argv), (e: unknown) => e instanceof ConfigurationError && e.code === 'USAGE');
    }
  });
  test('the context is the scanner-owned fixture with baseSha and headSha set to the built commit', () => {
    const context = loadSelfTestContext('1'.repeat(40));
    assert.equal(context.comparison.baseSha, '1'.repeat(40));
    assert.equal(context.comparison.headSha, '1'.repeat(40));
    assert.equal(context.side, 'HEAD');
  });
});

describe('per-state plan', () => {
  test('scoped states run at the self-test url; others are NOT_RUN with NOT_IN_SELF_TEST_SCOPE', () => {
    const plan = selfTestPlan(selfTest('button-name-and-legacy'));
    const pb = manifest.components.find(c => c.componentId === 'payment-button')!;
    const ht = manifest.components.find(c => c.componentId === 'help-tooltip')!;
    assert.deepEqual(plan(pb, pb.states[0]!), { run: true, route: '/?fixture=button-name&legacy=1' });
    const out = plan(ht, ht.states[1]!);
    assert.equal(out.run, false);
    assert.equal(!out.run && out.reason.code, NOT_IN_SELF_TEST_SCOPE);
  });
});

describe('evaluation against manifest expectations', () => {
  test('baseline passes with every scoped state COMPLETED and no findings; the result is INCOMPLETE', () => {
    const result = selfTestResult(selfTest('baseline'));
    assert.equal(result.runStatus, 'INCOMPLETE');
    assert.deepEqual(evaluateSelfTest(selfTest('baseline'), result), { passed: true, reasons: [], additionalFindings: [] });
  });
  test('baseline fails on any other finding (expectNoOtherFindings: true)', () => {
    const result = selfTestResult(selfTest('baseline'), {
      'help-tooltip/tooltip-open': b => ({ ...b, checks: b.checks.map(c => c.checkType === 'AXE'
        ? { ...c, status: 'FAILED' as const, findings: [axeFinding('help-tooltip', 'tooltip-open', 'aria-tooltip-name', 'tooltip-trigger')] } : c) }),
    });
    const evaluation = evaluateSelfTest(selfTest('baseline'), result);
    assert.equal(evaluation.passed, false);
    assert.match(evaluation.reasons.join('\n'), /expectNoOtherFindings/);
    assert.equal(evaluation.additionalFindings[0]?.ruleId, 'aria-tooltip-name');
  });
  test('a missing expected finding fails; extra findings are recorded when expectNoOtherFindings is false', () => {
    assert.match(evaluateSelfTest(selfTest('button-name'), selfTestResult(selfTest('button-name'))).reasons.join('\n'),
      /expected finding missing: AXE_RULE payment-button\/default button-name on payment-button/);
    const result = selfTestResult(selfTest('button-name'), {
      'payment-button/default': b => ({ ...b, checks: b.checks.map(c => c.checkType === 'AXE' ? { ...c, status: 'FAILED' as const,
        findings: [axeFinding('payment-button', 'default', 'button-name', 'payment-button'), axeFinding('payment-button', 'default', 'color-contrast', 'payment-status')] } : c) }),
    });
    const evaluation = evaluateSelfTest(selfTest('button-name'), result);
    assert.equal(evaluation.passed, true, evaluation.reasons.join('\n'));
    assert.deepEqual(evaluation.additionalFindings.map(f => f.ruleId), ['color-contrast']);
  });
  test('a keyboard expectation matches the scenario finding', () => {
    const result = selfTestResult(selfTest('tooltip-keyboard'), {
      'help-tooltip/tooltip-open': b => ({ ...b, checks: b.checks.map(c => c.checkType === 'KEYBOARD_SCENARIO'
        ? { ...c, status: 'FAILED' as const, findings: [keyboardFinding('help-tooltip', 'tooltip-open', 'tooltip-keyboard-open', 'tooltip-trigger')] } : c) }),
    });
    assert.equal(evaluateSelfTest(selfTest('tooltip-keyboard'), result).passed, true);
  });
  test('missing-target requires TARGET_MISSING; COMPLETED with zero findings fails', () => {
    assert.match(evaluateSelfTest(selfTest('missing-target'), selfTestResult(selfTest('missing-target'))).reasons.join('\n'),
      /payment-button\/default is COMPLETED, expected TARGET_MISSING/);
    const result = selfTestResult(selfTest('missing-target'), {
      'payment-button/default': b => ({ ...b, attempt: { ...b.attempt!, prepareFailure: { code: 'TARGET_MISSING', message: 'gone' } },
        checks: b.checks.map(c => ({ ...c, status: 'NOT_RUN' as const, error: { code: 'TARGET_MISSING', message: 'gone' } })) }),
    });
    assert.equal(evaluateSelfTest(selfTest('missing-target'), result).passed, true);
  });
  test('an execution error in scope fails the self-test', () => {
    const result = selfTestResult(selfTest('wrapper'), {
      'payment-button/default': b => ({ ...b, checks: b.checks.map(c => c.checkType === 'AXE'
        ? { ...c, status: 'ERROR' as const, error: { code: 'CHECK_EXCEPTION', message: 'x' } } : c) }),
    });
    const evaluation = evaluateSelfTest(selfTest('wrapper'), result);
    assert.equal(evaluation.passed, false);
    assert.match(evaluation.reasons.join('\n'), /EXECUTION_ERROR \(CHECK_EXCEPTION\)/);
    assert.match(evaluation.reasons.join('\n'), /runStatus is ERROR/);
  });
});

describe('child error classification and suite exit codes (tasks 6.1, 6.2)', () => {
  test('RESULT_INVALID is the only recoverable code, with a bounded reason', () => {
    const invalid = classifyChildError(new ConfigurationError('RESULT_INVALID', 'The assembled scan result failed contract validation; nothing was published.',
      Array.from({ length: 30 }, (_, i) => `semantic X${i} at /targets/${i}: ${'m'.repeat(500)}`)));
    assert.ok(invalid.recoverable);
    assert.equal(invalid.errorCode, 'RESULT_INVALID');
    assert.ok(invalid.reason.length <= 1000);
    assert.match(invalid.reason, /^The assembled scan result failed contract validation/);
    assert.deepEqual(RECOVERABLE_CHILD_ERROR_CODES, ['RESULT_INVALID']);
  });
  test('plain errors are fatal and are rethrown as CHILD_UNEXPECTED_ERROR (task 6.2)', () => {
    for (const error of [new Error('boom'), new TypeError(`boom at ${tmpdir()}/x.ts`), 'a string', undefined]) {
      assert.deepEqual(classifyChildError(error), { recoverable: false }, String(error));
      const fatal = fatalChildError(error, 'baseline');
      assert.equal(fatal.code, 'CHILD_UNEXPECTED_ERROR');
      assert.match(formatError(fatal), /^inclusiveci-scanner: CHILD_UNEXPECTED_ERROR: Unexpected (Type)?Error while running self-test baseline/);
    }
    const kept = new ConfigurationError('EVIDENCE_REF_INVALID', 'x');
    assert.equal(fatalChildError(kept, 'baseline'), kept, 'a ConfigurationError keeps its code');
  });
  test('every other ConfigurationError, including an unknown code, is fatal', () => {
    for (const code of ['OUTPUT_DIR_NOT_OWNED', 'OUTPUT_DIR_LOCKED', 'OUTPUT_WRITE_FAILED', 'EVIDENCE_REF_INVALID', 'EVIDENCE_PATH_INVALID',
      'CANONICAL_RESULT_PRESENT', 'OUTPUT_MODE_MISMATCH', 'TRUSTED_TREE_CHANGED', 'DIST_MODIFIED', 'AXE_VERSION_MISMATCH',
      'BROWSER_LAUNCH_FAILED', 'SHARED_BROWSER_DISCONNECTED', 'SHARED_SERVER_UNAVAILABLE', 'INTERRUPTED',
      'CHILD_UNEXPECTED_ERROR', 'CHILD_CLEANUP_FAILED', 'CHILD_OUTPUT_NOT_CLEAN', 'SOME_UNKNOWN_CODE', 'result_invalid']) {
      assert.deepEqual(classifyChildError(new ConfigurationError(code, 'x')), { recoverable: false }, code);
    }
  });
  test('a child directory is clean only when it holds exactly the ownership marker as a regular file', () => {
    const dir = tempDir();
    assert.equal(childDirHoldsOnlyMarker(dir), false, 'empty');
    writeFileSync(join(dir, MARKER_FILE), MARKER_CONTENT);
    assert.equal(childDirHoldsOnlyMarker(dir), true);
    writeFileSync(join(dir, 'stray.txt'), 'x');
    assert.equal(childDirHoldsOnlyMarker(dir), false, 'extra file');
    const asDir = tempDir();
    mkdirSync(join(asDir, MARKER_FILE));
    assert.equal(childDirHoldsOnlyMarker(asDir), false, 'marker is a directory');
    assert.equal(childDirHoldsOnlyMarker(join(dir, 'missing')), false, 'missing directory');
  });
  test('exit codes: 0 all PASSED, 2 expectation failures only, 3 any SCANNER_ERROR', () => {
    assert.equal(suiteExitCode(['PASSED', 'PASSED']), 0);
    assert.equal(suiteExitCode(['PASSED', 'EXPECTATION_FAILED']), 2);
    assert.equal(suiteExitCode(['EXPECTATION_FAILED', 'SCANNER_ERROR', 'PASSED']), 3);
    assert.equal(suiteExitCode(['SCANNER_ERROR']), 3);
  });
  test('shared resources: a disconnected browser or a server that no longer serves index.html is fatal', async () => {
    const root = tempDir();
    writeFileSync(join(root, 'index.html'), '<!doctype html><title>x</title>');
    const server = await startStaticServer(root);
    try {
      await assertSharedResourcesHealthy(() => true, server.url);
      await rejectsCode(assertSharedResourcesHealthy(() => false, server.url), 'SHARED_BROWSER_DISCONNECTED');
    } finally {
      await server.close();
    }
    await rejectsCode(assertSharedResourcesHealthy(() => true, server.url), 'SHARED_SERVER_UNAVAILABLE');
    const empty = await startStaticServer(tempDir());
    try {
      await rejectsCode(assertSharedResourcesHealthy(() => true, empty.url), 'SHARED_SERVER_UNAVAILABLE');
    } finally {
      await empty.close();
    }
  });
});

describe('repeatability projection', () => {
  test('excludes timestamps, messages, selectors, and evidenceRefs; keeps identity and status', () => {
    const make = (message: string, seconds: number) => {
      const { result } = assembleScanResult({ ...input(runs({
        'payment-button/default': b => ({ ...b, checks: b.checks.map(c => c.checkType === 'AXE' ? { ...c, status: 'FAILED' as const,
          findings: [{ ...axeFinding('payment-button', 'default', 'button-name', 'payment-button'), message, selector: `#${message}` }] } : c) }),
      })), completedAt: new Date(Date.parse('2026-01-01T00:00:00.000Z') + seconds * 1000).toISOString() });
      return result;
    };
    assert.deepEqual(normalizedProjection(make('a', 2000)), normalizedProjection(make('b', 3000)));
    const other = make('a', 2000);
    other.targets[0]!.status = 'EXECUTION_ERROR';
    assert.notDeepEqual(normalizedProjection(other), normalizedProjection(make('a', 2000)));
  });
});

describe('canonical mode refuses a dirty trusted tree', () => {
  test('canonical self-test exits before creating anything: no suite, no report', async () => {
    const out = join(tempDir(), 'out');
    await rejectsCode(runSelfTest({ out, diagnostic: false }, undefined, { inspectTree: () => DIRTY }), 'CANONICAL_PRECONDITION_FAILED');
    assert.equal(existsSync(out), false);
  });
  test('canonical scan writes no result or provenance', async () => {
    const out = tempDir();
    const context = join(tempDir(), 'context.json');
    writeFileSync(context, JSON.stringify(CONTEXT));
    await rejectsCode(runScan({ context, out, diagnostic: false, appInput: { kind: 'scanner-build' } }, undefined,
      { inspectTree: () => DIRTY }), 'CANONICAL_PRECONDITION_FAILED');
    for (const name of [CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE]) assert.equal(existsSync(join(out, name)), false, name);
  });
  test('the self-test output layout constants', () => {
    assert.equal(SELF_TESTS_DIR, 'self-tests');
    assert.equal(REPORT_FILE, 'report.json');
  });
});

describe('fail-closed scans that exit 1 with no result file', () => {
  const contextWith = (headSha: string): string => {
    const path = join(tempDir(), 'context.json');
    writeFileSync(path, JSON.stringify({ ...CONTEXT, comparison: { ...CONTEXT.comparison, headSha } }));
    return path;
  };
  const noResult = (out: string): void => {
    for (const name of [CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE, 'evidence']) assert.equal(existsSync(join(out, name)), false, name);
  };
  const cli = (args: string[], env: NodeJS.ProcessEnv = process.env) =>
    spawnSync(process.execPath, [CLI, ...args], { encoding: 'utf8', timeout: 120_000, env });

  test('a nonexistent commit gives COMMIT_NOT_FOUND', () => {
    const out = tempDir();
    const run = cli(['scan', '--context', contextWith('0'.repeat(40)), '--out', out, '--diagnostic']);
    assert.equal(run.status, 1, run.stderr);
    assert.match(run.stderr, /COMMIT_NOT_FOUND/);
    noResult(out);
  });
  test('a missing --app-dist gives APP_DIST_MISSING', () => {
    const out = tempDir();
    const run = cli(['scan', '--context', contextWith('b'.repeat(40)), '--out', out, '--diagnostic', '--app-dist', join(tempDir(), 'missing')]);
    assert.equal(run.status, 1, run.stderr);
    assert.match(run.stderr, /APP_DIST_MISSING/);
    noResult(out);
  });
  test('a failed browser launch gives BROWSER_LAUNCH_FAILED', () => {
    const out = tempDir();
    const run = cli(['scan', '--context', contextWith('b'.repeat(40)), '--out', out, '--diagnostic', '--app-dist', NEVER_READY],
      { ...process.env, PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH: join(tempDir(), 'no-such-chrome') });
    assert.equal(run.status, 1, run.stderr);
    assert.match(run.stderr, /BROWSER_LAUNCH_FAILED/);
    noResult(out);
  });
  test('a failed candidate build gives BUILD_FAILED', async () => {
    // A temporary repository whose application.path build script exits 3 (no dependencies, so npm ci runs offline).
    const repo = tempDir();
    const app = join(repo, ...manifest.application.path.split('/'));
    mkdirSync(app, { recursive: true });
    writeFileSync(join(app, 'package.json'), JSON.stringify({ name: 'demo', version: '1.0.0', private: true, scripts: { build: 'node -e "process.exit(3)"' } }));
    writeFileSync(join(app, 'package-lock.json'), JSON.stringify({ name: 'demo', version: '1.0.0', lockfileVersion: 3, requires: true, packages: { '': { name: 'demo', version: '1.0.0' } } }));
    const git = (args: string[]) => execFileSync('git', args, { cwd: repo, encoding: 'utf8', env: { PATH: process.env.PATH ?? '', HOME: repo } }).trim();
    git(['init', '-q']);
    git(['add', '.']);
    git(['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', 'commit', '-q', '-m', 'init']);
    const out = tempDir();
    await rejectsCode(runScan({ context: contextWith(git(['rev-parse', 'HEAD'])), out, diagnostic: true, appInput: { kind: 'scanner-build' } },
      undefined, { repoRoot: repo, inspectTree: () => ({ revision: 'c'.repeat(40), clean: true, problems: [] }) }), 'BUILD_FAILED');
    noResult(out);
    assert.deepEqual(readdirSync(out).sort(), ['.inclusiveci-output']);
  });
});

// End-to-end, diagnostic mode, real Chromium against the real harness built by src/build.ts from HEAD:
// the manifest self-tests (self-test command), route scans, repeatability, and fail-closed cases.
// Every scan and suite uses its own fresh temporary output directory. Expectations come from the trusted manifest.
// Runs `npm ci` for the harness from a fresh npm cache (network access to the npm registry is required).
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { lstatSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { ScanResult } from '../src/assemble.ts';
import { buildCandidate } from '../src/build.ts';
import type { CandidateBuild } from '../src/build.ts';
import { executeAndPublish, runScan } from '../src/cli.ts';
import type { ExecuteAndPublishInput, ScanArgs } from '../src/cli.ts';
import { validateScanResult } from '../src/contract.ts';
import { DEFAULT_REGISTRIES } from '../src/default-registries.ts';
import { ConfigurationError } from '../src/errors.ts';
import { loadTrustedManifest } from '../src/manifest.ts';
import { DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE } from '../src/output.ts';
import { normalizedProjection } from '../src/projection.ts';
import { findRepositoryRoot, gitEnv, inspectTrustedTree, installedPackageVersion } from '../src/provenance.ts';
import type { Provenance } from '../src/provenance.ts';
import type { KeyboardScenario, Registries } from '../src/registry.ts';
import { REPORT_FILE, runSelfTest, SELF_TESTS_DIR } from '../src/self-test.ts';
import type { EvaluatedSelfTestEntry, SelfTestReport, SelfTestReportEntry } from '../src/self-test.ts';
import { startStaticServer } from '../src/server.ts';
import { CONTEXT } from './synthetic.ts';

const { manifest, sha256: manifestSha256 } = loadTrustedManifest();
const repoRoot = findRepositoryRoot();
const headSha = execFileSync('git', ['rev-parse', '--verify', 'HEAD^{commit}'], { cwd: repoRoot, encoding: 'utf8', env: gitEnv() }).trim();
const NEVER_READY = fileURLToPath(new URL('./fixtures/pages/never-ready/', import.meta.url));
const temps: string[] = [];
const tempDir = (): string => {
  const dir = mkdtempSync(join(tmpdir(), 'inclusiveci-e2e-'));
  temps.push(dir);
  return dir;
};
const log = (line: string): void => console.log(`  scanner: ${line}`);

let build: CandidateBuild;
before(async () => {
  build = await buildCandidate({ repoRoot, commitSha: headSha, applicationPath: manifest.application.path });
  console.log(`measured: commit=${headSha} treeId=${build.treeId} distTreeHash=${build.distTreeHash}`);
});
after(async () => {
  await build?.cleanup();
  for (const dir of temps) rmSync(dir, { recursive: true, force: true });
});

/** The shared build handed to the self-test runner; its cleanup stays with this file. */
const sharedBuild = async (): Promise<CandidateBuild> => ({ ...build, cleanup: async () => undefined });

function snapshot(dir: string, prefix = ''): Record<string, string> {
  const out: Record<string, string> = {};
  for (const name of readdirSync(dir).sort()) {
    const path = join(dir, name);
    const rel = `${prefix}${name}`;
    if (lstatSync(path).isDirectory()) Object.assign(out, { [`${rel}/`]: 'dir' }, snapshot(path, `${rel}/`));
    else out[rel] = readFileSync(path).toString('base64');
  }
  return out;
}

function contextFile(): string {
  const path = join(tempDir(), 'context.json');
  writeFileSync(path, JSON.stringify({ ...CONTEXT, comparison: { ...CONTEXT.comparison, headSha } }));
  return path;
}

/** Runs one diagnostic scan into a fresh output directory and reads back the validated result. */
async function scan(appInput: ScanArgs['appInput'], registries?: Registries): Promise<{ exitCode: number; result: ScanResult; provenance: Provenance }> {
  const out = join(tempDir(), 'out');
  const summary = await runScan({ context: contextFile(), out, diagnostic: true, appInput }, log,
    { inspectTree: inspectTrustedTree, ...(registries !== undefined ? { registries } : {}) });
  assert.equal(summary.resultFile, DIAGNOSTIC_RESULT_FILE);
  const result = JSON.parse(readFileSync(join(summary.outDir, DIAGNOSTIC_RESULT_FILE), 'utf8')) as ScanResult;
  const provenance = JSON.parse(readFileSync(join(summary.outDir, PROVENANCE_FILE), 'utf8')) as Provenance;
  assert.deepEqual(validateScanResult(result, manifest, manifestSha256, { canonical: false }), { valid: true, errors: [] });
  assert.equal(result.manifest.sha256, '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac');
  assert.equal(result.toolchain.node, process.versions.node);
  assert.equal(result.toolchain.playwright, installedPackageVersion('playwright'));
  assert.equal(result.toolchain.axeCore, installedPackageVersion('axe-core'));
  assert.match(result.toolchain.browser.version, /^\d+\.\d+\.\d+\.\d+$/);
  assert.equal(result.scanner.revision, headSha);
  assert.equal(result.commitSha, headSha);
  assert.ok(Date.parse(result.startedAt) <= Date.parse(result.completedAt));
  assert.equal(summary.exitCode, result.runStatus === 'COMPLETE' ? 0 : 2);
  return { exitCode: summary.exitCode, result, provenance };
}

/** Asserts that a report entry was evaluated (not SCANNER_ERROR) and narrows its type. */
function evaluated(entry: SelfTestReportEntry): EvaluatedSelfTestEntry {
  assert.notEqual(entry.outcome, 'SCANNER_ERROR', `${entry.selfTestId}: ${JSON.stringify(entry)}`);
  return entry as EvaluatedSelfTestEntry;
}

const summarize = (r: ScanResult) => ({
  runStatus: r.runStatus,
  targets: r.targets.map(t => `${t.componentId}/${t.stateId}=${t.status}${t.error ? `(${t.error.code})` : ''} [${t.checks.map(c => `${c.scenarioId ?? c.checkType}:${c.status}${c.error ? `(${c.error.code})` : ''}`).join(', ')}]`),
  findings: r.findings.map(f => `${f.findingType} ${f.componentId}/${f.stateId} ${f.findingType === 'AXE_RULE' ? f.ruleId : f.scenarioId} ${f.targetMapping}:${f.targetMapping === 'DECLARED' ? f.stableTargetId : f.selector} #${f.occurrence} ${f.impact}`),
});

describe('self-test suite (manifest selfTests)', () => {
  const out = join(tmpdir(), `inclusiveci-e2e-suites-${process.pid}`);
  temps.push(out);
  let first: { suiteDir: string; report: SelfTestReport; exitCode: number };

  test('all manifest self-tests pass, each in its own verified, scanner-owned directory', async () => {
    first = await runSelfTest({ out, diagnostic: true }, log, { inspectTree: inspectTrustedTree, build: sharedBuild });
    const { report } = first;
    for (const entry of report.selfTests) console.log(`observed: self-test ${JSON.stringify(entry)}`);
    console.log(`observed: suite ${JSON.stringify({ ...report, selfTests: undefined })}`);
    assert.equal(first.exitCode, 0, JSON.stringify(report.selfTests.filter(e => !e.passed)));
    assert.equal(report.passed, true);
    assert.deepEqual(report.selfTests.map(e => e.selfTestId), manifest.selfTests.map(s => s.selfTestId));
    assert.deepEqual(report.selfTests.map(e => e.outcome), manifest.selfTests.map(() => 'PASSED'));
    assert.deepEqual(report.totals, { selfTests: 9, passed: 9, failed: 0, expectationFailed: 0, scannerErrors: 0 });
    assert.equal(report.mode, 'diagnostic');
    assert.equal(report.candidate.commitSha, headSha);
    assert.equal(report.candidate.distTreeHash, build.distTreeHash);
    let digestCount = 0;
    for (const raw of report.selfTests) {
      const entry = evaluated(raw);
      assert.equal(entry.evidence.verified, true, entry.selfTestId);
      assert.equal(entry.evidence.resultValid, true, entry.selfTestId);
      const dir = join(first.suiteDir, entry.selfTestId);
      assert.ok(lstatSync(join(dir, '.inclusiveci-output')).isFile());
      assert.throws(() => lstatSync(join(dir, '.inclusiveci-lock')), 'child lock released');
      // The persisted digests in the child's provenance.json equal the sha256 of the bytes on disk.
      const prov = JSON.parse(readFileSync(join(dir, PROVENANCE_FILE), 'utf8')) as Provenance;
      assert.equal(prov.provenanceVersion, '1.1.0');
      assert.deepEqual(prov.evidenceDigests.map(d => d.path), prov.evidenceFiles);
      digestCount += prov.evidenceDigests.length;
      for (const d of prov.evidenceDigests) {
        assert.equal(createHash('sha256').update(readFileSync(join(dir, ...d.path.split('/')))).digest('hex'), d.sha256, d.path);
      }
      assert.deepEqual(entry.evidence.files, prov.evidenceDigests);
    }
    // missing-target writes no evidence (its scoped state is TARGET_MISSING); the suite as a whole does.
    assert.ok(digestCount > 0);
    assert.throws(() => lstatSync(join(first.suiteDir, '.inclusiveci-lock')), 'suite lock released');
    const report2 = JSON.parse(readFileSync(join(first.suiteDir, REPORT_FILE), 'utf8')) as SelfTestReport;
    assert.deepEqual(report2, report);
    const tooltip = evaluated(report.selfTests.find(e => e.selfTestId === 'tooltip-keyboard')!);
    assert.equal(tooltip.targets.find(t => t.componentId === 'help-tooltip' && t.stateId === 'tooltip-open')!.status, 'COMPLETED');
    assert.ok(tooltip.findings.some(f => f.findingType === 'KEYBOARD_SCENARIO' && f.scenarioId === 'tooltip-keyboard-open'));
    const missing = evaluated(report.selfTests.find(e => e.selfTestId === 'missing-target')!);
    assert.equal(missing.targets.find(t => t.componentId === 'payment-button' && t.stateId === 'default')!.status, 'TARGET_MISSING');
  });

  test('a forced failing self-test (tampered copy of the expectations) exits 2 with a truthful passed: false report; the earlier suite is untouched', async () => {
    assert.ok(first !== undefined, 'first suite ran');
    const before = snapshot(first.suiteDir);
    const tampered = structuredClone(manifest) as unknown as { selfTests: Array<Record<string, unknown>> };
    const wrapper = tampered.selfTests.find(s => s.selfTestId === 'wrapper')!;
    tampered.selfTests = [{ ...wrapper, expectedFindings: [
      { findingType: 'AXE_RULE', componentId: 'payment-button', stateId: 'default', ruleId: 'button-name', stableTargetId: 'payment-button' },
    ] }];
    const path = join(tempDir(), 'tampered-manifest.json');
    writeFileSync(path, `${JSON.stringify(tampered, null, 2)}\n`);
    const second = await runSelfTest({ out, diagnostic: true }, log,
      { inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: () => loadTrustedManifest({ path }) });
    console.log(`observed: forced failure ${JSON.stringify(second.report.selfTests)}`);
    assert.equal(second.exitCode, 2);
    assert.equal(second.report.passed, false);
    assert.deepEqual(second.report.totals, { selfTests: 1, passed: 0, failed: 1, expectationFailed: 1, scannerErrors: 0 });
    const entry = evaluated(second.report.selfTests[0]!);
    assert.equal(entry.outcome, 'EXPECTATION_FAILED');
    assert.match(entry.reasons.join('\n'), /expected finding missing: AXE_RULE payment-button\/default button-name/);
    assert.equal(entry.evidence.verified, true);
    assert.deepEqual(JSON.parse(readFileSync(join(second.suiteDir, REPORT_FILE), 'utf8')), second.report);
    assert.notEqual(second.suiteDir, first.suiteDir);
    assert.deepEqual(snapshot(first.suiteDir), before, 'the earlier suite directory is byte-identical');
    assert.equal(readdirSync(join(out, SELF_TESTS_DIR)).length, 2);
  });
});

describe('self-test child errors (tasks 6.1, 6.2)', () => {
  /** A validated manifest copy with only the listed self-tests (expectations unchanged). */
  const subsetManifest = (ids: string[]) => {
    const copy = structuredClone(manifest) as unknown as { selfTests: Array<{ selfTestId: string }> };
    copy.selfTests = copy.selfTests.filter(s => ids.includes(s.selfTestId));
    const path = join(tempDir(), 'subset-manifest.json');
    writeFileSync(path, `${JSON.stringify(copy, null, 2)}\n`);
    return () => loadTrustedManifest({ path });
  };
  const childListing = (dir: string) => readdirSync(dir).sort();
  /** Runs the real scan but forces runStatus COMPLETE on a record with NOT_RUN targets: the real validator gives RESULT_INVALID. */
  const forceResultInvalid = (input: ExecuteAndPublishInput, beforePublish: () => void = () => undefined) => {
    const output = { ...input.output, publish: (p: Parameters<typeof input.output.publish>[0]) => {
      beforePublish();
      return input.output.publish({ ...p, result: { ...p.result, runStatus: 'COMPLETE' } });
    } };
    return executeAndPublish({ ...input, output });
  };
  /** A fatal suite: no report.json, suite and child locks released, only the first child directory with its marker. */
  const assertFatalSuite = (out: string, suiteId: string): void => {
    const suiteDir = join(out, SELF_TESTS_DIR, suiteId);
    assert.deepEqual(childListing(suiteDir), ['.inclusiveci-output', 'baseline'], 'no report.json, no suite lock, second child never ran');
    assert.deepEqual(childListing(join(suiteDir, 'baseline')).filter(n => n !== 'stray.txt'), ['.inclusiveci-output'], 'child lock released');
  };

  test('RESULT_INVALID is recoverable: SCANNER_ERROR entry, the other self-tests still run and pass, exit 3', async () => {
    const out = join(tempDir(), 'out');
    const summary = await runSelfTest({ out, diagnostic: true }, log, {
      inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: subsetManifest(['baseline', 'button-name', 'wrapper']),
      executeChild: async (input, selfTest) => selfTest.selfTestId === 'baseline' ? forceResultInvalid(input) : executeAndPublish(input),
    });
    console.log(`observed: recoverable ${JSON.stringify(summary.report.selfTests.map(e => e.outcome === 'SCANNER_ERROR'
      ? { id: e.selfTestId, outcome: e.outcome, errorCode: e.errorCode, reason: e.reason } : { id: e.selfTestId, outcome: e.outcome }))}`);
    assert.equal(summary.exitCode, 3);
    assert.equal(summary.report.passed, false);
    assert.deepEqual(summary.report.totals, { selfTests: 3, passed: 2, failed: 1, expectationFailed: 0, scannerErrors: 1 });
    const [baseline, buttonName, wrapper] = summary.report.selfTests;
    assert.deepEqual([baseline!.outcome, buttonName!.outcome, wrapper!.outcome], ['SCANNER_ERROR', 'PASSED', 'PASSED']);
    assert.ok(baseline!.outcome === 'SCANNER_ERROR');
    assert.equal(baseline!.errorCode, 'RESULT_INVALID');
    assert.equal(baseline!.passed, false);
    assert.ok(baseline!.reason.length > 0 && baseline!.reason.length <= 1000);
    assert.equal(baseline!.reason.includes(tmpdir()), false, 'no absolute paths');
    assert.match(baseline!.reason, /failed contract validation/);
    assert.equal('resultFile' in baseline!, false);
    assert.equal('findings' in baseline!, false);
    // Unpublished outputs removed, lock released: only the ownership marker remains.
    assert.deepEqual(childListing(join(summary.suiteDir, 'baseline')), ['.inclusiveci-output']);
    assert.equal(evaluated(buttonName!).evidence.verified, true);
    assert.equal(evaluated(wrapper!).evidence.verified, true);
    assert.deepEqual(JSON.parse(readFileSync(summary.reportFile, 'utf8')), summary.report);
    assert.throws(() => lstatSync(join(summary.suiteDir, '.inclusiveci-lock')), 'suite lock released');
  });

  test('an unexpected plain Error in a child is fatal: CHILD_UNEXPECTED_ERROR, no report.json, locks released (task 6.2)', async () => {
    const out = join(tempDir(), 'out');
    const suiteId = '20260101-000000-000-0000000c';
    await assert.rejects(runSelfTest({ out, diagnostic: true }, log, {
      inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: subsetManifest(['baseline', 'wrapper']), suiteId: () => suiteId,
      executeChild: async () => { throw new Error('injected plain error'); },
    }), (e: unknown) => e instanceof ConfigurationError && e.code === 'CHILD_UNEXPECTED_ERROR');
    assertFatalSuite(out, suiteId);
  });

  test('RESULT_INVALID whose child cleanup fails is fatal: CHILD_CLEANUP_FAILED, no report.json (task 6.2)', async () => {
    const out = join(tempDir(), 'out');
    const suiteId = '20260101-000000-000-0000000d';
    await assert.rejects(runSelfTest({ out, diagnostic: true }, log, {
      inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: subsetManifest(['baseline', 'wrapper']), suiteId: () => suiteId,
      executeChild: async (input, _selfTest, childCleanup) => {
        childCleanup.add(() => { throw new Error('injected cleanup failure'); });
        return forceResultInvalid(input);
      },
    }), (e: unknown) => e instanceof ConfigurationError && e.code === 'CHILD_CLEANUP_FAILED');
    assertFatalSuite(out, suiteId);
  });

  test('RESULT_INVALID that leaves files besides the marker is fatal: CHILD_OUTPUT_NOT_CLEAN, no report.json (task 6.2)', async () => {
    const out = join(tempDir(), 'out');
    const suiteId = '20260101-000000-000-0000000e';
    await assert.rejects(runSelfTest({ out, diagnostic: true }, log, {
      inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: subsetManifest(['baseline', 'wrapper']), suiteId: () => suiteId,
      executeChild: async input => forceResultInvalid(input, () => writeFileSync(join(input.output.outDir, 'stray.txt'), 'x')),
    }), (e: unknown) => e instanceof ConfigurationError && e.code === 'CHILD_OUTPUT_NOT_CLEAN');
    assertFatalSuite(out, suiteId);
    assert.ok(childListing(join(out, SELF_TESTS_DIR, suiteId, 'baseline')).includes('stray.txt'), 'the stray file is reported, not deleted');
  });

  test('a fatal evidence-integrity error in a child gives EVIDENCE_REF_INVALID and no report.json', async () => {
    const out = join(tempDir(), 'out');
    const suiteId = '20260101-000000-000-0000000a';
    await assert.rejects(runSelfTest({ out, diagnostic: true }, log, {
      inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: subsetManifest(['baseline', 'wrapper']), suiteId: () => suiteId,
      executeChild: async input => {
        // Overwrite one evidence file before publication: the real publish path rejects it.
        const output = { ...input.output, publish: (p: Parameters<typeof input.output.publish>[0]) => {
          const file = input.output.evidence.files()[0]!;
          writeFileSync(join(input.output.outDir, ...file.split('/')), '{"tampered":true}\n');
          return input.output.publish(p);
        } };
        return executeAndPublish({ ...input, output });
      },
    }), (e: unknown) => e instanceof ConfigurationError && e.code === 'EVIDENCE_REF_INVALID');
    const suiteDir = join(out, SELF_TESTS_DIR, suiteId);
    assert.deepEqual(childListing(suiteDir), ['.inclusiveci-output', 'baseline'], 'no report.json, no lock, second child never ran');
    assert.deepEqual(childListing(join(suiteDir, 'baseline')), ['.inclusiveci-output']);
  });

  test('a closed shared browser after RESULT_INVALID is fatal: SHARED_BROWSER_DISCONNECTED and no report.json', async () => {
    const out = join(tempDir(), 'out');
    const suiteId = '20260101-000000-000-0000000b';
    await assert.rejects(runSelfTest({ out, diagnostic: true }, log, {
      inspectTree: inspectTrustedTree, build: sharedBuild, loadManifest: subsetManifest(['baseline', 'wrapper']), suiteId: () => suiteId,
      executeChild: async input => {
        try {
          return await forceResultInvalid(input);
        } catch (error) {
          // RESULT_INVALID is the recoverable candidate; the closed browser must still make it fatal.
          assert.ok(error instanceof ConfigurationError && error.code === 'RESULT_INVALID', String(error));
          await input.launched.close();
          throw error;
        }
      },
    }), (e: unknown) => e instanceof ConfigurationError && e.code === 'SHARED_BROWSER_DISCONNECTED');
    assertFatalSuite(out, suiteId);
  });
});

describe('route scans of the build', () => {
  let scannerBuilt: ScanResult;

  test('a scanner-built route scan exits 0 with COMPLETE, 7 COMPLETED targets, keyboard PASSED, and only legacy-debt label', async () => {
    const { exitCode, result, provenance } = await scan({ kind: 'scanner-build' });
    scannerBuilt = result;
    console.log(`observed: route scan ${JSON.stringify(summarize(result))}`);
    console.log(`measured: toolchain=${JSON.stringify(result.toolchain)} build=${JSON.stringify(provenance.build)}`);
    assert.equal(exitCode, 0);
    assert.equal(result.runStatus, 'COMPLETE');
    assert.equal(result.targets.length, 7);
    assert.ok(result.targets.every(t => t.status === 'COMPLETED'));
    for (const t of result.targets) {
      for (const c of t.checks) {
        const isLegacyAxe = c.checkType === 'AXE' && t.componentId === 'legacy-debt' && t.stateId === 'default';
        assert.equal(c.status, isLegacyAxe ? 'FAILED' : 'PASSED', `${t.componentId}/${t.stateId} ${c.scenarioId ?? c.checkType}`);
      }
    }
    assert.deepEqual(result.findings.map(f => [f.findingType, f.componentId, f.stateId, f.findingType === 'AXE_RULE' ? f.ruleId : f.scenarioId,
      f.targetMapping === 'DECLARED' ? f.stableTargetId : null]), [['AXE_RULE', 'legacy-debt', 'default', 'label', 'legacy-input']]);
    assert.equal(provenance.build.kind, 'scanner-build');
    assert.ok(provenance.build.kind === 'scanner-build' && provenance.build.distTreeHashBefore === provenance.build.distTreeHashAfter);
    assert.ok(provenance.build.kind === 'scanner-build' && provenance.build.distTreeHashBefore === build.distTreeHash, 'same dist as the shared build');
  });

  test('two route scans of the same build have identical normalized projections', async () => {
    const a = await scan({ kind: 'app-dist', dir: build.distDir });
    const b = await scan({ kind: 'app-dist', dir: build.distDir });
    assert.deepEqual(normalizedProjection(b.result), normalizedProjection(a.result));
    if (scannerBuilt !== undefined) assert.deepEqual(normalizedProjection(a.result), normalizedProjection(scannerBuilt));
  });
});

describe('fail-closed route scans', () => {
  test('an unreachable --base-url gives exit 2, ERROR, and no COMPLETED target', async () => {
    const closed = await startStaticServer(NEVER_READY);
    const url = closed.url;
    await closed.close();
    const { exitCode, result } = await scan({ kind: 'base-url', url });
    console.log(`observed: unreachable ${JSON.stringify(summarize(result))}`);
    assert.equal(exitCode, 2);
    assert.equal(result.runStatus, 'ERROR');
    assert.ok(result.targets.every(t => t.status !== 'COMPLETED'));
    assert.ok(result.targets.every(t => t.error?.code === 'NAVIGATION_FAILED'));
    assert.deepEqual(result.findings, []);
  });

  test('the never-ready page gives READINESS_TIMEOUT on every target', async () => {
    const { exitCode, result } = await scan({ kind: 'app-dist', dir: NEVER_READY });
    console.log(`observed: never-ready ${JSON.stringify(summarize(result))}`);
    assert.equal(exitCode, 2);
    assert.equal(result.runStatus, 'ERROR');
    assert.ok(result.targets.every(t => t.status === 'EXECUTION_ERROR' && t.error?.code === 'READINESS_TIMEOUT'));
  });

  test('an injected scenario that throws gives check ERROR, target EXECUTION_ERROR, and run ERROR', async () => {
    const throwing: KeyboardScenario = { scenarioId: 'payment-button-keyboard-activation', description: 'injected: throws',
      run: async () => { throw new Error('injected'); } };
    const registries: Registries = { preparations: DEFAULT_REGISTRIES.preparations,
      scenarios: new Map([...DEFAULT_REGISTRIES.scenarios, [throwing.scenarioId, throwing]]) };
    const { exitCode, result } = await scan({ kind: 'app-dist', dir: build.distDir }, registries);
    console.log(`observed: throwing scenario ${JSON.stringify(summarize(result))}`);
    assert.equal(exitCode, 2);
    assert.equal(result.runStatus, 'ERROR');
    const target = result.targets.find(t => t.componentId === 'payment-button' && t.stateId === 'default')!;
    assert.equal(target.status, 'EXECUTION_ERROR');
    const check = target.checks.find(c => c.scenarioId === 'payment-button-keyboard-activation')!;
    assert.equal(check.status, 'ERROR');
    assert.equal(check.error?.code, 'CHECK_EXCEPTION');
    assert.equal(result.findings.some(f => f.componentId === 'payment-button'), false);
  });
});

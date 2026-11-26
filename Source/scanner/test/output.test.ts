// Unit tests for output: contract validation before publication, mode-specific file names, provenance.json with
// withheld diagnoses, atomic writes, evidence path safety, and removal of scanner-owned outputs. No browser.
// Output directories are temporary directories created here.
import { after, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { assembleScanResult } from '../src/assemble.ts';
import type { ScanResult, TargetRun } from '../src/assemble.ts';
import { CleanupStack } from '../src/cleanup.ts';
import { buildEffectiveConfiguration, configurationHash } from '../src/config.ts';
import { DEFAULT_REGISTRIES } from '../src/default-registries.ts';
import { ConfigurationError } from '../src/errors.ts';
import {
  atomicWriteFile, CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, EvidenceWriter, openOutputSession, prepareOutputDir,
  PROVENANCE_FILE, removeOwnedOutputs, TEMP_PREFIX,
} from '../src/output.ts';
import type { OutputSession } from '../src/output.ts';
import { findRepositoryRoot, SCANNER_ROOT } from '../src/provenance.ts';
import type { Provenance, WithheldDiagnosis } from '../src/provenance.ts';
import { axeFinding, input, manifest, manifestSha256, runs } from './synthetic.ts';

const repoRoot = findRepositoryRoot();
const temps: string[] = [];
after(() => {
  for (const dir of temps) rmSync(dir, { recursive: true, force: true });
});
function tempDir(): string {
  const dir = mkdtempSync(join(tmpdir(), 'inclusiveci-output-test-'));
  temps.push(dir);
  return dir;
}

const CANONICAL = { canonical: true, resultFileName: CANONICAL_RESULT_FILE } as const;
const DIAGNOSTIC = { canonical: false, resultFileName: DIAGNOSTIC_RESULT_FILE } as const;
const configuration = buildEffectiveConfiguration({ scannerVersion: '0.1.0', manifest, manifestSha256, registries: DEFAULT_REGISTRIES });

function provenance(mode: 'canonical' | 'diagnostic', withheld: WithheldDiagnosis[], evidenceFiles: string[]): Provenance {
  return {
    provenanceVersion: '1.0.0', mode, relaxedCanonicalPreconditions: [],
    scanner: { name: 'inclusiveci-scanner', version: '0.1.0', revision: 'c'.repeat(40), trustedTreeClean: true, trustedTreeProblems: [] },
    dependencies: { lockfileSha256: 'e'.repeat(64), installedTreeVerified: false, requirement: 'npm ci from committed lockfile in a trusted environment' },
    build: { kind: 'app-dist', commitSha: 'b'.repeat(40), applicationPath: manifest.application.path, distTreeHash: 'unverified' },
    npmVersion: '10.0.0', axeCoreVersionSource: 'testEngine', configuration, configurationHash: configurationHash(configuration),
    withheldDiagnoses: withheld, evidenceFiles,
  };
}

/** Opens a session, writes the evidence the records reference, assembles, and returns everything for publish. */
function scenario(targets: TargetRun[], evidence: Array<[string, string, string]>, outDir = tempDir()) {
  const stack = new CleanupStack();
  const session = openOutputSession(outDir, repoRoot, stack);
  for (const [c, s, f] of evidence) session.evidence.write(c, s, f, '{}\n');
  const { result, withheld } = assembleScanResult(input(targets));
  return { stack, session, result, withheld, outDir: session.outDir };
}
function publish(session: OutputSession, mode: typeof CANONICAL | typeof DIAGNOSTIC, result: ScanResult, withheld: WithheldDiagnosis[] = []) {
  return session.publish({
    mode, result, manifest, manifestSha256,
    provenance: provenance(mode.canonical ? 'canonical' : 'diagnostic', withheld, session.evidence.files()),
  });
}
const listing = (dir: string) => readdirSync(dir).sort();
const isCode = (code: string) => (e: unknown) => e instanceof ConfigurationError && e.code === code;

describe('publication', () => {
  test('canonical mode writes scan-result.json and provenance.json atomically, no temp files remain', async () => {
    const { stack, session, result, outDir } = scenario(runs(), []);
    assert.deepEqual(publish(session, CANONICAL, result), { resultFile: CANONICAL_RESULT_FILE });
    await stack.run();
    assert.deepEqual(listing(outDir), [PROVENANCE_FILE, CANONICAL_RESULT_FILE].sort());
    assert.deepEqual(JSON.parse(readFileSync(join(outDir, CANONICAL_RESULT_FILE), 'utf8')), result);
    assert.equal(JSON.parse(readFileSync(join(outDir, PROVENANCE_FILE), 'utf8')).mode, 'canonical');
  });

  test('diagnostic mode writes diagnostic-scan-result.json only; a stale scan-result.json is removed and never rewritten', async () => {
    const outDir = tempDir();
    writeFileSync(join(outDir, CANONICAL_RESULT_FILE), '{"stale":true}');
    const { stack, session, result } = scenario(runs(), [], outDir);
    assert.equal(existsSync(join(outDir, CANONICAL_RESULT_FILE)), false, 'stale canonical result removed at start');
    assert.deepEqual(publish(session, DIAGNOSTIC, result), { resultFile: DIAGNOSTIC_RESULT_FILE });
    await stack.run();
    assert.deepEqual(listing(outDir), [DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE].sort());
  });

  test('a diagnostic mode decision cannot be published under the canonical name', () => {
    const { session, result } = scenario(runs(), []);
    assert.throws(() => publish(session, { canonical: false, resultFileName: CANONICAL_RESULT_FILE } as never, result),
      isCode('OUTPUT_MODE_MISMATCH'));
    assert.deepEqual(listing(session.outDir), []);
  });

  test('a record with an executable override is rejected as canonical and accepted as diagnostic', () => {
    const { session, result } = scenario(runs(), []);
    const overridden = { ...result, toolchain: { ...result.toolchain, executableOverride: true } };
    assert.throws(() => publish(session, CANONICAL, overridden), (e: unknown) => isCode('RESULT_INVALID')(e)
      && (e as Error).message.includes('NON_CANONICAL_TOOLCHAIN'));
    assert.deepEqual(listing(session.outDir), []);
    publish(session, DIAGNOSTIC, overridden);
    assert.deepEqual(listing(session.outDir), [DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE].sort());
  });

  test('a record the validator rejects (forced COMPLETE with a missing target) leaves no result and no provenance', async () => {
    const targets = runs({ 'payment-button/default': b => ({ ...b,
      attempt: { ...b.attempt!, prepareFailure: { code: 'TARGET_MISSING', message: 'missing' } },
      checks: b.checks.map(c => ({ ...c, status: 'NOT_RUN', error: { code: 'TARGET_MISSING', message: 'missing' } }) as never) }) });
    const { stack, session, result, outDir } = scenario(targets, [['email-field', 'default', 'axe.json']]);
    assert.equal(result.runStatus, 'INCOMPLETE');
    const forced: ScanResult = { ...result, runStatus: 'COMPLETE' };
    assert.throws(() => publish(session, CANONICAL, forced), isCode('RESULT_INVALID'));
    assert.equal(existsSync(join(outDir, CANONICAL_RESULT_FILE)), false);
    assert.equal(existsSync(join(outDir, PROVENANCE_FILE)), false);
    // The failed run's cleanup (also what SIGINT/SIGTERM triggers) removes this run's evidence too.
    await stack.run();
    assert.deepEqual(listing(outDir), []);
  });

  test('withheld findings (FAILED then ERROR) are absent from findings and listed in provenance.json', () => {
    const targets = runs({ 'payment-button/default': b => ({ ...b, checks: [
      { checkType: 'AXE', status: 'FAILED', findings: [axeFinding('payment-button', 'default', 'button-name', 'payment-button')] },
      { checkType: 'KEYBOARD_SCENARIO', scenarioId: 'payment-button-keyboard-activation', status: 'ERROR',
        error: { code: 'CHECK_EXCEPTION', message: 'Unexpected Error during the check.' } },
    ] }) });
    const { session, result, withheld, outDir } = scenario(targets, [['payment-button', 'default', 'axe.json']]);
    assert.equal(result.runStatus, 'ERROR');
    publish(session, CANONICAL, result, withheld);
    const written = JSON.parse(readFileSync(join(outDir, CANONICAL_RESULT_FILE), 'utf8')) as ScanResult;
    assert.deepEqual(written.findings, []);
    const prov = JSON.parse(readFileSync(join(outDir, PROVENANCE_FILE), 'utf8')) as Provenance;
    assert.equal(prov.withheldDiagnoses.length, 1);
    assert.deepEqual([prov.withheldDiagnoses[0]!.checkType, prov.withheldDiagnoses[0]!.ruleId, prov.withheldDiagnoses[0]!.targetStatus],
      ['AXE', 'button-name', 'EXECUTION_ERROR']);
    assert.deepEqual(prov.evidenceFiles, ['evidence/payment-button/default/axe.json']);
  });

  test('every evidenceRef must be a file written by this run inside the output directory', () => {
    const targets = runs({ 'email-field/default': b => ({ ...b, checks: [
      { checkType: 'AXE', status: 'FAILED', findings: [axeFinding('email-field', 'default', 'label', 'email-input')] }] }) });
    // Not written by this run (file placed by someone else).
    const a = scenario(targets, []);
    mkdirSync(join(a.outDir, 'evidence', 'email-field', 'default'), { recursive: true });
    writeFileSync(join(a.outDir, 'evidence', 'email-field', 'default', 'axe.json'), '{}');
    assert.throws(() => publish(a.session, CANONICAL, a.result), isCode('EVIDENCE_REF_INVALID'));
    assert.equal(existsSync(join(a.outDir, CANONICAL_RESULT_FILE)), false);
    // Written, then deleted before publication.
    const b = scenario(targets, [['email-field', 'default', 'axe.json']]);
    rmSync(join(b.outDir, 'evidence', 'email-field', 'default', 'axe.json'));
    assert.throws(() => publish(b.session, CANONICAL, b.result), isCode('EVIDENCE_REF_INVALID'));
    // Written, then replaced by a symbolic link.
    const c = scenario(targets, [['email-field', 'default', 'axe.json']]);
    const evidenceFile = join(c.outDir, 'evidence', 'email-field', 'default', 'axe.json');
    rmSync(evidenceFile);
    symlinkSync(join(tempDir(), 'elsewhere.json'), evidenceFile);
    assert.throws(() => publish(c.session, CANONICAL, c.result), isCode('EVIDENCE_REF_INVALID'));
    // Written: accepted.
    const d = scenario(targets, [['email-field', 'default', 'axe.json']]);
    publish(d.session, CANONICAL, d.result);
    assert.ok(existsSync(join(d.outDir, CANONICAL_RESULT_FILE)));
  });
});

describe('evidence paths', () => {
  test('paths are built only from kebab-case IDs and known file names', () => {
    const writer = new EvidenceWriter(tempDir());
    for (const [c, s, f] of [['..', 'default', 'axe.json'], ['a/b', 'default', 'axe.json'], ['/abs', 'default', 'axe.json'],
      ['email-field', 'default', '../x.json'], ['email-field', 'default', 'x.sh'], ['Email', 'default', 'axe.json']] as const) {
      assert.throws(() => writer.write(c, s, f, '{}'), isCode('EVIDENCE_PATH_INVALID'), `${c}/${s}/${f}`);
    }
    assert.equal(writer.write('email-field', 'default', 'axe.json', '{}'), 'evidence/email-field/default/axe.json');
    assert.throws(() => writer.write('email-field', 'default', 'axe.json', '{}'), /EEXIST/, 'never overwrites');
  });

  test('a symbolic link in the evidence directory chain is refused', () => {
    const outDir = tempDir();
    const target = tempDir();
    symlinkSync(target, join(outDir, 'evidence'));
    assert.throws(() => new EvidenceWriter(outDir).write('email-field', 'default', 'axe.json', '{}'), isCode('EVIDENCE_PATH_INVALID'));
    assert.deepEqual(readdirSync(target), []);
  });
});

describe('output directory and cleanup', () => {
  test('previous scanner outputs, evidence, and scanner temp files are removed; other files are kept', () => {
    const outDir = tempDir();
    const linkTarget = tempDir();
    writeFileSync(join(linkTarget, 'keep.txt'), 'keep');
    for (const name of [CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE, `${TEMP_PREFIX}abc-scan-result.json`, 'notes.txt']) {
      writeFileSync(join(outDir, name), 'old');
    }
    mkdirSync(join(outDir, 'evidence', 'a', 'b'), { recursive: true });
    writeFileSync(join(outDir, 'evidence', 'a', 'b', 'axe.json'), 'old');
    mkdirSync(join(outDir, 'other'));
    removeOwnedOutputs(outDir);
    assert.deepEqual(listing(outDir), ['notes.txt', 'other']);
    // A symbolic link named evidence is removed itself; its target is untouched.
    symlinkSync(linkTarget, join(outDir, 'evidence'));
    removeOwnedOutputs(outDir);
    assert.deepEqual(listing(outDir), ['notes.txt', 'other']);
    assert.deepEqual(readdirSync(linkTarget), ['keep.txt']);
  });

  test('refuses the repository root, its ancestors, trusted source directories, and symbolic links', () => {
    for (const dir of [repoRoot, join(repoRoot, '..'), join(repoRoot, 'Source'), join(repoRoot, 'Source', 'scanner'),
      join(repoRoot, 'Source', 'scanner', 'src'), join(repoRoot, 'Source', 'contracts'),
      join(repoRoot, 'Source', 'examples', 'component-harness'), join(repoRoot, '.git')]) {
      assert.throws(() => prepareOutputDir(dir, repoRoot), isCode('OUTPUT_DIR_REFUSED'), dir);
    }
    const real = tempDir();
    const link = join(tempDir(), 'link');
    symlinkSync(real, link);
    assert.throws(() => prepareOutputDir(link, repoRoot), isCode('OUTPUT_DIR_REFUSED'));
    const file = join(tempDir(), 'file');
    writeFileSync(file, 'x');
    assert.throws(() => prepareOutputDir(file, repoRoot), isCode('OUTPUT_DIR_REFUSED'));
  });

  test('accepts Source/scanner/out (path check only) and a fresh directory outside the repository', () => {
    const outside = join(tempDir(), 'new', 'out');
    assert.ok(prepareOutputDir(outside, repoRoot).endsWith(join('new', 'out')));
    assert.ok(existsSync(outside));
    assert.ok(prepareOutputDir(join(SCANNER_ROOT, 'out'), repoRoot).endsWith(join('scanner', 'out')));
  });

  test('a failed atomic write leaves neither a temp file nor a partial result', () => {
    const dir = tempDir();
    mkdirSync(join(dir, CANONICAL_RESULT_FILE));
    writeFileSync(join(dir, CANONICAL_RESULT_FILE, 'occupied'), 'x');
    assert.throws(() => atomicWriteFile(dir, CANONICAL_RESULT_FILE, '{}'));
    assert.deepEqual(listing(dir), [CANONICAL_RESULT_FILE]);
    atomicWriteFile(dir, PROVENANCE_FILE, '{"ok":true}\n');
    assert.deepEqual(listing(dir), [CANONICAL_RESULT_FILE, PROVENANCE_FILE].sort());
  });
});

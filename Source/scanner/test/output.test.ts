// Unit tests for output: contract validation before publication, mode-specific file names, provenance.json with
// withheld diagnoses, atomic writes, evidence path safety, and removal of scanner-owned outputs. No browser.
// Output directories are temporary directories created here.
import { after, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  existsSync, lstatSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, readlinkSync, rmSync, symlinkSync, writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { assembleScanResult } from '../src/assemble.ts';
import type { ScanResult, TargetRun } from '../src/assemble.ts';
import { CleanupStack } from '../src/cleanup.ts';
import { assertTrustedTreeUnchanged } from '../src/cli.ts';
import { buildEffectiveConfiguration, configurationHash } from '../src/config.ts';
import { DEFAULT_REGISTRIES } from '../src/default-registries.ts';
import { ConfigurationError } from '../src/errors.ts';
import {
  acquireOutputLock, atomicWriteFile, CANONICAL_RESULT_FILE, checkOutputDir, DIAGNOSTIC_RESULT_FILE, EvidenceWriter, LOCK_FILE,
  MARKER_CONTENT, MARKER_FILE, openOutputSession, prepareOutputDir, PROVENANCE_FILE, removeOwnedOutputs, TEMP_PREFIX,
} from '../src/output.ts';
import type { OutputSession } from '../src/output.ts';
import { findRepositoryRoot, SCANNER_ROOT } from '../src/provenance.ts';
import type { EvidenceDigest, Provenance, TrustedTreeState, WithheldDiagnosis } from '../src/provenance.ts';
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

function provenance(mode: 'canonical' | 'diagnostic', withheld: WithheldDiagnosis[], evidenceFiles: string[],
  evidenceDigests: EvidenceDigest[] = []): Provenance {
  return {
    provenanceVersion: '1.1.0', mode, relaxedCanonicalPreconditions: [],
    scanner: { name: 'inclusiveci-scanner', version: '0.1.0', revision: 'c'.repeat(40), trustedTreeClean: true, trustedTreeProblems: [] },
    dependencies: { lockfileSha256: 'e'.repeat(64), installedTreeVerified: false, requirement: 'npm ci from committed lockfile in a trusted environment' },
    build: { kind: 'app-dist', commitSha: 'b'.repeat(40), applicationPath: manifest.application.path, distTreeHash: 'unverified' },
    npmVersion: '10.0.0', axeCoreVersionSource: 'testEngine', configuration, configurationHash: configurationHash(configuration),
    withheldDiagnoses: withheld, evidenceFiles, evidenceDigests,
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
    provenance: provenance(mode.canonical ? 'canonical' : 'diagnostic', withheld, session.evidence.files(), session.evidence.digests()),
  });
}
/** Directory entries other than the ownership marker and the lock (those have dedicated tests below). */
const listing = (dir: string) => readdirSync(dir).filter(name => name !== MARKER_FILE && name !== LOCK_FILE).sort();
/** Recursive byte-level snapshot: relative path -> file content, symlink target, or directory marker. */
function snapshot(dir: string, prefix = ''): Record<string, string> {
  const out: Record<string, string> = {};
  for (const name of readdirSync(dir).sort()) {
    const path = join(dir, name);
    const rel = `${prefix}${name}`;
    const stat = lstatSync(path);
    if (stat.isSymbolicLink()) out[rel] = `link:${readlinkSync(path)}`;
    else if (stat.isDirectory()) Object.assign(out, { [`${rel}/`]: 'dir' }, snapshot(path, `${rel}/`));
    else out[rel] = readFileSync(path).toString('base64');
  }
  return out;
}
const markOwned = (dir: string) => writeFileSync(join(dir, MARKER_FILE), MARKER_CONTENT);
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
    markOwned(outDir);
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
    markOwned(outDir);
    writeFileSync(join(outDir, LOCK_FILE), '{"pid":1,"token":"x"}\n');
    removeOwnedOutputs(outDir);
    assert.deepEqual(readdirSync(outDir).sort(), [LOCK_FILE, MARKER_FILE, 'notes.txt', 'other'].sort(), 'marker and lock are never owned outputs');
    rmSync(join(outDir, LOCK_FILE));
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

describe('output ownership marker', () => {
  test('an unowned non-empty directory is refused and every file stays byte-identical', () => {
    const outDir = tempDir();
    for (const name of [CANONICAL_RESULT_FILE, PROVENANCE_FILE, 'notes.txt']) writeFileSync(join(outDir, name), `old ${name}`);
    mkdirSync(join(outDir, 'evidence', 'a', 'b'), { recursive: true });
    writeFileSync(join(outDir, 'evidence', 'a', 'b', 'axe.json'), 'old');
    const before = snapshot(outDir);
    assert.throws(() => checkOutputDir(outDir, repoRoot), isCode('OUTPUT_DIR_NOT_OWNED'));
    assert.throws(() => prepareOutputDir(outDir, repoRoot), isCode('OUTPUT_DIR_NOT_OWNED'));
    assert.throws(() => openOutputSession(outDir, repoRoot, new CleanupStack()), isCode('OUTPUT_DIR_NOT_OWNED'));
    assert.deepEqual(snapshot(outDir), before);
  });

  test('the marker is created for new and empty directories and reused afterwards', () => {
    const fresh = join(tempDir(), 'new');
    const empty = tempDir();
    for (const dir of [fresh, empty]) {
      const real = prepareOutputDir(dir, repoRoot);
      assert.equal(readFileSync(join(real, MARKER_FILE), 'utf8'), MARKER_CONTENT);
      assert.ok(lstatSync(join(real, MARKER_FILE)).isFile());
      writeFileSync(join(real, 'notes.txt'), 'keep');
      assert.equal(prepareOutputDir(dir, repoRoot), real, 'a marked non-empty directory is reused');
      assert.equal(readFileSync(join(real, MARKER_FILE), 'utf8'), MARKER_CONTENT);
    }
    assert.equal(checkOutputDir(join(tempDir(), 'missing'), repoRoot).endsWith('missing'), true);
  });

  test('invalid marker content, a marker symlink, and a marker directory are refused', () => {
    const elsewhere = join(tempDir(), 'marker.json');
    writeFileSync(elsewhere, MARKER_CONTENT);
    const cases: Array<[string, (dir: string) => void]> = [
      ['wrong content', dir => writeFileSync(join(dir, MARKER_FILE), '{"owner":"someone-else","markerVersion":1}\n')],
      ['missing newline', dir => writeFileSync(join(dir, MARKER_FILE), MARKER_CONTENT.trimEnd())],
      ['symlink', dir => symlinkSync(elsewhere, join(dir, MARKER_FILE))],
      ['directory', dir => mkdirSync(join(dir, MARKER_FILE))],
    ];
    for (const [label, make] of cases) {
      const dir = tempDir();
      make(dir);
      writeFileSync(join(dir, CANONICAL_RESULT_FILE), 'old');
      const before = snapshot(dir);
      assert.throws(() => prepareOutputDir(dir, repoRoot), isCode('OUTPUT_DIR_NOT_OWNED'), label);
      assert.deepEqual(snapshot(dir), before, label);
    }
    assert.equal(readFileSync(elsewhere, 'utf8'), MARKER_CONTENT);
  });
});

describe('output lock', () => {
  test('a pre-existing lock and a lock symlink are refused and nothing is touched', () => {
    const lockTarget = join(tempDir(), 'target.json');
    writeFileSync(lockTarget, 'target');
    for (const make of [(dir: string) => writeFileSync(join(dir, LOCK_FILE), '{"pid":1,"token":"other"}\n'),
      (dir: string) => symlinkSync(lockTarget, join(dir, LOCK_FILE))]) {
      const dir = tempDir();
      markOwned(dir);
      writeFileSync(join(dir, CANONICAL_RESULT_FILE), 'old');
      make(dir);
      const before = snapshot(dir);
      const stack = new CleanupStack();
      assert.throws(() => openOutputSession(dir, repoRoot, stack), (e: unknown) => isCode('OUTPUT_DIR_LOCKED')(e)
        && (e as Error).message.includes(LOCK_FILE) && (e as Error).message.includes('manually'));
      assert.deepEqual(snapshot(dir), before);
    }
    assert.equal(readFileSync(lockTarget, 'utf8'), 'target');
  });

  test('two concurrent sessions: the second is refused and its cleanup deletes nothing', async () => {
    const first = scenario(runs({ 'email-field/default': b => ({ ...b, checks: [
      { checkType: 'AXE', status: 'FAILED', findings: [axeFinding('email-field', 'default', 'label', 'email-input')] }] }) }),
    [['email-field', 'default', 'axe.json']]);
    publish(first.session, CANONICAL, first.result);
    const before = snapshot(first.outDir);
    const second = new CleanupStack();
    assert.throws(() => openOutputSession(first.outDir, repoRoot, second), isCode('OUTPUT_DIR_LOCKED'));
    await second.run();
    assert.deepEqual(snapshot(first.outDir), before);
    await first.stack.run();
    assert.equal(existsSync(join(first.outDir, LOCK_FILE)), false);
    assert.ok(existsSync(join(first.outDir, CANONICAL_RESULT_FILE)));
  });

  test('the lock is released after success and after failure, so the next session can acquire it', async () => {
    const ok = scenario(runs(), []);
    assert.ok(existsSync(join(ok.outDir, LOCK_FILE)), 'held during the session');
    publish(ok.session, CANONICAL, ok.result);
    await ok.stack.run();
    assert.equal(existsSync(join(ok.outDir, LOCK_FILE)), false);
    const failed = scenario(runs(), [], ok.outDir);
    assert.throws(() => publish(failed.session, CANONICAL, { ...failed.result, runStatus: 'INCOMPLETE' } as ScanResult),
      isCode('RESULT_INVALID'));
    await failed.stack.run();
    assert.equal(existsSync(join(ok.outDir, LOCK_FILE)), false);
    const next = new CleanupStack();
    openOutputSession(ok.outDir, repoRoot, next);
    await next.run();
  });

  test('release does not delete a lock holding a foreign token', () => {
    const dir = tempDir();
    const lock = acquireOutputLock(dir);
    const parsed = JSON.parse(readFileSync(join(dir, LOCK_FILE), 'utf8')) as { pid: number; token: string };
    assert.deepEqual([parsed.pid, parsed.token], [process.pid, lock.token]);
    writeFileSync(join(dir, LOCK_FILE), `${JSON.stringify({ pid: 1, token: 'foreign' })}\n`);
    lock.release();
    assert.equal(JSON.parse(readFileSync(join(dir, LOCK_FILE), 'utf8')).token, 'foreign');
  });

  for (const signal of ['SIGINT', 'SIGTERM'] as const) {
    test(`the lock is released and unpublished outputs removed after ${signal} to a spawned process`, async () => {
      const outDir = tempDir();
      const helper = fileURLToPath(new URL('./fixtures/hold-output-session.ts', import.meta.url));
      const child = spawn(process.execPath, [helper, outDir], { stdio: ['ignore', 'pipe', 'pipe'] });
      let stderr = '';
      child.stderr.on('data', (chunk: Buffer) => { stderr += chunk.toString(); });
      const exited = new Promise<{ code: number | null; signal: NodeJS.Signals | null }>(resolve => {
        child.on('exit', (code, sig) => resolve({ code, signal: sig }));
      });
      await new Promise<void>((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error(`helper not ready: ${stderr}`)), 30_000);
        child.stdout.on('data', (chunk: Buffer) => {
          if (chunk.toString().includes('ready')) {
            clearTimeout(timer);
            resolve();
          }
        });
        child.on('exit', () => reject(new Error(`helper exited early: ${stderr}`)));
      });
      assert.ok(existsSync(join(outDir, LOCK_FILE)));
      assert.ok(existsSync(join(outDir, 'evidence', 'email-field', 'default', 'axe.json')));
      child.kill(signal);
      const result = await exited;
      assert.equal(result.signal, signal, stderr);
      assert.deepEqual(readdirSync(outDir), [MARKER_FILE]);
      const next = new CleanupStack();
      openOutputSession(outDir, repoRoot, next);
      await next.run();
    });
  }
});

describe('evidence integrity and run isolation', () => {
  test('evidence overwritten with different bytes is rejected and nothing is published', () => {
    // The overwritten file is not referenced by any finding: every written evidence file is verified.
    const { session, result, outDir } = scenario(runs(), [['email-field', 'default', 'axe.json']]);
    writeFileSync(join(outDir, 'evidence', 'email-field', 'default', 'axe.json'), '{"tampered":true}\n');
    assert.throws(() => publish(session, CANONICAL, result), (e: unknown) => isCode('EVIDENCE_REF_INVALID')(e)
      && (e as Error).message.includes('changed after it was written'));
    assert.equal(existsSync(join(outDir, CANONICAL_RESULT_FILE)), false);
    assert.equal(existsSync(join(outDir, PROVENANCE_FILE)), false);
  });

  test('provenance must list exactly the evidence written by this run', () => {
    const { session, result, outDir } = scenario(runs(), [['email-field', 'default', 'axe.json']]);
    assert.throws(() => session.publish({ mode: CANONICAL, result, manifest, manifestSha256, provenance: provenance('canonical', [], []) }),
      isCode('EVIDENCE_REF_INVALID'));
    assert.equal(existsSync(join(outDir, PROVENANCE_FILE)), false);
  });

  test('provenance.json evidenceDigests equal the sha256 of the published evidence bytes', () => {
    const { session, result, outDir } = scenario(runs(), [['email-field', 'default', 'axe.json'], ['payment-button', 'default', 'axe.json']]);
    publish(session, CANONICAL, result);
    const prov = JSON.parse(readFileSync(join(outDir, PROVENANCE_FILE), 'utf8')) as Provenance;
    assert.equal(prov.provenanceVersion, '1.1.0');
    assert.deepEqual(prov.evidenceDigests.map(d => d.path), prov.evidenceFiles);
    assert.equal(prov.evidenceDigests.length, 2);
    for (const d of prov.evidenceDigests) {
      assert.equal(d.sha256, createHash('sha256').update(readFileSync(join(outDir, ...d.path.split('/')))).digest('hex'), d.path);
    }
  });

  test('a provenance with a wrong, missing, or reordered digest is rejected before publication', () => {
    const evidence: Array<[string, string, string]> = [['email-field', 'default', 'axe.json'], ['payment-button', 'default', 'axe.json']];
    const variants: Array<[string, (d: EvidenceDigest[]) => EvidenceDigest[]]> = [
      ['wrong sha256', d => [{ ...d[0]!, sha256: '0'.repeat(64) }, d[1]!]],
      ['missing entry', d => [d[0]!]],
      ['reordered', d => [d[1]!, d[0]!]],
      ['extra property', d => [{ ...d[0]!, size: 3 } as EvidenceDigest, d[1]!]],
    ];
    for (const [label, mutate] of variants) {
      const { session, result, outDir } = scenario(runs(), evidence);
      assert.throws(() => session.publish({ mode: CANONICAL, result, manifest, manifestSha256,
        provenance: provenance('canonical', [], session.evidence.files(), mutate(session.evidence.digests())) }),
      (e: unknown) => isCode('EVIDENCE_REF_INVALID')(e) && (e as Error).message.includes('evidenceDigests'), label);
      assert.equal(existsSync(join(outDir, CANONICAL_RESULT_FILE)), false, label);
      assert.equal(existsSync(join(outDir, PROVENANCE_FILE)), false, label);
    }
  });

  test('a run in a neighbouring directory leaves a sibling run\'s completed result and evidence untouched', async () => {
    const parent = tempDir();
    const done = scenario(runs(), [['email-field', 'default', 'axe.json']], join(parent, 'run-a'));
    publish(done.session, CANONICAL, done.result);
    await done.stack.run();
    const before = snapshot(done.outDir);
    const failing = scenario(runs(), [['email-field', 'default', 'axe.json']], join(parent, 'run-b'));
    assert.throws(() => publish(failing.session, CANONICAL, { ...failing.result, runStatus: 'INCOMPLETE' } as ScanResult));
    await failing.stack.run();
    assert.deepEqual(snapshot(done.outDir), before);
    assert.deepEqual(readdirSync(failing.outDir), [MARKER_FILE]);
  });
});

describe('post-build trusted-tree verification', () => {
  const clean: TrustedTreeState = { revision: 'c'.repeat(40), clean: true, problems: [] };

  test('a changed tree or revision in canonical mode gives TRUSTED_TREE_CHANGED and nothing is published', async () => {
    for (const after of [{ ...clean, clean: false, problems: ['changed (M): Source/scanner/src/cli.ts'] },
      { ...clean, revision: 'd'.repeat(40) }]) {
      const { stack, session, result, outDir } = scenario(runs(), [['email-field', 'default', 'axe.json']]);
      assert.throws(() => {
        assertTrustedTreeUnchanged({ canonical: true }, clean, repoRoot, () => after);
        publish(session, CANONICAL, result);
      }, isCode('TRUSTED_TREE_CHANGED'));
      await stack.run();
      assert.deepEqual(listing(outDir), []);
    }
  });

  test('an unchanged tree passes; diagnostic mode does not re-inspect', () => {
    assertTrustedTreeUnchanged({ canonical: true }, clean, repoRoot, () => ({ ...clean }));
    let calls = 0;
    assertTrustedTreeUnchanged({ canonical: false }, clean, repoRoot, () => { calls++; return { ...clean, clean: false }; });
    assert.equal(calls, 0);
  });
});

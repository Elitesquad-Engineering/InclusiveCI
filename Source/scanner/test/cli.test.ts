// CLI argument parsing and exit codes. The spawned runs fail before any build or browser launch.
import { after, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, lstatSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULT_OUT_DIR, EXIT_COMPLETE, EXIT_FAILURE, EXIT_NOT_COMPLETE, exitCodeForRunStatus, parseScanArgs } from '../src/cli.ts';
import { ConfigurationError } from '../src/errors.ts';
import { CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, MARKER_CONTENT, MARKER_FILE, PROVENANCE_FILE } from '../src/output.ts';
import { CONTEXT } from './synthetic.ts';

const CLI = fileURLToPath(new URL('../src/cli.ts', import.meta.url));
const temps: string[] = [];
after(() => {
  for (const dir of temps) rmSync(dir, { recursive: true, force: true });
});
function tempDir(): string {
  const dir = mkdtempSync(join(tmpdir(), 'inclusiveci-cli-test-'));
  temps.push(dir);
  return dir;
}
function cli(args: string[]) {
  return spawnSync(process.execPath, [CLI, ...args], { encoding: 'utf8', timeout: 60_000 });
}
/** A valid run context file (synthetic placeholder values). */
function contextFile(): string {
  const path = join(tempDir(), 'context.json');
  writeFileSync(path, JSON.stringify(CONTEXT));
  return path;
}
/** Previous scanner outputs plus an unrelated file. */
function populate(out: string): void {
  for (const name of [CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE, 'unrelated.txt']) writeFileSync(join(out, name), `old ${name}`);
  mkdirSync(join(out, 'evidence', 'a'), { recursive: true });
  writeFileSync(join(out, 'evidence', 'a', 'axe.json'), 'old');
}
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

describe('exit codes', () => {
  test('0 for COMPLETE, 2 for INCOMPLETE and ERROR, 1 reserved for failures with no result', () => {
    assert.equal(exitCodeForRunStatus('COMPLETE'), EXIT_COMPLETE);
    assert.equal(exitCodeForRunStatus('INCOMPLETE'), EXIT_NOT_COMPLETE);
    assert.equal(exitCodeForRunStatus('ERROR'), EXIT_NOT_COMPLETE);
    assert.deepEqual([EXIT_COMPLETE, EXIT_FAILURE, EXIT_NOT_COMPLETE], [0, 1, 2]);
  });

  test('a context failure exits 1, writes no result, and leaves owned and unowned output directories byte-identical', () => {
    for (const owned of [true, false]) {
      const out = tempDir();
      if (owned) writeFileSync(join(out, MARKER_FILE), MARKER_CONTENT);
      populate(out);
      const before = snapshot(out);
      const run = cli(['scan', '--context', join(tempDir(), 'missing.json'), '--out', out, '--diagnostic']);
      assert.equal(run.status, 1, run.stderr);
      assert.match(run.stderr, /CONTEXT_UNREADABLE/);
      assert.match(run.stderr, /No result was written/);
      assert.equal(run.stdout, '');
      assert.deepEqual(snapshot(out), before, owned ? 'owned' : 'unowned');
    }
  });

  test('an unowned non-empty output directory is refused with OUTPUT_DIR_NOT_OWNED and stays byte-identical', () => {
    const out = tempDir();
    populate(out);
    const before = snapshot(out);
    const run = cli(['scan', '--context', contextFile(), '--out', out, '--diagnostic']);
    assert.equal(run.status, 1, run.stderr);
    assert.match(run.stderr, /OUTPUT_DIR_NOT_OWNED/);
    assert.equal(run.stdout, '');
    assert.deepEqual(snapshot(out), before);
  });

  test('invalid arguments exit 1', () => {
    assert.equal(cli(['scan', '--unknown']).status, 1);
    assert.equal(cli(['scan']).status, 1);
    assert.equal(cli(['other', '--context', 'x']).status, 1);
  });
});

describe('argument parsing', () => {
  test('defaults to a scanner build, canonical mode, and Source/scanner/out', () => {
    assert.deepEqual(parseScanArgs(['scan', '--context', 'c.json']),
      { context: 'c.json', out: DEFAULT_OUT_DIR, diagnostic: false, appInput: { kind: 'scanner-build' } });
    assert.deepEqual(parseScanArgs(['scan', '--context', 'c.json', '--diagnostic', '--base-url', 'http://127.0.0.1:1/']).appInput,
      { kind: 'base-url', url: 'http://127.0.0.1:1/' });
    assert.equal(parseScanArgs(['scan', '--context', 'c.json', '--app-dist', 'd']).appInput.kind, 'app-dist');
  });

  test('rejects missing --context, both app inputs, and unknown flags', () => {
    for (const argv of [['scan'], ['scan', '--context', 'c', '--app-dist', 'd', '--base-url', 'http://x/'], ['scan', '--context', 'c', '--x']]) {
      assert.throws(() => parseScanArgs(argv), (e: unknown) => e instanceof ConfigurationError && e.code === 'USAGE');
    }
  });

  test('the spawned CLI refuses an output directory inside a trusted source directory', () => {
    const run = cli(['scan', '--context', contextFile(), '--out', fileURLToPath(new URL('../src', import.meta.url))]);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /OUTPUT_DIR_REFUSED/);
    assert.equal(existsSync(fileURLToPath(new URL('../src/provenance.json', import.meta.url))), false);
  });
});

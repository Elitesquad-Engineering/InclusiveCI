// CLI argument parsing and exit codes. The spawned runs fail before any build or browser launch.
import { after, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULT_OUT_DIR, EXIT_COMPLETE, EXIT_FAILURE, EXIT_NOT_COMPLETE, exitCodeForRunStatus, parseScanArgs } from '../src/cli.ts';
import { ConfigurationError } from '../src/errors.ts';
import { CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE } from '../src/output.ts';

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

describe('exit codes', () => {
  test('0 for COMPLETE, 2 for INCOMPLETE and ERROR, 1 reserved for failures with no result', () => {
    assert.equal(exitCodeForRunStatus('COMPLETE'), EXIT_COMPLETE);
    assert.equal(exitCodeForRunStatus('INCOMPLETE'), EXIT_NOT_COMPLETE);
    assert.equal(exitCodeForRunStatus('ERROR'), EXIT_NOT_COMPLETE);
    assert.deepEqual([EXIT_COMPLETE, EXIT_FAILURE, EXIT_NOT_COMPLETE], [0, 1, 2]);
  });

  test('a configuration failure exits 1, writes no result, and removes previous scanner outputs', () => {
    const out = tempDir();
    for (const name of [CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE, 'unrelated.txt']) writeFileSync(join(out, name), 'old');
    mkdirSync(join(out, 'evidence', 'a'), { recursive: true });
    writeFileSync(join(out, 'evidence', 'a', 'axe.json'), 'old');
    const run = cli(['scan', '--context', join(tempDir(), 'missing.json'), '--out', out, '--diagnostic']);
    assert.equal(run.status, 1, run.stderr);
    assert.match(run.stderr, /CONTEXT_UNREADABLE/);
    assert.match(run.stderr, /No result was written/);
    assert.equal(run.stdout, '');
    assert.deepEqual(readdirSync(out), ['unrelated.txt']);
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
    const run = cli(['scan', '--context', 'x.json', '--out', fileURLToPath(new URL('../src', import.meta.url))]);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /OUTPUT_DIR_REFUSED/);
    assert.equal(existsSync(fileURLToPath(new URL('../src/provenance.json', import.meta.url))), false);
  });
});

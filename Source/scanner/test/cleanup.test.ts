// Cleanup stack and interruption handling.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { CleanupStack, withInterruptCleanup } from '../src/cleanup.ts';

describe('CleanupStack', () => {
  test('runs each action once, last registered first, and continues after a failing action', async () => {
    const order: string[] = [];
    const stack = new CleanupStack();
    stack.add(() => { order.push('a'); });
    stack.add(() => { throw new Error('b failed'); });
    stack.add(async () => { order.push('c'); });
    await assert.rejects(stack.run(), AggregateError);
    await stack.run();
    assert.deepEqual(order, ['c', 'a']);
  });
  test('a released action runs immediately and not again', async () => {
    let runs = 0;
    const stack = new CleanupStack();
    const release = stack.add(() => { runs++; });
    await release();
    await release();
    await stack.run();
    assert.equal(runs, 1);
  });
});

describe('withInterruptCleanup', () => {
  test('cleans up on success and on error, keeps the original error, and removes its signal handlers', async () => {
    const before = { int: process.listenerCount('SIGINT'), term: process.listenerCount('SIGTERM') };
    let cleaned = 0;
    const ok = new CleanupStack();
    ok.add(() => { cleaned++; });
    assert.equal(await withInterruptCleanup(ok, async () => 42), 42);
    const failing = new CleanupStack();
    failing.add(() => { cleaned++; throw new Error('cleanup failed'); });
    await assert.rejects(withInterruptCleanup(failing, async () => { throw new Error('original'); }), /original/);
    assert.equal(cleaned, 2);
    assert.deepEqual({ int: process.listenerCount('SIGINT'), term: process.listenerCount('SIGTERM') }, before);
  });

  test('SIGTERM runs the cleanup and the process still terminates with the signal', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'inclusiveci-cleanup-signal-'));
    const moduleUrl = new URL('../src/cleanup.ts', import.meta.url).href;
    const code = [
      `import { CleanupStack, withInterruptCleanup } from ${JSON.stringify(moduleUrl)};`,
      "import { rmSync } from 'node:fs';",
      'const stack = new CleanupStack();',
      `stack.add(() => rmSync(${JSON.stringify(dir)}, { recursive: true, force: true }));`,
      "await withInterruptCleanup(stack, () => new Promise(() => { setInterval(() => {}, 1000); process.stdout.write('ready\\n'); }));",
    ].join('\n');
    const child = spawn(process.execPath, ['--input-type=module', '-e', code], { stdio: ['ignore', 'pipe', 'inherit'] });
    try {
      await new Promise<void>((resolve, reject) => {
        child.stdout.on('data', (chunk: Buffer) => { if (chunk.toString().includes('ready')) resolve(); });
        child.once('exit', () => reject(new Error('child exited early')));
      });
      const exited = new Promise<NodeJS.Signals | null>(resolve => child.once('exit', (_code, signal) => resolve(signal)));
      child.kill('SIGTERM');
      assert.equal(await exited, 'SIGTERM');
      assert.equal(existsSync(dir), false, 'cleanup removed the directory before the process exited');
    } finally {
      child.kill('SIGKILL');
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

// Unit tests for the Run_Key state file and the single-instance lock (Requirements 4.2, 4.5, 4.7).
import { afterEach, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { hostname, tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  STALE_UNREADABLE_LOCK_MS, StateError, acquireLock, isDone, readState, recordOutcome, runKey,
} from '../src/state.ts';

let dir: string;
let statePath: string;
let lockPath: string;
beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'ingest-state-'));
  statePath = join(dir, 'state.json');
  lockPath = join(dir, 'ingest.lock');
});
afterEach(() => rmSync(dir, { recursive: true, force: true }));

const mode = (path: string) => statSync(path).mode & 0o777;

describe('state file', () => {
  test('runKey is "<workflow_run_id>:<run_attempt>" and rejects non-positive values', () => {
    assert.equal(runKey(19876543210, 2), '19876543210:2');
    assert.throws(() => runKey(0, 1), TypeError);
    assert.throws(() => runKey(1, 1.5), TypeError);
  });

  test('a missing file is empty; outcomes are recorded atomically with mode 600', () => {
    assert.deepEqual(readState(statePath), { version: 1, runs: {} });
    recordOutcome(statePath, '5:1', 'STALE', new Date('2026-01-01T00:00:00Z'));
    assert.equal(isDone(readState(statePath), '5:1'), false);
    recordOutcome(statePath, '5:1', 'DONE', new Date('2026-01-02T00:00:00Z'));
    recordOutcome(statePath, '6:1', 'BACKEND_ERROR');
    const state = readState(statePath);
    assert.equal(isDone(state, '5:1'), true);
    assert.equal(isDone(state, '6:1'), false);
    assert.equal(isDone(state, '5:2'), false);
    assert.deepEqual(state.runs['5:1'], { outcome: 'DONE', at: '2026-01-02T00:00:00.000Z' });
    assert.equal(mode(statePath), 0o600);
    assert.deepEqual(readdirSync(dir), ['state.json'], 'no temp files remain');
  });

  test('DONE is never downgraded by a later outcome', () => {
    recordOutcome(statePath, '7:1', 'DONE');
    recordOutcome(statePath, '7:1', 'BACKEND_ERROR');
    assert.equal(readState(statePath).runs['7:1']!.outcome, 'DONE');
  });

  test('a corrupt state file fails closed and is left untouched', () => {
    for (const text of ['{not json', '[]', '{"version":2,"runs":{}}', '{"version":1,"runs":{"x":{"outcome":"DONE","at":"t"}}}']) {
      writeFileSync(statePath, text);
      assert.throws(() => readState(statePath), StateError, text);
      assert.throws(() => recordOutcome(statePath, '1:1', 'DONE'), StateError, text);
      assert.equal(readFileSync(statePath, 'utf8'), text);
    }
  });

  test('an unwritable directory gives StateError', () => {
    assert.throws(() => recordOutcome(join(dir, 'missing-dir', 'state.json'), '1:1', 'DONE'), StateError);
  });
});

describe('single-instance lock', () => {
  test('is exclusive, mode 600, and reports the holder', () => {
    const first = acquireLock(lockPath);
    assert.ok(first.ok);
    assert.equal(mode(lockPath), 0o600);
    const second = acquireLock(lockPath);
    assert.equal(second.ok, false);
    if (!second.ok) {
      assert.equal(second.reason, 'LOCK_HELD');
      assert.equal(second.holder?.pid, process.pid);
      assert.equal(second.holder?.hostname, hostname());
    }
    first.lock.release();
    assert.equal(existsSync(lockPath), false);
    const third = acquireLock(lockPath);
    assert.ok(third.ok);
    third.lock.release();
  });

  test('a stale lock is refused without the flag and broken with it only when the holder is dead', () => {
    const held = acquireLock(lockPath);
    assert.ok(held.ok);

    const noFlag = acquireLock(lockPath, { isProcessAlive: () => false });
    assert.equal(noFlag.ok, false);
    const alive = acquireLock(lockPath, { breakStaleLock: true, isProcessAlive: () => true });
    assert.equal(alive.ok, false);
    if (!alive.ok) assert.match(alive.detail, /not provably stale/);

    const broken = acquireLock(lockPath, { breakStaleLock: true, isProcessAlive: () => false });
    assert.ok(broken.ok);
    assert.equal(broken.brokeStaleLock, true);
    // The original holder's release must not remove the new holder's lock.
    held.lock.release();
    assert.equal(existsSync(lockPath), true);
    broken.lock.release();
    assert.equal(existsSync(lockPath), false);
  });

  test('a lock from another host is never broken automatically', () => {
    writeFileSync(lockPath, JSON.stringify({ pid: 999999, hostname: `${hostname()}-other`, startedAt: 't', nonce: 'n' }));
    const result = acquireLock(lockPath, { breakStaleLock: true, isProcessAlive: () => false });
    assert.equal(result.ok, false);
  });

  test('an unreadable lock is broken only once it is older than the grace period', () => {
    writeFileSync(lockPath, '');
    const fresh = acquireLock(lockPath, { breakStaleLock: true });
    assert.equal(fresh.ok, false);
    const old = new Date(Date.now() - STALE_UNREADABLE_LOCK_MS - 5_000);
    utimesSync(lockPath, old, old);
    const broken = acquireLock(lockPath, { breakStaleLock: true });
    assert.ok(broken.ok);
    broken.lock.release();
  });
});

// Run_Key state file and single-instance lock (Requirements 4.2, 4.5, 4.7).
//
// State file: JSON `{ "version": 1, "runs": { "<workflow_run_id>:<run_attempt>": { "outcome", "at" } } }`.
// Only outcome "DONE" suppresses reprocessing; every other outcome is a ReasonCode kept for the operator's record.
// A DONE entry is never downgraded. Writes go to a fresh temp file in the same directory (created exclusively,
// mode 600), are fsynced, then renamed over the state file, so a crash leaves either the old or the new file.
// A state file that exists but cannot be parsed is an error (fail closed): it is never silently replaced.
//
// Lock file: created with O_CREAT|O_EXCL (flag "wx"), mode 600, holding `{ pid, hostname, startedAt, nonce }`.
// If it already exists the second instance refuses with LOCK_HELD and reports the holder; nothing is removed
// automatically. Stale-lock handling is explicit: with the operator flag `--break-stale-lock` the lock is removed
// only when it was written on this host by a process that no longer exists (or it is unreadable and older than
// STALE_UNREADABLE_LOCK_MS), and acquisition is then retried once with O_EXCL. A lock held by a live process is
// never broken. Release removes the lock only while it still carries this instance's nonce.
import { randomBytes } from 'node:crypto';
import { closeSync, fsyncSync, openSync, readFileSync, renameSync, statSync, unlinkSync, writeSync } from 'node:fs';
import { hostname } from 'node:os';
import { basename, dirname, join } from 'node:path';
import type { ReasonCode } from './config.ts';

export type RunOutcome = 'DONE' | ReasonCode;

export interface RunRecord {
  outcome: RunOutcome;
  at: string;
}

export interface StateFile {
  version: 1;
  runs: Record<string, RunRecord>;
}

/** Local state problem (unreadable, corrupt, or unwritable state file). Never contains token material. */
export class StateError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'StateError';
  }
}

const isPositiveSafeInt = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v) && v > 0;
const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);
const RUN_KEY = /^[1-9][0-9]*:[1-9][0-9]*$/;

export function runKey(workflowRunId: number, runAttempt: number): string {
  if (!isPositiveSafeInt(workflowRunId) || !isPositiveSafeInt(runAttempt)) {
    throw new TypeError('workflow run id and attempt must be positive safe integers');
  }
  return `${workflowRunId}:${runAttempt}`;
}

export const emptyState = (): StateFile => ({ version: 1, runs: {} });

function parseState(text: string): StateFile {
  let json: unknown;
  try {
    json = JSON.parse(text);
  } catch {
    throw new StateError('state file is not valid JSON');
  }
  if (!isRecord(json) || json.version !== 1 || !isRecord(json.runs)) throw new StateError('state file has an unexpected shape');
  const runs: Record<string, RunRecord> = {};
  for (const [key, value] of Object.entries(json.runs)) {
    if (!RUN_KEY.test(key) || !isRecord(value) || typeof value.outcome !== 'string' || typeof value.at !== 'string') {
      throw new StateError('state file has a malformed run entry');
    }
    runs[key] = { outcome: value.outcome as RunOutcome, at: value.at };
  }
  return { version: 1, runs };
}

/** Read the state file; a missing file is an empty state. */
export function readState(path: string): StateFile {
  let text: string;
  try {
    text = readFileSync(path, 'utf8');
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'ENOENT') return emptyState();
    throw new StateError(`state file cannot be read (${(error as NodeJS.ErrnoException).code ?? 'error'})`);
  }
  return parseState(text);
}

export function isDone(state: StateFile, key: string): boolean {
  return Object.hasOwn(state.runs, key) && state.runs[key]!.outcome === 'DONE';
}

/** Atomically replace the state file: exclusive temp file (mode 600) in the same directory, fsync, rename. */
export function writeStateAtomic(path: string, state: StateFile): void {
  const temp = join(dirname(path), `.${basename(path)}.${process.pid}.${randomBytes(6).toString('hex')}.tmp`);
  let fd: number | undefined;
  try {
    fd = openSync(temp, 'wx', 0o600);
    writeSync(fd, `${JSON.stringify(state, null, 2)}\n`);
    fsyncSync(fd);
    closeSync(fd);
    fd = undefined;
    renameSync(temp, path);
  } catch (error) {
    if (fd !== undefined) closeSync(fd);
    try { unlinkSync(temp); } catch { /* temp may not exist */ }
    throw new StateError(`state file cannot be written (${(error as NodeJS.ErrnoException).code ?? 'error'})`);
  }
  // Best effort: persist the rename itself. Not every platform allows fsync on a directory.
  try {
    const dirFd = openSync(dirname(path), 'r');
    try { fsyncSync(dirFd); } finally { closeSync(dirFd); }
  } catch { /* ignore */ }
}

/** Record a Run_Key outcome. A DONE record is never overwritten by a later non-DONE outcome. */
export function recordOutcome(path: string, key: string, outcome: RunOutcome, now: Date = new Date()): StateFile {
  if (!RUN_KEY.test(key)) throw new TypeError('malformed Run_Key');
  const state = readState(path);
  if (isDone(state, key) && outcome !== 'DONE') return state;
  state.runs[key] = { outcome, at: now.toISOString() };
  writeStateAtomic(path, state);
  return state;
}

// ---------------------------------------------------------------------------------------------------------------
// Single-instance lock

/** An unreadable lock younger than this may be one whose holder is still writing it; never break it. */
export const STALE_UNREADABLE_LOCK_MS = 60_000;

export interface LockInfo {
  pid: number;
  hostname: string;
  startedAt: string;
}

export interface LockHandle {
  readonly path: string;
  /** Remove the lock if it is still ours. Idempotent. */
  release(): void;
}

export type LockResult =
  | { ok: true; lock: LockHandle; brokeStaleLock: boolean }
  | { ok: false; reason: 'LOCK_HELD'; detail: string; holder: LockInfo | null };

export interface LockOptions {
  /** Operator flag: remove a provably stale lock (dead local holder) before acquiring. */
  breakStaleLock?: boolean;
  now?: () => Date;
  /** Liveness probe, injectable for tests. Default: process.kill(pid, 0). */
  isProcessAlive?: (pid: number) => boolean;
}

interface LockContent extends LockInfo {
  nonce: string;
}

export function defaultIsProcessAlive(pid: number): boolean {
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    // EPERM: the process exists but belongs to someone else.
    return (error as NodeJS.ErrnoException).code === 'EPERM';
  }
}

function readLock(path: string): LockContent | null {
  try {
    const json: unknown = JSON.parse(readFileSync(path, 'utf8'));
    if (isRecord(json) && isPositiveSafeInt(json.pid) && typeof json.hostname === 'string'
      && typeof json.startedAt === 'string' && typeof json.nonce === 'string') {
      return { pid: json.pid, hostname: json.hostname, startedAt: json.startedAt, nonce: json.nonce };
    }
  } catch { /* unreadable or vanished */ }
  return null;
}

function tryCreate(path: string, content: LockContent): boolean {
  let fd: number;
  try {
    fd = openSync(path, 'wx', 0o600);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'EEXIST') return false;
    throw new StateError(`lock file cannot be created (${(error as NodeJS.ErrnoException).code ?? 'error'})`);
  }
  try {
    writeSync(fd, `${JSON.stringify(content)}\n`);
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
  return true;
}

const describeHolder = (holder: LockInfo | null) => holder === null
  ? 'lock file exists (holder unknown)'
  : `lock held by pid ${holder.pid} on ${holder.hostname} since ${holder.startedAt}`;

/** Decide whether an existing lock is provably stale. */
function isStale(path: string, holder: LockContent | null, now: Date, alive: (pid: number) => boolean): boolean {
  if (holder === null) {
    try {
      return now.getTime() - statSync(path).mtimeMs > STALE_UNREADABLE_LOCK_MS;
    } catch {
      return false;
    }
  }
  // A lock from another host cannot be probed; only the operator can decide, by deleting it manually.
  return holder.hostname === hostname() && !alive(holder.pid);
}

export function acquireLock(path: string, options: LockOptions = {}): LockResult {
  const now = options.now ?? (() => new Date());
  const alive = options.isProcessAlive ?? defaultIsProcessAlive;
  const content: LockContent = { pid: process.pid, hostname: hostname(), startedAt: now().toISOString(), nonce: randomBytes(16).toString('hex') };

  const handle = (): LockHandle => {
    let released = false;
    return {
      path,
      release() {
        if (released) return;
        released = true;
        if (readLock(path)?.nonce !== content.nonce) return; // not ours any more: leave it alone
        try { unlinkSync(path); } catch { /* already gone */ }
      },
    };
  };

  if (tryCreate(path, content)) return { ok: true, lock: handle(), brokeStaleLock: false };

  const holder = readLock(path);
  const info: LockInfo | null = holder === null ? null : { pid: holder.pid, hostname: holder.hostname, startedAt: holder.startedAt };
  if (!options.breakStaleLock) {
    return { ok: false, reason: 'LOCK_HELD', detail: `${describeHolder(info)}; another instance may be running`, holder: info };
  }
  if (!isStale(path, holder, now(), alive)) {
    return { ok: false, reason: 'LOCK_HELD', detail: `${describeHolder(info)}; not provably stale, refusing to break it`, holder: info };
  }
  // Re-read just before removing, so a lock replaced meanwhile by another breaker is not removed.
  if (readLock(path)?.nonce !== holder?.nonce) {
    return { ok: false, reason: 'LOCK_HELD', detail: 'lock changed while breaking it', holder: info };
  }
  try { unlinkSync(path); } catch { /* removed by someone else; the O_EXCL retry decides */ }
  if (tryCreate(path, content)) return { ok: true, lock: handle(), brokeStaleLock: true };
  const winner = readLock(path);
  return {
    ok: false, reason: 'LOCK_HELD', detail: 'lock re-acquired by another instance',
    holder: winner === null ? null : { pid: winner.pid, hostname: winner.hostname, startedAt: winner.startedAt },
  };
}

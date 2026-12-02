// Property 11: State idempotence (Requirement 4.5).
// Feature: pr-scan-ingest, Property 11: For any state file recording a Run_Key as DONE, reprocessing that Run_Key is
// a no-op that performs no gateway reads and no backend calls.
// Deterministic generated cases only: seeded loops from test/support/prng.ts. Every failure message carries the
// seed and iteration index. Every case uses its own temp directory, removed afterwards.
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { closeSync, fsyncSync, mkdtempSync, openSync, readFileSync, readdirSync, rmSync, writeSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { REASON_CODES } from '../src/config.ts';
import { ingestOne } from '../src/ingest.ts';
import type { IngestDeps } from '../src/ingest.ts';
import { readOperatorAuthorization } from '../src/register.ts';
import { emptyState, isDone, readState, recordOutcome, runKey, writeStateAtomic } from '../src/state.ts';
import type { RunOutcome, StateFile } from '../src/state.ts';
import { startFakeBackend } from './support/fake-backend.ts';
import type { FakeBackend } from './support/fake-backend.ts';
import { SCENARIO, makeScenarioDir, makeScenarioGateway } from './support/ingest-fixtures.ts';
import { caseLabel, createPrng } from './support/prng.ts';
import type { Prng } from './support/prng.ts';

const STATE_ITERATIONS = 150;
const INGEST_ITERATIONS = 100;
const BASE_SEED = 0x51a7e11;
const OUTCOMES: readonly RunOutcome[] = ['DONE', ...REASON_CODES];

const withTempDir = <T>(body: (dir: string) => T): T => {
  const dir = mkdtempSync(join(tmpdir(), 'ingest-state-prop-'));
  try {
    return body(dir);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
};

const randomKeys = (rng: Prng, count: number): string[] => {
  const keys = new Set<string>();
  while (keys.size < count) {
    // Small id/attempt ranges on purpose, so keys share prefixes (e.g. "12:1" vs "12:2" vs "1:2").
    keys.add(rng.bool(0.3) ? runKey(rng.int(1, 3), rng.int(1, 3)) : runKey(rng.int(1, 2 ** 40), rng.int(1, 5)));
  }
  return [...keys];
};

/** Outcome biased towards DONE so DONE-after-rejection and rejection-after-DONE both occur often. */
const randomOutcome = (rng: Prng): RunOutcome => (rng.bool(0.35) ? 'DONE' : rng.pick(REASON_CODES));

/** Reference model: a key's record follows its last allowed transition; DONE is absorbing. */
const applyModel = (model: StateFile, key: string, outcome: RunOutcome, at: string): void => {
  if (model.runs[key]?.outcome === 'DONE' && outcome !== 'DONE') return;
  model.runs[key] = { outcome, at };
};

/**
 * Simulated crash between temp write and rename: the same steps as writeStateAtomic (exclusive temp file in the
 * state file's directory, write, fsync) but the process "dies" before renameSync.
 */
const crashBeforeRename = (path: string, next: StateFile, rng: Prng): string => {
  const temp = join(path, '..', `.${basename(path)}.${process.pid}.${rng.string('0123456789abcdef', 12)}.tmp`);
  const fd = openSync(temp, 'wx', 0o600);
  const text = `${JSON.stringify(next, null, 2)}\n`;
  // Sometimes a torn (partial) write, sometimes a complete one.
  writeSync(fd, rng.bool() ? text : text.slice(0, rng.int(0, text.length - 1)));
  fsyncSync(fd);
  closeSync(fd);
  return basename(temp);
};

const sortedRuns = (state: StateFile) => Object.fromEntries(Object.entries(state.runs).sort(([a], [b]) => a.localeCompare(b)));

describe('Property 11: state idempotence (state file operations)', () => {
  test(`random operation sequences persist each key's final allowed transition (${STATE_ITERATIONS} seeded cases)`, () => {
    for (let iteration = 0; iteration < STATE_ITERATIONS; iteration++) {
      const seed = BASE_SEED + iteration;
      const rng = createPrng(seed);
      withTempDir(dir => {
        const path = join(dir, 'state.json');
        const keys = randomKeys(rng, rng.int(1, 6));
        const model: StateFile = emptyState();
        const doneAt = new Map<string, string>();
        const crashedTemps: string[] = [];
        let clock = Date.UTC(2026, 0, 1) + rng.int(0, 1_000_000) * 1000;
        const ops: string[] = [];
        const opCount = rng.int(5, 40);
        for (let step = 0; step < opCount; step++) {
          const label = () => `${caseLabel(seed, iteration, { keys, step })} ops=${ops.join(',')}`;
          const kind = rng.int(0, 9);
          if (kind <= 5) {
            // Record an outcome for a random key (repeats are frequent with few keys).
            const key = rng.pick(keys);
            const outcome = randomOutcome(rng);
            clock += rng.int(1, 3600) * 1000;
            const now = new Date(clock);
            ops.push(`record(${key},${outcome})`);
            const returned = recordOutcome(path, key, outcome, now);
            applyModel(model, key, outcome, now.toISOString());
            assert.deepEqual(sortedRuns(returned), sortedRuns(model), `recordOutcome return value: ${label()}`);
          } else if (kind <= 7) {
            ops.push('reload');
          } else if (kind === 8) {
            // Crash between temp write and rename while applying some candidate transition.
            const key = rng.pick(keys);
            const outcome = randomOutcome(rng);
            const candidate: StateFile = structuredClone(model);
            applyModel(candidate, key, outcome, new Date(clock + 1000).toISOString());
            ops.push(`crash(${key},${outcome})`);
            crashedTemps.push(crashBeforeRename(path, candidate, rng));
          } else {
            // Idempotent rewrite of what is on disk (another writer re-saving the same state).
            ops.push('rewrite');
            writeStateAtomic(path, readState(path));
          }
          // After every operation, the persisted state equals the model and DONE was never downgraded.
          const onDisk = readState(path);
          assert.deepEqual(sortedRuns(onDisk), sortedRuns(model), `persisted state: ${label()}`);
          for (const key of keys) {
            const record = onDisk.runs[key];
            if (doneAt.has(key)) {
              // Once DONE, always DONE; only a later DONE may refresh the timestamp.
              assert.equal(record?.outcome, 'DONE', `DONE downgraded for ${key}: ${label()}`);
              assert.ok(record.at >= doneAt.get(key)!, `DONE timestamp went backwards for ${key}: ${label()}`);
              assert.equal(isDone(onDisk, key), true, `isDone(${key}): ${label()}`);
            }
            if (record?.outcome === 'DONE') doneAt.set(key, record.at);
          }
        }
        // Final state: exactly each touched key's final allowed transition, nothing else.
        const final = readState(path);
        assert.deepEqual(sortedRuns(final), sortedRuns(model), `final state: ${caseLabel(seed, iteration, { keys })} ops=${ops.join(',')}`);
        // Crashed temp files are ignored by readers and were not adopted; successful writes left no temp files behind.
        const leftovers = readdirSync(dir).filter(name => name.endsWith('.tmp')).sort();
        assert.deepEqual(leftovers, [...crashedTemps].sort(), `temp files: ${caseLabel(seed, iteration, { keys })}`);
      });
    }
  });
});

describe('Property 11: state idempotence (ingestion)', () => {
  let backend: FakeBackend;
  before(async () => {
    backend = await startFakeBackend();
  });
  after(async () => {
    await backend.close();
  });

  test(`ingesting an already-DONE Run_Key performs zero GitHub reads and zero backend calls (${INGEST_ITERATIONS} seeded cases)`, async () => {
    const target = runKey(SCENARIO.workflowRunId, SCENARIO.runAttempt);
    for (let iteration = 0; iteration < INGEST_ITERATIONS; iteration++) {
      const seed = BASE_SEED + 0x10000 + iteration;
      const rng = createPrng(seed);
      const scenario = makeScenarioDir();
      try {
        backend.reset();
        const gateway = makeScenarioGateway();
        const config = scenario.config(backend.url);
        // A generated state file: random other keys with random outcomes, plus the target, which reached DONE
        // after an arbitrary history of rejections and may have later rejections that must not downgrade it.
        const others = randomKeys(rng, rng.int(0, 8)).filter(k => k !== target);
        const history: string[] = [];
        let clock = Date.UTC(2026, 0, 1);
        const record = (key: string, outcome: RunOutcome) => {
          clock += 1000;
          history.push(`${key}=${outcome}`);
          recordOutcome(config.statePath, key, outcome, new Date(clock));
        };
        for (const key of others) record(key, OUTCOMES[rng.int(0, OUTCOMES.length - 1)]!);
        for (let i = rng.int(0, 3); i > 0; i--) record(target, rng.pick(REASON_CODES));
        record(target, 'DONE');
        for (let i = rng.int(0, 3); i > 0; i--) record(rng.bool() ? target : rng.pick([target, ...others]), rng.pick(REASON_CODES));
        const before = readFileSync(config.statePath);
        const label = caseLabel(seed, iteration, { history });
        const deps: IngestDeps = {
          config, gateway, readAuthorization: () => readOperatorAuthorization(config.operatorHeaderFile),
        };
        const repeats = rng.int(1, 4);
        for (let r = 0; r < repeats; r++) {
          const outcome = await ingestOne(deps, {
            workflowRunId: SCENARIO.workflowRunId,
            runAttempt: SCENARIO.runAttempt,
            pullRequestNumber: rng.bool() ? SCENARIO.pullRequestNumber : undefined,
          });
          assert.equal(outcome.status, 'already-done', `status (repeat ${r}): ${label}`);
          assert.equal(outcome.registration, null, `registration (repeat ${r}): ${label}`);
          assert.deepEqual(outcome.uploadedSides, [], `uploads (repeat ${r}): ${label}`);
        }
        assert.deepEqual(gateway.calls, [], `GitHub reads: ${label}`);
        assert.deepEqual(backend.requests.map(q => `${q.method} ${q.path}`), [], `backend calls: ${label}`);
        assert.deepEqual(readFileSync(config.statePath), before, `state file changed: ${label}`);
      } finally {
        scenario.cleanup();
      }
    }
  });

  test(`repeated ingest of the same valid run registers once and uploads BASE and HEAD once (${INGEST_ITERATIONS} seeded cases)`, async () => {
    const target = runKey(SCENARIO.workflowRunId, SCENARIO.runAttempt);
    for (let iteration = 0; iteration < INGEST_ITERATIONS; iteration++) {
      const seed = BASE_SEED + 0x20000 + iteration;
      const rng = createPrng(seed);
      const scenario = makeScenarioDir();
      try {
        backend.reset();
        const gateway = makeScenarioGateway();
        const config = scenario.config(backend.url);
        const deps: IngestDeps = {
          config, gateway, readAuthorization: () => readOperatorAuthorization(config.operatorHeaderFile),
        };
        const plan: string[] = [];
        const label = () => caseLabel(seed, iteration, { plan });
        // Optional prior rejections of the same run (artifact listing unavailable): recorded, never DONE, no backend.
        const artifacts = gateway.fixtures.artifacts;
        const rejections = rng.int(0, 2);
        for (let i = 0; i < rejections; i++) {
          gateway.fixtures.artifacts = {};
          plan.push('reject');
          const outcome = await ingestOne(deps, { workflowRunId: SCENARIO.workflowRunId, runAttempt: rng.bool() ? SCENARIO.runAttempt : undefined });
          assert.equal(outcome.status, 'rejected', `prior rejection status: ${label()}`);
          assert.equal(isDone(readState(config.statePath), target), false, `rejection marked DONE: ${label()}`);
        }
        gateway.fixtures.artifacts = artifacts;
        assert.equal(backend.requests.length, 0, `rejections reached the backend: ${label()}`);
        // Repeated ingests, interleaved with unrelated state writes and reloads.
        const repeats = rng.int(2, 5);
        for (let r = 0; r < repeats; r++) {
          const knownAttempt = rng.bool();
          plan.push(knownAttempt ? 'ingest(attempt)' : 'ingest');
          gateway.calls.length = 0;
          const outcome = await ingestOne(deps, {
            workflowRunId: SCENARIO.workflowRunId, runAttempt: knownAttempt ? SCENARIO.runAttempt : undefined,
          });
          assert.equal(outcome.status, r === 0 ? 'ingested' : 'already-done', `status (repeat ${r}): ${label()}`);
          if (r > 0) {
            // Known attempt: zero reads. Unknown attempt: only the run read that supplies run_attempt.
            assert.deepEqual(gateway.calls, knownAttempt ? [] : [`getWorkflowRun:${SCENARIO.workflowRunId}`], `GitHub reads (repeat ${r}): ${label()}`);
          }
          if (rng.bool(0.4)) {
            const other = runKey(rng.int(1, 2 ** 40), rng.int(1, 5));
            const outcome2 = randomOutcome(rng);
            plan.push(`record(${other},${outcome2})`);
            if (other !== target) recordOutcome(config.statePath, other, outcome2);
          }
          if (rng.bool(0.3)) {
            // A late rejection for the DONE key (e.g. from a concurrent poll's stale view) must not downgrade it.
            plan.push('late-reject');
            recordOutcome(config.statePath, target, rng.pick(REASON_CODES));
          }
          assert.equal(isDone(readState(config.statePath), target), true, `DONE after repeat ${r}: ${label()}`);
        }
        assert.deepEqual(backend.requests.map(q => `${q.method} ${q.path.split('/').pop()}`), ['POST runs', 'PUT BASE', 'PUT HEAD'],
          `backend calls in total: ${label()}`);
        assert.equal(backend.sides.size, 2, `stored sides: ${label()}`);
      } finally {
        scenario.cleanup();
      }
    }
  });
});

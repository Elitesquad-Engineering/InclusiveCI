// Focused wiring tests for the orchestrator and CLI. The full acceptance scenarios A-H live in task 6.3.
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { main } from '../src/cli.ts';
import { ingestOne, pollRuns } from '../src/ingest.ts';
import type { IngestDeps } from '../src/ingest.ts';
import { readOperatorAuthorization } from '../src/register.ts';
import { acquireLock, readState } from '../src/state.ts';
import type { FakeGateway } from './support/fake-gateway.ts';
import { OPERATOR_TOKEN, startFakeBackend } from './support/fake-backend.ts';
import type { FakeBackend } from './support/fake-backend.ts';
import { SCENARIO, makeScenarioDir, makeScenarioGateway } from './support/ingest-fixtures.ts';
import type { ScenarioDir } from './support/ingest-fixtures.ts';

let backend: FakeBackend;
let scenario: ScenarioDir;
let gateway: FakeGateway;
before(async () => {
  backend = await startFakeBackend();
});
after(async () => {
  await backend.close();
  scenario?.cleanup();
});
beforeEach(() => {
  scenario?.cleanup();
  scenario = makeScenarioDir();
  gateway = makeScenarioGateway();
  backend.reset();
});

const deps = (): IngestDeps => {
  const config = scenario.config(backend.url);
  return { config, gateway, readAuthorization: () => readOperatorAuthorization(config.operatorHeaderFile) };
};
const key = `${SCENARIO.workflowRunId}:${SCENARIO.runAttempt}`;

describe('ingestOne', () => {
  test('valid run: registers from GitHub facts, uploads BASE then HEAD, records DONE', async () => {
    const outcome = await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId });
    assert.deepEqual([outcome.status, outcome.reason, outcome.registration, outcome.uploadedSides],
      ['ingested', null, 'created', ['BASE', 'HEAD']]);
    assert.deepEqual(backend.requests.map(r => `${r.method} ${r.path.split('/').pop()}`), ['POST runs', 'PUT BASE', 'PUT HEAD']);
    const registered = JSON.parse(backend.requests[0]!.body.toString('utf8'));
    assert.equal(registered.runId, SCENARIO.runId);
    assert.equal(registered.baseSha, SCENARIO.mergeBaseSha);
    assert.equal(registered.headSha, SCENARIO.headSha);
    assert.equal(readState(scenario.config(backend.url).statePath).runs[key]!.outcome, 'DONE');
    // The PR head was re-read immediately before registering.
    assert.equal(gateway.calls.filter(c => c.startsWith('getPullRequest:')).length, 2);
  });

  test('DONE Run_Key with a known attempt is a no-op: no gateway or backend calls', async () => {
    await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId });
    gateway.calls.length = 0;
    backend.requests.length = 0;
    const outcome = await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId, runAttempt: SCENARIO.runAttempt });
    assert.equal(outcome.status, 'already-done');
    assert.deepEqual([gateway.calls, backend.requests.length], [[], 0]);
  });

  test('failed run: SCAN_FAILED, no registration, not DONE', async () => {
    gateway.fixtures.runs![SCENARIO.workflowRunId]!.conclusion = 'failure';
    const outcome = await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId });
    assert.deepEqual([outcome.status, outcome.reason], ['rejected', 'SCAN_FAILED']);
    assert.equal(backend.requests.length, 0);
    assert.equal(readState(scenario.config(backend.url).statePath).runs[key]!.outcome, 'SCAN_FAILED');
  });

  test('backend error after registration leaves the Run_Key not done', async () => {
    backend.override = r => (r.method === 'PUT' && r.path.endsWith('/HEAD') ? { status: 500 } : undefined);
    const outcome = await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId });
    backend.override = null;
    assert.deepEqual([outcome.reason, outcome.uploadedSides], ['BACKEND_ERROR', ['BASE']]);
    assert.equal(readState(scenario.config(backend.url).statePath).runs[key]!.outcome, 'BACKEND_ERROR');
    // A sequential retry re-registers (token rotated) and completes with the newest token.
    const retry = await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId });
    assert.deepEqual([retry.status, retry.registration], ['ingested', 'token-rotated']);
  });

  test('a held lock gives LOCK_HELD with no reads', async () => {
    const held = acquireLock(scenario.config(backend.url).lockPath);
    assert.ok(held.ok);
    const outcome = await ingestOne(deps(), { workflowRunId: SCENARIO.workflowRunId });
    held.lock.release();
    assert.equal(outcome.reason, 'LOCK_HELD');
    assert.deepEqual(gateway.calls, []);
  });

  test('poll ingests only the newest run per PR and marks older runs SUPERSEDED without reads', async () => {
    const older = SCENARIO.workflowRunId - 5;
    const lister = { listCompletedPullRequestRuns: async () => [
      { id: older, run_attempt: 1, head_sha: 'f'.repeat(40), pull_requests: [SCENARIO.pullRequestNumber] },
      { id: SCENARIO.workflowRunId, run_attempt: 1, head_sha: SCENARIO.headSha, pull_requests: [SCENARIO.pullRequestNumber] },
    ] };
    const outcomes = await pollRuns(deps(), lister);
    assert.deepEqual(outcomes.map(o => [o.workflowRunId, o.status, o.reason]),
      [[older, 'rejected', 'SUPERSEDED'], [SCENARIO.workflowRunId, 'ingested', null]]);
    assert.ok(!gateway.calls.some(c => c.includes(String(older))));
  });
});

describe('cli', () => {
  const capture = () => {
    const out: string[] = [];
    const err: string[] = [];
    return { out, err, io: { out: (l: string) => out.push(l), err: (l: string) => err.push(l), env: {} } };
  };

  test('ingest prints a token-free JSON summary and exits 0', async () => {
    const configPath = join(scenario.dir, 'config.json');
    const config = scenario.config(backend.url);
    writeFileSync(configPath, JSON.stringify({ ...config, limits: { ...config.limits } }));
    const c = capture();
    const code = await main(['ingest', '--config', configPath, '--run', String(SCENARIO.workflowRunId)], c.io,
      { makeGateway: () => Object.assign(gateway, { listCompletedPullRequestRuns: async () => [] }) });
    assert.equal(code, 0, c.err.join('\n'));
    assert.deepEqual(JSON.parse(c.out[0]!), {
      workflowRunId: SCENARIO.workflowRunId, runAttempt: 1, status: 'ingested', reason: null,
      registration: 'created', uploadedSides: ['BASE', 'HEAD'],
    });
    const printed = [...c.out, ...c.err].join('\n');
    for (const secret of [OPERATOR_TOKEN, scenario.headerFile, ...backend.tokens.values()]) assert.ok(!printed.includes(secret));
  });

  test('non-loopback backend config exits 2 with NON_LOOPBACK_BACKEND and never prints the header path', async () => {
    const configPath = join(scenario.dir, 'config.json');
    const config = scenario.config(backend.url);
    writeFileSync(configPath, JSON.stringify({ ...config, backendUrl: 'http://localhost:8080' }));
    const c = capture();
    const code = await main(['poll', '--config', configPath], c.io, { makeGateway: () => { throw new Error('must not build gateway'); } });
    assert.equal(code, 2);
    assert.deepEqual(JSON.parse(c.out[0]!), { status: 'error', reason: 'NON_LOOPBACK_BACKEND' });
    assert.ok(![...c.out, ...c.err].join('\n').includes(scenario.headerFile));
  });

  test('usage errors exit 2', async () => {
    for (const argv of [[], ['ingest'], ['ingest', '--run', 'abc', '--config', 'x'], ['poll', '--run', '1', '--config', 'x'], ['bogus']]) {
      const c = capture();
      assert.equal(await main(argv, c.io), 2, argv.join(' '));
    }
  });
});

// Unit tests for BASE/HEAD multipart upload (Requirements 4.1, 4.3, 4.7) against an in-process loopback fake backend.
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { Secret, buildRegistration, registerRun } from '../src/register.ts';
import { uploadEvidence, uploadPath } from '../src/upload.ts';
import { OPERATOR_TOKEN, startFakeBackend } from './support/fake-backend.ts';
import type { FakeBackend } from './support/fake-backend.ts';
import { SCENARIO, makeScenarioDir } from './support/ingest-fixtures.ts';
import type { ScenarioDir } from './support/ingest-fixtures.ts';

const enc = (s: string) => new TextEncoder().encode(s);
const EVIDENCE = {
  BASE: { scanResultBytes: enc('{"side":"BASE"}'), provenanceBytes: enc('{"p":"BASE"}') },
  HEAD: { scanResultBytes: enc('{"side":"HEAD"}'), provenanceBytes: enc('{"p":"HEAD"}') },
};

let backend: FakeBackend;
let scenario: ScenarioDir;
let attempt = 10;
before(async () => {
  backend = await startFakeBackend();
  scenario = makeScenarioDir();
});
after(async () => {
  await backend.close();
  scenario.cleanup();
});
beforeEach(() => {
  backend.override = null;
  attempt += 1;
});

async function register(): Promise<{ token: Secret; runId: string }> {
  const body = buildRegistration(scenario.config(backend.url), {
    workflowRunId: SCENARIO.workflowRunId, runAttempt: attempt, pullRequestNumber: 1,
    mergeBaseSha: SCENARIO.mergeBaseSha, headSha: SCENARIO.headSha,
  });
  const result = await registerRun({ backendUrl: backend.url }, new Secret(`Bearer ${OPERATOR_TOKEN}`), body);
  assert.ok(result.ok);
  return { token: result.uploadToken, runId: body.runId };
}

const puts = () => backend.requests.filter(r => r.method === 'PUT');

describe('uploadEvidence', () => {
  test('uploads BASE then HEAD as multipart scanResult + provenance with the exact bytes', async () => {
    const { token, runId } = await register();
    const before = puts().length;
    const result = await uploadEvidence({ backendUrl: backend.url }, token, runId, attempt, EVIDENCE);
    assert.ok(result.ok);
    assert.deepEqual(result.sides.map(s => [s.side, s.ok && s.result]), [['BASE', 'stored'], ['HEAD', 'stored']]);
    const sent = puts().slice(before);
    assert.deepEqual(sent.map(r => r.path), [uploadPath(runId, attempt, 'BASE'), uploadPath(runId, attempt, 'HEAD')]);
    for (const [i, side] of (['BASE', 'HEAD'] as const).entries()) {
      const parts = sent[i]!.parts!;
      assert.deepEqual(Object.keys(parts).sort(), ['provenance', 'scanResult']);
      assert.deepEqual(new Uint8Array(parts.scanResult![0]!.bytes), EVIDENCE[side].scanResultBytes);
      assert.deepEqual(new Uint8Array(parts.provenance![0]!.bytes), EVIDENCE[side].provenanceBytes);
      assert.equal(sent[i]!.authorization, `Bearer ${token.reveal()}`);
    }
  });

  test('an identical repeat (200 identical) is success', async () => {
    const { token, runId } = await register();
    assert.ok((await uploadEvidence({ backendUrl: backend.url }, token, runId, attempt, EVIDENCE)).ok);
    const again = await uploadEvidence({ backendUrl: backend.url }, token, runId, attempt, EVIDENCE);
    assert.ok(again.ok);
    assert.deepEqual(again.sides.map(s => s.ok && s.result), ['identical', 'identical']);
  });

  test('a BASE failure stops before HEAD and reports BACKEND_ERROR', async () => {
    const { token, runId } = await register();
    const before = puts().length;
    backend.override = r => (r.method === 'PUT' ? { status: 409, body: { error: 'conflict' } } : undefined);
    const result = await uploadEvidence({ backendUrl: backend.url }, token, runId, attempt, EVIDENCE);
    assert.equal(result.ok, false);
    if (result.ok) return;
    assert.deepEqual([result.failure.side, result.failure.reason, result.failure.status, result.uploaded], ['BASE', 'BACKEND_ERROR', 409, []]);
    assert.equal(puts().length - before, 1);
  });

  test('a HEAD failure reports BASE as uploaded', async () => {
    const { token, runId } = await register();
    backend.override = r => (r.method === 'PUT' && r.path.endsWith('/HEAD') ? { status: 413 } : undefined);
    const result = await uploadEvidence({ backendUrl: backend.url }, token, runId, attempt, EVIDENCE);
    assert.equal(result.ok, false);
    if (!result.ok) assert.deepEqual([result.failure.side, result.failure.status, result.uploaded], ['HEAD', 413, ['BASE']]);
  });

  test('wrong token (401) and unrecognised success bodies are failures', async () => {
    const { runId } = await register();
    const unauthorized = await uploadEvidence({ backendUrl: backend.url }, new Secret('wrong'), runId, attempt, EVIDENCE);
    assert.equal(unauthorized.ok, false);
    if (!unauthorized.ok) assert.equal(unauthorized.failure.status, 401);

    const { token } = await register();
    for (const forced of [{ status: 200, body: { result: 'stored' } }, { status: 201, body: { result: 'identical' } }, { status: 204 }]) {
      backend.override = r => (r.method === 'PUT' ? forced : undefined);
      const result = await uploadEvidence({ backendUrl: backend.url }, token, runId, attempt, EVIDENCE);
      assert.equal(result.ok, false, JSON.stringify(forced));
    }
  });

  test('uploadPath validates its inputs', () => {
    assert.throws(() => uploadPath('NOT-A-UUID', 1, 'BASE'), TypeError);
    assert.throws(() => uploadPath(SCENARIO.runId, 0, 'BASE'), TypeError);
    assert.throws(() => uploadPath(SCENARIO.runId, 1, '../x' as 'BASE'), TypeError);
  });
});

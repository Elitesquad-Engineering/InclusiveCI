// Unit tests for registration (Requirements 2.4, 4.1, 4.3, 4.4, 4.7) against an in-process loopback fake backend.
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { inspect } from 'node:util';
import {
  OperatorHeaderError, Secret, backendEndpoint, buildRegistration, readOperatorAuthorization, registerRun,
} from '../src/register.ts';
import type { RegistrationFacts } from '../src/register.ts';
import { uploadSide } from '../src/upload.ts';
import { OPERATOR_TOKEN, startFakeBackend } from './support/fake-backend.ts';
import type { FakeBackend } from './support/fake-backend.ts';
import { SCENARIO, makeScenarioDir } from './support/ingest-fixtures.ts';
import type { ScenarioDir } from './support/ingest-fixtures.ts';

const FACTS: RegistrationFacts = {
  workflowRunId: SCENARIO.workflowRunId, runAttempt: 1, pullRequestNumber: SCENARIO.pullRequestNumber,
  mergeBaseSha: SCENARIO.mergeBaseSha, headSha: SCENARIO.headSha,
};

let backend: FakeBackend;
let scenario: ScenarioDir;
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
});

describe('readOperatorAuthorization', () => {
  test('reads one Authorization line, with or without a trailing newline', () => {
    assert.equal(readOperatorAuthorization(scenario.headerFile).reveal(), `Bearer ${OPERATOR_TOKEN}`);
    const bare = join(scenario.dir, 'bare');
    writeFileSync(bare, 'authorization: bearer abc.DEF-123');
    assert.equal(readOperatorAuthorization(bare).reveal(), 'Bearer abc.DEF-123');
  });

  test('rejects malformed files without revealing the path or contents', () => {
    const cases = ['', 'Bearer secret-xyz\n', 'Authorization: Basic secret-xyz\n', 'Authorization: Bearer secret-xyz\nextra\n',
      'Authorization: Bearer secret xyz\n', 'Authorization: Bearer \n'];
    for (const [i, text] of cases.entries()) {
      const file = join(scenario.dir, `bad-header-${i}`);
      writeFileSync(file, text);
      assert.throws(() => readOperatorAuthorization(file), (error: Error) => {
        assert.ok(error instanceof OperatorHeaderError, `case ${i}`);
        assert.ok(!error.message.includes(file) && !error.message.includes('secret'), `case ${i}`);
        return true;
      });
    }
    assert.throws(() => readOperatorAuthorization(join(scenario.dir, 'missing')), OperatorHeaderError);
  });

  test('Secret never stringifies its value', () => {
    const secret = new Secret('top-secret-value');
    const rendered = [String(secret), `${secret}`, JSON.stringify({ secret }), inspect(secret), inspect({ secret })].join(' ');
    assert.ok(!rendered.includes('top-secret-value'), rendered);
  });
});

describe('buildRegistration', () => {
  test('uses GitHub facts and trusted config only', () => {
    const config = scenario.config(backend.url);
    assert.deepEqual(buildRegistration(config, FACTS), {
      repositoryId: SCENARIO.repositoryId, repositoryFullName: SCENARIO.repositoryFullName, installationId: SCENARIO.installationId,
      pullRequestNumber: SCENARIO.pullRequestNumber, runId: SCENARIO.runId, attempt: 1, baseSelection: 'MERGE_BASE',
      baseSha: SCENARIO.mergeBaseSha, headSha: SCENARIO.headSha, manifestSha256: SCENARIO.trustedManifestSha256,
      configurationHash: SCENARIO.trustedConfigurationHash, scannerRevision: SCENARIO.trustedRevision,
    });
  });
});

describe('registerRun', () => {
  const auth = () => new Secret(`Bearer ${OPERATOR_TOKEN}`);

  test('Created, then identical repeat rotates the token and only the newest token works', async () => {
    const body = buildRegistration(scenario.config(backend.url), { ...FACTS, runAttempt: 2 });
    const first = await registerRun({ backendUrl: backend.url }, auth(), body);
    assert.ok(first.ok);
    assert.equal(first.kind, 'Created');
    const second = await registerRun({ backendUrl: backend.url }, auth(), body);
    assert.ok(second.ok);
    assert.equal(second.kind, 'TokenRotated');
    assert.notEqual(second.uploadToken.reveal(), first.uploadToken.reveal());

    const docs = { scanResultBytes: new Uint8Array([123, 125]), provenanceBytes: new Uint8Array([123, 125]) };
    const stale = await uploadSide({ backendUrl: backend.url }, first.uploadToken, body.runId, 2, 'BASE', docs);
    assert.equal(stale.ok, false);
    if (!stale.ok) assert.equal(stale.status, 401);
    const fresh = await uploadSide({ backendUrl: backend.url }, second.uploadToken, body.runId, 2, 'BASE', docs);
    assert.ok(fresh.ok);

    const request = backend.requests.find(r => r.method === 'POST')!;
    assert.equal(request.authorization, `Bearer ${OPERATOR_TOKEN}`);
    assert.deepEqual(JSON.parse(request.body.toString('utf8')), body);
  });

  test('conflicting values give REGISTRATION_CONFLICT', async () => {
    const body = buildRegistration(scenario.config(backend.url), { ...FACTS, runAttempt: 3 });
    assert.ok((await registerRun({ backendUrl: backend.url }, auth(), body)).ok);
    const result = await registerRun({ backendUrl: backend.url }, auth(), { ...body, headSha: 'e'.repeat(40) });
    assert.deepEqual(result.ok ? null : [result.reason, result.status], ['REGISTRATION_CONFLICT', 409]);
  });

  test('other statuses, malformed success bodies, and network failures give BACKEND_ERROR', async () => {
    const body = buildRegistration(scenario.config(backend.url), { ...FACTS, runAttempt: 4 });
    const wrongOperator = await registerRun({ backendUrl: backend.url }, new Secret('Bearer nope'), body);
    assert.deepEqual(wrongOperator.ok ? null : [wrongOperator.reason, wrongOperator.status], ['BACKEND_ERROR', 401]);

    for (const forced of [{ status: 422, body: { error: 'manifest' } }, { status: 400 }, { status: 500 },
      { status: 201, body: { runId: body.runId, attempt: 4 } }, { status: 200, body: { runId: 'other', attempt: 4, uploadToken: 't' } }]) {
      backend.override = () => forced;
      const result = await registerRun({ backendUrl: backend.url }, auth(), body);
      assert.deepEqual(result.ok ? null : [result.reason, result.status], ['BACKEND_ERROR', forced.status], JSON.stringify(forced));
    }

    const closed = await startFakeBackend();
    const url = closed.url;
    await closed.close();
    const refused = await registerRun({ backendUrl: url }, auth(), body);
    assert.deepEqual(refused.ok ? null : [refused.reason, refused.status], ['BACKEND_ERROR', null]);
  });

  test('error details never contain token material', async () => {
    const body = buildRegistration(scenario.config(backend.url), { ...FACTS, runAttempt: 5 });
    backend.override = () => ({ status: 500, body: { error: OPERATOR_TOKEN } });
    const result = await registerRun({ backendUrl: backend.url }, auth(), body);
    assert.ok(!JSON.stringify(result).includes(OPERATOR_TOKEN));
  });
});

describe('backendEndpoint', () => {
  test('stays on the loopback origin', () => {
    assert.equal(backendEndpoint('http://127.0.0.1:8080', '/api/v1/runs').href, 'http://127.0.0.1:8080/api/v1/runs');
    assert.throws(() => backendEndpoint('http://127.0.0.1:8080', '//example.com/api/v1/runs'), TypeError);
  });
});

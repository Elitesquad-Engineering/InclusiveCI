// Acceptance scenarios A-H for the Local Ingester (task 6.3; Requirements 4.1-4.7, 5.1, 5.2).
//
// Every scenario runs end to end through ingestOne / ingestRun / pollRuns (and the CLI where it adds coverage) with
// the in-memory FakeGateway and the fake backend listening on 127.0.0.1. No other network access. Each rejection
// scenario asserts zero backend requests, that the operator header was never read, that the Run_Key is not DONE,
// and that the outcome summary contains neither token nor the operator header path.
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import type { IngestConfig } from '../src/config.ts';
import { EXIT, main, summarize } from '../src/cli.ts';
import type { PullRequest, WorkflowRun, WorkflowRunLister } from '../src/github/gateway.ts';
import { ingestOne, ingestRun, pollRuns, runWithLock } from '../src/ingest.ts';
import type { IngestDeps, IngestOutcome } from '../src/ingest.ts';
import { readOperatorAuthorization } from '../src/register.ts';
import { computeRunId } from '../src/runid.ts';
import { acquireLock, readState, runKey } from '../src/state.ts';
import { SCAN_FAILED_MESSAGE } from '../src/validate/metadata.ts';
import type { FakeGateway } from './support/fake-gateway.ts';
import { OPERATOR_TOKEN, startFakeBackend } from './support/fake-backend.ts';
import type { FakeBackend } from './support/fake-backend.ts';
import { SCENARIO, evidenceEntries, makeScenarioDir, makeScenarioGateway } from './support/ingest-fixtures.ts';
import type { ScenarioDir } from './support/ingest-fixtures.ts';
import { sha256Digest } from './support/validate-fixtures.ts';
import { buildZip } from './support/zip-writer.ts';
import type { WriterEntry } from './support/zip-writer.ts';

const S = SCENARIO;
const OTHER_SHA = 'e'.repeat(40);
const MOVED_HEAD_SHA = '9'.repeat(40);
const KEY = runKey(S.workflowRunId, S.runAttempt);

let backend: FakeBackend;
let scenario: ScenarioDir;
/** Every upload token the fake backend ever issued in this file (reset() clears backend.tokens). */
const issuedTokens = new Set<string>();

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
  backend.reset();
});

// ---------------------------------------------------------------------------------------------------------------
// Helpers

type Json = Record<string, any>;
const enc = new TextEncoder();
const dec = new TextDecoder();

/** The fixture evidence entries with `edit` applied to the parsed documents (keyed by entry name). */
function editedEntries(edit: (docs: Record<string, Json>) => void): WriterEntry[] {
  const entries = evidenceEntries();
  const docs: Record<string, Json> = Object.fromEntries(entries.map(e => [e.name, JSON.parse(dec.decode(e.data))]));
  edit(docs);
  return entries.map(e => ({ name: e.name, data: enc.encode(`${JSON.stringify(docs[e.name], null, 2)}\n`) }));
}

interface Harness {
  gateway: FakeGateway;
  config: IngestConfig;
  deps: IngestDeps;
  /** How many times the operator header file was read. */
  authReads: number;
}

function harness(gateway: FakeGateway = makeScenarioGateway()): Harness {
  const config = scenario.config(backend.url);
  const h: Harness = { gateway, config, authReads: 0, deps: undefined as unknown as IngestDeps };
  h.deps = {
    config,
    gateway,
    readAuthorization: () => {
      h.authReads++;
      return readOperatorAuthorization(config.operatorHeaderFile);
    },
  };
  return h;
}

function secrets(): string[] {
  for (const token of backend.tokens.values()) issuedTokens.add(token);
  return [OPERATOR_TOKEN, scenario.headerFile, ...issuedTokens];
}

function assertTokenFree(text: string, label = 'output'): void {
  for (const secret of secrets()) assert.ok(!text.includes(secret), `${label} leaked secret material`);
  assert.ok(!/Bearer\s/i.test(text), `${label} contains a bearer header`);
}

function assertOutcomeTokenFree(outcome: IngestOutcome): void {
  assertTokenFree(`${JSON.stringify(summarize(outcome))}\n${outcome.detail}`, 'outcome summary/detail');
}

/** A rejection with no registration, no upload, no backend contact, no header read, and no DONE record. */
function assertRejectedWithoutBackend(h: Harness, outcome: IngestOutcome, reason: string, label = reason): void {
  assert.equal(outcome.status, 'rejected', `${label}: status (${outcome.detail})`);
  assert.equal(outcome.reason, reason, `${label}: reason (${outcome.detail})`);
  assert.equal(outcome.registration, null, `${label}: registration`);
  assert.deepEqual(outcome.uploadedSides, [], `${label}: uploadedSides`);
  assert.equal(backend.requests.length, 0, `${label}: backend requests`);
  assert.equal(h.authReads, 0, `${label}: operator header read`);
  assert.notEqual(readState(h.config.statePath).runs[KEY]?.outcome, 'DONE', `${label}: Run_Key must not be DONE`);
  assertOutcomeTokenFree(outcome);
}

const downloaded = (h: Harness) => h.gateway.calls.some(c => c.startsWith('downloadArtifactZip:'));
const artifactTouched = (h: Harness) => h.gateway.calls.some(c => c.startsWith('listRunArtifacts:') || c.startsWith('downloadArtifactZip:'));

/** Make the N-th and later reads of a gateway method return a modified record. */
function changeOnRead<K extends 'getPullRequest' | 'getWorkflowRun'>(gateway: FakeGateway, method: K, fromCall: number,
  change: (value: K extends 'getPullRequest' ? PullRequest : WorkflowRun) => void): void {
  const original = (gateway[method] as (n: number) => Promise<any>).bind(gateway);
  let calls = 0;
  (gateway as any)[method] = async (n: number) => {
    const value = await original(n);
    if (++calls >= fromCall) change(value);
    return value;
  };
}

function capture() {
  const out: string[] = [];
  const err: string[] = [];
  return { out, err, io: { out: (l: string) => out.push(l), err: (l: string) => err.push(l), env: {} } };
}

function writeCliConfig(config: IngestConfig): string {
  const path = join(scenario.dir, 'config.json');
  writeFileSync(path, JSON.stringify(config));
  return path;
}

const asCliGateway = (gateway: FakeGateway, lister: WorkflowRunLister['listCompletedPullRequestRuns'] = async () => []) =>
  () => Object.assign(gateway, { listCompletedPullRequestRuns: lister });

// ---------------------------------------------------------------------------------------------------------------

describe('Scenario A: valid workflow metadata and artifact are registered then uploaded', () => {
  test('A: POST registration from GitHub facts, then PUT BASE, then PUT HEAD with the exact validated bytes; state DONE', async () => {
    // PR base differs from the compare merge base, so baseSha can only come from the compare API.
    const entries = editedEntries(docs => { docs['identity.json']!.base_sha = OTHER_SHA; });
    const gateway = makeScenarioGateway(buildZip(entries));
    gateway.fixtures.pullRequests![S.pullRequestNumber]!.base.sha = OTHER_SHA;
    gateway.fixtures.runs![S.workflowRunId]!.pull_requests[0]!.base.sha = OTHER_SHA;
    gateway.fixtures.compares = { [`${OTHER_SHA}...${S.headSha}`]: { mergeBaseSha: S.mergeBaseSha } };
    const h = harness(gateway);

    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });

    assert.deepEqual([outcome.status, outcome.reason, outcome.registration, outcome.uploadedSides],
      ['ingested', null, 'created', ['BASE', 'HEAD']], outcome.detail);
    const runId = computeRunId(S.repositoryId, S.workflowRunId);
    assert.equal(runId, S.runId);
    assert.deepEqual(backend.requests.map(r => `${r.method} ${r.path}`), [
      'POST /api/v1/runs',
      `PUT /api/v1/runs/${runId}/attempts/1/sides/BASE`,
      `PUT /api/v1/runs/${runId}/attempts/1/sides/HEAD`,
    ]);

    const [post, putBase, putHead] = backend.requests;
    assert.equal(post!.authorization, `Bearer ${OPERATOR_TOKEN}`);
    assert.deepEqual(JSON.parse(post!.body.toString('utf8')), {
      repositoryId: S.repositoryId,
      repositoryFullName: S.repositoryFullName,
      installationId: S.installationId,
      pullRequestNumber: S.pullRequestNumber,
      runId,
      attempt: S.runAttempt,
      baseSelection: 'MERGE_BASE',
      baseSha: S.mergeBaseSha, // compare-API merge base, not the PR base (OTHER_SHA)
      headSha: S.headSha, // fresh PR head
      manifestSha256: S.trustedManifestSha256,
      configurationHash: S.trustedConfigurationHash,
      scannerRevision: S.trustedRevision,
    });

    const token = backend.tokens.get(`${runId}:1`);
    assert.ok(token);
    const bytes = (name: string) => Buffer.from(entries.find(e => e.name === name)!.data);
    for (const [put, side] of [[putBase!, 'BASE'], [putHead!, 'HEAD']] as const) {
      assert.equal(put.authorization, `Bearer ${token}`, `${side} uses the upload token`);
      assert.deepEqual(Object.keys(put.parts ?? {}).sort(), ['provenance', 'scanResult']);
      assert.ok(put.parts!.scanResult![0]!.bytes.equals(bytes(`${side}/scan-result.json`)), `${side} scanResult bytes`);
      assert.ok(put.parts!.provenance![0]!.bytes.equals(bytes(`${side}/provenance.json`)), `${side} provenance bytes`);
    }

    assert.equal(readState(h.config.statePath).runs[KEY]!.outcome, 'DONE');
    assert.equal(h.authReads, 1);
    assertOutcomeTokenFree(outcome);
  });

  test('A via CLI: exit 0 and stdout/stderr never contain the upload token, operator token, or header path', async () => {
    const h = harness();
    const c = capture();
    const code = await main(['ingest', '--config', writeCliConfig(h.config), '--run', String(S.workflowRunId)], c.io,
      { makeGateway: asCliGateway(h.gateway) });
    assert.equal(code, EXIT.OK, c.err.join('\n'));
    assert.deepEqual(JSON.parse(c.out[0]!), {
      workflowRunId: S.workflowRunId, runAttempt: 1, status: 'ingested', reason: null,
      registration: 'created', uploadedSides: ['BASE', 'HEAD'],
    });
    assert.ok(backend.tokens.size > 0);
    assertTokenFree([...c.out, ...c.err].join('\n'), 'CLI output');
  });
});

describe('Scenario B: wrong artifact digest', () => {
  test('B: declared digest does not match the downloaded bytes -> DIGEST_MISMATCH, zero backend calls', async () => {
    const h = harness();
    h.gateway.fixtures.artifacts![S.workflowRunId]![0]!.digest = sha256Digest(enc.encode('some other artifact'));
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assertRejectedWithoutBackend(h, outcome, 'DIGEST_MISMATCH');
  });

  test('B: downloaded bytes tampered (same length) -> DIGEST_MISMATCH, zero backend calls', async () => {
    const h = harness();
    const zip = h.gateway.fixtures.zips![S.artifactId]!;
    zip[100] = zip[100]! ^ 0xff;
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assertRejectedWithoutBackend(h, outcome, 'DIGEST_MISMATCH');
  });
});

describe('Scenario C: wrong HEAD SHA or wrong PR number', () => {
  const docCases: [string, (docs: Record<string, Json>) => void][] = [
    ['identity.json head_sha claims a different head', docs => { docs['identity.json']!.head_sha = OTHER_SHA; }],
    ['HEAD scan-result commitSha claims a different head', docs => { docs['HEAD/scan-result.json']!.commitSha = OTHER_SHA; }],
    ['HEAD scan-result comparison.headSha claims a different head', docs => { docs['HEAD/scan-result.json']!.comparison.headSha = OTHER_SHA; }],
    ['HEAD provenance build.commitSha claims a different head', docs => { docs['HEAD/provenance.json']!.build.commitSha = OTHER_SHA; }],
    ['identity.json pull_request_number is wrong', docs => { docs['identity.json']!.pull_request_number = 2; }],
    ['HEAD scan-result pullRequestNumber is wrong', docs => { docs['HEAD/scan-result.json']!.pullRequestNumber = 2; }],
  ];
  for (const [label, edit] of docCases) {
    test(`C: ${label} -> DOC_MISMATCH, zero backend calls`, async () => {
      const h = harness(makeScenarioGateway(buildZip(editedEntries(edit))));
      const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assertRejectedWithoutBackend(h, outcome, 'DOC_MISMATCH', label);
    });
  }

  test('C: run.head_sha differs from the fresh PR head -> STALE, zero backend calls, artifact never downloaded', async () => {
    const h = harness();
    h.gateway.fixtures.pullRequests![S.pullRequestNumber]!.head.sha = MOVED_HEAD_SHA;
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assertRejectedWithoutBackend(h, outcome, 'STALE');
    assert.equal(artifactTouched(h), false);
  });

  test('C: requested PR number not in run.pull_requests -> PR_INVALID, zero backend calls', async () => {
    const h = harness();
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId, pullRequestNumber: S.pullRequestNumber + 1 });
    assertRejectedWithoutBackend(h, outcome, 'PR_INVALID');
    assert.equal(artifactTouched(h), false);
  });

  test('C: GitHub returns a PR record with a different number -> PR_INVALID, zero backend calls', async () => {
    const h = harness();
    h.gateway.fixtures.pullRequests![S.pullRequestNumber]!.number = S.pullRequestNumber + 1;
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assertRejectedWithoutBackend(h, outcome, 'PR_INVALID');
  });
});

describe('Scenario D: wrong scanner revision in evidence', () => {
  const cases: [string, (docs: Record<string, Json>) => void][] = [
    ['HEAD scan-result scanner.revision', docs => { docs['HEAD/scan-result.json']!.scanner.revision = OTHER_SHA; }],
    ['BASE scan-result scanner.revision', docs => { docs['BASE/scan-result.json']!.scanner.revision = OTHER_SHA; }],
    ['HEAD provenance scanner.revision', docs => { docs['HEAD/provenance.json']!.scanner.revision = OTHER_SHA; }],
  ];
  for (const [label, edit] of cases) {
    test(`D: ${label} differs from the trusted revision -> DOC_MISMATCH, zero backend calls`, async () => {
      const h = harness(makeScenarioGateway(buildZip(editedEntries(edit))));
      const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assertRejectedWithoutBackend(h, outcome, 'DOC_MISMATCH', label);
    });
  }
});

describe('Scenario E: unsafe ZIP entries', () => {
  const MiB = 1024 * 1024;
  const replace = (name: string, entry: WriterEntry) => evidenceEntries().map(e => (e.name === name ? entry : e));
  const cases: [string, () => WriterEntry[]][] = [
    ['path traversal entry ../identity.json', () => [...evidenceEntries(), { name: '../identity.json', data: enc.encode('{}') }]],
    ['absolute path entry /identity.json', () => replace('identity.json', { name: '/identity.json', data: enc.encode('{}') })],
    ['extra entry HEAD/screenshot.png', () => [...evidenceEntries(), { name: 'HEAD/screenshot.png', data: enc.encode('png') }]],
    ['symlink entry identity.json', () => replace('identity.json',
      { name: 'identity.json', data: enc.encode('/etc/passwd'), externalAttrs: (0o120777 << 16) >>> 0 })],
    ['decompression bomb: 2 MiB of zeros declared as 600 bytes', () => {
      const bomb = new Uint8Array(2 * MiB);
      return replace('HEAD/scan-result.json', {
        name: 'HEAD/scan-result.json', data: bomb, local: { uncompressedSize: 600 }, central: { uncompressedSize: 600 },
      });
    }],
    ['entry over the 1 MiB per-entry limit', () => replace('HEAD/scan-result.json',
      { name: 'HEAD/scan-result.json', data: new Uint8Array(MiB + 1) })],
  ];
  for (const [label, build] of cases) {
    test(`E: ${label} -> ZIP_UNSAFE, zero backend calls`, async () => {
      const h = harness(makeScenarioGateway(buildZip(build())));
      const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assertRejectedWithoutBackend(h, outcome, 'ZIP_UNSAFE', label);
      assert.ok(downloaded(h), `${label}: rejection happened at the ZIP stage`);
    });
  }
});

describe('Scenario F: stale, duplicate, superseded, and concurrent runs', () => {
  test('F: PR head moves between validation and the pre-registration re-check -> STALE, zero backend calls', async () => {
    const h = harness();
    changeOnRead(h.gateway, 'getPullRequest', 2, pr => { pr.head.sha = MOVED_HEAD_SHA; });
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assertRejectedWithoutBackend(h, outcome, 'STALE');
    assert.ok(downloaded(h), 'full validation passed before the re-check');
    assert.equal(h.gateway.calls.filter(c => c.startsWith('getPullRequest:')).length, 2);
  });

  test('F: duplicate run skipped via state: the second ingest makes zero backend calls', async () => {
    const h = harness();
    const first = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assert.equal(first.status, 'ingested', first.detail);
    backend.requests.length = 0;
    h.gateway.calls.length = 0;
    h.authReads = 0;

    // Attempt unknown (ingest --run): only the fresh run read that supplies run_attempt.
    const second = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assert.deepEqual([second.status, second.reason, second.registration], ['already-done', null, null]);
    assert.deepEqual(h.gateway.calls, [`getWorkflowRun:${S.workflowRunId}`]);

    // Attempt known (poll): no gateway reads at all.
    h.gateway.calls.length = 0;
    const lister: WorkflowRunLister = { listCompletedPullRequestRuns: async () => [
      { id: S.workflowRunId, run_attempt: S.runAttempt, head_sha: S.headSha, pull_requests: [S.pullRequestNumber] },
    ] };
    const polled = await pollRuns(h.deps, lister);
    assert.deepEqual(polled.map(o => o.status), ['already-done']);
    assert.deepEqual(h.gateway.calls, []);

    assert.equal(backend.requests.length, 0);
    assert.equal(h.authReads, 0);
    for (const o of [second, ...polled]) assertOutcomeTokenFree(o);
  });

  test('F: a newer attempt supersedes the older one; the older attempt is never registered, the newer one is', async () => {
    const entries = editedEntries(docs => {
      for (const name of ['BASE/scan-result.json', 'HEAD/scan-result.json']) docs[name]!.attempt = 2;
      docs['identity.json']!.run_attempt = 2;
    });
    const h = harness(makeScenarioGateway(buildZip(entries)));
    h.gateway.fixtures.runs![S.workflowRunId]!.run_attempt = 2;

    const older = await ingestRun(h.deps, { workflowRunId: S.workflowRunId, runAttempt: 1 });
    assert.deepEqual([older.status, older.reason, older.registration], ['rejected', 'SUPERSEDED', null]);
    assert.deepEqual(h.gateway.calls, [`getWorkflowRun:${S.workflowRunId}`]);
    assert.equal(backend.requests.length, 0);
    assert.equal(readState(h.config.statePath).runs[KEY]!.outcome, 'SUPERSEDED');
    assertOutcomeTokenFree(older);

    const newer = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assert.deepEqual([newer.status, newer.runAttempt, newer.registration], ['ingested', 2, 'created'], newer.detail);
    assert.equal(JSON.parse(backend.requests[0]!.body.toString('utf8')).attempt, 2);
    assert.ok(backend.requests.slice(1).every(r => r.path.includes('/attempts/2/')));
    assert.equal(readState(h.config.statePath).runs[runKey(S.workflowRunId, 2)]!.outcome, 'DONE');
    assert.notEqual(readState(h.config.statePath).runs[KEY]!.outcome, 'DONE');
  });

  test('F: a new attempt appears between validation and registration -> SUPERSEDED, zero backend calls', async () => {
    const h = harness();
    changeOnRead(h.gateway, 'getWorkflowRun', 2, run => { run.run_attempt = 2; });
    const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
    assertRejectedWithoutBackend(h, outcome, 'SUPERSEDED');
  });

  test('F: poll reports older runs of the same PR SUPERSEDED without reading them', async () => {
    const h = harness();
    const older = S.workflowRunId - 7;
    const outcomes = await pollRuns(h.deps, { listCompletedPullRequestRuns: async () => [
      { id: older, run_attempt: 1, head_sha: OTHER_SHA, pull_requests: [S.pullRequestNumber] },
      { id: S.workflowRunId, run_attempt: 1, head_sha: S.headSha, pull_requests: [S.pullRequestNumber] },
    ] });
    assert.deepEqual(outcomes.map(o => [o.workflowRunId, o.status, o.reason]),
      [[older, 'rejected', 'SUPERSEDED'], [S.workflowRunId, 'ingested', null]]);
    assert.ok(!h.gateway.calls.some(c => c.includes(String(older))));
    assert.equal(backend.requests.filter(r => r.method === 'POST').length, 1);
  });

  test('F: a concurrent instance is blocked by the lock: LOCK_HELD, no reads, no backend calls; CLI exits 3', async () => {
    const h = harness();
    // A second instance while the first holds the lock for its whole run.
    const first = await runWithLock(h.config, {}, async () => {
      const blocked = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assert.equal(blocked.reason, 'LOCK_HELD');
      assert.deepEqual(h.gateway.calls, []);
      assert.equal(backend.requests.length, 0);
      assertOutcomeTokenFree(blocked);

      const configPath = writeCliConfig(h.config);
      for (const argv of [['ingest', '--config', configPath, '--run', String(S.workflowRunId)], ['poll', '--config', configPath]]) {
        const c = capture();
        const code = await main(argv, c.io, { makeGateway: asCliGateway(h.gateway, async () => { throw new Error('must not list'); }) });
        assert.equal(code, EXIT.LOCK_HELD, `${argv[0]}: ${c.err.join('\n')}`);
        assert.equal(code, 3);
        assert.equal(JSON.parse(c.out[0]!).reason, 'LOCK_HELD');
        assertTokenFree([...c.out, ...c.err].join('\n'), `${argv[0]} CLI output`);
      }
      assert.deepEqual(h.gateway.calls, []);
      assert.equal(backend.requests.length, 0);
      return 'held';
    });
    assert.deepEqual(first, { ok: true, value: 'held' });

    // Once released, the lock is acquirable again (the blocked attempts did not remove it).
    const again = acquireLock(h.config.lockPath);
    assert.ok(again.ok);
    again.lock.release();
  });
});

describe('Scenario G: protected-path change', () => {
  const cases: [string, string[]][] = [
    ['.github/workflows/x.yml', ['README.md', '.github/workflows/x.yml']],
    ['Source/scanner/src/cli.ts', ['Source/scanner/src/cli.ts']],
    ['Source/contracts/target-manifest.json', ['Source/examples/component-harness/src/main.tsx', 'Source/contracts/target-manifest.json']],
    // The gateway flattens a rename to [filename, previous_filename].
    ['rename whose previous path was protected', ['docs/cli.ts', 'Source/scanner/src/cli.ts']],
  ];
  for (const [label, files] of cases) {
    test(`G: ${label} -> PROTECTED_PATH_CHANGED, zero backend calls, artifact never downloaded`, async () => {
      const h = harness();
      h.gateway.fixtures.changedFiles![S.pullRequestNumber] = files;
      const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assertRejectedWithoutBackend(h, outcome, 'PROTECTED_PATH_CHANGED', label);
      assert.equal(artifactTouched(h), false, `${label}: artifact must not be listed or downloaded`);
    });
  }
});

describe('Scenario H: missing evidence and failed runs never register and never pass', () => {
  const evidenceCases: [string, string, (g: FakeGateway) => void][] = [
    ['artifact missing (only other artifacts)', 'ARTIFACT_INVALID', g => {
      g.fixtures.artifacts![S.workflowRunId]![0]!.name = 'playwright-report';
    }],
    ['artifact expired', 'ARTIFACT_INVALID', g => { g.fixtures.artifacts![S.workflowRunId]![0]!.expired = true; }],
    ['zero artifacts', 'ARTIFACT_INVALID', g => { g.fixtures.artifacts![S.workflowRunId] = []; }],
    ['artifact download unavailable', 'ARTIFACT_INVALID', g => { delete g.fixtures.zips![S.artifactId]; }],
    ['ZIP missing the HEAD files', 'ZIP_UNSAFE', g => {
      const zip = buildZip(evidenceEntries().filter(e => !e.name.startsWith('HEAD/')));
      g.fixtures.zips![S.artifactId] = zip;
      Object.assign(g.fixtures.artifacts![S.workflowRunId]![0]!, { size_in_bytes: zip.byteLength, digest: sha256Digest(zip) });
    }],
  ];
  for (const [label, reason, mutate] of evidenceCases) {
    test(`H: ${label} -> ${reason}, no registration, never PASS`, async () => {
      const h = harness();
      mutate(h.gateway);
      const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assertRejectedWithoutBackend(h, outcome, reason, label);
      assert.notEqual(outcome.status, 'ingested');
    });
  }

  for (const conclusion of ['failure', 'cancelled', 'timed_out', null]) {
    test(`H: run conclusion ${JSON.stringify(conclusion)} -> SCAN_FAILED ("${SCAN_FAILED_MESSAGE}"), no registration, never PASS`, async () => {
      const h = harness();
      h.gateway.fixtures.runs![S.workflowRunId]!.conclusion = conclusion;
      const outcome = await ingestOne(h.deps, { workflowRunId: S.workflowRunId });
      assertRejectedWithoutBackend(h, outcome, 'SCAN_FAILED', String(conclusion));
      assert.ok(outcome.detail.includes(SCAN_FAILED_MESSAGE));
      assert.deepEqual(h.gateway.calls, [`getWorkflowRun:${S.workflowRunId}`], 'nothing past the metadata gate is read');
      assert.equal(readState(h.config.statePath).runs[KEY]!.outcome, 'SCAN_FAILED');
    });
  }

  test('H via CLI: failed run exits 1 with reason SCAN_FAILED and token-free output', async () => {
    const h = harness();
    h.gateway.fixtures.runs![S.workflowRunId]!.conclusion = 'failure';
    const c = capture();
    const code = await main(['ingest', '--config', writeCliConfig(h.config), '--run', String(S.workflowRunId)], c.io,
      { makeGateway: asCliGateway(h.gateway) });
    assert.equal(code, EXIT.REJECTED);
    assert.deepEqual(JSON.parse(c.out[0]!), {
      workflowRunId: S.workflowRunId, runAttempt: 1, status: 'rejected', reason: 'SCAN_FAILED',
      registration: null, uploadedSides: [],
    });
    assert.ok(c.err.join('\n').includes(SCAN_FAILED_MESSAGE));
    assert.equal(backend.requests.length, 0);
    assertTokenFree([...c.out, ...c.err].join('\n'), 'CLI output');
  });
});

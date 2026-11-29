// Unit tests for evidence document cross-field validation (Requirement 3.8).
// Fixtures in test/fixtures/evidence/ are trimmed copies of the canonical live-a17dc23f BASE/HEAD evidence with runId
// replaced by computeRunId(1476027539, 19876543210).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  EVIDENCE_ENTRY_NAMES,
  parseJsonObject,
  validateEvidenceDocuments,
  type EvidenceEntry,
  type ExpectedRunFacts,
} from '../src/validate/documents.ts';

const FIXTURES = new URL('./fixtures/evidence/', import.meta.url);

const FACTS: ExpectedRunFacts = Object.freeze({
  repositoryId: 1476027539,
  repositoryFullName: 'praneeth77777/inclusiveci-sandbox',
  workflowRunId: 19876543210,
  runAttempt: 1,
  pullRequestNumber: 1,
  pullRequestBaseSha: '3bf22cf69354ef137f188f35fcee3fc352c72fab',
  mergeBaseSha: '3bf22cf69354ef137f188f35fcee3fc352c72fab',
  headSha: 'd3c5d7523596dbbf41dfc56f29f725cdb170021b',
  trustedRevision: '16d93b61170fe1c71cad05c729f1e5cfe7724dd5',
  trustedManifestSha256: '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac',
  trustedConfigurationHash: 'a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd',
});

function fixtureEntries(): EvidenceEntry[] {
  return EVIDENCE_ENTRY_NAMES.map(name => ({ name, data: new Uint8Array(readFileSync(new URL(name, FIXTURES))) }));
}

const encode = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));

/** Replace one document with a mutated copy. path is dot-separated; value undefined deletes the field. */
function mutate(name: string, path: string, value: unknown): EvidenceEntry[] {
  return fixtureEntries().map(entry => {
    if (entry.name !== name) return entry;
    const root = JSON.parse(new TextDecoder().decode(entry.data));
    const keys = path.split('.');
    let target = root;
    for (const key of keys.slice(0, -1)) target = target[key];
    const last = keys[keys.length - 1]!;
    if (value === undefined) delete target[last];
    else target[last] = value;
    return { name, data: encode(root) };
  });
}

function assertMismatch(entries: EvidenceEntry[], detail: string, facts: ExpectedRunFacts = FACTS): void {
  const result = validateEvidenceDocuments(entries, facts);
  assert.equal(result.ok, false, detail);
  if (result.ok) return;
  assert.equal(result.reason, 'DOC_MISMATCH');
  assert.equal(result.detail, detail);
}

describe('validateEvidenceDocuments', () => {
  test('accepts the canonical fixture evidence and returns the original bytes', () => {
    const entries = fixtureEntries();
    const result = validateEvidenceDocuments(entries, FACTS);
    assert.equal(result.ok, true);
    if (!result.ok) return;
    assert.equal(result.evidence.runId, '2345205f-08a4-5620-b348-f6e785100f28');
    assert.equal(result.evidence.BASE.scanResultBytes, entries[0]!.data);
    assert.equal(result.evidence.HEAD.provenanceBytes, entries[3]!.data);
    assert.equal(result.evidence.BASE.runStatus, 'COMPLETE');
  });

  test('entry order does not matter', () => {
    assert.equal(validateEvidenceDocuments(fixtureEntries().reverse(), FACTS).ok, true);
  });

  const SCAN_FIELDS: Array<[string, unknown]> = [
    ['schemaVersion', '2.0.1'],
    ['runId', '2345205f-08a4-5620-b348-f6e785100f29'],
    ['runId', '2345205F-08A4-5620-B348-F6E785100F28'],
    ['attempt', 2],
    ['attempt', '1'],
    ['repository.id', 1476027540],
    ['repository.fullName', 'praneeth77777/other'],
    ['pullRequestNumber', 2],
    ['comparison.baseSelection', 'BASE_TIP'],
    ['comparison.baseSha', 'd3c5d7523596dbbf41dfc56f29f725cdb170021b'],
    ['comparison.headSha', '3bf22cf69354ef137f188f35fcee3fc352c72fab'],
    ['scanner.revision', '0'.repeat(40)],
    ['manifest.sha256', '0'.repeat(64)],
    ['configurationHash', '0'.repeat(64)],
    ['toolchain.executableOverride', true],
    ['runStatus', undefined],
    ['runStatus', 'PASSED'],
  ];
  for (const side of ['BASE', 'HEAD'] as const) {
    for (const [path, value] of SCAN_FIELDS) {
      test(`${side}/scan-result.json rejects ${path}=${JSON.stringify(value)}`, () => {
        assertMismatch(mutate(`${side}/scan-result.json`, path, value), `${side}/scan-result.json: ${path}`);
      });
    }
  }

  test('side and commitSha must match the side the document is stored under', () => {
    assertMismatch(mutate('BASE/scan-result.json', 'side', 'HEAD'), 'BASE/scan-result.json: side');
    assertMismatch(mutate('HEAD/scan-result.json', 'side', 'BASE'), 'HEAD/scan-result.json: side');
    // BASE commit must be the merge base; HEAD commit must be the PR head.
    assertMismatch(mutate('BASE/scan-result.json', 'commitSha', FACTS.headSha), 'BASE/scan-result.json: commitSha');
    assertMismatch(mutate('HEAD/scan-result.json', 'commitSha', FACTS.mergeBaseSha), 'HEAD/scan-result.json: commitSha');
  });

  const PROVENANCE_FIELDS: Array<[string, unknown]> = [
    ['provenanceVersion', '1.0.0'],
    ['mode', 'diagnostic'],
    ['relaxedCanonicalPreconditions', ['trusted tree not clean']],
    ['scanner.revision', '0'.repeat(40)],
    ['scanner.trustedTreeClean', false],
    ['scanner.trustedTreeClean', 'true'],
    ['build.kind', 'app-dist'],
    ['build.commitSha', '0'.repeat(40)],
    ['configuration.manifestSha256', '0'.repeat(64)],
    ['configurationHash', '0'.repeat(64)],
  ];
  for (const side of ['BASE', 'HEAD'] as const) {
    for (const [path, value] of PROVENANCE_FIELDS) {
      test(`${side}/provenance.json rejects ${path}=${JSON.stringify(value)}`, () => {
        assertMismatch(mutate(`${side}/provenance.json`, path, value), `${side}/provenance.json: ${path}`);
      });
    }
  }

  const IDENTITY_FIELDS: Array<[string, unknown]> = [
    ['run_id', 19876543211],
    ['run_id', '19876543210'],
    ['run_attempt', 2],
    ['pull_request_number', 2],
    ['head_sha', '0'.repeat(40)],
    ['base_sha', '0'.repeat(40)],
    ['merge_base', '0'.repeat(40)],
    ['runId', 'a17dc23f-715c-48de-9f52-ae8cb11cc781'],
  ];
  for (const [path, value] of IDENTITY_FIELDS) {
    test(`identity.json rejects ${path}=${JSON.stringify(value)}`, () => {
      assertMismatch(mutate('identity.json', path, value), `identity.json: ${path}`);
    });
  }

  test('runId is recomputed from GitHub facts: a different workflow run id rejects otherwise consistent documents', () => {
    assertMismatch(fixtureEntries(), 'BASE/scan-result.json: runId', { ...FACTS, workflowRunId: 19876543211 });
  });

  test('missing, duplicate, and unexpected entries are rejected', () => {
    assertMismatch(fixtureEntries().slice(0, 4), 'identity.json: missing');
    const entries = fixtureEntries();
    assertMismatch([...entries, entries[0]!], 'BASE/scan-result.json: duplicate entry');
    assertMismatch([...entries, { name: 'HEAD/evidence.json', data: encode({}) }], 'unexpected evidence entry');
  });

  test('non-JSON, non-object, BOM-prefixed, and invalid UTF-8 documents are rejected', () => {
    const bad: Uint8Array[] = [
      new TextEncoder().encode('{"runId":'),
      encode([1, 2]),
      encode('string'),
      encode(null),
      new Uint8Array([0xef, 0xbb, 0xbf, ...encode({})]),
      new Uint8Array([0x7b, 0x22, 0xff, 0x22, 0x3a, 0x31, 0x7d]),
    ];
    for (const data of bad) {
      const entries = fixtureEntries().map(e => (e.name === 'HEAD/provenance.json' ? { name: e.name, data } : e));
      assertMismatch(entries, 'HEAD/provenance.json: not a JSON object');
    }
  });

  test('failure detail never echoes document contents', () => {
    const secret = 'ghs_SECRET_TOKEN_VALUE';
    const result = validateEvidenceDocuments(mutate('HEAD/scan-result.json', 'repository.fullName', secret), FACTS);
    assert.equal(result.ok, false);
    assert.ok(!result.ok && !result.detail.includes(secret));
  });

  test('a missing field is a mismatch, and prototype properties never count as present', () => {
    assertMismatch(mutate('identity.json', 'runId', undefined), 'identity.json: runId');
    assertMismatch(mutate('BASE/scan-result.json', 'repository', { constructor: 1 }), 'BASE/scan-result.json: repository.id');
  });
});

describe('parseJsonObject', () => {
  test('returns the parsed object for valid UTF-8 JSON objects only', () => {
    assert.deepEqual(parseJsonObject(encode({ a: 1 })), { a: 1 });
    assert.equal(parseJsonObject(encode([])), undefined);
    assert.equal(parseJsonObject(new Uint8Array()), undefined);
  });
});

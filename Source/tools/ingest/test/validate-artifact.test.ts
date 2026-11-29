// Unit tests for evidence artifact resolution and byte/digest integrity (Requirements 3.6, 5.1).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import type { Artifact } from '../src/github/gateway.ts';
import { resolveEvidenceArtifact, selectArtifact, verifyArtifactBytes } from '../src/validate/artifact.ts';
import { FakeGateway } from './support/fake-gateway.ts';
import { HEAD_SHA, RUN_ID, ZIP_BYTES, makeArtifact, makeRun } from './support/validate-fixtures.ts';

const LIMIT = 5 * 1024 * 1024;
const run = { id: RUN_ID, head_sha: HEAD_SHA };

function gatewayWith(artifacts: Artifact[], bytes: Uint8Array = ZIP_BYTES): FakeGateway {
  return new FakeGateway({ artifacts: { [RUN_ID]: artifacts }, zips: Object.fromEntries(artifacts.map(a => [a.id, bytes])) });
}

describe('selectArtifact', () => {
  test('selects the single non-expired evidence artifact, ignoring others', () => {
    const other = { ...makeArtifact(), id: 1, name: 'logs' };
    const expired = { ...makeArtifact(), id: 2, expired: true };
    const result = selectArtifact([other, expired, makeArtifact()], run, LIMIT);
    assert.equal(result.ok && result.value.id, 55);
  });

  const invalid: [string, () => Artifact[]][] = [
    ['missing', () => []],
    ['only expired', () => [{ ...makeArtifact(), expired: true }]],
    ['duplicated', () => [makeArtifact(), { ...makeArtifact(), id: 56 }]],
    ['from another run', () => [{ ...makeArtifact(), workflow_run: { id: RUN_ID + 1, head_sha: HEAD_SHA } }]],
    ['for another head', () => [{ ...makeArtifact(), workflow_run: { id: RUN_ID, head_sha: 'e'.repeat(40) } }]],
    ['without workflow_run', () => [{ ...makeArtifact(), workflow_run: null }]],
    ['over the size limit', () => [{ ...makeArtifact(), size_in_bytes: LIMIT + 1 }]],
    ['empty', () => [{ ...makeArtifact(), size_in_bytes: 0 }]],
    ['without digest', () => [{ ...makeArtifact(), digest: null }]],
    ['with a malformed digest', () => [{ ...makeArtifact(), digest: `sha1:${'f'.repeat(40)}` }]],
  ];
  for (const [label, artifacts] of invalid) {
    test(`rejects an artifact list that is ${label} with ARTIFACT_INVALID`, () => {
      const result = selectArtifact(artifacts(), run, LIMIT);
      assert.equal(!result.ok && result.reason, 'ARTIFACT_INVALID');
    });
  }
});

describe('verifyArtifactBytes', () => {
  test('accepts bytes matching declared size and digest', () => {
    assert.equal(verifyArtifactBytes(makeArtifact(), ZIP_BYTES).ok, true);
  });

  test('rejects a length mismatch with DIGEST_MISMATCH', () => {
    const result = verifyArtifactBytes(makeArtifact(), ZIP_BYTES.subarray(1));
    assert.equal(!result.ok && result.reason, 'DIGEST_MISMATCH');
  });

  test('rejects same-length bytes with a different sha256 with DIGEST_MISMATCH', () => {
    const tampered = new Uint8Array(ZIP_BYTES);
    tampered[tampered.length - 1]! ^= 0xff;
    const result = verifyArtifactBytes(makeArtifact(), tampered);
    assert.equal(!result.ok && result.reason, 'DIGEST_MISMATCH');
  });
});

describe('resolveEvidenceArtifact', () => {
  test('downloads and verifies the evidence artifact', async () => {
    const gateway = gatewayWith([makeArtifact()]);
    const result = await resolveEvidenceArtifact(gateway, makeRun(), LIMIT);
    assert.equal(result.ok, true);
    assert.deepEqual(result.ok && result.value.bytes, ZIP_BYTES);
    assert.deepEqual(gateway.calls, [`listRunArtifacts:${RUN_ID}`, 'downloadArtifactZip:55']);
  });

  test('does not download when the artifact record is invalid', async () => {
    const gateway = gatewayWith([{ ...makeArtifact(), size_in_bytes: LIMIT + 1 }]);
    const result = await resolveEvidenceArtifact(gateway, makeRun(), LIMIT);
    assert.equal(!result.ok && result.reason, 'ARTIFACT_INVALID');
    assert.deepEqual(gateway.calls, [`listRunArtifacts:${RUN_ID}`]);
  });

  test('rejects downloaded bytes that disagree with the digest', async () => {
    const result = await resolveEvidenceArtifact(gatewayWith([makeArtifact()], new Uint8Array(ZIP_BYTES.length)), makeRun(), LIMIT);
    assert.equal(!result.ok && result.reason, 'DIGEST_MISMATCH');
  });

  test('maps gateway read failures to ARTIFACT_INVALID', async () => {
    const listFails = await resolveEvidenceArtifact(new FakeGateway(), makeRun(), LIMIT);
    assert.equal(!listFails.ok && listFails.reason, 'ARTIFACT_INVALID');
    const downloadFails = await resolveEvidenceArtifact(new FakeGateway({ artifacts: { [RUN_ID]: [makeArtifact()] } }), makeRun(), LIMIT);
    assert.equal(!downloadFails.ok && downloadFails.reason, 'ARTIFACT_INVALID');
  });
});

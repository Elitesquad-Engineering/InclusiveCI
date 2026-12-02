// Unit tests for runId computation (Requirement 3.8). Expected values were computed with Python's uuid module:
//   python3 -c 'import uuid; print(uuid.uuid5(uuid.UUID("<ns>"), "<name>"))'
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { computeRunId, RUN_ID_NAMESPACE, runIdName, uuidV5 } from '../src/runid.ts';

const NAMESPACE_DNS = '6ba7b810-9dad-11d1-80b4-00c04fd430c8';
const NAMESPACE_URL = '6ba7b811-9dad-11d1-80b4-00c04fd430c8';

describe('uuidV5', () => {
  test('matches Python uuid.uuid5 for the RFC DNS namespace', () => {
    assert.equal(uuidV5(NAMESPACE_DNS, 'python.org'), '886313e1-3b8a-5372-9b90-0c9aee199e5d');
  });

  test('the frozen namespace is uuid5(NAMESPACE_URL, "urn:inclusiveci:pr-scan-ingest:run-id")', () => {
    assert.equal(RUN_ID_NAMESPACE, 'f5d1af72-93b8-5eba-8b81-fbdc49bbba23');
    assert.equal(uuidV5(NAMESPACE_URL, 'urn:inclusiveci:pr-scan-ingest:run-id'), RUN_ID_NAMESPACE);
  });

  test('accepts an uppercase namespace and always returns lowercase', () => {
    assert.equal(uuidV5(NAMESPACE_DNS.toUpperCase(), 'python.org'), '886313e1-3b8a-5372-9b90-0c9aee199e5d');
  });

  test('rejects a malformed namespace', () => {
    assert.throws(() => uuidV5('not-a-uuid', 'x'), TypeError);
  });
});

describe('computeRunId', () => {
  test('known answers match Python uuid.uuid5(RUN_ID_NAMESPACE, "<repository_id>:<run_id>")', () => {
    assert.equal(computeRunId(1476027539, 19876543210), '2345205f-08a4-5620-b348-f6e785100f28');
    assert.equal(computeRunId(1476027539, 1), 'c4a47a3d-7064-597f-b2b8-8841521a3fa6');
  });

  test('output is a lowercase version-5 RFC 4122 UUID', () => {
    const id = computeRunId(1476027539, 42);
    assert.match(id, /^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  });

  test('name is "<repository_id>:<run_id>" and non-positive or unsafe ids are rejected', () => {
    assert.equal(runIdName(1476027539, 19876543210), '1476027539:19876543210');
    for (const bad of [0, -1, 1.5, Number.NaN, 2 ** 53]) {
      assert.throws(() => computeRunId(1476027539, bad), TypeError);
      assert.throws(() => computeRunId(bad, 1), TypeError);
    }
  });
});

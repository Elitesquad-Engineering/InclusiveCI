// Run identity: RFC 4122 UUIDv5 (SHA-1, name-based) over a fixed namespace.
//
// runId = uuidv5(RUN_ID_NAMESPACE, "<repository_id>:<workflow_run_id>")
//
// RUN_ID_NAMESPACE is frozen. It was derived once as
//   uuid5(NAMESPACE_URL, "urn:inclusiveci:pr-scan-ingest:run-id")
// and is stored here as a literal; the scan workflow template must use the same literal. Changing it changes every
// runId and breaks agreement with already-produced evidence. Equivalent Python:
//   python3 -c 'import uuid; print(uuid.uuid5(uuid.UUID("f5d1af72-93b8-5eba-8b81-fbdc49bbba23"), "<repo_id>:<run_id>"))'
import { createHash } from 'node:crypto';

export const RUN_ID_NAMESPACE = 'f5d1af72-93b8-5eba-8b81-fbdc49bbba23';

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

function uuidToBytes(uuid: string): Buffer {
  const lower = uuid.toLowerCase();
  if (!UUID_PATTERN.test(lower)) throw new TypeError('namespace must be a UUID in 8-4-4-4-12 hex form');
  return Buffer.from(lower.replaceAll('-', ''), 'hex');
}

function bytesToUuid(bytes: Uint8Array): string {
  const hex = Buffer.from(bytes).toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20, 32)}`;
}

/** RFC 4122 section 4.3 name-based UUID, version 5 (SHA-1). Returns lowercase 8-4-4-4-12 form. */
export function uuidV5(namespace: string, name: string): string {
  const digest = createHash('sha1').update(uuidToBytes(namespace)).update(Buffer.from(name, 'utf8')).digest();
  const bytes = digest.subarray(0, 16);
  bytes[6] = (bytes[6]! & 0x0f) | 0x50; // version 5
  bytes[8] = (bytes[8]! & 0x3f) | 0x80; // RFC 4122 variant
  return bytesToUuid(bytes);
}

const isPositiveSafeInt = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v) && v > 0;

/** The UUIDv5 name for a run: "<repository_id>:<workflow_run_id>" in base-10 with no padding. */
export function runIdName(repositoryId: number, workflowRunId: number): string {
  if (!isPositiveSafeInt(repositoryId)) throw new TypeError('repositoryId must be a positive safe integer');
  if (!isPositiveSafeInt(workflowRunId)) throw new TypeError('workflowRunId must be a positive safe integer');
  return `${repositoryId}:${workflowRunId}`;
}

/** The runId the ingester expects for a workflow run, computed from GitHub API facts only. */
export function computeRunId(repositoryId: number, workflowRunId: number): string {
  return uuidV5(RUN_ID_NAMESPACE, runIdName(repositoryId, workflowRunId));
}

// Evidence artifact gate (Requirements 3.6, 5.1).
// Resolves exactly one non-expired artifact named inclusiveci-evidence for the run, checks its declared
// metadata against the run and the size limit, downloads it into memory, and verifies the byte length and
// sha256 against the declared size_in_bytes and digest. Metadata problems (missing, duplicate, wrong run,
// oversize, no digest) yield ARTIFACT_INVALID; byte disagreements yield DIGEST_MISMATCH. Nothing touches disk.
import { createHash } from 'node:crypto';
import type { Artifact, GitHubGateway, WorkflowRun } from '../github/gateway.ts';
import { fail, pass, read } from './result.ts';
import type { Validation } from './result.ts';

export const EVIDENCE_ARTIFACT_NAME = 'inclusiveci-evidence';
const DIGEST = /^sha256:([0-9a-f]{64})$/;

export interface VerifiedArtifact {
  artifact: Artifact;
  bytes: Uint8Array;
}

/** Select and check the artifact record without downloading. */
export function selectArtifact(artifacts: readonly Artifact[], run: Pick<WorkflowRun, 'id' | 'head_sha'>,
  maxArtifactBytes: number): Validation<Artifact> {
  const candidates = artifacts.filter(a => a.name === EVIDENCE_ARTIFACT_NAME && !a.expired);
  if (candidates.length !== 1) {
    return fail('ARTIFACT_INVALID', `expected exactly one non-expired ${EVIDENCE_ARTIFACT_NAME} artifact, found ${candidates.length}`);
  }
  const artifact = candidates[0]!;
  if (artifact.workflow_run === null || artifact.workflow_run.id !== run.id || artifact.workflow_run.head_sha !== run.head_sha) {
    return fail('ARTIFACT_INVALID', 'artifact workflow_run id/head_sha does not match the run');
  }
  if (!Number.isSafeInteger(artifact.size_in_bytes) || artifact.size_in_bytes <= 0 || artifact.size_in_bytes > maxArtifactBytes) {
    return fail('ARTIFACT_INVALID', `artifact size_in_bytes must be between 1 and ${maxArtifactBytes}`);
  }
  if (artifact.digest === null || !DIGEST.test(artifact.digest)) {
    return fail('ARTIFACT_INVALID', 'artifact digest must be "sha256:<64 lowercase hex>"');
  }
  return pass(artifact);
}

/** Compare downloaded bytes to the artifact's declared size and digest. */
export function verifyArtifactBytes(artifact: Artifact, bytes: Uint8Array): Validation<Uint8Array> {
  if (bytes.byteLength !== artifact.size_in_bytes) {
    return fail('DIGEST_MISMATCH', `downloaded ${bytes.byteLength} bytes, declared ${artifact.size_in_bytes}`);
  }
  const declared = artifact.digest === null ? null : DIGEST.exec(artifact.digest)?.[1];
  const actual = createHash('sha256').update(bytes).digest('hex');
  if (declared == null || actual !== declared) return fail('DIGEST_MISMATCH', 'downloaded sha256 does not equal the declared digest');
  return pass(bytes);
}

export async function resolveEvidenceArtifact(gateway: GitHubGateway, run: Pick<WorkflowRun, 'id' | 'head_sha'>,
  maxArtifactBytes: number): Promise<Validation<VerifiedArtifact>> {
  const listed = await read('ARTIFACT_INVALID', 'artifact list read failed', () => gateway.listRunArtifacts(run.id));
  if (!listed.ok) return listed;
  const selected = selectArtifact(listed.value, run, maxArtifactBytes);
  if (!selected.ok) return selected;
  const artifact = selected.value;

  const downloaded = await read('ARTIFACT_INVALID', 'artifact download failed', () => gateway.downloadArtifactZip(artifact.id));
  if (!downloaded.ok) return downloaded;
  const verified = verifyArtifactBytes(artifact, downloaded.value);
  if (!verified.ok) return verified;
  return pass({ artifact, bytes: verified.value });
}

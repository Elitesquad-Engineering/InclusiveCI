// Conforming GitHub fixture records shared by the validator tests. Each test mutates a structuredClone.
import { createHash } from 'node:crypto';
import type { Artifact, PullRequest, WorkflowRun } from '../../src/github/gateway.ts';
import type { MetadataExpectations } from '../../src/validate/metadata.ts';

export const REPO = 'praneeth77777/inclusiveci-sandbox';
export const REPO_ID = 1476027539;
export const WORKFLOW_PATH = '.github/workflows/inclusiveci-scan.yml';
export const RUN_ID = 9001;
export const PR_NUMBER = 2;
export const BASE_SHA = 'a'.repeat(40);
export const HEAD_SHA = 'b'.repeat(40);
export const MERGE_BASE_SHA = 'c'.repeat(40);

export const EXPECTED: MetadataExpectations = { repositoryId: REPO_ID, repositoryFullName: REPO, workflowPath: WORKFLOW_PATH };

export function makeRun(): WorkflowRun {
  return {
    id: RUN_ID, run_attempt: 1, event: 'pull_request', path: WORKFLOW_PATH, status: 'completed', conclusion: 'success',
    head_sha: HEAD_SHA, repository: { id: REPO_ID, full_name: REPO }, head_repository: { id: REPO_ID },
    pull_requests: [{ number: PR_NUMBER, head: { sha: HEAD_SHA }, base: { sha: BASE_SHA, ref: 'main' } }],
  };
}

export function makePullRequest(): PullRequest {
  return { number: PR_NUMBER, state: 'open', head: { sha: HEAD_SHA }, base: { sha: BASE_SHA, ref: 'main' } };
}

export const ZIP_BYTES = new Uint8Array([0x50, 0x4b, 0x05, 0x06, 1, 2, 3, 4, 5, 6]);
export const sha256Digest = (bytes: Uint8Array) => `sha256:${createHash('sha256').update(bytes).digest('hex')}`;

export function makeArtifact(bytes: Uint8Array = ZIP_BYTES): Artifact {
  return {
    id: 55, name: 'inclusiveci-evidence', size_in_bytes: bytes.byteLength, expired: false,
    digest: sha256Digest(bytes), workflow_run: { id: RUN_ID, head_sha: HEAD_SHA },
  };
}

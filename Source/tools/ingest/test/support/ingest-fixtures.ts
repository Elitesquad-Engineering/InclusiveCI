// A complete, conforming ingestion scenario built from test/fixtures/evidence: config, GitHub fixture records that
// agree with the evidence documents, the evidence ZIP, and a temp directory for state, lock, and operator header.
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { loadConfig } from '../../src/config.ts';
import type { IngestConfig } from '../../src/config.ts';
import type { Artifact, PullRequest, WorkflowRun } from '../../src/github/gateway.ts';
import { EVIDENCE_ENTRY_NAMES } from '../../src/validate/documents.ts';
import { FakeGateway } from './fake-gateway.ts';
import { OPERATOR_TOKEN } from './fake-backend.ts';
import { sha256Digest } from './validate-fixtures.ts';
import { buildZip } from './zip-writer.ts';

export const SCENARIO = Object.freeze({
  repositoryId: 1476027539,
  repositoryFullName: 'praneeth77777/inclusiveci-sandbox',
  installationId: 186969224,
  workflowPath: '.github/workflows/inclusiveci-scan.yml',
  workflowRunId: 19876543210,
  runAttempt: 1,
  pullRequestNumber: 1,
  baseSha: '3bf22cf69354ef137f188f35fcee3fc352c72fab',
  mergeBaseSha: '3bf22cf69354ef137f188f35fcee3fc352c72fab',
  headSha: 'd3c5d7523596dbbf41dfc56f29f725cdb170021b',
  trustedRevision: '16d93b61170fe1c71cad05c729f1e5cfe7724dd5',
  trustedManifestSha256: '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac',
  trustedConfigurationHash: 'a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd',
  runId: '2345205f-08a4-5620-b348-f6e785100f28',
  artifactId: 777,
});

const FIXTURES = new URL('../fixtures/evidence/', import.meta.url);

export function evidenceEntries(): { name: string; data: Uint8Array }[] {
  return EVIDENCE_ENTRY_NAMES.map(name => ({ name, data: new Uint8Array(readFileSync(new URL(name, FIXTURES))) }));
}

export function makeScenarioRun(): WorkflowRun {
  const s = SCENARIO;
  return {
    id: s.workflowRunId, run_attempt: s.runAttempt, event: 'pull_request', path: s.workflowPath, status: 'completed',
    conclusion: 'success', head_sha: s.headSha, repository: { id: s.repositoryId, full_name: s.repositoryFullName },
    head_repository: { id: s.repositoryId },
    pull_requests: [{ number: s.pullRequestNumber, head: { sha: s.headSha }, base: { sha: s.baseSha, ref: 'main' } }],
  };
}

export function makeScenarioPullRequest(): PullRequest {
  const s = SCENARIO;
  return { number: s.pullRequestNumber, state: 'open', head: { sha: s.headSha }, base: { sha: s.baseSha, ref: 'main' } };
}

export function makeScenarioGateway(zip: Uint8Array = buildZip(evidenceEntries())): FakeGateway {
  const s = SCENARIO;
  const artifact: Artifact = {
    id: s.artifactId, name: 'inclusiveci-evidence', size_in_bytes: zip.byteLength, expired: false,
    digest: sha256Digest(zip), workflow_run: { id: s.workflowRunId, head_sha: s.headSha },
  };
  return new FakeGateway({
    runs: { [s.workflowRunId]: makeScenarioRun() },
    pullRequests: { [s.pullRequestNumber]: makeScenarioPullRequest() },
    changedFiles: { [s.pullRequestNumber]: ['Source/examples/component-harness/src/main.tsx'] },
    compares: { [`${s.baseSha}...${s.headSha}`]: { mergeBaseSha: s.mergeBaseSha } },
    artifacts: { [s.workflowRunId]: [artifact] },
    zips: { [s.artifactId]: zip },
  });
}

export interface ScenarioDir {
  dir: string;
  headerFile: string;
  config(backendUrl: string, extra?: Record<string, unknown>): IngestConfig;
  cleanup(): void;
}

export function makeScenarioDir(): ScenarioDir {
  const dir = mkdtempSync(join(tmpdir(), 'ingest-test-'));
  const headerFile = join(dir, 'operator-header');
  writeFileSync(headerFile, `Authorization: Bearer ${OPERATOR_TOKEN}\n`);
  chmodSync(headerFile, 0o600);
  return {
    dir,
    headerFile,
    config(backendUrl, extra = {}) {
      const s = SCENARIO;
      const result = loadConfig({
        repositoryFullName: s.repositoryFullName, repositoryId: s.repositoryId, installationId: s.installationId,
        workflowPath: s.workflowPath, trustedRevision: s.trustedRevision, trustedManifestSha256: s.trustedManifestSha256,
        trustedConfigurationHash: s.trustedConfigurationHash, backendUrl, operatorHeaderFile: headerFile,
        statePath: join(dir, 'state.json'), lockPath: join(dir, 'ingest.lock'), ...extra,
      });
      if (!result.ok) throw new Error(`scenario config rejected: ${result.reason}`);
      return result.config;
    },
    cleanup: () => rmSync(dir, { recursive: true, force: true }),
  };
}

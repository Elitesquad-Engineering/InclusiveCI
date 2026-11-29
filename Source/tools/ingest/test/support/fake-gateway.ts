// In-memory GitHubGateway for tests: serves fixture records and records every call. No network access.
import type { Artifact, CompareResult, GitHubGateway, PullRequest, WorkflowRun } from '../../src/github/gateway.ts';
import { GatewayError } from '../../src/github/gateway.ts';

export interface FakeGatewayFixtures {
  runs?: Record<number, WorkflowRun>;
  pullRequests?: Record<number, PullRequest>;
  changedFiles?: Record<number, string[]>;
  /** Keyed by "<base>...<head>". */
  compares?: Record<string, CompareResult>;
  artifacts?: Record<number, Artifact[]>;
  zips?: Record<number, Uint8Array>;
}

export class FakeGateway implements GitHubGateway {
  readonly calls: string[] = [];
  readonly fixtures: FakeGatewayFixtures;

  constructor(fixtures: FakeGatewayFixtures = {}) {
    this.fixtures = fixtures;
  }

  private serve<T>(call: string, table: Record<string | number, T> | undefined, key: string | number): Promise<T> {
    this.calls.push(call);
    const value = table?.[key];
    if (value === undefined) return Promise.reject(new GatewayError(`fake gateway: no fixture for ${call}`));
    return Promise.resolve(structuredClone(value));
  }

  getWorkflowRun(runId: number): Promise<WorkflowRun> {
    return this.serve(`getWorkflowRun:${runId}`, this.fixtures.runs, runId);
  }
  getPullRequest(number: number): Promise<PullRequest> {
    return this.serve(`getPullRequest:${number}`, this.fixtures.pullRequests, number);
  }
  listChangedFiles(number: number): Promise<string[]> {
    return this.serve(`listChangedFiles:${number}`, this.fixtures.changedFiles, number);
  }
  compareCommits(base: string, head: string): Promise<CompareResult> {
    return this.serve(`compareCommits:${base}...${head}`, this.fixtures.compares, `${base}...${head}`);
  }
  listRunArtifacts(runId: number): Promise<Artifact[]> {
    return this.serve(`listRunArtifacts:${runId}`, this.fixtures.artifacts, runId);
  }
  downloadArtifactZip(artifactId: number): Promise<Uint8Array> {
    return this.serve(`downloadArtifactZip:${artifactId}`, this.fixtures.zips, artifactId);
  }
}

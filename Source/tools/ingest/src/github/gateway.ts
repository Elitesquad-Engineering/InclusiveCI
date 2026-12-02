// GitHubGateway: every GitHub read the Local Ingester performs. The real implementation shells out to
// `gh api` (gh-gateway.ts); tests substitute a fake (test/support/fake-gateway.ts) with no network access.
// Records carry only the GitHub REST fields the validators use, with snake_case names as GitHub returns them.

export interface PullRequestRef {
  number: number;
  head: { sha: string };
  base: { sha: string; ref: string };
}

export interface WorkflowRun {
  id: number;
  run_attempt: number;
  event: string;
  path: string;
  status: string;
  conclusion: string | null;
  head_sha: string;
  repository: { id: number; full_name: string };
  head_repository: { id: number } | null;
  pull_requests: PullRequestRef[];
}

export interface PullRequest {
  number: number;
  state: string;
  head: { sha: string };
  base: { sha: string; ref: string };
}

export interface Artifact {
  id: number;
  name: string;
  size_in_bytes: number;
  expired: boolean;
  digest: string | null;
  workflow_run: { id: number; head_sha: string } | null;
}

export interface CompareResult {
  mergeBaseSha: string;
}

export interface GitHubGateway {
  getWorkflowRun(runId: number): Promise<WorkflowRun>;
  getPullRequest(number: number): Promise<PullRequest>;
  /** All changed file paths of the pull request, across every page, including the previous path of each rename. */
  listChangedFiles(number: number): Promise<string[]>;
  compareCommits(base: string, head: string): Promise<CompareResult>;
  listRunArtifacts(runId: number): Promise<Artifact[]>;
  /** Raw ZIP bytes; never written to disk. */
  downloadArtifactZip(artifactId: number): Promise<Uint8Array>;
}

/** One entry of the configured workflow's completed pull_request runs (used only by `poll` to pick candidates). */
export interface WorkflowRunSummary {
  id: number;
  run_attempt: number;
  head_sha: string;
  /** PR numbers from run.pull_requests. */
  pull_requests: number[];
}

/**
 * Lists the newest completed pull_request runs of one workflow. Separate from GitHubGateway so the per-run
 * ingestion path (and its fakes) never depends on listing. Listing output is only a hint: every candidate
 * is re-read and fully validated by the orchestrator.
 */
export interface WorkflowRunLister {
  listCompletedPullRequestRuns(workflowPath: string): Promise<WorkflowRunSummary[]>;
}

/** Unexpected GitHub read failure (gh exit, malformed response, size bound exceeded). Never contains tokens. */
export class GatewayError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'GatewayError';
  }
}

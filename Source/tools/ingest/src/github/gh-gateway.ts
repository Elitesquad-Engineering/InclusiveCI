// Real GitHubGateway backed by the operator's existing `gh` session.
// Every call is `execFile("gh", ["api", "--method", "GET", ...])` with an argument array: no shell, GET only,
// bounded stdout, and a hard timeout. Endpoint segments are built only from validated integers, 40-hex SHAs,
// and the validated repository full name. stderr is reduced to a redacted tail and token material is never printed.
import { execFile } from 'node:child_process';
import type {
  Artifact, CompareResult, GitHubGateway, PullRequest, PullRequestRef, WorkflowRun, WorkflowRunLister, WorkflowRunSummary,
} from './gateway.ts';
import { GatewayError } from './gateway.ts';

export interface GhRunOptions {
  maxBuffer: number;
  timeoutMs: number;
}

/** Runs `gh` with the given argument array and resolves its raw stdout. */
export type GhRunner = (args: readonly string[], options: GhRunOptions) => Promise<Uint8Array>;

const API_VERSION_HEADER = 'X-GitHub-Api-Version: 2022-11-28';
const JSON_ACCEPT_HEADER = 'Accept: application/vnd.github+json';
const JSON_MAX_BUFFER = 4 * 1024 * 1024;
const TIMEOUT_MS = 60_000;
const PER_PAGE = 100;
/** GitHub's pull request files endpoint returns at most 3000 files (30 pages of 100). */
const MAX_FILE_PAGES = 30;
const STDERR_TAIL = 500;

const FULL_NAME = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;
const HEX40 = /^[0-9a-f]{40}$/;

/** Remove anything that looks like a GitHub token or bearer credential. */
export function redact(text: string): string {
  return text
    .replace(/\b(gh[pousr]_[A-Za-z0-9]{20,})\b/g, '[REDACTED]')
    .replace(/\bgithub_pat_[A-Za-z0-9_]{20,}\b/g, '[REDACTED]')
    .replace(/\bv1\.[0-9a-f]{40}\b/g, '[REDACTED]')
    .replace(/(authorization:\s*)?(bearer|token)\s+[^\s"']+/gi, '[REDACTED]');
}

export const execFileGhRunner: GhRunner = (args, options) => new Promise((resolve, reject) => {
  execFile('gh', [...args], {
    shell: false,
    encoding: 'buffer',
    maxBuffer: options.maxBuffer,
    timeout: options.timeoutMs,
    windowsHide: true,
    env: { ...process.env, GH_PROMPT_DISABLED: '1', GH_NO_UPDATE_NOTIFIER: '1', NO_COLOR: '1', CLICOLOR: '0' },
  }, (error, stdout, stderr) => {
    if (error) {
      const tail = redact(Buffer.from(stderr ?? []).toString('utf8')).slice(-STDERR_TAIL).trim();
      const code = (error as NodeJS.ErrnoException).code;
      const reason = code === 'ERR_CHILD_PROCESS_STDIO_MAXBUFFER' ? 'output exceeded size bound'
        : error.killed ? 'timed out or killed' : `exit ${String(code ?? 'unknown')}`;
      reject(new GatewayError(`gh api failed (${reason})${tail ? `: ${tail}` : ''}`));
      return;
    }
    resolve(new Uint8Array(stdout));
  });
});

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

function requireId(value: number, label: string): string {
  if (!Number.isSafeInteger(value) || value <= 0) throw new GatewayError(`${label} must be a positive integer`);
  return String(value);
}
function requireSha(value: string, label: string): string {
  if (typeof value !== 'string' || !HEX40.test(value)) throw new GatewayError(`${label} must be a 40-hex SHA`);
  return value;
}

function field<T>(record: Record<string, unknown>, key: string, check: (v: unknown) => v is T, where: string): T {
  const value = record[key];
  if (!check(value)) throw new GatewayError(`malformed GitHub response: ${where}.${key}`);
  return value;
}
const isInt = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v);
const isStr = (v: unknown): v is string => typeof v === 'string';
const isBool = (v: unknown): v is boolean => typeof v === 'boolean';
const isStrOrNull = (v: unknown): v is string | null => v === null || typeof v === 'string';
const isRec = (v: unknown): v is Record<string, unknown> => isRecord(v);
const isRecOrNull = (v: unknown): v is Record<string, unknown> | null => v === null || isRecord(v);
const isArr = (v: unknown): v is unknown[] => Array.isArray(v);

function toBranch(value: unknown, where: string): { sha: string; ref: string } {
  if (!isRecord(value)) throw new GatewayError(`malformed GitHub response: ${where}`);
  return { sha: field(value, 'sha', isStr, where), ref: field(value, 'ref', isStr, where) };
}
function toHead(value: unknown, where: string): { sha: string } {
  if (!isRecord(value)) throw new GatewayError(`malformed GitHub response: ${where}`);
  return { sha: field(value, 'sha', isStr, where) };
}

export function toWorkflowRun(json: unknown): WorkflowRun {
  if (!isRecord(json)) throw new GatewayError('malformed GitHub response: workflow run');
  const repository = field(json, 'repository', isRec, 'run');
  const headRepository = field(json, 'head_repository', isRecOrNull, 'run');
  const pullRequests: PullRequestRef[] = field(json, 'pull_requests', isArr, 'run').map((pr, i) => {
    const where = `run.pull_requests[${i}]`;
    if (!isRecord(pr)) throw new GatewayError(`malformed GitHub response: ${where}`);
    return { number: field(pr, 'number', isInt, where), head: toHead(pr.head, `${where}.head`), base: toBranch(pr.base, `${where}.base`) };
  });
  return {
    id: field(json, 'id', isInt, 'run'),
    run_attempt: field(json, 'run_attempt', isInt, 'run'),
    event: field(json, 'event', isStr, 'run'),
    path: field(json, 'path', isStr, 'run'),
    status: field(json, 'status', isStr, 'run'),
    conclusion: field(json, 'conclusion', isStrOrNull, 'run'),
    head_sha: field(json, 'head_sha', isStr, 'run'),
    repository: { id: field(repository, 'id', isInt, 'run.repository'), full_name: field(repository, 'full_name', isStr, 'run.repository') },
    head_repository: headRepository === null ? null : { id: field(headRepository, 'id', isInt, 'run.head_repository') },
    pull_requests: pullRequests,
  };
}

export function toPullRequest(json: unknown): PullRequest {
  if (!isRecord(json)) throw new GatewayError('malformed GitHub response: pull request');
  return {
    number: field(json, 'number', isInt, 'pr'),
    state: field(json, 'state', isStr, 'pr'),
    head: toHead(json.head, 'pr.head'),
    base: toBranch(json.base, 'pr.base'),
  };
}

export function toArtifact(json: unknown, i: number): Artifact {
  const where = `artifacts[${i}]`;
  if (!isRecord(json)) throw new GatewayError(`malformed GitHub response: ${where}`);
  const run = field(json, 'workflow_run', isRecOrNull, where);
  return {
    id: field(json, 'id', isInt, where),
    name: field(json, 'name', isStr, where),
    size_in_bytes: field(json, 'size_in_bytes', isInt, where),
    expired: field(json, 'expired', isBool, where),
    digest: json.digest === undefined ? null : field(json, 'digest', isStrOrNull, where),
    workflow_run: run === null ? null : {
      id: field(run, 'id', isInt, `${where}.workflow_run`),
      head_sha: field(run, 'head_sha', isStr, `${where}.workflow_run`),
    },
  };
}

export interface GhGatewayOptions {
  repositoryFullName: string;
  /** Upper bound on downloaded artifact ZIP bytes (stdout beyond this aborts the call). */
  maxArtifactBytes: number;
  runner?: GhRunner;
  timeoutMs?: number;
}

const WORKFLOW_FILE = /^[A-Za-z0-9_.-]+\.ya?ml$/;

/** Map one workflow-runs list entry (already reduced by --jq) to a WorkflowRunSummary. */
export function toWorkflowRunSummary(json: unknown, i: number): WorkflowRunSummary {
  const where = `workflow_runs[${i}]`;
  if (!isRecord(json)) throw new GatewayError(`malformed GitHub response: ${where}`);
  const prs = field(json, 'pull_requests', isArr, where);
  if (!prs.every(isInt)) throw new GatewayError(`malformed GitHub response: ${where}.pull_requests`);
  return {
    id: field(json, 'id', isInt, where),
    run_attempt: field(json, 'run_attempt', isInt, where),
    head_sha: field(json, 'head_sha', isStr, where),
    pull_requests: prs as number[],
  };
}

export function createGhGateway(options: GhGatewayOptions): GitHubGateway & WorkflowRunLister {
  if (!FULL_NAME.test(options.repositoryFullName)
    || options.repositoryFullName.split('/').some(part => part === '.' || part === '..')) {
    throw new GatewayError('repositoryFullName must be "<owner>/<repo>"');
  }
  if (!Number.isSafeInteger(options.maxArtifactBytes) || options.maxArtifactBytes <= 0) {
    throw new GatewayError('maxArtifactBytes must be a positive integer');
  }
  const run = options.runner ?? execFileGhRunner;
  const timeoutMs = options.timeoutMs ?? TIMEOUT_MS;
  const repo = `repos/${options.repositoryFullName}`;

  async function getJson(endpoint: string, jq?: string): Promise<unknown> {
    const args = ['api', '--method', 'GET', '-H', JSON_ACCEPT_HEADER, '-H', API_VERSION_HEADER];
    if (jq !== undefined) args.push('--jq', jq);
    args.push(endpoint);
    const out = await run(args, { maxBuffer: JSON_MAX_BUFFER, timeoutMs });
    try {
      return JSON.parse(Buffer.from(out).toString('utf8'));
    } catch {
      throw new GatewayError('malformed GitHub response: not JSON');
    }
  }

  return {
    async getWorkflowRun(runId) {
      return toWorkflowRun(await getJson(`${repo}/actions/runs/${requireId(runId, 'runId')}`));
    },
    async getPullRequest(number) {
      return toPullRequest(await getJson(`${repo}/pulls/${requireId(number, 'pull request number')}`));
    },
    async listChangedFiles(number) {
      const pr = requireId(number, 'pull request number');
      const files: string[] = [];
      for (let page = 1; page <= MAX_FILE_PAGES; page++) {
        // One inner array per changed file: [filename] or, for renames and copies, [filename, previous_filename].
        const entries = await getJson(`${repo}/pulls/${pr}/files?per_page=${PER_PAGE}&page=${page}`,
          '[.[] | [.filename, (.previous_filename // empty)]]');
        if (!Array.isArray(entries) || !entries.every(e => Array.isArray(e) && e.length >= 1 && e.length <= 2 && e.every(isStr))) {
          throw new GatewayError('malformed GitHub response: pull request files');
        }
        for (const entry of entries as string[][]) files.push(...entry);
        if (entries.length < PER_PAGE) return files;
      }
      // Every page was full: the endpoint's 3000-file cap may have truncated the list, so fail closed.
      throw new GatewayError('pull request changed-file list may be truncated');
    },
    async compareCommits(base, head) {
      const endpoint = `${repo}/compare/${requireSha(base, 'base')}...${requireSha(head, 'head')}?per_page=1`;
      const json = await getJson(endpoint, '{merge_base_sha: .merge_base_commit.sha}');
      if (!isRecord(json) || typeof json.merge_base_sha !== 'string' || !HEX40.test(json.merge_base_sha)) {
        throw new GatewayError('malformed GitHub response: compare merge_base_commit');
      }
      return { mergeBaseSha: json.merge_base_sha } satisfies CompareResult;
    },
    async listRunArtifacts(runId) {
      const json = await getJson(`${repo}/actions/runs/${requireId(runId, 'runId')}/artifacts?per_page=${PER_PAGE}`);
      if (!isRecord(json) || !isInt(json.total_count) || !Array.isArray(json.artifacts)) {
        throw new GatewayError('malformed GitHub response: artifacts');
      }
      if (json.total_count > json.artifacts.length) throw new GatewayError('artifact list exceeds one page');
      return json.artifacts.map(toArtifact);
    },
    async downloadArtifactZip(artifactId) {
      const args = ['api', '--method', 'GET', '-H', API_VERSION_HEADER,
        `${repo}/actions/artifacts/${requireId(artifactId, 'artifactId')}/zip`];
      return run(args, { maxBuffer: options.maxArtifactBytes, timeoutMs });
    },
    async listCompletedPullRequestRuns(workflowPath) {
      // Only the newest page (100 runs) is listed; older runs are never candidates for registration anyway.
      const file = workflowPath.split('/').pop() ?? '';
      if (!workflowPath.startsWith('.github/workflows/') || !WORKFLOW_FILE.test(file)) {
        throw new GatewayError('workflowPath must be .github/workflows/<name>.yml');
      }
      const json = await getJson(
        `${repo}/actions/workflows/${file}/runs?event=pull_request&status=completed&per_page=${PER_PAGE}`,
        '[.workflow_runs[] | {id, run_attempt, head_sha, pull_requests: [.pull_requests[].number]}]');
      if (!Array.isArray(json)) throw new GatewayError('malformed GitHub response: workflow runs');
      return json.map(toWorkflowRunSummary);
    },
  };
}

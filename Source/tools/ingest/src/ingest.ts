// Orchestration of one workflow-run ingestion (Requirements 4.1-4.7, 5.1, 5.2).
//
// Order (design "Orchestration"), short-circuiting on the first failure with a ReasonCode:
//   1. single-instance lock (runWithLock / ingestOne; LOCK_HELD if held)
//   2. Run_Key state check: DONE -> no-op. When the caller already knows the attempt (poll) this happens before any
//      GitHub read; otherwise right after the fresh workflow-run read that supplies run_attempt.
//   3. workflow metadata gate, then conclusion gate (SCAN_FAILED: no registration, never PASS)
//   4. PR gate: open, number in run.pull_requests, base ref main, STALE, merge base from compare API
//   5. protected paths
//   6. artifact select / download / length + digest
//   7. strict in-memory ZIP parse
//   8. evidence documents vs ingester-computed facts
//   9. re-read run and PR immediately before registering (SUPERSEDED if a newer attempt exists, STALE if head moved)
//  10. register from GitHub facts (Created / TokenRotated; Conflict -> REGISTRATION_CONFLICT)
//  11. upload BASE then HEAD with the newest upload token
//  12. record DONE. Any backend failure is reported and the Run_Key is left not done, so a later run retries safely.
// Rejections with a known Run_Key are recorded with their ReasonCode (informational; only DONE suppresses).
// Nothing in this module prints; callers render IngestOutcome, which never contains token material.
import type { IngestConfig, ReasonCode } from './config.ts';
import type { GitHubGateway, WorkflowRun, WorkflowRunLister } from './github/gateway.ts';
import { OperatorHeaderError, buildRegistration, registerRun } from './register.ts';
import type { RegistrationKind, Secret } from './register.ts';
import { acquireLock, isDone, readState, recordOutcome, runKey } from './state.ts';
import type { LockOptions } from './state.ts';
import { uploadEvidence } from './upload.ts';
import type { Side } from './validate/documents.ts';
import { validateEvidenceDocuments } from './validate/documents.ts';
import { resolveEvidenceArtifact } from './validate/artifact.ts';
import { validateWorkflowRun } from './validate/metadata.ts';
import { validateChangedPaths } from './validate/paths.ts';
import { REQUIRED_BASE_REF, validatePullRequest } from './validate/pr.ts';
import { read } from './validate/result.ts';
import { EVIDENCE_ALLOWLIST, parseEvidenceZip } from './zip/parse.ts';

export type IngestStatus = 'ingested' | 'already-done' | 'rejected';

export interface IngestOutcome {
  workflowRunId: number;
  runAttempt: number | null;
  status: IngestStatus;
  /** null only for ingested and already-done. */
  reason: ReasonCode | null;
  /** Human-readable, token-free; for stderr. */
  detail: string;
  registration: 'created' | 'token-rotated' | null;
  uploadedSides: Side[];
}

export interface IngestDeps {
  config: IngestConfig;
  gateway: GitHubGateway;
  /** Read lazily, only once every validation has passed. */
  readAuthorization: () => Secret;
  fetch?: typeof fetch;
  now?: () => Date;
  backendTimeoutMs?: number;
}

export interface IngestRequest {
  workflowRunId: number;
  /** When known (poll), enables the zero-read DONE check and pins the attempt to ingest. */
  runAttempt?: number;
  /** Optional: the PR the caller expects; must be listed in run.pull_requests. */
  pullRequestNumber?: number;
}

const REGISTRATION_LABEL: Record<RegistrationKind, 'created' | 'token-rotated'> = { Created: 'created', TokenRotated: 'token-rotated' };

/**
 * Ingest one run. The caller must hold the single-instance lock (see runWithLock). Throws only for local state
 * errors (StateError) and programming errors; every expected rejection is returned as an outcome.
 */
export async function ingestRun(deps: IngestDeps, request: IngestRequest): Promise<IngestOutcome> {
  const { config, gateway } = deps;
  const now = deps.now ?? (() => new Date());
  const id = request.workflowRunId;
  let attempt: number | null = request.runAttempt ?? null;
  let registration: IngestOutcome['registration'] = null;
  let uploadedSides: Side[] = [];

  const outcome = (status: IngestStatus, reason: ReasonCode | null, detail: string): IngestOutcome =>
    ({ workflowRunId: id, runAttempt: attempt, status, reason, detail, registration, uploadedSides });
  const reject = (reason: ReasonCode, detail: string): IngestOutcome => {
    if (attempt !== null) recordOutcome(config.statePath, runKey(id, attempt), reason, now());
    return outcome('rejected', reason, detail);
  };
  const alreadyDone = () => outcome('already-done', null, 'Run_Key already recorded as done');

  // 2. State check before any GitHub read when the attempt is known.
  if (attempt !== null && isDone(readState(config.statePath), runKey(id, attempt))) return alreadyDone();

  // 3. Fresh workflow metadata.
  const fetched = await read('METADATA_INVALID', 'workflow run read failed', () => gateway.getWorkflowRun(id));
  if (!fetched.ok) return reject(fetched.reason, fetched.detail);
  const freshAttempt = fetched.value.run_attempt;
  if (attempt !== null && freshAttempt !== attempt) {
    // A newer attempt of this run exists; registering the older one would supersede it.
    return reject('SUPERSEDED', `requested attempt ${attempt} superseded by attempt ${String(freshAttempt)}`);
  }
  if (attempt === null && Number.isSafeInteger(freshAttempt) && freshAttempt > 0) {
    attempt = freshAttempt;
    if (isDone(readState(config.statePath), runKey(id, attempt))) return alreadyDone();
  }
  const meta = validateWorkflowRun(fetched.value, id, config);
  if (!meta.ok) return reject(meta.reason, meta.detail);
  const run: WorkflowRun = meta.value;
  attempt = run.run_attempt;

  // 4. Pull request state, STALE, merge base.
  const pr = await validatePullRequest(gateway, run, request.pullRequestNumber);
  if (!pr.ok) return reject(pr.reason, pr.detail);
  const facts = pr.value;

  // 5. Protected paths.
  const paths = await validateChangedPaths(gateway, facts.pullRequestNumber);
  if (!paths.ok) return reject(paths.reason, paths.detail);

  // 6. Artifact.
  const artifact = await resolveEvidenceArtifact(gateway, run, config.limits.maxArtifactBytes);
  if (!artifact.ok) return reject(artifact.reason, artifact.detail);

  // 7. ZIP, in memory only.
  const zip = parseEvidenceZip(artifact.value.bytes, {
    maxEntryBytes: config.limits.maxEntryBytes,
    maxTotalBytes: config.limits.maxTotalBytes,
    allowlist: EVIDENCE_ALLOWLIST,
  });
  if (!zip.ok) return reject(zip.reason, zip.detail);

  // 8. Documents against computed facts.
  const docs = validateEvidenceDocuments(zip.entries, {
    repositoryId: config.repositoryId,
    repositoryFullName: config.repositoryFullName,
    workflowRunId: run.id,
    runAttempt: run.run_attempt,
    pullRequestNumber: facts.pullRequestNumber,
    pullRequestBaseSha: facts.baseSha,
    mergeBaseSha: facts.mergeBaseSha,
    headSha: facts.headSha,
    trustedRevision: config.trustedRevision,
    trustedManifestSha256: config.trustedManifestSha256,
    trustedConfigurationHash: config.trustedConfigurationHash,
  });
  if (!docs.ok) return reject(docs.reason, docs.detail);
  const evidence = docs.evidence;

  // 9. Narrow the stale window: re-read run and PR just before registering.
  const rerun = await read('METADATA_INVALID', 'workflow run re-read failed', () => gateway.getWorkflowRun(id));
  if (!rerun.ok) return reject(rerun.reason, rerun.detail);
  if (rerun.value.run_attempt !== run.run_attempt) {
    return reject('SUPERSEDED', `attempt ${run.run_attempt} superseded by attempt ${String(rerun.value.run_attempt)}`);
  }
  const repr = await read('PR_INVALID', 'pull request re-read failed', () => gateway.getPullRequest(facts.pullRequestNumber));
  if (!repr.ok) return reject(repr.reason, repr.detail);
  if (repr.value.state !== 'open' || repr.value.base.ref !== REQUIRED_BASE_REF) {
    return reject('PR_INVALID', 'pull request is no longer open against main');
  }
  if (repr.value.head.sha !== run.head_sha) return reject('STALE', 'pull request head.sha moved before registration');

  // 10. Register from GitHub facts.
  let authorization: Secret;
  try {
    authorization = deps.readAuthorization();
  } catch (error) {
    if (error instanceof OperatorHeaderError) return reject('CONFIG_INVALID', error.message);
    throw error;
  }
  const body = buildRegistration(config, {
    workflowRunId: run.id,
    runAttempt: run.run_attempt,
    pullRequestNumber: facts.pullRequestNumber,
    mergeBaseSha: facts.mergeBaseSha,
    headSha: facts.headSha,
  });
  const backend = { backendUrl: config.backendUrl, fetch: deps.fetch, timeoutMs: deps.backendTimeoutMs };
  const registered = await registerRun(backend, authorization, body);
  if (!registered.ok) return reject(registered.reason, registered.detail);
  registration = REGISTRATION_LABEL[registered.kind];

  // 11. Upload BASE then HEAD with the newest (only) token.
  const uploaded = await uploadEvidence(backend, registered.uploadToken, evidence.runId, run.run_attempt, {
    BASE: evidence.BASE,
    HEAD: evidence.HEAD,
  });
  if (!uploaded.ok) {
    uploadedSides = uploaded.uploaded;
    return reject(uploaded.failure.reason, uploaded.failure.detail);
  }
  uploadedSides = uploaded.sides.map(s => s.side);

  // 12. Done.
  recordOutcome(config.statePath, runKey(id, run.run_attempt), 'DONE', now());
  return outcome('ingested', null, `registered (${registration}) and uploaded BASE and HEAD`);
}

export type LockedResult<T> = { ok: true; value: T } | { ok: false; reason: 'LOCK_HELD'; detail: string };

/** Run `body` while holding the single-instance lock; the lock is always released afterwards. */
export async function runWithLock<T>(config: IngestConfig, lockOptions: LockOptions, body: () => Promise<T>): Promise<LockedResult<T>> {
  const lock = acquireLock(config.lockPath, lockOptions);
  if (!lock.ok) return { ok: false, reason: lock.reason, detail: lock.detail };
  try {
    return { ok: true, value: await body() };
  } finally {
    lock.lock.release();
  }
}

/** `ingest --run <id>`: lock, then ingest one run. */
export async function ingestOne(deps: IngestDeps, request: IngestRequest, lockOptions: LockOptions = {}): Promise<IngestOutcome> {
  const locked = await runWithLock(deps.config, lockOptions, () => ingestRun(deps, request));
  if (locked.ok) return locked.value;
  return {
    workflowRunId: request.workflowRunId, runAttempt: request.runAttempt ?? null, status: 'rejected',
    reason: 'LOCK_HELD', detail: locked.detail, registration: null, uploadedSides: [],
  };
}

/**
 * `poll`: list completed pull_request runs of the configured workflow and ingest the newest run per PR. Older runs
 * of a PR are reported SUPERSEDED with no further reads (registering them would supersede the newer run). Runs
 * that do not name exactly one PR are passed through so the validators reject them with a precise reason.
 */
export async function pollRuns(deps: IngestDeps, lister: WorkflowRunLister): Promise<IngestOutcome[]> {
  const listed = await lister.listCompletedPullRequestRuns(deps.config.workflowPath);
  const newestByPr = new Map<number, number>();
  for (const r of listed) {
    if (r.pull_requests.length !== 1) continue;
    const pr = r.pull_requests[0]!;
    newestByPr.set(pr, Math.max(newestByPr.get(pr) ?? 0, r.id));
  }
  const outcomes: IngestOutcome[] = [];
  const now = deps.now ?? (() => new Date());
  for (const r of [...listed].sort((a, b) => a.id - b.id)) {
    const valid = Number.isSafeInteger(r.run_attempt) && r.run_attempt > 0;
    const pr = r.pull_requests.length === 1 ? r.pull_requests[0]! : undefined;
    if (valid && pr !== undefined && newestByPr.get(pr) !== r.id) {
      const key = runKey(r.id, r.run_attempt);
      if (isDone(readState(deps.config.statePath), key)) {
        outcomes.push({ workflowRunId: r.id, runAttempt: r.run_attempt, status: 'already-done', reason: null,
          detail: 'Run_Key already recorded as done', registration: null, uploadedSides: [] });
        continue;
      }
      recordOutcome(deps.config.statePath, key, 'SUPERSEDED', now());
      outcomes.push({ workflowRunId: r.id, runAttempt: r.run_attempt, status: 'rejected', reason: 'SUPERSEDED',
        detail: `a newer run exists for pull request #${pr}`, registration: null, uploadedSides: [] });
      continue;
    }
    outcomes.push(await ingestRun(deps, { workflowRunId: r.id, runAttempt: valid ? r.run_attempt : undefined, pullRequestNumber: pr }));
  }
  return outcomes;
}

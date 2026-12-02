// Run registration against the loopback backend (Requirements 2.3, 2.4, 4.1, 4.3, 4.4, 4.7).
//
// The registration body is built only from GitHub API facts (workflow run id and attempt, PR number, merge base from
// the compare API, fresh PR head) and trusted configuration; nothing is taken from the artifact. Backend contract
// (RunRegistrationController): 201 {uploadToken} new run (Created), 200 {uploadToken} byte-identical repeat with a
// rotated token that invalidates the previous one (TokenRotated), 409 conflicting values (Conflict), 422 manifest
// mismatch, 400 malformed, 401 unauthorized, 413 too large. Only the token from the newest response is ever used,
// and it is held in memory only, wrapped in Secret so it cannot reach logs or JSON output by accident.
//
// The operator header file holds one line `Authorization: Bearer <token>`. Neither its contents nor its path appear
// in any error message.
import { readFileSync } from 'node:fs';
import { inspect } from 'node:util';
import { isLoopbackBackendUrl } from './config.ts';
import type { IngestConfig, ReasonCode } from './config.ts';
import { computeRunId } from './runid.ts';

/** Holds a credential. Every implicit string, JSON, or inspect conversion yields "[REDACTED]". */
export class Secret {
  readonly #value: string;
  constructor(value: string) {
    this.#value = value;
  }
  reveal(): string {
    return this.#value;
  }
  toString(): string {
    return '[REDACTED]';
  }
  toJSON(): string {
    return '[REDACTED]';
  }
  [inspect.custom](): string {
    return '[REDACTED]';
  }
}

/** Operator header file problem. The message never contains the path or the file contents. */
export class OperatorHeaderError extends Error {
  constructor() {
    super('operator header file is unreadable or not a single "Authorization: Bearer <token>" line');
    this.name = 'OperatorHeaderError';
  }
}

const MAX_HEADER_FILE_BYTES = 8 * 1024;
const HEADER_LINE = /^authorization:[ \t]*(bearer [\x21-\x7e]+)$/i;

/** Read the operator header file and return the Authorization header value ("Bearer <token>"). */
export function readOperatorAuthorization(path: string): Secret {
  let bytes: Buffer;
  try {
    bytes = readFileSync(path);
  } catch {
    throw new OperatorHeaderError();
  }
  if (bytes.byteLength === 0 || bytes.byteLength > MAX_HEADER_FILE_BYTES) throw new OperatorHeaderError();
  let text: string;
  try {
    text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    throw new OperatorHeaderError();
  }
  const line = text.replace(/\r?\n$/, '');
  const match = HEADER_LINE.exec(line);
  if (match === null) throw new OperatorHeaderError();
  // Normalize the scheme spelling; the backend compares it case-insensitively.
  return new Secret(`Bearer ${match[1]!.slice('bearer '.length)}`);
}

/** GitHub API facts for one validated run. */
export interface RegistrationFacts {
  workflowRunId: number;
  runAttempt: number;
  pullRequestNumber: number;
  /** Merge base from the compare API. */
  mergeBaseSha: string;
  /** Fresh PR head.sha (equal to run.head_sha). */
  headSha: string;
}

/** Exactly the fields RunRegistrationController.parse reads. */
export interface RegistrationBody {
  repositoryId: number;
  repositoryFullName: string;
  installationId: number;
  pullRequestNumber: number;
  runId: string;
  attempt: number;
  baseSelection: 'MERGE_BASE';
  baseSha: string;
  headSha: string;
  manifestSha256: string;
  configurationHash: string;
  scannerRevision: string;
}

export function buildRegistration(config: IngestConfig, facts: RegistrationFacts): RegistrationBody {
  return {
    repositoryId: config.repositoryId,
    repositoryFullName: config.repositoryFullName,
    installationId: config.installationId,
    pullRequestNumber: facts.pullRequestNumber,
    runId: computeRunId(config.repositoryId, facts.workflowRunId),
    attempt: facts.runAttempt,
    baseSelection: 'MERGE_BASE',
    baseSha: facts.mergeBaseSha,
    headSha: facts.headSha,
    manifestSha256: config.trustedManifestSha256,
    configurationHash: config.trustedConfigurationHash,
    scannerRevision: config.trustedRevision,
  };
}

export type RegistrationKind = 'Created' | 'TokenRotated';

export type RegisterResult =
  | { ok: true; kind: RegistrationKind; uploadToken: Secret }
  | { ok: false; reason: Extract<ReasonCode, 'REGISTRATION_CONFLICT' | 'BACKEND_ERROR'>; status: number | null; detail: string };

export interface BackendRequestOptions {
  backendUrl: string;
  fetch?: typeof fetch;
  timeoutMs?: number;
}

export const BACKEND_TIMEOUT_MS = 30_000;
const MAX_RESPONSE_BYTES = 64 * 1024;

/** Resolve an absolute API path against the configured backend and re-assert the loopback rule. */
export function backendEndpoint(backendUrl: string, path: string): URL {
  const url = new URL(path, backendUrl);
  if (!isLoopbackBackendUrl(url.href)) throw new TypeError('backend endpoint is not a loopback URL');
  return url;
}

/** Read a bounded response body as text; oversize bodies are treated as unreadable. */
export async function readBoundedText(response: Response): Promise<string | null> {
  const buffer = new Uint8Array(await response.arrayBuffer());
  if (buffer.byteLength > MAX_RESPONSE_BYTES) return null;
  return new TextDecoder().decode(buffer);
}

const backendError = (status: number | null, detail: string): RegisterResult => ({ ok: false, reason: 'BACKEND_ERROR', status, detail });

/** POST /api/v1/runs. Never throws for backend or network failures. */
export async function registerRun(options: BackendRequestOptions, authorization: Secret, body: RegistrationBody): Promise<RegisterResult> {
  const doFetch = options.fetch ?? fetch;
  let response: Response;
  try {
    response = await doFetch(backendEndpoint(options.backendUrl, '/api/v1/runs'), {
      method: 'POST',
      headers: { 'Authorization': authorization.reveal(), 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify(body),
      redirect: 'error',
      signal: AbortSignal.timeout(options.timeoutMs ?? BACKEND_TIMEOUT_MS),
    });
  } catch (error) {
    return backendError(null, `registration request failed (${(error as Error).name})`);
  }

  let text: string | null;
  try {
    text = await readBoundedText(response);
  } catch {
    text = null;
  }
  if (response.status === 409) {
    return { ok: false, reason: 'REGISTRATION_CONFLICT', status: 409, detail: 'run attempt already registered with different values' };
  }
  if (response.status !== 201 && response.status !== 200) {
    return backendError(response.status, `registration rejected with HTTP ${response.status}`);
  }
  let json: unknown;
  try {
    json = text === null ? undefined : JSON.parse(text);
  } catch {
    json = undefined;
  }
  if (typeof json !== 'object' || json === null) return backendError(response.status, 'registration response is not a JSON object');
  const record = json as Record<string, unknown>;
  if (record.runId !== body.runId || record.attempt !== body.attempt) {
    return backendError(response.status, 'registration response does not echo the registered run');
  }
  const token = record.uploadToken;
  if (typeof token !== 'string' || !/^[\x21-\x7e]{1,512}$/.test(token)) {
    return backendError(response.status, 'registration response has no usable upload token');
  }
  return { ok: true, kind: response.status === 201 ? 'Created' : 'TokenRotated', uploadToken: new Secret(token) };
}

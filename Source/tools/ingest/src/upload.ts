// BASE then HEAD evidence upload to the loopback backend (Requirements 2.3, 4.1, 4.3, 4.7).
//
// Backend contract (UploadController): PUT /api/v1/runs/{runId}/attempts/{attempt}/sides/{BASE|HEAD}, multipart parts
// `scanResult` and `provenance` (1 B..1 MiB each), bearer upload token. 201 {"result":"stored"} and
// 200 {"result":"identical"} are success; 409 conflict, 401, 400, 413, 500, and anything else are failures. The
// uploaded bytes are exactly the validated document bytes from the artifact, unchanged.
import type { ReasonCode } from './config.ts';
import type { BackendRequestOptions, Secret } from './register.ts';
import { BACKEND_TIMEOUT_MS, backendEndpoint, readBoundedText } from './register.ts';
import type { Side } from './validate/documents.ts';

export const SIDES: readonly Side[] = Object.freeze(['BASE', 'HEAD']);

export interface SideDocuments {
  scanResultBytes: Uint8Array;
  provenanceBytes: Uint8Array;
}

export type UploadSideResult =
  | { ok: true; side: Side; result: 'stored' | 'identical' }
  | { ok: false; side: Side; reason: Extract<ReasonCode, 'BACKEND_ERROR'>; status: number | null; detail: string };

export type UploadResult =
  | { ok: true; sides: UploadSideResult[] }
  | { ok: false; uploaded: Side[]; failure: Extract<UploadSideResult, { ok: false }> };

const LOWERCASE_UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export function uploadPath(runId: string, attempt: number, side: Side): string {
  if (!LOWERCASE_UUID.test(runId)) throw new TypeError('runId must be a lowercase UUID');
  if (!Number.isSafeInteger(attempt) || attempt < 1 || attempt > 100) throw new TypeError('attempt must be 1..100');
  if (side !== 'BASE' && side !== 'HEAD') throw new TypeError('side must be BASE or HEAD');
  return `/api/v1/runs/${runId}/attempts/${attempt}/sides/${side}`;
}

/** PUT one side. Never throws for backend or network failures. */
export async function uploadSide(options: BackendRequestOptions, uploadToken: Secret, runId: string, attempt: number,
  side: Side, documents: SideDocuments): Promise<UploadSideResult> {
  const doFetch = options.fetch ?? fetch;
  const failure = (status: number | null, detail: string): UploadSideResult => ({ ok: false, side, reason: 'BACKEND_ERROR', status, detail });
  const form = new FormData();
  // Uint8Array.from copies into a plain ArrayBuffer (Blob rejects SharedArrayBuffer views); bytes are unchanged.
  form.append('scanResult', new Blob([Uint8Array.from(documents.scanResultBytes)], { type: 'application/json' }), 'scan-result.json');
  form.append('provenance', new Blob([Uint8Array.from(documents.provenanceBytes)], { type: 'application/json' }), 'provenance.json');

  let response: Response;
  try {
    response = await doFetch(backendEndpoint(options.backendUrl, uploadPath(runId, attempt, side)), {
      method: 'PUT',
      headers: { 'Authorization': `Bearer ${uploadToken.reveal()}`, 'Accept': 'application/json' },
      body: form,
      redirect: 'error',
      signal: AbortSignal.timeout(options.timeoutMs ?? BACKEND_TIMEOUT_MS),
    });
  } catch (error) {
    return failure(null, `${side} upload request failed (${(error as Error).name})`);
  }
  let text: string | null;
  try {
    text = await readBoundedText(response);
  } catch {
    text = null;
  }
  if (response.status !== 201 && response.status !== 200) return failure(response.status, `${side} upload rejected with HTTP ${response.status}`);
  let result: unknown;
  try {
    result = text === null ? undefined : (JSON.parse(text) as Record<string, unknown> | null)?.result;
  } catch {
    result = undefined;
  }
  if (response.status === 201 && result === 'stored') return { ok: true, side, result: 'stored' };
  if (response.status === 200 && result === 'identical') return { ok: true, side, result: 'identical' };
  return failure(response.status, `${side} upload response is not a recognised success`);
}

/** Upload BASE then HEAD. HEAD is not attempted when BASE fails. */
export async function uploadEvidence(options: BackendRequestOptions, uploadToken: Secret, runId: string, attempt: number,
  evidence: Record<Side, SideDocuments>): Promise<UploadResult> {
  const sides: UploadSideResult[] = [];
  for (const side of SIDES) {
    const result = await uploadSide(options, uploadToken, runId, attempt, side, evidence[side]);
    if (!result.ok) return { ok: false, uploaded: sides.map(s => s.side), failure: result };
    sides.push(result);
  }
  return { ok: true, sides };
}

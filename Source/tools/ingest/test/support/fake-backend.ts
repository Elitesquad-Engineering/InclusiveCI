// In-process fake of the InclusiveCI backend's registration and upload endpoints, bound to 127.0.0.1 on an
// ephemeral port. It mirrors RunRegistrationController / UploadController status semantics:
//   POST /api/v1/runs: 401 bad operator token, 400 malformed, 201 new (token), 200 identical (rotated token; the
//   previous token stops working), 409 different values for the same (runId, attempt).
//   PUT /api/v1/runs/{runId}/attempts/{attempt}/sides/{BASE|HEAD}: 401 unless the current upload token, 400 without
//   exactly the scanResult and provenance parts, 201 {"result":"stored"}, 200 {"result":"identical"}, 409 different.
// `override` lets a test force any response for a request. Every request is recorded.
import { randomBytes } from 'node:crypto';
import { createServer } from 'node:http';
import type { IncomingMessage, Server, ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';

export interface RecordedRequest {
  method: string;
  path: string;
  authorization: string | undefined;
  contentType: string | undefined;
  body: Buffer;
  /** For uploads: the parsed multipart parts. */
  parts?: Record<string, { filename: string; bytes: Buffer }[]>;
}

export interface ForcedResponse {
  status: number;
  body?: unknown;
}

export interface FakeBackend {
  url: string;
  requests: RecordedRequest[];
  /** Current upload token per "<runId>:<attempt>". */
  tokens: Map<string, string>;
  /** Stored sides per "<runId>:<attempt>:<side>" as "<scanResult hex>|<provenance hex>". */
  sides: Map<string, string>;
  override: ((request: RecordedRequest) => ForcedResponse | undefined) | null;
  /** Forget every registration, token, stored side, recorded request, and override. */
  reset(): void;
  close(): Promise<void>;
}

export const OPERATOR_TOKEN = 'operator-test-token-0123456789';

function send(res: ServerResponse, status: number, body: unknown): void {
  const text = JSON.stringify(body ?? {});
  res.writeHead(status, { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(text) });
  res.end(text);
}

async function readBody(req: IncomingMessage): Promise<Buffer> {
  const chunks: Buffer[] = [];
  for await (const chunk of req) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks);
}

async function parseMultipart(contentType: string | undefined, body: Buffer): Promise<RecordedRequest['parts']> {
  if (contentType === undefined || !contentType.startsWith('multipart/form-data')) return undefined;
  try {
    const form = await new Request('http://127.0.0.1/', { method: 'PUT', headers: { 'content-type': contentType }, body }).formData();
    const parts: NonNullable<RecordedRequest['parts']> = {};
    for (const [name, value] of form.entries()) {
      if (typeof value === 'string') continue;
      (parts[name] ??= []).push({ filename: value.name, bytes: Buffer.from(await value.arrayBuffer()) });
    }
    return parts;
  } catch {
    return undefined;
  }
}

export async function startFakeBackend(): Promise<FakeBackend> {
  const registrations = new Map<string, string>();
  const backend: Omit<FakeBackend, 'url' | 'close' | 'reset'> = { requests: [], tokens: new Map(), sides: new Map(), override: null };

  const handle = async (req: IncomingMessage, res: ServerResponse) => {
    const body = await readBody(req);
    const contentType = req.headers['content-type'];
    const request: RecordedRequest = {
      method: req.method ?? '', path: req.url ?? '', authorization: req.headers.authorization, contentType, body,
    };
    if (req.method === 'PUT') request.parts = await parseMultipart(contentType, body);
    backend.requests.push(request);

    const forced = backend.override?.(request);
    if (forced !== undefined) return send(res, forced.status, forced.body);

    if (req.method === 'POST' && request.path === '/api/v1/runs') {
      if (request.authorization !== `Bearer ${OPERATOR_TOKEN}`) return send(res, 401, { error: 'unauthorized' });
      let json: Record<string, unknown>;
      try {
        json = JSON.parse(body.toString('utf8'));
      } catch {
        return send(res, 400, { error: 'body: must be well-formed JSON' });
      }
      const key = `${String(json.runId)}:${String(json.attempt)}`;
      const canonical = JSON.stringify(json);
      const previous = registrations.get(key);
      if (previous !== undefined && previous !== canonical) return send(res, 409, { error: 'conflict' });
      const token = randomBytes(24).toString('base64url');
      registrations.set(key, canonical);
      backend.tokens.set(key, token);
      return send(res, previous === undefined ? 201 : 200, { runId: json.runId, attempt: json.attempt, uploadToken: token });
    }

    const upload = /^\/api\/v1\/runs\/([0-9a-f-]{36})\/attempts\/([0-9]+)\/sides\/([A-Z]+)$/.exec(request.path);
    if (req.method === 'PUT' && upload !== null) {
      const [, runId, attempt, side] = upload;
      const key = `${runId}:${attempt}`;
      const token = backend.tokens.get(key);
      if (token === undefined || request.authorization !== `Bearer ${token}`) return send(res, 401, { error: 'unauthorized' });
      if (side !== 'BASE' && side !== 'HEAD') return send(res, 400, { error: 'side' });
      const scan = request.parts?.scanResult;
      const prov = request.parts?.provenance;
      if (scan?.length !== 1 || prov?.length !== 1) return send(res, 400, { error: 'parts' });
      const stored = `${scan[0]!.bytes.toString('hex')}|${prov[0]!.bytes.toString('hex')}`;
      const sideKey = `${key}:${side}`;
      const existing = backend.sides.get(sideKey);
      if (existing === undefined) {
        backend.sides.set(sideKey, stored);
        return send(res, 201, { runId, attempt: Number(attempt), side, result: 'stored', evaluated: side === 'HEAD' });
      }
      if (existing === stored) return send(res, 200, { runId, attempt: Number(attempt), side, result: 'identical', evaluated: false });
      return send(res, 409, { error: 'conflict' });
    }
    return send(res, 404, { error: 'not found' });
  };

  const server: Server = createServer((req, res) => {
    handle(req, res).catch(() => send(res, 500, { error: 'internal error' }));
  });
  await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address() as AddressInfo;
  return Object.assign(backend, {
    url: `http://127.0.0.1:${port}`,
    reset() {
      registrations.clear();
      backend.tokens.clear();
      backend.sides.clear();
      backend.requests.length = 0;
      backend.override = null;
    },
    close: () => new Promise<void>((resolve, reject) => {
      server.closeAllConnections();
      server.close(error => (error ? reject(error) : resolve()));
    }),
  });
}

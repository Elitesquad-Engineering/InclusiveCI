// Minimal static file server for the scanner-built dist directory.
// Binds only to 127.0.0.1 on an ephemeral port; GET and HEAD only; no directory listing.
// Path safety: the request path is decoded exactly once; decode errors, NUL, backslashes, encoded '/' or '\',
// any '%' left after decoding (double encoding), and '.' or '..' segments are rejected with 400. The remaining
// path is resolved with realpath and must stay inside the realpath of the root, so symlinks cannot escape it.
import { constants, realpathSync } from 'node:fs';
import { open, realpath } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { IncomingMessage, ServerResponse } from 'node:http';
import type { Socket } from 'node:net';
import { extname, join, sep } from 'node:path';

export const BIND_HOST = '127.0.0.1';

const CONTENT_TYPES: Readonly<Record<string, string>> = Object.freeze({
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
  '.txt': 'text/plain; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
});
const FALLBACK_TYPE = 'application/octet-stream';

export interface StaticServer {
  /** Always 127.0.0.1. */
  readonly host: string;
  readonly port: number;
  /** http://127.0.0.1:<port>/ */
  readonly url: string;
  /** Stops listening and destroys open connections. Idempotent. */
  close(): Promise<void>;
}

/** Returns the root-relative segments, or null when the request target must be rejected (400). */
export function parseRequestPath(rawTarget: string): string[] | null {
  if (!rawTarget.startsWith('/')) return null;
  const end = rawTarget.search(/[?#]/);
  const rawPath = end === -1 ? rawTarget : rawTarget.slice(0, end);
  if (rawPath.includes('\\') || /%(2f|5c)/i.test(rawPath)) return null;
  let decoded: string;
  try {
    decoded = decodeURIComponent(rawPath);
  } catch {
    return null;
  }
  if (decoded.includes('\0') || decoded.includes('\\') || decoded.includes('%')) return null;
  if (decoded === '/') return ['index.html'];
  const segments = decoded.slice(1).split('/');
  for (const segment of segments) {
    if (segment === '' || segment === '.' || segment === '..') return null;
  }
  return segments;
}

function send(res: ServerResponse, status: number, headers: Record<string, string> = {}): void {
  res.writeHead(status, { 'Content-Type': 'text/plain; charset=utf-8', 'X-Content-Type-Options': 'nosniff', 'Cache-Control': 'no-store', ...headers });
  res.end();
}

async function handle(rootReal: string, req: IncomingMessage, res: ServerResponse): Promise<void> {
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    send(res, 405, { Allow: 'GET, HEAD' });
    return;
  }
  const segments = parseRequestPath(req.url ?? '');
  if (segments === null) {
    send(res, 400);
    return;
  }
  let real: string;
  try {
    real = await realpath(join(rootReal, ...segments));
  } catch {
    send(res, 404);
    return;
  }
  if (!real.startsWith(rootReal + sep)) {
    send(res, 404);
    return;
  }
  let handle;
  try {
    // O_NOFOLLOW: refuse if the final component was swapped for a symlink after realpath.
    handle = await open(real, constants.O_RDONLY | constants.O_NOFOLLOW);
  } catch {
    send(res, 404);
    return;
  }
  try {
    const stat = await handle.stat();
    if (!stat.isFile()) {
      send(res, 404);
      return;
    }
    res.writeHead(200, {
      'Content-Type': CONTENT_TYPES[extname(real).toLowerCase()] ?? FALLBACK_TYPE,
      'Content-Length': String(stat.size),
      'X-Content-Type-Options': 'nosniff',
      'Cache-Control': 'no-store',
    });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    res.end(await handle.readFile());
  } finally {
    await handle.close();
  }
}

export function startStaticServer(root: string): Promise<StaticServer> {
  const rootReal = realpathSync(root);
  const sockets = new Set<Socket>();
  const server = createServer((req, res) => {
    handle(rootReal, req, res).catch(() => {
      if (!res.headersSent) send(res, 500);
      else res.destroy();
    });
  });
  server.on('connection', socket => {
    sockets.add(socket);
    socket.once('close', () => sockets.delete(socket));
  });
  let closing: Promise<void> | undefined;
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen({ host: BIND_HOST, port: 0, exclusive: true }, () => {
      server.removeListener('error', reject);
      const address = server.address();
      if (address === null || typeof address === 'string' || address.address !== BIND_HOST) {
        server.close();
        reject(new Error('Static server did not bind to 127.0.0.1.'));
        return;
      }
      resolve({
        host: address.address,
        port: address.port,
        url: `http://${BIND_HOST}:${address.port}/`,
        close: () => {
          closing ??= new Promise<void>(done => {
            server.close(() => done());
            server.closeAllConnections();
            for (const socket of sockets) socket.destroy();
          });
          return closing;
        },
      });
    });
  });
}

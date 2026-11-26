// Static server: bind address, method rejection, traversal and symlink-escape rejection, content types, and closing.
// Requests are written to a raw socket so the exact request target reaches the server (no client normalization).
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { connect } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { BIND_HOST, parseRequestPath, startStaticServer } from '../src/server.ts';
import type { StaticServer } from '../src/server.ts';

interface RawResponse { status: number; headers: Record<string, string>; body: string }

function rawRequest(port: number, method: string, target: string): Promise<RawResponse> {
  return new Promise((resolve, reject) => {
    const socket = connect({ host: BIND_HOST, port });
    let data = '';
    socket.setEncoding('latin1');
    socket.on('data', chunk => { data += chunk; });
    socket.on('error', reject);
    socket.on('end', () => {
      const [head = '', ...rest] = data.split('\r\n\r\n');
      const [statusLine = '', ...headerLines] = head.split('\r\n');
      const headers: Record<string, string> = {};
      for (const line of headerLines) {
        const i = line.indexOf(':');
        headers[line.slice(0, i).trim().toLowerCase()] = line.slice(i + 1).trim();
      }
      resolve({ status: Number(statusLine.split(' ')[1]), headers, body: rest.join('\r\n\r\n') });
    });
    socket.write(`${method} ${target} HTTP/1.1\r\nHost: ${BIND_HOST}:${port}\r\nConnection: close\r\n\r\n`);
  });
}

const tempRoot = mkdtempSync(join(tmpdir(), 'inclusiveci-server-'));
const root = join(tempRoot, 'dist');
let server: StaticServer;

before(async () => {
  mkdirSync(join(root, 'assets'), { recursive: true });
  mkdirSync(join(tempRoot, 'outside-dir'));
  writeFileSync(join(root, 'index.html'), '<!doctype html><title>ok</title>');
  writeFileSync(join(root, 'assets', 'app.js'), 'console.log(1);');
  writeFileSync(join(root, 'assets', 'style.css'), 'body{}');
  writeFileSync(join(root, 'data.bin'), 'x');
  writeFileSync(join(tempRoot, 'secret.txt'), 'SECRET');
  writeFileSync(join(tempRoot, 'outside-dir', 'secret.txt'), 'SECRET');
  symlinkSync(join(tempRoot, 'secret.txt'), join(root, 'link-out.txt'));
  symlinkSync(join(tempRoot, 'outside-dir'), join(root, 'link-dir'));
  symlinkSync(join(root, 'assets', 'app.js'), join(root, 'link-in.js'));
  server = await startStaticServer(root);
});
after(async () => {
  await server.close();
  rmSync(tempRoot, { recursive: true, force: true });
});

describe('binding', () => {
  test('binds only to 127.0.0.1 on an ephemeral port', () => {
    assert.equal(server.host, '127.0.0.1');
    assert.ok(server.port > 0);
    assert.equal(server.url, `http://127.0.0.1:${server.port}/`);
  });
});

describe('serving', () => {
  test('/ serves index.html as text/html with nosniff; the query string is ignored', async () => {
    for (const target of ['/', '/?fixture=missing-target', '/index.html?x=1#y']) {
      const res = await rawRequest(server.port, 'GET', target);
      assert.equal(res.status, 200, target);
      assert.equal(res.headers['content-type'], 'text/html; charset=utf-8');
      assert.equal(res.headers['x-content-type-options'], 'nosniff');
      assert.equal(res.body, '<!doctype html><title>ok</title>');
    }
  });
  test('restrictive content types', async () => {
    assert.equal((await rawRequest(server.port, 'GET', '/assets/app.js')).headers['content-type'], 'text/javascript; charset=utf-8');
    assert.equal((await rawRequest(server.port, 'GET', '/assets/style.css')).headers['content-type'], 'text/css; charset=utf-8');
    assert.equal((await rawRequest(server.port, 'GET', '/data.bin')).headers['content-type'], 'application/octet-stream');
  });
  test('HEAD returns headers without a body', async () => {
    const res = await rawRequest(server.port, 'HEAD', '/');
    assert.equal(res.status, 200);
    assert.equal(res.headers['content-length'], '32');
    assert.equal(res.body, '');
  });
  test('no directory listing and unknown files are 404', async () => {
    assert.equal((await rawRequest(server.port, 'GET', '/assets')).status, 404);
    assert.equal((await rawRequest(server.port, 'GET', '/missing.html')).status, 404);
    assert.equal((await rawRequest(server.port, 'GET', '/assets/')).status, 400);
  });
  test('a symlink inside the root to a file inside the root is served', async () => {
    const res = await rawRequest(server.port, 'GET', '/link-in.js');
    assert.equal(res.status, 200);
    assert.equal(res.body, 'console.log(1);');
  });
});

describe('rejection', () => {
  test('non-GET/HEAD methods get 405 with Allow', async () => {
    for (const method of ['POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS']) {
      const res = await rawRequest(server.port, method, '/');
      assert.equal(res.status, 405, method);
      assert.equal(res.headers.allow, 'GET, HEAD');
    }
  });
  test('traversal: plain, encoded, double-encoded, backslash, NUL, and malformed encodings are 400', async () => {
    const targets = [
      '/../secret.txt',
      '/assets/../../secret.txt',
      '/./index.html',
      '/%2e%2e/secret.txt',
      '/%2E%2E/secret.txt',
      '/assets/%2e%2e/%2e%2e/secret.txt',
      '/..%2fsecret.txt',
      '/%2e%2e%2fsecret.txt',
      '/%252e%252e/secret.txt',
      '/%252e%252e%252fsecret.txt',
      '/..\\secret.txt',
      '/assets\\..\\..\\secret.txt',
      '/..%5csecret.txt',
      '/index.html%00.js',
      '/%00',
      '/%E0%A4%A',
      '//etc/passwd',
      'http://127.0.0.1/index.html',
      '*',
    ];
    for (const target of targets) {
      const res = await rawRequest(server.port, 'GET', target);
      assert.equal(res.status, 400, target);
      assert.ok(!res.body.includes('SECRET'), target);
    }
  });
  test('symlink escapes (file and directory outside the root) are 404 and never leak content', async () => {
    for (const target of ['/link-out.txt', '/link-dir/secret.txt']) {
      const res = await rawRequest(server.port, 'GET', target);
      assert.equal(res.status, 404, target);
      assert.ok(!res.body.includes('SECRET'), target);
    }
  });
  test('parseRequestPath decodes exactly once', () => {
    assert.deepEqual(parseRequestPath('/assets/app%2Ejs'), ['assets', 'app.js']);
    assert.equal(parseRequestPath('/a%2520b'), null);
    assert.deepEqual(parseRequestPath('/'), ['index.html']);
  });
});

describe('closing', () => {
  test('close() is idempotent, destroys open connections, and the port stops accepting connections', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'inclusiveci-server-close-'));
    writeFileSync(join(dir, 'index.html'), 'x');
    const s = await startStaticServer(dir);
    const idle = connect({ host: BIND_HOST, port: s.port });
    await new Promise<void>(resolve => idle.once('connect', () => resolve()));
    const idleClosed = new Promise<void>(resolve => idle.once('close', () => resolve()));
    await Promise.all([s.close(), s.close()]);
    await idleClosed;
    await s.close();
    const refused = await new Promise<string>(resolve => {
      const socket = connect({ host: BIND_HOST, port: s.port });
      socket.once('connect', () => { socket.destroy(); resolve('connected'); });
      socket.once('error', (error: NodeJS.ErrnoException) => resolve(error.code ?? 'error'));
    });
    assert.equal(refused, 'ECONNREFUSED');
    rmSync(dir, { recursive: true, force: true });
  });
});

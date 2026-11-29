// Property 1: Loopback-only backend acceptance.
// **Validates: Requirements 2.6**
//
// For any configuration whose backend URL is not http with a host written exactly as 127.0.0.1 or
// [::1], loadConfig rejects with NON_LOOPBACK_BACKEND; the same configuration with backend URL
// http://127.0.0.1:<port> or http://[::1]:<port> for any valid port is accepted.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.ts';
import { caseLabel, createPrng, type Prng } from './support/prng.ts';

const SEED = 0x1c1_2026;
const ITERATIONS = 200;

const BASE: Readonly<Record<string, unknown>> = Object.freeze({
  repositoryFullName: 'praneeth77777/inclusiveci-sandbox',
  repositoryId: 1476027539,
  installationId: 186969224,
  workflowPath: '.github/workflows/inclusiveci-scan.yml',
  trustedRevision: '16d93b6'.padEnd(40, '0'),
  trustedManifestSha256: '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac',
  trustedConfigurationHash: 'a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd',
  backendUrl: 'http://127.0.0.1:8080',
  operatorHeaderFile: '/tmp/operator-header',
  statePath: '/tmp/ingest-state.json',
  lockPath: '/tmp/ingest.lock',
});

const outcome = (backendUrl: unknown): string => {
  const r = loadConfig({ ...BASE, backendUrl });
  return r.ok ? 'ok' : r.reason;
};

/** Rejection table from the design, plus a few extra spellings. */
const REJECTED_TABLE: readonly unknown[] = [
  'http://localhost:8080',
  'http://LOCALHOST',
  'http://localhost',
  'http://127.0.0.2',
  'http://127.1',
  'http://0x7f.0.0.1',
  'http://0177.0.0.1',
  'http://2130706433',
  'http://0.0.0.0',
  'http://[0:0:0:0:0:0:0:1]',
  'http://[::ffff:127.0.0.1]',
  'http://[::1%25lo0]',
  'http://example.com',
  'https://127.0.0.1',
  'https://[::1]:8443',
  'http://user@127.0.0.1',
  'http://user:pass@127.0.0.1:8080',
  'http://127.0.0.1@evil.example',
  'http://127.0.0.1:80@evil.example',
  'http://127.0.0.1.nip.io',
  'http://127.0.0.1:99999',
  'HTTP://127.0.0.1',
  ' http://127.0.0.1',
  'http://127.0.0.1 ',
  'http:127.0.0.1',
  'http:/127.0.0.1',
  'ftp://127.0.0.1',
  'ws://127.0.0.1:8080',
  '127.0.0.1:8080',
  '',
  8080,
  null,
  undefined,
];

const validPort = (rng: Prng): number => rng.int(1, 65535);

/** Hosts that must never be admitted. None is written literally as 127.0.0.1 or [::1]. */
function rejectedHost(rng: Prng): string {
  switch (rng.int(0, 7)) {
    case 0: { // other 127/8 addresses
      let host: string;
      do host = `127.${rng.int(0, 255)}.${rng.int(0, 255)}.${rng.int(0, 255)}`; while (host === '127.0.0.1');
      return host;
    }
    case 1: { // arbitrary IPv4 outside 127/8
      return `${rng.pick([0, 10, 169, 172, 192, 8, 1, 255])}.${rng.int(0, 255)}.${rng.int(0, 255)}.${rng.int(0, 255)}`;
    }
    case 2: // random DNS names, including localhost variants
      return rng.pick(['localhost', 'LocalHost', 'localhost.localdomain', 'ip6-localhost',
        `${rng.string('abcdefghijklmnopqrstuvwxyz', rng.int(1, 12))}.${rng.pick(['com', 'example', 'local', 'internal'])}`]);
    case 3: // short or numeric IPv4 spellings that URL normalizes to 127.0.0.1
      return rng.pick(['127.1', '127.0.1', '0x7f.0.0.1', '0x7f000001', '2130706433', '017700000001', '0177.0.0.1', '127.000.000.001']);
    case 4: // alternate IPv6 spellings of loopback
      return rng.pick(['[0:0:0:0:0:0:0:1]', '[0::1]', '[::0:1]', '[0000::1]', '[::ffff:127.0.0.1]', '[::ffff:7f00:1]', '[::]']);
    case 5: // random IPv6 addresses
      return `[${Array.from({ length: 8 }, () => rng.int(0, 0xffff).toString(16)).join(':')}]`;
    case 6: // loopback with userinfo
      return `${rng.string('abcdefgh', rng.int(1, 6))}${rng.bool() ? `:${rng.string('xyz123', rng.int(1, 6))}` : ''}@${rng.pick(['127.0.0.1', '[::1]'])}`;
    default: // loopback literal used as a subdomain or userinfo-like prefix
      return rng.pick(['127.0.0.1.example.com', '127.0.0.1@example.com', '[::1].example.com']);
  }
}

/** A generated URL expected to be rejected, varying scheme, host, and port. */
function rejectedUrl(rng: Prng): string {
  const port = rng.bool(0.7) ? `:${validPort(rng)}` : '';
  switch (rng.int(0, 2)) {
    case 0: // wrong scheme with an otherwise accepted host
      return `${rng.pick(['https', 'ftp', 'ws', 'wss', 'file', 'HTTP', 'Http'])}://${rng.pick(['127.0.0.1', '[::1]'])}${port}`;
    case 1: // out-of-range port on an accepted host
      return `http://${rng.pick(['127.0.0.1', '[::1]'])}:${rng.int(65536, 99999)}`;
    default: // http with a rejected host
      return `http://${rejectedHost(rng)}${port}`;
  }
}

describe('Property 1: Loopback-only backend acceptance', () => {
  test('rejects every URL in the design rejection table with NON_LOOPBACK_BACKEND', () => {
    REJECTED_TABLE.forEach((url, i) => {
      assert.equal(outcome(url), 'NON_LOOPBACK_BACKEND', `table index=${i} input=${JSON.stringify(url)}`);
    });
  });

  test(`accepts http://127.0.0.1:<port> and http://[::1]:<port> for generated valid ports (seed=${SEED}, ${ITERATIONS} cases)`, () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const url = `http://${rng.pick(['127.0.0.1', '[::1]'])}:${validPort(rng)}${rng.bool(0.25) ? '/api' : ''}`;
      assert.equal(outcome(url), 'ok', caseLabel(SEED, i, url));
    }
  });

  test(`rejects generated non-loopback hosts, schemes, and ports (seed=${SEED + 1}, ${ITERATIONS} cases)`, () => {
    const seed = SEED + 1;
    const rng = createPrng(seed);
    for (let i = 0; i < ITERATIONS; i++) {
      const url = rejectedUrl(rng);
      assert.equal(outcome(url), 'NON_LOOPBACK_BACKEND', caseLabel(seed, i, url));
    }
  });

  test('createPrng is deterministic for a fixed seed', () => {
    const a = createPrng(SEED);
    const b = createPrng(SEED);
    for (let i = 0; i < 50; i++) assert.equal(a.nextUint32(), b.nextUint32(), caseLabel(SEED, i, 'nextUint32'));
    const c = createPrng(SEED);
    for (let i = 0; i < 1000; i++) {
      const n = c.int(3, 7);
      assert.ok(Number.isInteger(n) && n >= 3 && n <= 7, caseLabel(SEED, i, n));
    }
  });
});

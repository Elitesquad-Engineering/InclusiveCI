// Unit tests for configuration loading (Requirements 2.4, 2.5, 2.6).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { describeConfig, isLoopbackBackendUrl, loadConfig, MAX_LIMITS } from '../src/config.ts';

const HEADER_PATH = '/Users/operator/.inclusiveci/operator-header-secret-path';

function validRaw(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    repositoryFullName: 'praneeth77777/inclusiveci-sandbox',
    repositoryId: 1476027539,
    installationId: 186969224,
    workflowPath: '.github/workflows/inclusiveci-scan.yml',
    trustedRevision: '16d93b6'.padEnd(40, '0'),
    trustedManifestSha256: '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac',
    trustedConfigurationHash: 'a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd',
    backendUrl: 'http://127.0.0.1:8080',
    operatorHeaderFile: HEADER_PATH,
    statePath: '/tmp/ingest-state.json',
    lockPath: '/tmp/ingest.lock',
    ...overrides,
  };
}

describe('loadConfig', () => {
  test('accepts the documented sandbox configuration and defaults limits to the maxima', () => {
    const result = loadConfig(validRaw());
    assert.equal(result.ok, true);
    if (!result.ok) return;
    assert.equal(result.config.repositoryId, 1476027539);
    assert.equal(result.config.installationId, 186969224);
    assert.deepEqual(result.config.limits, { maxArtifactBytes: 5 * 1024 * 1024, maxEntryBytes: 1024 * 1024, maxTotalBytes: 5 * 1024 * 1024 });
    assert.ok(Object.isFrozen(result.config));
  });

  test('accepts smaller limits and rejects limits above the requirement maxima', () => {
    const smaller = loadConfig(validRaw({ limits: { maxEntryBytes: 1000 } }));
    assert.equal(smaller.ok && smaller.config.limits.maxEntryBytes, 1000);
    for (const key of Object.keys(MAX_LIMITS)) {
      const r = loadConfig(validRaw({ limits: { [key]: (MAX_LIMITS as Record<string, number>)[key]! + 1 } }));
      assert.deepEqual(r.ok ? 'ok' : r.reason, 'CONFIG_INVALID', key);
    }
  });

  test('accepts numeric loopback backends with any port and a path', () => {
    for (const url of ['http://127.0.0.1', 'http://127.0.0.1:8080', 'http://[::1]:8080', 'http://[::1]', 'http://127.0.0.1:65535/api']) {
      assert.equal(loadConfig(validRaw({ backendUrl: url })).ok, true, url);
    }
  });

  test('rejects non-loopback backends with NON_LOOPBACK_BACKEND', () => {
    for (const url of ['http://localhost:8080', 'http://127.1', 'http://0x7f.0.0.1', 'http://2130706433', 'http://127.0.0.2',
      'http://[0:0:0:0:0:0:0:1]', 'http://[::ffff:127.0.0.1]', 'https://127.0.0.1', 'http://user@127.0.0.1',
      'http://127.0.0.1:99999', 'http://127.0.0.1:80@evil.example', 'HTTP://127.0.0.1', ' http://127.0.0.1', 'http://example.com', '', 8080, undefined]) {
      const r = loadConfig(validRaw({ backendUrl: url }));
      assert.equal(r.ok ? 'ok' : r.reason, 'NON_LOOPBACK_BACKEND', String(url));
    }
    assert.equal(isLoopbackBackendUrl('http://127.0.0.1:8080'), true);
  });

  test('rejects malformed fields with CONFIG_INVALID', () => {
    const cases: Record<string, unknown>[] = [
      { repositoryFullName: '../etc' }, { repositoryFullName: 'owner/repo/x' }, { repositoryFullName: 'owner/..' },
      { repositoryId: '1476027539' }, { repositoryId: 0 }, { installationId: 1.5 },
      { workflowPath: 'workflows/x.yml' }, { trustedRevision: 'ABC' }, { trustedManifestSha256: 'x'.repeat(64) },
      { trustedConfigurationHash: undefined }, { operatorHeaderFile: '' }, { statePath: 42 }, { lockPath: '/tmp/ingest-state.json' },
      { limits: [] },
    ];
    for (const overrides of cases) {
      const r = loadConfig(validRaw(overrides));
      assert.equal(r.ok ? 'ok' : r.reason, 'CONFIG_INVALID', JSON.stringify(overrides));
    }
    assert.equal(loadConfig(null).ok, false);
  });

  test('never exposes the operator header file path in details or the log summary', () => {
    for (const overrides of [{ lockPath: HEADER_PATH, statePath: HEADER_PATH }, { operatorHeaderFile: `${HEADER_PATH}\0` }]) {
      const r = loadConfig(validRaw(overrides));
      assert.equal(r.ok, false);
      if (!r.ok) assert.ok(!r.detail.includes(HEADER_PATH));
    }
    const ok = loadConfig(validRaw());
    assert.ok(ok.ok);
    if (!ok.ok) return;
    const summary = JSON.stringify(describeConfig(ok.config));
    assert.ok(!summary.includes(HEADER_PATH));
    assert.ok(!summary.includes('operatorHeaderFile'));
  });
});

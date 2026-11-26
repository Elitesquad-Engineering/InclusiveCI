// Proves the scanner reuses the real contract validator through src/contract.ts.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { validateManifest, validateScanResult } from '../src/contract.ts';

const contracts = new URL('../../contracts/', import.meta.url);
const manifestBytes = readFileSync(new URL('target-manifest.json', contracts));
const manifestSha256 = createHash('sha256').update(manifestBytes).digest('hex');
const manifest: unknown = JSON.parse(manifestBytes.toString('utf8'));
const cleanBase = JSON.parse(readFileSync(new URL('examples/valid-clean-base.json', contracts), 'utf8')) as Record<string, unknown>;

test('the real trusted manifest is valid and has the expected sha256', () => {
  assert.equal(manifestSha256, '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac');
  assert.deepEqual(validateManifest(manifest), { valid: true, errors: [] });
});

test('valid-clean-base.json is accepted against the real manifest and its sha256', () => {
  assert.deepEqual(validateScanResult(cleanBase, manifest, manifestSha256), { valid: true, errors: [] });
});

test('a copy with a wrong schemaVersion is rejected', () => {
  const mutated = { ...structuredClone(cleanBase), schemaVersion: '1.0.0' };
  const result = validateScanResult(mutated, manifest, manifestSha256);
  assert.equal(result.valid, false);
  assert.ok(result.errors.some(e => e.layer === 'schema' && e.path === '/schemaVersion'),
    `expected a schema error at /schemaVersion, got ${JSON.stringify(result.errors)}`);
});

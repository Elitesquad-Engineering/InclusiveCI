// Unit tests for the strict in-memory ZIP parser (Requirements 3.7, 3.9).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { crc32 as zlibCrc32, deflateRawSync } from 'node:zlib';
import { EVIDENCE_ALLOWLIST, parseEvidenceZip, type ZipLimits } from '../src/zip/parse.ts';
import { MAX_LIMITS } from '../src/config.ts';
import { buildZip, crc32, type WriterEntry, type WriterOptions } from './support/zip-writer.ts';

const enc = new TextEncoder();
const LIMITS: ZipLimits = { maxEntryBytes: MAX_LIMITS.maxEntryBytes, maxTotalBytes: MAX_LIMITS.maxTotalBytes, allowlist: EVIDENCE_ALLOWLIST };

function evidence(overrides: Partial<Record<string, Partial<WriterEntry>>> = {}): WriterEntry[] {
  return EVIDENCE_ALLOWLIST.map(name => ({
    name,
    data: enc.encode(JSON.stringify({ file: name, padding: 'x'.repeat(200) })),
    ...overrides[name],
  }));
}

function rejects(bytes: Uint8Array, pattern: RegExp, limits: ZipLimits = LIMITS): void {
  const result = parseEvidenceZip(bytes, limits);
  assert.equal(result.ok, false, 'expected rejection');
  if (result.ok) return;
  assert.equal(result.reason, 'ZIP_UNSAFE');
  assert.match(result.detail, pattern);
}

function build(overrides: Partial<Record<string, Partial<WriterEntry>>> = {}, options?: WriterOptions): Uint8Array {
  return buildZip(evidence(overrides), options);
}

const FIRST = EVIDENCE_ALLOWLIST[0]!;

describe('zip-writer CRC-32', () => {
  test('matches node:zlib crc32 and the standard check value', () => {
    assert.equal(crc32(enc.encode('123456789')), 0xcbf43926);
    const sample = enc.encode('inclusiveci evidence');
    assert.equal(crc32(sample), zlibCrc32(sample) >>> 0);
  });
});

describe('parseEvidenceZip accepts legitimate archives', () => {
  test('deflate entries with plain local headers round-trip', () => {
    const entries = evidence();
    const result = parseEvidenceZip(buildZip(entries), LIMITS);
    assert.equal(result.ok, true, result.ok ? '' : result.detail);
    if (!result.ok) return;
    assert.deepEqual(result.entries.map(e => e.name), [...EVIDENCE_ALLOWLIST]);
    for (const e of entries) assert.deepEqual(result.byName.get(e.name), e.data);
  });

  test('stored entries round-trip', () => {
    const all = Object.fromEntries(EVIDENCE_ALLOWLIST.map(n => [n, { method: 0 }]));
    const result = parseEvidenceZip(build(all), LIMITS);
    assert.equal(result.ok, true, result.ok ? '' : result.detail);
  });

  test('upload-artifact v4 style: deflate, bit 3, zero local CRC/sizes, signed or unsigned descriptor', () => {
    for (const descriptorSignature of [true, false]) {
      const all = Object.fromEntries(EVIDENCE_ALLOWLIST.map(n => [n, { dataDescriptor: true, descriptorSignature }]));
      const entries = evidence(all);
      const result = parseEvidenceZip(buildZip(entries), LIMITS);
      assert.equal(result.ok, true, result.ok ? '' : result.detail);
      if (!result.ok) return;
      for (const e of entries) assert.deepEqual(result.byName.get(e.name), e.data);
    }
  });

  test('empty entries and entries exactly at the per-entry limit are accepted', () => {
    const limits = { ...LIMITS, maxEntryBytes: 4096 };
    const result = parseEvidenceZip(build({
      [FIRST]: { data: new Uint8Array(0) },
      'identity.json': { data: new Uint8Array(4096).fill(0x20) },
    }), limits);
    assert.equal(result.ok, true, result.ok ? '' : result.detail);
  });
});

describe('parseEvidenceZip rejects unsafe archives', () => {
  test('entry names outside the allowlist, duplicates, and missing entries', () => {
    rejects(buildZip([...evidence(), { name: 'extra.json', data: enc.encode('{}') }]), /entries; at most/);
    rejects(buildZip([...evidence().slice(1), { name: 'base/scan-result.json', data: enc.encode('{}') }]), /not allowlisted/);
    rejects(buildZip([...evidence().slice(0, 4), { name: FIRST, data: enc.encode('{}') }]), /duplicate entry/);
    rejects(build({}, { duplicateCentral: true }), /entries; at most/);
    rejects(buildZip(evidence().slice(0, 4)), /missing entry/);
  });

  test('traversal, absolute, backslash, NUL, and non-canonical names', () => {
    const cases: Array<[string, RegExp]> = [
      ['../identity.json', /parent-relative/],
      ['BASE/../identity.json', /parent-relative/],
      ['/identity.json', /absolute/],
      ['C:/identity.json', /drive-letter/],
      ['BASE\\scan-result.json', /backslash/],
      ['identity.json\u0000.txt', /NUL/],
      ['./identity.json', /non-canonical/],
      ['BASE//scan-result.json', /non-canonical/],
      ['BASE/', /directory entry/],
    ];
    for (const [name, pattern] of cases) {
      rejects(buildZip([...evidence().slice(0, 4), { name, data: enc.encode('{}') }]), pattern);
    }
  });

  test('names that are not valid UTF-8, or non-ASCII without the UTF-8 flag', () => {
    rejects(build({ 'identity.json': { nameBytes: Uint8Array.of(0x69, 0xff, 0x6a) } }), /not valid UTF-8/);
    const latin = buildZip([...evidence().slice(0, 4), { name: 'identit\u00e9.json', data: enc.encode('{}') }]);
    // Clear the UTF-8 flag in both headers by writing explicit flags.
    rejects(buildZip([...evidence().slice(0, 4), { name: 'identit\u00e9.json', data: enc.encode('{}'), local: { flags: 0 }, central: { flags: 0 } }]), /non-ASCII without the UTF-8 flag/);
    rejects(latin, /not allowlisted/);
  });

  test('directory and symlink entries by external attributes', () => {
    rejects(build({ 'identity.json': { externalAttrs: ((0o120777 << 16) >>> 0) } }), /symlink entry/);
    rejects(build({ 'identity.json': { externalAttrs: ((0o040755 << 16) >>> 0) } }), /directory entry \(Unix mode\)/);
    rejects(build({ 'identity.json': { externalAttrs: 0x10, versionMadeBy: 0x0014 } }), /MS-DOS attribute/);
    rejects(build({ 'identity.json': { externalAttrs: ((0o060644 << 16) >>> 0) } }), /non-regular file/);
  });

  test('encryption and unsupported flags', () => {
    rejects(build({ 'identity.json': { extraFlags: 0x0001 } }), /encrypted entry/);
    rejects(build({ 'identity.json': { extraFlags: 0x0040 } }), /unsupported general-purpose flags/);
    rejects(build({ 'identity.json': { extraFlags: 0x2000 } }), /unsupported general-purpose flags/);
  });

  test('compression methods other than stored and deflate', () => {
    for (const method of [1, 9, 12, 14, 93, 99]) {
      rejects(build({ 'identity.json': { method } }), /unsupported compression method/);
    }
  });

  test('declared sizes beyond the per-entry and total limits are rejected before inflating', () => {
    rejects(build({ 'identity.json': { data: new Uint8Array(2049) } }), /declares 2049 bytes/, { ...LIMITS, maxEntryBytes: 2048 });
    rejects(build(), /archive declares \d+ bytes; limit is 1000/, { ...LIMITS, maxTotalBytes: 1000 });
  });

  test('deflate bombs that under-declare their size are stopped by maxOutputLength', () => {
    const bomb = new Uint8Array(LIMITS.maxEntryBytes + 1);
    const payload = new Uint8Array(deflateRawSync(bomb));
    rejects(build({ 'identity.json': { data: bomb, payload, central: { uncompressedSize: 10 }, local: { uncompressedSize: 10 } } }), /inflates beyond the size limit/);
    // Each entry within the per-entry cap but the running total exceeds the total cap.
    const limits = { ...LIMITS, maxEntryBytes: 1000, maxTotalBytes: 2500 };
    const big = new Uint8Array(900);
    const lies = Object.fromEntries(EVIDENCE_ALLOWLIST.map(n => [n, { data: big, central: { uncompressedSize: 100 }, local: { uncompressedSize: 100 } }]));
    rejects(build(lies), /inflates beyond the size limit|size differs/, limits);
  });

  test('declared size or CRC that disagrees with the inflated bytes', () => {
    rejects(build({ 'identity.json': { central: { uncompressedSize: 5 }, local: { uncompressedSize: 5 } } }), /size differs from its declared size|inflates beyond/);
    rejects(build({ 'identity.json': { central: { crc: 1 }, local: { crc: 1 } } }), /CRC-32 mismatch/);
    rejects(build({ 'identity.json': { method: 0, central: { crc: 7 }, local: { crc: 7 } } }), /CRC-32 mismatch/);
  });

  test('corrupt or padded deflate streams', () => {
    const data = enc.encode('{"a":1}');
    const good = new Uint8Array(deflateRawSync(data));
    rejects(build({ 'identity.json': { data, payload: good.subarray(0, good.length - 1) } }), /not a valid deflate stream/);
    rejects(build({ 'identity.json': { data, payload: Uint8Array.from([...good, 0, 0, 0]) } }), /bytes after the end of its deflate stream/);
  });

  test('stored entry whose compressed and uncompressed sizes differ', () => {
    rejects(build({ 'identity.json': { method: 0, central: { compressedSize: 1 } } }), /stored entry with differing sizes/);
  });

  test('local header inconsistent with the central directory', () => {
    rejects(build({ 'identity.json': { local: { nameBytes: enc.encode('identity.jsoN') } } }), /name differs/);
    rejects(build({ 'identity.json': { local: { method: 0 } } }), /compression method differs/);
    rejects(build({ 'identity.json': { local: { flags: 0x0802 } } }), /flags differ/);
    rejects(build({ 'identity.json': { local: { versionNeeded: 10 } } }), /version needed differs/);
    rejects(build({ 'identity.json': { local: { crc: 123 } } }), /CRC or sizes differ/);
    rejects(build({ 'identity.json': { local: { uncompressedSize: 1 } } }), /CRC or sizes differ/);
    rejects(build({ 'identity.json': { dataDescriptor: true, local: { compressedSize: 3 } } }), /CRC or sizes differ/);
  });

  test('data descriptor inconsistent with the central directory', () => {
    rejects(build({ 'identity.json': { dataDescriptor: true, descriptor: { crc: 9 } } }), /data descriptor .* differs/);
    rejects(build({ 'identity.json': { dataDescriptor: true, descriptor: { uncompressedSize: 9 } } }), /data descriptor .* differs/);
  });

  test('ZIP64 markers in the EOCD, entries, or extra fields', () => {
    rejects(build({}, { eocd: { count: 0xffff, diskEntries: 0xffff } }), /ZIP64/);
    rejects(build({}, { eocd: { cdOffset: 0xffffffff } }), /ZIP64/);
    rejects(build({ 'identity.json': { central: { compressedSize: 0xffffffff } } }), /ZIP64 entry/);
    const zip64Extra = Uint8Array.of(0x01, 0x00, 0x00, 0x00);
    rejects(build({ 'identity.json': { central: { extra: zip64Extra } } }), /ZIP64 extra field/);
    rejects(build({ 'identity.json': { local: { extra: zip64Extra } } }), /ZIP64 extra field/);
    const locator = new Uint8Array(20);
    new DataView(locator.buffer).setUint32(0, 0x07064b50, true);
    rejects(build({}, { beforeEocd: locator }), /ZIP64 archives/);
    rejects(build({ 'identity.json': { central: { versionNeeded: 45 }, local: { versionNeeded: 45 } } }), /version needed 45/);
  });

  test('Unicode path extra field and malformed extra fields', () => {
    rejects(build({ 'identity.json': { central: { extra: Uint8Array.of(0x75, 0x70, 0x00, 0x00) } } }), /Unicode path/);
    rejects(build({ 'identity.json': { central: { extra: Uint8Array.of(0x55, 0x54, 0x09) } } }), /malformed extra field/);
    rejects(build({ 'identity.json': { local: { extra: Uint8Array.of(0x55, 0x54, 0x09, 0x00, 0x01) } } }), /malformed extra field/);
  });

  test('multi-disk archives', () => {
    rejects(build({}, { eocd: { disk: 1 } }), /multi-disk/);
    rejects(build({}, { eocd: { diskEntries: 4 } }), /multi-disk/);
  });

  test('archive comment, trailing garbage, prefix, gap, and overlapping entries', () => {
    rejects(build({}, { comment: enc.encode('hi') }), /not at the end of the input|comment/);
    rejects(build({}, { trailing: Uint8Array.of(0) }), /not at the end of the input/);
    rejects(build({}, { prefix: enc.encode('MZ stub') }), /bytes before entry/);
    rejects(build({}, { gap: Uint8Array.of(1, 2, 3) }), /between the last entry and the central directory/);
    rejects(build({ 'identity.json': { central: { localOffset: 0 } } }), /overlaps|name differs|flags differ|CRC or sizes/);
  });

  test('central directory size or offset that does not match the records', () => {
    const good = build();
    const view = new DataView(good.buffer, good.byteOffset, good.byteLength);
    const cdSize = view.getUint32(good.length - 22 + 12, true);
    const cdOffset = view.getUint32(good.length - 22 + 16, true);
    rejects(build({}, { eocd: { cdSize: cdSize - 1 } }), /central directory does not end at the EOCD/);
    rejects(build({}, { eocd: { cdSize: cdSize - 1, cdOffset: cdOffset + 1 } }), /central directory/);
  });

  test('truncated and non-ZIP inputs never throw', () => {
    const good = build();
    for (const bytes of [new Uint8Array(0), enc.encode('not a zip'), good.subarray(0, good.length - 1), good.subarray(10)]) {
      const result = parseEvidenceZip(bytes, LIMITS);
      assert.equal(result.ok, false);
      if (!result.ok) assert.equal(result.reason, 'ZIP_UNSAFE');
    }
  });

  test('invalid parser limits are rejected', () => {
    rejects(build(), /invalid parser limits/, { ...LIMITS, maxEntryBytes: 0 });
    rejects(build(), /invalid parser limits/, { ...LIMITS, allowlist: [] });
  });
});

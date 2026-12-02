// Property 8: ZIP safety rejection.            **Validates: Requirements 3.7, 3.9**
// Property 9: ZIP round-trip for allowlisted evidence.  **Validates: Requirements 3.7**
//
// Property 8: for any archive containing a disallowed or duplicate name, a directory or symlink entry,
// an absolute, parent-relative, backslash, or NUL path, an encrypted entry, an unsupported compression
// method, an entry or total over the size limit (declared or actual, including deflate bombs), a CRC
// mismatch, a local/central header mismatch, truncation or extra framing bytes, or a ZIP64 marker,
// parseEvidenceZip returns ZIP_UNSAFE and never throws. Every case starts from a randomly generated
// valid archive that is first confirmed to parse, so the mutation alone causes the rejection.
//
// Property 9: any mapping of the allowlisted names to bounded random contents, written stored or
// deflate, with or without data descriptors, in any order, parses back to exactly the same entry set
// with identical bytes.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { deflateRawSync } from 'node:zlib';
import { EVIDENCE_ALLOWLIST, parseEvidenceZip, type ZipLimits, type ZipResult } from '../src/zip/parse.ts';
import { MAX_LIMITS } from '../src/config.ts';
import { buildZip, crc32, type WriterEntry, type WriterOptions } from './support/zip-writer.ts';
import { caseLabel, createPrng, type Prng } from './support/prng.ts';

const enc = new TextEncoder();

/** Small limits so size-limit cases stay cheap; the round-trip uses the full per-entry range. */
const MAX_ENTRY = 4096;
const LIMITS: ZipLimits = { maxEntryBytes: MAX_ENTRY, maxTotalBytes: 4 * MAX_ENTRY, allowlist: EVIDENCE_ALLOWLIST };
const ROUND_TRIP_LIMITS: ZipLimits = { maxEntryBytes: MAX_ENTRY, maxTotalBytes: 5 * MAX_ENTRY, allowlist: EVIDENCE_ALLOWLIST };

/** Call the parser and fail the case (with its label) if it throws instead of returning a result. */
function parseNoThrow(bytes: Uint8Array, limits: ZipLimits, label: string): ZipResult {
  try {
    return parseEvidenceZip(bytes, limits);
  } catch (err) {
    return assert.fail(`${label}: parser threw ${String(err)}`);
  }
}

function shuffle<T>(rng: Prng, items: readonly T[]): T[] {
  const out = [...items];
  for (let i = out.length - 1; i > 0; i--) {
    const j = rng.int(0, i);
    [out[i], out[j]] = [out[j]!, out[i]!];
  }
  return out;
}

function randomBytes(rng: Prng, length: number): Uint8Array {
  const out = new Uint8Array(length);
  for (let i = 0; i < length; i++) out[i] = rng.nextUint32() & 0xff;
  return out;
}

// ---------------------------------------------------------------------------------------------
// Property 8
// ---------------------------------------------------------------------------------------------

const TEXT = 'abcdefghijklmnopqrstuvwxyz0123456789 {}":,';

/** A random valid archive: all allowlisted names in random order, random text, method, descriptor. */
function baseEntries(rng: Prng): WriterEntry[] {
  return shuffle(rng, EVIDENCE_ALLOWLIST).map(name => {
    const method = rng.pick([0, 8]);
    const dataDescriptor = rng.bool();
    return {
      name,
      data: enc.encode(rng.string(TEXT, rng.int(0, 512))),
      method,
      dataDescriptor,
      descriptorSignature: rng.bool(),
    };
  });
}

const ZIP64_EXTRA = (rng: Prng): Uint8Array => {
  const extra = new Uint8Array(20);
  const v = new DataView(extra.buffer);
  v.setUint16(0, 0x0001, true);
  v.setUint16(2, 16, true);
  extra.set(randomBytes(rng, 16), 4);
  return extra;
};

interface Mutation {
  variant: string;
  entries: WriterEntry[];
  options?: WriterOptions;
  /** Post-process the built bytes (truncation). */
  post?: (bytes: Uint8Array) => Uint8Array;
  /** Detail the rejection must mention, when the mutation targets one specific check. */
  expect?: RegExp;
}

type Mutator = (rng: Prng, entries: WriterEntry[]) => Mutation;

/** Index of a random entry, and a helper to patch it. */
function target(rng: Prng, entries: WriterEntry[]): { i: number; e: WriterEntry } {
  const i = rng.int(0, entries.length - 1);
  return { i, e: entries[i]! };
}

function withName(e: WriterEntry, name: string): void {
  e.nameBytes = enc.encode(name);
}

function randomSafeSegment(rng: Prng): string {
  return rng.string('abcdefghijklmnopqrstuvwxyz-_.0123456789', rng.int(1, 10)).replace(/^\.+$/, 'x');
}

const MUTATORS: Readonly<Record<string, Mutator>> = {
  traversal(rng, entries) {
    const { e } = target(rng, entries);
    const segments = e.name.split('/');
    const count = rng.int(1, 3);
    for (let k = 0; k < count; k++) segments.splice(rng.int(0, segments.length - 1), 0, '..');
    if (rng.bool(0.3)) segments.splice(rng.int(0, segments.length - 1), 0, rng.pick(['.', '']));
    const name = segments.join('/');
    withName(e, name);
    return { variant: `traversal ${JSON.stringify(name)}`, entries };
  },
  absolute(rng, entries) {
    const { e } = target(rng, entries);
    const drive = rng.string('ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz', 1);
    const name = rng.pick([`/${e.name}`, `//${e.name}`, `${drive}:/${e.name}`, `${drive}:${e.name}`, `${drive}:\\${e.name}`]);
    withName(e, name);
    return { variant: `absolute ${JSON.stringify(name)}`, entries };
  },
  backslash(rng, entries) {
    const { e } = target(rng, entries);
    let name: string;
    if (e.name.includes('/') && rng.bool()) {
      name = e.name.replace('/', '\\');
    } else {
      const at = rng.int(0, e.name.length);
      name = `${e.name.slice(0, at)}\\${e.name.slice(at)}`;
    }
    withName(e, name);
    return { variant: `backslash ${JSON.stringify(name)}`, entries };
  },
  nulOrControl(rng, entries) {
    const { e } = target(rng, entries);
    const at = rng.int(0, e.name.length);
    const ch = rng.bool(0.6) ? '\u0000' : String.fromCharCode(rng.pick([0x01, 0x09, 0x0a, 0x0d, 0x1f, 0x7f]));
    const name = `${e.name.slice(0, at)}${ch}${e.name.slice(at)}`;
    withName(e, name);
    return { variant: `control char ${JSON.stringify(name)}`, entries };
  },
  symlink(rng, entries) {
    const { e } = target(rng, entries);
    e.versionMadeBy = rng.pick([0x0314, 0x1314, 0x0014]);
    e.externalAttrs = ((0o120000 | rng.int(0, 0o7777)) << 16) >>> 0;
    return { variant: `symlink ${e.name} madeBy=0x${e.versionMadeBy.toString(16)}`, entries, expect: /symlink/ };
  },
  directory(rng, entries) {
    const { e } = target(rng, entries);
    const kind = rng.int(0, 2);
    if (kind === 0) {
      e.externalAttrs = ((0o040000 | rng.int(0, 0o7777)) << 16) >>> 0;
    } else if (kind === 1) {
      e.versionMadeBy = rng.pick([0x0014, 0x0314]);
      e.externalAttrs = (((e.versionMadeBy === 0x0314 ? 0o100644 : 0) << 16) | 0x10) >>> 0;
    } else {
      withName(e, `${e.name}/`);
    }
    return { variant: `directory kind=${kind} ${e.name}`, entries, expect: /directory/ };
  },
  encrypted(rng, entries) {
    const { e } = target(rng, entries);
    e.extraFlags = rng.pick([0x0001, 0x0040, 0x0041]) | (rng.bool() ? 0x0002 : 0);
    return { variant: `flags |= 0x${e.extraFlags.toString(16)} on ${e.name}`, entries };
  },
  unsupportedMethod(rng, entries) {
    const { e } = target(rng, entries);
    let method = rng.bool(0.7) ? rng.pick([1, 2, 3, 4, 5, 6, 7, 9, 10, 12, 14, 18, 19, 93, 95, 96, 97, 98, 99]) : rng.int(0, 0xffff);
    if (method === 0 || method === 8) method = 12;
    e.method = method;
    return { variant: `method=${method} on ${e.name}`, entries, expect: /compression method/ };
  },
  duplicate(rng, entries) {
    const i = rng.int(0, entries.length - 1);
    let j = rng.int(0, entries.length - 2);
    if (j >= i) j++;
    entries[j]!.name = entries[i]!.name;
    entries[j]!.nameBytes = undefined;
    return { variant: `entry ${j} renamed to ${entries[i]!.name}`, entries, expect: /duplicate/ };
  },
  notAllowlisted(rng, entries) {
    const allowed = new Set(EVIDENCE_ALLOWLIST);
    let name: string;
    do {
      name = rng.pick([
        () => `${rng.pick(['BASE', 'HEAD', 'base', 'head', 'BASE/HEAD', randomSafeSegment(rng)])}/${randomSafeSegment(rng)}`,
        () => rng.pick(EVIDENCE_ALLOWLIST).toUpperCase(),
        () => `${rng.pick(EVIDENCE_ALLOWLIST)}${rng.pick(['.bak', '~', ' ', '.json'])}`,
        () => randomSafeSegment(rng),
      ])();
    } while (allowed.has(name));
    if (rng.bool()) {
      // Replace one entry: the set has an unknown name (and is missing one).
      const { e } = target(rng, entries);
      e.name = name;
      e.nameBytes = undefined;
      return { variant: `replaced ${JSON.stringify(name)}`, entries };
    }
    // Add a sixth entry.
    entries.splice(rng.int(0, entries.length), 0, { name, data: enc.encode('{}'), method: rng.pick([0, 8]) });
    return { variant: `extra entry ${JSON.stringify(name)}`, entries };
  },
  declaredOverLimit(rng, entries) {
    const { e } = target(rng, entries);
    const size = MAX_ENTRY + rng.int(1, 1 << 20);
    e.central = { ...e.central, uncompressedSize: size, ...(e.method === 0 ? { compressedSize: size } : {}) };
    return { variant: `central uncompressedSize=${size} on ${e.name}`, entries };
  },
  actualOverLimit(rng, entries) {
    if (rng.bool()) {
      const { e } = target(rng, entries);
      e.data = enc.encode(rng.string(TEXT, MAX_ENTRY + rng.int(1, 2048)));
      return { variant: `honest ${e.data.length}-byte entry ${e.name}`, entries, expect: /limit/ };
    }
    // Every entry under the per-entry limit, but the total over it.
    const each = Math.ceil(LIMITS.maxTotalBytes / entries.length) + 1;
    for (const e of entries) e.data = enc.encode(rng.string(TEXT, rng.int(each, MAX_ENTRY)));
    return { variant: `total over limit (each >= ${each})`, entries, expect: /limit/ };
  },
  deflateBomb(rng, entries) {
    const { e } = target(rng, entries);
    const outSize = MAX_ENTRY + rng.int(1, 16 * MAX_ENTRY);
    // Headers describe the small honest data; the payload inflates far beyond the limit.
    e.method = 8;
    e.data = enc.encode(rng.string(TEXT, rng.int(0, 64)));
    e.payload = new Uint8Array(deflateRawSync(new Uint8Array(outSize).fill(rng.int(0, 255)), { level: 9 }));
    return { variant: `bomb ${e.payload.length}->${outSize} on ${e.name}`, entries, expect: /inflates beyond the size limit/ };
  },
  crcMismatch(rng, entries) {
    const { e } = target(rng, entries);
    const bad = (crc32(e.data) ^ (rng.nextUint32() | 1)) >>> 0;
    e.central = { ...e.central, crc: bad };
    if (e.dataDescriptor) e.descriptor = { ...e.descriptor, crc: bad };
    else e.local = { ...e.local, crc: bad };
    return { variant: `consistent wrong CRC 0x${bad.toString(16)} on ${e.name}`, entries, expect: /CRC-32 mismatch/ };
  },
  headerMismatch(rng, entries) {
    const { e } = target(rng, entries);
    const crc = crc32(e.data);
    const kinds = ['flags', 'method', 'version', 'name', 'crc', 'csize', 'usize', 'offset'];
    if (e.dataDescriptor) kinds.push('descriptor');
    const kind = rng.pick(kinds);
    const flags = 0x0800 | (e.dataDescriptor ? 0x0008 : 0);
    switch (kind) {
      case 'flags': e.local = { flags: flags ^ rng.pick([0x0002, 0x0004, 0x0008, 0x0800]) }; break;
      case 'method': e.local = { method: e.method === 0 ? 8 : 0 }; break;
      case 'version': e.local = { versionNeeded: rng.pick([10, 14, 45, 63]) }; break;
      case 'name': {
        const other = EVIDENCE_ALLOWLIST.find(n => n !== e.name && n.length === e.name.length);
        const bytes = enc.encode(other ?? e.name);
        if (other === undefined) bytes[rng.int(0, bytes.length - 1)] ^= 0x20;
        e.local = { nameBytes: bytes };
        break;
      }
      case 'crc': e.local = { crc: (crc ^ (rng.nextUint32() | 1)) >>> 0 }; break;
      case 'csize': e.local = { compressedSize: rng.int(1, 0x7fffffff) }; break;
      case 'usize': e.local = { uncompressedSize: e.data.length + rng.int(1, 1000) }; break;
      case 'offset': e.central = { localOffset: rng.int(1, 0x7fffffff) }; break;
      case 'descriptor':
        e.descriptor = rng.pick([
          { crc: (crc ^ (rng.nextUint32() | 1)) >>> 0 },
          { compressedSize: rng.int(0, 0x7fffffff) + 0x10000 },
          { uncompressedSize: e.data.length + rng.int(1, 1000) },
        ]);
        break;
    }
    return { variant: `${kind} differs on ${e.name}`, entries };
  },
  framing(rng, entries) {
    const n = rng.int(1, 64);
    const kind = rng.pick(['truncate', 'trailing', 'prefix', 'gap', 'comment']);
    switch (kind) {
      case 'truncate': {
        return { variant: 'truncate', entries, post: b => b.subarray(0, rng.int(0, b.length - 1)) };
      }
      case 'trailing': return { variant: `${n} trailing bytes`, entries, options: { trailing: randomBytes(rng, n) } };
      case 'prefix': return { variant: `${n} prefix bytes`, entries, options: { prefix: randomBytes(rng, n) } };
      case 'gap': return { variant: `${n} gap bytes`, entries, options: { gap: randomBytes(rng, n) } };
      default: return { variant: `${n}-byte comment`, entries, options: { comment: randomBytes(rng, n) } };
    }
  },
  zip64(rng, entries) {
    const { e } = target(rng, entries);
    const kind = rng.pick(['csize', 'usize', 'offset', 'centralExtra', 'localExtra', 'locator', 'count', 'cdOffset']);
    switch (kind) {
      case 'csize': e.central = { compressedSize: 0xffffffff }; break;
      case 'usize': e.central = { uncompressedSize: 0xffffffff }; break;
      case 'offset': e.central = { localOffset: 0xffffffff }; break;
      case 'centralExtra': e.central = { extra: ZIP64_EXTRA(rng) }; break;
      case 'localExtra': e.local = { extra: ZIP64_EXTRA(rng) }; break;
      case 'locator': {
        const locator = new Uint8Array(20);
        const v = new DataView(locator.buffer);
        v.setUint32(0, 0x07064b50, true);
        v.setUint32(16, 1, true);
        return { variant: 'zip64 locator', entries, options: { beforeEocd: locator }, expect: /ZIP64/ };
      }
      case 'count': return { variant: 'eocd count 0xffff', entries, options: { eocd: { count: 0xffff, diskEntries: 0xffff } }, expect: /ZIP64/ };
      default: return { variant: 'eocd cdOffset 0xffffffff', entries, options: { eocd: { cdOffset: 0xffffffff } }, expect: /ZIP64/ };
    }
    return { variant: `zip64 ${kind} on ${e.name}`, entries, expect: /ZIP64/ };
  },
};

const KINDS = Object.keys(MUTATORS);

describe('Property 8: ZIP safety rejection', () => {
  const SEED = 0x2192_0308;
  const ROUNDS = 25;

  test(`every unsafe mutation yields ZIP_UNSAFE without throwing (${KINDS.length} kinds x ${ROUNDS})`, () => {
    const rng = createPrng(SEED);
    const iterations = KINDS.length * ROUNDS;
    for (let i = 0; i < iterations; i++) {
      const kind = KINDS[i % KINDS.length]!;
      const entries = baseEntries(rng);
      const baseLabel = caseLabel(SEED, i, { kind, stage: 'unmutated base' });
      const base = parseNoThrow(buildZip(entries), LIMITS, baseLabel);
      assert.equal(base.ok, true, `${baseLabel}: ${base.ok ? '' : base.detail}`);

      const m = MUTATORS[kind]!(rng, entries);
      let bytes = buildZip(m.entries, m.options);
      if (m.post) bytes = m.post(bytes);
      const label = caseLabel(SEED, i, { kind, variant: m.variant, bytes: bytes.length });
      const result = parseNoThrow(bytes, LIMITS, label);
      assert.equal(result.ok, false, `${label}: unsafe archive was accepted`);
      if (result.ok) continue;
      assert.equal(result.reason, 'ZIP_UNSAFE', label);
      assert.equal(typeof result.detail, 'string', label);
      assert.ok(result.detail.length > 0, label);
      if (m.expect) assert.match(result.detail, m.expect, label);
    }
  });

  test('random byte corruption of a valid archive never throws and never yields different bytes', () => {
    const seed = 0x2192_0309;
    const rng = createPrng(seed);
    for (let i = 0; i < 300; i++) {
      const entries = baseEntries(rng);
      const bytes = buildZip(entries);
      const flips = rng.int(1, 4);
      for (let k = 0; k < flips; k++) bytes[rng.int(0, bytes.length - 1)] ^= rng.int(1, 255);
      const label = caseLabel(seed, i, { flips, bytes: bytes.length });
      const result = parseNoThrow(bytes, LIMITS, label);
      if (!result.ok) {
        assert.equal(result.reason, 'ZIP_UNSAFE', label);
        continue;
      }
      // A flip that lands somewhere the parser does not interpret (e.g. timestamps) may still parse;
      // then every entry must still be exactly the original bytes (CRC-32 guards the payload).
      for (const e of entries) assert.deepEqual(result.byName.get(e.name), e.data, label);
    }
  });
});

describe('decompression bomb', () => {
  test('a ~32 KiB deflate payload that inflates to 32 MiB is stopped at maxOutputLength', () => {
    const limits: ZipLimits = { maxEntryBytes: MAX_LIMITS.maxEntryBytes, maxTotalBytes: MAX_LIMITS.maxTotalBytes, allowlist: EVIDENCE_ALLOWLIST };
    const outSize = 32 * 1024 * 1024;
    const payload = new Uint8Array(deflateRawSync(new Uint8Array(outSize), { level: 9 }));
    assert.ok(payload.length < 64 * 1024, `bomb payload is ${payload.length} bytes`);
    assert.ok(outSize / payload.length > 500, 'compression ratio is large');
    const entries: WriterEntry[] = EVIDENCE_ALLOWLIST.map(name => ({ name, data: enc.encode('{"ok":true}') }));
    // Declared sizes and CRC are those of the small honest data, so only inflation can catch it.
    entries[2] = { ...entries[2]!, payload, dataDescriptor: true };
    const bytes = buildZip(entries);
    const before = process.memoryUsage().arrayBuffers;
    const result = parseEvidenceZip(bytes, limits);
    const grown = process.memoryUsage().arrayBuffers - before;
    assert.equal(result.ok, false);
    if (result.ok) return;
    assert.equal(result.reason, 'ZIP_UNSAFE');
    assert.match(result.detail, /inflates beyond the size limit/);
    assert.ok(grown < outSize / 2, `parser retained ${grown} bytes of array buffers`);
  });

  test('the same bomb with honest declared sizes is rejected before inflating', () => {
    const outSize = 32 * 1024 * 1024;
    const data = new Uint8Array(outSize);
    const entries: WriterEntry[] = EVIDENCE_ALLOWLIST.map(name => ({ name, data: enc.encode('{}') }));
    entries[0] = { name: EVIDENCE_ALLOWLIST[0]!, data };
    const result = parseEvidenceZip(buildZip(entries), { ...LIMITS, maxEntryBytes: MAX_LIMITS.maxEntryBytes, maxTotalBytes: MAX_LIMITS.maxTotalBytes });
    assert.equal(result.ok, false);
    if (!result.ok) assert.match(result.detail, /declares 33554432 bytes; limit is 1048576/);
  });
});

// ---------------------------------------------------------------------------------------------
// Property 9
// ---------------------------------------------------------------------------------------------

function randomContent(rng: Prng): { shape: string; data: Uint8Array } {
  const length = rng.bool(0.1) ? MAX_ENTRY : rng.int(0, 2048);
  const shape = rng.pick(['bytes', 'text', 'run', 'empty']);
  switch (shape) {
    case 'bytes': return { shape, data: randomBytes(rng, length) };
    case 'text': return { shape, data: enc.encode(rng.string(TEXT, length)) };
    case 'run': return { shape, data: new Uint8Array(length).fill(rng.int(0, 255)) };
    default: return { shape, data: new Uint8Array(0) };
  }
}

describe('Property 9: ZIP round-trip for allowlisted evidence', () => {
  const SEED = 0x2192_0309 ^ 0x5a5a;
  const ITERATIONS = 200;

  test(`allowlisted entries parse back to identical bytes (${ITERATIONS} cases)`, () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const described: unknown[] = [];
      const entries: WriterEntry[] = shuffle(rng, EVIDENCE_ALLOWLIST).map(name => {
        const { shape, data } = randomContent(rng);
        const method = rng.pick([0, 8]);
        const dataDescriptor = rng.bool();
        const descriptorSignature = rng.bool();
        const entry: WriterEntry = { name, data, method, dataDescriptor, descriptorSignature };
        let level: number | undefined;
        if (method === 8) {
          level = rng.int(0, 9);
          entry.payload = new Uint8Array(deflateRawSync(data, { level }));
          if (rng.bool(0.3)) entry.extraFlags = rng.pick([0x0002, 0x0004, 0x0006]);
        }
        described.push({ name, shape, size: data.length, method, level, dataDescriptor, descriptorSignature });
        return entry;
      });
      const label = caseLabel(SEED, i, described);
      const result = parseNoThrow(buildZip(entries), ROUND_TRIP_LIMITS, label);
      assert.equal(result.ok, true, `${label}: ${result.ok ? '' : result.detail}`);
      if (!result.ok) continue;
      assert.deepEqual(result.entries.map(e => e.name), entries.map(e => e.name), label);
      assert.equal(result.byName.size, EVIDENCE_ALLOWLIST.length, label);
      for (const e of entries) {
        const got = result.byName.get(e.name);
        assert.ok(got instanceof Uint8Array, label);
        assert.deepEqual(got, e.data, `${label}: bytes differ for ${e.name}`);
      }
    }
  });
});

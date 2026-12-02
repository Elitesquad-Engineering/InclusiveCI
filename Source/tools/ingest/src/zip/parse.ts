// Strict in-memory ZIP parser for the inclusiveci-evidence artifact (Requirements 3.7, 3.9).
//
// The parser trusts nothing in the archive. It reads the End of Central Directory record, walks the
// central directory, and rejects anything outside a narrow profile before inflating a single byte:
//   - single-disk, non-ZIP64 archive with no archive comment; EOCD must be the last 22 bytes;
//   - exactly the allowlisted entry names, each once (no extra, missing, or duplicate entries);
//   - no directory or symlink entries (Unix mode in external attributes, MS-DOS directory bit);
//   - no absolute, drive-letter, `.`/`..`, empty-segment, backslash, NUL, or control-character names;
//   - general-purpose flags limited to deflate options, data descriptor (bit 3), and UTF-8 (bit 11),
//     so encrypted (bit 0), strong-encrypted (bit 6), patched (bit 5), and masked (bit 13) entries fail;
//   - compression method stored (0) or deflate (8) only;
//   - declared sizes within the per-entry and total limits;
//   - local header consistent with the central directory (version needed, flags, method, name, and
//     CRC/sizes, or zeros when bit 3 defers them to the data descriptor, which must then match);
//   - local records laid out contiguously from offset 0 up to the central directory, so there are no
//     prefixes, gaps, overlapping entries, or trailing bytes.
// Deflate data is inflated with zlib.inflateRawSync bounded by maxOutputLength (per entry and running
// total), must consume exactly the declared compressed bytes, and must match the declared size and
// CRC32. Nothing is ever written to disk. The function never throws for malformed input.
//
// GitHub upload-artifact v4 archives (zip-stream/archiver) use deflate, set bit 3 with zero CRC/sizes
// in the local header, write a signed data descriptor, set the UTF-8 flag, and record Unix regular-file
// modes. All of those are accepted.
import { crc32, inflateRawSync } from 'node:zlib';

export interface ZipEntry {
  name: string;
  data: Uint8Array;
}

export type ZipResult =
  | { ok: true; entries: ZipEntry[]; byName: ReadonlyMap<string, Uint8Array> }
  | { ok: false; reason: 'ZIP_UNSAFE'; detail: string };

export interface ZipLimits {
  maxEntryBytes: number;
  maxTotalBytes: number;
  allowlist: readonly string[];
}

/** The exact entry set of the inclusiveci-evidence artifact. */
export const EVIDENCE_ALLOWLIST: readonly string[] = Object.freeze([
  'BASE/scan-result.json',
  'BASE/provenance.json',
  'HEAD/scan-result.json',
  'HEAD/provenance.json',
  'identity.json',
]);

const SIG_LOCAL = 0x04034b50;
const SIG_CENTRAL = 0x02014b50;
const SIG_EOCD = 0x06054b50;
const SIG_ZIP64_LOCATOR = 0x07064b50;
const SIG_DESCRIPTOR = 0x08074b50;

const EOCD_SIZE = 22;
const CENTRAL_SIZE = 46;
const LOCAL_SIZE = 30;

/** Bits 1-2 (deflate options), 3 (data descriptor), 11 (UTF-8 names). Everything else is rejected. */
const ALLOWED_FLAGS = 0x0002 | 0x0004 | 0x0008 | 0x0800;
const FLAG_ENCRYPTED = 0x0001;
const FLAG_DESCRIPTOR = 0x0008;
const FLAG_UTF8 = 0x0800;

const METHOD_STORED = 0;
const METHOD_DEFLATE = 8;
/** Stored, deflate, and data descriptors all need at most version 2.0. */
const MAX_VERSION_NEEDED = 20;

const S_IFMT = 0o170000;
const S_IFREG = 0o100000;
const S_IFDIR = 0o040000;
const S_IFLNK = 0o120000;
const DOS_DIRECTORY = 0x10;

/** Extra-field ids that would change how sizes or names are interpreted. */
const EXTRA_ZIP64 = 0x0001;
const EXTRA_UNICODE_PATH = 0x7075;

class ZipRejection extends Error {}

function reject(detail: string): never {
  throw new ZipRejection(detail);
}

interface CentralRecord {
  name: string;
  nameBytes: Uint8Array;
  versionNeeded: number;
  flags: number;
  method: number;
  crc: number;
  compressedSize: number;
  uncompressedSize: number;
  localOffset: number;
}

interface Located {
  record: CentralRecord;
  dataStart: number;
  end: number;
}

const utf8 = new TextDecoder('utf-8', { fatal: true });

function show(name: string): string {
  return JSON.stringify(name.length > 80 ? `${name.slice(0, 80)}...` : name);
}

function isSafeLimit(v: unknown): v is number {
  return typeof v === 'number' && Number.isSafeInteger(v) && v > 0;
}

function bytesEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

function checkExtraField(view: DataView, start: number, length: number, where: string): void {
  let p = start;
  const end = start + length;
  while (p < end) {
    if (end - p < 4) reject(`${where}: malformed extra field`);
    const id = view.getUint16(p, true);
    const size = view.getUint16(p + 2, true);
    if (p + 4 + size > end) reject(`${where}: malformed extra field`);
    if (id === EXTRA_ZIP64) reject(`${where}: ZIP64 extra field is not supported`);
    if (id === EXTRA_UNICODE_PATH) reject(`${where}: Unicode path extra field is not allowed`);
    p += 4 + size;
  }
}

function decodeName(nameBytes: Uint8Array, flags: number): string {
  if ((flags & FLAG_UTF8) === 0) {
    // Without bit 11 names are CP437; only the ASCII subset decodes the same way everywhere.
    for (const b of nameBytes) if (b > 0x7f) reject('entry name is non-ASCII without the UTF-8 flag');
  }
  try {
    return utf8.decode(nameBytes);
  } catch {
    return reject('entry name is not valid UTF-8');
  }
}

function checkPath(name: string): void {
  if (name.length === 0) reject('empty entry name');
  for (let i = 0; i < name.length; i++) {
    const c = name.charCodeAt(i);
    if (c === 0) reject('entry name contains NUL');
    if (c < 0x20 || c === 0x7f) reject(`entry name contains a control character: ${show(name)}`);
  }
  if (name.includes('\\')) reject(`entry name contains a backslash: ${show(name)}`);
  if (name.startsWith('/')) reject(`absolute entry name: ${show(name)}`);
  if (/^[A-Za-z]:/.test(name)) reject(`drive-letter entry name: ${show(name)}`);
  if (name.endsWith('/')) reject(`directory entry: ${show(name)}`);
  for (const segment of name.split('/')) {
    if (segment === '..') reject(`parent-relative entry name: ${show(name)}`);
    if (segment === '.' || segment === '') reject(`non-canonical entry name: ${show(name)}`);
  }
}

function checkAttributes(versionMadeBy: number, externalAttrs: number, name: string): void {
  if ((externalAttrs & DOS_DIRECTORY) !== 0) reject(`directory entry (MS-DOS attribute): ${show(name)}`);
  const host = versionMadeBy >>> 8;
  const mode = externalAttrs >>> 16;
  const type = mode & S_IFMT;
  // Unix hosts (3) and macOS (19) carry st_mode in the high 16 bits. Other hosts normally leave them 0,
  // but any nonzero file type is checked regardless of host.
  if (type === S_IFLNK) reject(`symlink entry: ${show(name)}`);
  if (type === S_IFDIR) reject(`directory entry (Unix mode): ${show(name)}`);
  if (type !== 0 && type !== S_IFREG) reject(`non-regular file entry: ${show(name)}`);
  if ((host === 3 || host === 19) && mode !== 0 && type === 0) {
    reject(`Unix entry without a file type: ${show(name)}`);
  }
}

function readEocd(view: DataView, length: number, maxEntries: number): { count: number; cdSize: number; cdOffset: number; eocdOffset: number } {
  if (length < EOCD_SIZE) reject('input is too short to be a ZIP archive');
  const eocdOffset = length - EOCD_SIZE;
  // Archive comments are not allowed, so the EOCD record must be exactly the last 22 bytes. This also
  // removes any ambiguity from searching backwards for a signature inside a comment.
  if (view.getUint32(eocdOffset, true) !== SIG_EOCD) {
    reject('end of central directory record is not at the end of the input (comment or trailing bytes)');
  }
  const disk = view.getUint16(eocdOffset + 4, true);
  const cdDisk = view.getUint16(eocdOffset + 6, true);
  const diskEntries = view.getUint16(eocdOffset + 8, true);
  const count = view.getUint16(eocdOffset + 10, true);
  const cdSize = view.getUint32(eocdOffset + 12, true);
  const cdOffset = view.getUint32(eocdOffset + 16, true);
  const commentLength = view.getUint16(eocdOffset + 20, true);
  if (commentLength !== 0) reject('archive comments are not allowed');
  if (eocdOffset >= 20 && view.getUint32(eocdOffset - 20, true) === SIG_ZIP64_LOCATOR) {
    reject('ZIP64 archives are not supported');
  }
  if (count === 0xffff || diskEntries === 0xffff || cdSize === 0xffffffff || cdOffset === 0xffffffff
    || disk === 0xffff || cdDisk === 0xffff) {
    reject('ZIP64 archives are not supported');
  }
  if (disk !== 0 || cdDisk !== 0 || diskEntries !== count) reject('multi-disk archives are not supported');
  if (count > maxEntries) reject(`archive has ${count} entries; at most ${maxEntries} are allowed`);
  if (cdOffset + cdSize !== eocdOffset) reject('central directory does not end at the EOCD record');
  return { count, cdSize, cdOffset, eocdOffset };
}

function readCentralDirectory(bytes: Uint8Array, view: DataView, cdOffset: number, cdSize: number, count: number): CentralRecord[] {
  const records: CentralRecord[] = [];
  const cdEnd = cdOffset + cdSize;
  let p = cdOffset;
  for (let i = 0; i < count; i++) {
    if (p + CENTRAL_SIZE > cdEnd) reject('central directory is truncated');
    if (view.getUint32(p, true) !== SIG_CENTRAL) reject('bad central directory header signature');
    const versionMadeBy = view.getUint16(p + 4, true);
    const versionNeeded = view.getUint16(p + 6, true);
    const flags = view.getUint16(p + 8, true);
    const method = view.getUint16(p + 10, true);
    const crc = view.getUint32(p + 16, true);
    const compressedSize = view.getUint32(p + 20, true);
    const uncompressedSize = view.getUint32(p + 24, true);
    const nameLength = view.getUint16(p + 28, true);
    const extraLength = view.getUint16(p + 30, true);
    const commentLength = view.getUint16(p + 32, true);
    const diskStart = view.getUint16(p + 34, true);
    const externalAttrs = view.getUint32(p + 38, true);
    const localOffset = view.getUint32(p + 42, true);
    const recordEnd = p + CENTRAL_SIZE + nameLength + extraLength + commentLength;
    if (recordEnd > cdEnd) reject('central directory record exceeds the central directory');

    const nameBytes = bytes.subarray(p + CENTRAL_SIZE, p + CENTRAL_SIZE + nameLength);
    const name = decodeName(nameBytes, flags);
    checkPath(name);
    if ((flags & FLAG_ENCRYPTED) !== 0) reject(`encrypted entry: ${show(name)}`);
    if ((flags & ~ALLOWED_FLAGS) !== 0) reject(`unsupported general-purpose flags 0x${flags.toString(16)}: ${show(name)}`);
    if (method !== METHOD_STORED && method !== METHOD_DEFLATE) reject(`unsupported compression method ${method}: ${show(name)}`);
    if (versionNeeded > MAX_VERSION_NEEDED) reject(`unsupported version needed ${versionNeeded}: ${show(name)}`);
    if (compressedSize === 0xffffffff || uncompressedSize === 0xffffffff || localOffset === 0xffffffff || diskStart === 0xffff) {
      reject(`ZIP64 entry: ${show(name)}`);
    }
    if (diskStart !== 0) reject(`multi-disk entry: ${show(name)}`);
    checkAttributes(versionMadeBy, externalAttrs, name);
    checkExtraField(view, p + CENTRAL_SIZE + nameLength, extraLength, `central header of ${show(name)}`);
    if (method === METHOD_STORED && compressedSize !== uncompressedSize) {
      reject(`stored entry with differing sizes: ${show(name)}`);
    }
    records.push({ name, nameBytes, versionNeeded, flags, method, crc, compressedSize, uncompressedSize, localOffset });
    p = recordEnd;
  }
  if (p !== cdEnd) reject('central directory size does not match its records');
  return records;
}

function checkNames(records: CentralRecord[], allowlist: readonly string[]): void {
  const allowed = new Set(allowlist);
  const seen = new Set<string>();
  for (const r of records) {
    if (!allowed.has(r.name)) reject(`entry name is not allowlisted: ${show(r.name)}`);
    if (seen.has(r.name)) reject(`duplicate entry: ${show(r.name)}`);
    seen.add(r.name);
  }
  for (const name of allowed) if (!seen.has(name)) reject(`missing entry: ${show(name)}`);
}

function checkDeclaredSizes(records: CentralRecord[], limits: ZipLimits): void {
  let total = 0;
  for (const r of records) {
    if (r.uncompressedSize > limits.maxEntryBytes) {
      reject(`entry ${show(r.name)} declares ${r.uncompressedSize} bytes; limit is ${limits.maxEntryBytes}`);
    }
    total += r.uncompressedSize;
  }
  if (total > limits.maxTotalBytes) reject(`archive declares ${total} bytes; limit is ${limits.maxTotalBytes}`);
}

function locate(bytes: Uint8Array, view: DataView, r: CentralRecord, cdOffset: number): Located {
  const p = r.localOffset;
  const where = `local header of ${show(r.name)}`;
  if (p + LOCAL_SIZE > cdOffset) reject(`${where} is outside the entry area`);
  if (view.getUint32(p, true) !== SIG_LOCAL) reject(`${where}: bad signature`);
  const versionNeeded = view.getUint16(p + 4, true);
  const flags = view.getUint16(p + 6, true);
  const method = view.getUint16(p + 8, true);
  const crc = view.getUint32(p + 14, true);
  const compressedSize = view.getUint32(p + 18, true);
  const uncompressedSize = view.getUint32(p + 22, true);
  const nameLength = view.getUint16(p + 26, true);
  const extraLength = view.getUint16(p + 28, true);
  if (versionNeeded !== r.versionNeeded) reject(`${where}: version needed differs from the central directory`);
  if (flags !== r.flags) reject(`${where}: flags differ from the central directory`);
  if (method !== r.method) reject(`${where}: compression method differs from the central directory`);
  const nameStart = p + LOCAL_SIZE;
  const dataStart = nameStart + nameLength + extraLength;
  if (dataStart > cdOffset) reject(`${where} is truncated`);
  if (!bytesEqual(bytes.subarray(nameStart, nameStart + nameLength), r.nameBytes)) {
    reject(`${where}: name differs from the central directory`);
  }
  checkExtraField(view, nameStart + nameLength, extraLength, where);

  const deferred = (r.flags & FLAG_DESCRIPTOR) !== 0;
  if (deferred) {
    // Writers either leave these zero (zip-stream) or repeat the real values; nothing else is accepted.
    if ((crc !== 0 && crc !== r.crc) || (compressedSize !== 0 && compressedSize !== r.compressedSize)
      || (uncompressedSize !== 0 && uncompressedSize !== r.uncompressedSize)) {
      reject(`${where}: CRC or sizes differ from the central directory`);
    }
  } else if (crc !== r.crc || compressedSize !== r.compressedSize || uncompressedSize !== r.uncompressedSize) {
    reject(`${where}: CRC or sizes differ from the central directory`);
  }

  const dataEnd = dataStart + r.compressedSize;
  if (dataEnd > cdOffset) reject(`entry data of ${show(r.name)} overruns the central directory`);
  let end = dataEnd;
  if (deferred) {
    // Data descriptor: optional signature, then CRC-32, compressed size, uncompressed size (32-bit).
    let q = dataEnd;
    if (q + 4 <= cdOffset && view.getUint32(q, true) === SIG_DESCRIPTOR) q += 4;
    if (q + 12 > cdOffset) reject(`data descriptor of ${show(r.name)} is truncated`);
    if (view.getUint32(q, true) !== r.crc || view.getUint32(q + 4, true) !== r.compressedSize
      || view.getUint32(q + 8, true) !== r.uncompressedSize) {
      reject(`data descriptor of ${show(r.name)} differs from the central directory`);
    }
    end = q + 12;
  }
  return { record: r, dataStart, end };
}

function checkLayout(located: Located[], cdOffset: number): void {
  const sorted = [...located].sort((a, b) => a.record.localOffset - b.record.localOffset);
  let expected = 0;
  for (const l of sorted) {
    if (l.record.localOffset < expected) reject(`entry ${show(l.record.name)} overlaps another entry`);
    if (l.record.localOffset > expected) reject(`unexpected bytes before entry ${show(l.record.name)}`);
    expected = l.end;
  }
  if (expected !== cdOffset) reject('unexpected bytes between the last entry and the central directory');
}

function extract(bytes: Uint8Array, l: Located, remainingTotal: number, limits: ZipLimits): Uint8Array {
  const r = l.record;
  const compressed = bytes.subarray(l.dataStart, l.dataStart + r.compressedSize);
  let data: Uint8Array;
  if (r.method === METHOD_STORED) {
    data = Uint8Array.from(compressed);
  } else {
    const cap = Math.max(1, Math.min(limits.maxEntryBytes, remainingTotal));
    let result: { buffer: Buffer; engine: { bytesWritten: number } };
    try {
      result = inflateRawSync(compressed, { maxOutputLength: cap, info: true }) as unknown as typeof result;
    } catch (err) {
      const code = (err as { code?: unknown }).code;
      if (code === 'ERR_BUFFER_TOO_LARGE') reject(`entry ${show(r.name)} inflates beyond the size limit`);
      return reject(`entry ${show(r.name)} is not a valid deflate stream`);
    }
    if (result.engine.bytesWritten !== compressed.length) {
      reject(`entry ${show(r.name)} has bytes after the end of its deflate stream`);
    }
    data = new Uint8Array(result.buffer.buffer, result.buffer.byteOffset, result.buffer.byteLength);
  }
  if (data.length !== r.uncompressedSize) reject(`entry ${show(r.name)} size differs from its declared size`);
  if (data.length > limits.maxEntryBytes || data.length > remainingTotal) {
    reject(`entry ${show(r.name)} exceeds the size limit`);
  }
  if ((crc32(data) >>> 0) !== r.crc) reject(`CRC-32 mismatch for entry ${show(r.name)}`);
  return data;
}

/**
 * Parse the evidence artifact ZIP strictly and entirely in memory.
 * Returns every allowlisted entry (central-directory order) or ZIP_UNSAFE with a log-safe detail.
 */
export function parseEvidenceZip(bytes: Uint8Array, limits: ZipLimits): ZipResult {
  try {
    if (!(bytes instanceof Uint8Array)) reject('input is not a byte array');
    if (!isSafeLimit(limits?.maxEntryBytes) || !isSafeLimit(limits?.maxTotalBytes)
      || !Array.isArray(limits.allowlist) || limits.allowlist.length === 0) {
      reject('invalid parser limits');
    }
    for (const name of limits.allowlist) checkPath(name);
    if (new Set(limits.allowlist).size !== limits.allowlist.length) reject('allowlist contains duplicates');

    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const { count, cdSize, cdOffset } = readEocd(view, bytes.length, limits.allowlist.length);
    const records = readCentralDirectory(bytes, view, cdOffset, cdSize, count);
    checkNames(records, limits.allowlist);
    checkDeclaredSizes(records, limits);
    const located = records.map(r => locate(bytes, view, r, cdOffset));
    checkLayout(located, cdOffset);

    const entries: ZipEntry[] = [];
    const byName = new Map<string, Uint8Array>();
    let remaining = limits.maxTotalBytes;
    for (const l of located) {
      const data = extract(bytes, l, remaining, limits);
      remaining -= data.length;
      entries.push({ name: l.record.name, data });
      byName.set(l.record.name, data);
    }
    return { ok: true, entries, byName };
  } catch (err) {
    if (err instanceof ZipRejection) return { ok: false, reason: 'ZIP_UNSAFE', detail: err.message };
    return { ok: false, reason: 'ZIP_UNSAFE', detail: 'malformed ZIP structure' };
  }
}

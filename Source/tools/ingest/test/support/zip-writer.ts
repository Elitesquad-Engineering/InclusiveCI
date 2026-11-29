// Hand-written ZIP writer for tests. It produces well-formed archives by default and exposes
// per-entry and per-archive overrides so tests can build each defect the parser must reject.
// CRC-32 is implemented here independently of node:zlib so the parser's check is cross-validated.
import { deflateRawSync } from 'node:zlib';

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

export function crc32(data: Uint8Array): number {
  let c = 0xffffffff;
  for (const b of data) c = CRC_TABLE[(c ^ b) & 0xff]! ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

export interface WriterEntry {
  name: string;
  data: Uint8Array;
  /** 0 = stored, 8 = deflate (default). Any other value is written as-is with the raw data. */
  method?: number;
  /** Write zero CRC/sizes in the local header and a trailing data descriptor (sets flag bit 3). */
  dataDescriptor?: boolean;
  /** Include the optional 0x08074b50 descriptor signature (default true). */
  descriptorSignature?: boolean;
  /** Extra flag bits ORed into both headers (UTF-8 bit 11 is always set). */
  extraFlags?: number;
  versionMadeBy?: number;
  /** Defaults to a Unix regular file, mode 0644. */
  externalAttrs?: number;
  /** Raw name bytes override (both headers). */
  nameBytes?: Uint8Array;
  /** Overrides applied only to the central directory record. */
  central?: Partial<{ crc: number; compressedSize: number; uncompressedSize: number; localOffset: number; flags: number; method: number; versionNeeded: number; extra: Uint8Array }>;
  /** Overrides applied only to the local header. */
  local?: Partial<{ crc: number; compressedSize: number; uncompressedSize: number; flags: number; method: number; versionNeeded: number; nameBytes: Uint8Array; extra: Uint8Array }>;
  /** Overrides applied to the data descriptor. */
  descriptor?: Partial<{ crc: number; compressedSize: number; uncompressedSize: number }>;
  /** Replace the compressed payload bytes written to the archive. */
  payload?: Uint8Array;
}

export interface WriterOptions {
  prefix?: Uint8Array;
  /** Bytes inserted between the last entry and the central directory. */
  gap?: Uint8Array;
  /** Bytes inserted between the central directory and the EOCD record (e.g. a ZIP64 locator). */
  beforeEocd?: Uint8Array;
  comment?: Uint8Array;
  trailing?: Uint8Array;
  eocd?: Partial<{ disk: number; cdDisk: number; diskEntries: number; count: number; cdSize: number; cdOffset: number }>;
  /** Write each central record this many times (duplicates point at the same local header). */
  duplicateCentral?: boolean;
}

const enc = new TextEncoder();

function concat(parts: Uint8Array[]): Uint8Array {
  const total = parts.reduce((n, p) => n + p.length, 0);
  const out = new Uint8Array(total);
  let o = 0;
  for (const p of parts) {
    out.set(p, o);
    o += p.length;
  }
  return out;
}

export function buildZip(entries: WriterEntry[], options: WriterOptions = {}): Uint8Array {
  const parts: Uint8Array[] = [];
  const centrals: Uint8Array[] = [];
  let offset = 0;
  const push = (p: Uint8Array) => {
    parts.push(p);
    offset += p.length;
  };
  if (options.prefix) push(options.prefix);

  for (const e of entries) {
    const method = e.method ?? 8;
    const payload = e.payload ?? (method === 8 ? new Uint8Array(deflateRawSync(e.data)) : e.data);
    const crc = crc32(e.data);
    const flags = 0x0800 | (e.dataDescriptor ? 0x0008 : 0) | (e.extraFlags ?? 0);
    const nameBytes = e.nameBytes ?? enc.encode(e.name);
    const localOffset = offset;
    const L = { crc: e.dataDescriptor ? 0 : crc, compressedSize: e.dataDescriptor ? 0 : payload.length,
      uncompressedSize: e.dataDescriptor ? 0 : e.data.length, flags, method, versionNeeded: 20,
      nameBytes, extra: new Uint8Array(0), ...e.local };
    const local = new Uint8Array(30 + L.nameBytes.length + L.extra.length);
    const lv = new DataView(local.buffer);
    lv.setUint32(0, 0x04034b50, true);
    lv.setUint16(4, L.versionNeeded, true);
    lv.setUint16(6, L.flags, true);
    lv.setUint16(8, L.method, true);
    lv.setUint16(10, 0, true);
    lv.setUint16(12, 0x21, true);
    lv.setUint32(14, L.crc, true);
    lv.setUint32(18, L.compressedSize, true);
    lv.setUint32(22, L.uncompressedSize, true);
    lv.setUint16(26, L.nameBytes.length, true);
    lv.setUint16(28, L.extra.length, true);
    local.set(L.nameBytes, 30);
    local.set(L.extra, 30 + L.nameBytes.length);
    push(local);
    push(payload);
    if (e.dataDescriptor) {
      const D = { crc, compressedSize: payload.length, uncompressedSize: e.data.length, ...e.descriptor };
      const sig = e.descriptorSignature ?? true;
      const dd = new Uint8Array(sig ? 16 : 12);
      const dv = new DataView(dd.buffer);
      let q = 0;
      if (sig) {
        dv.setUint32(0, 0x08074b50, true);
        q = 4;
      }
      dv.setUint32(q, D.crc, true);
      dv.setUint32(q + 4, D.compressedSize, true);
      dv.setUint32(q + 8, D.uncompressedSize, true);
      push(dd);
    }

    const C = { crc, compressedSize: payload.length, uncompressedSize: e.data.length, localOffset, flags, method,
      versionNeeded: 20, extra: new Uint8Array(0), ...e.central };
    const central = new Uint8Array(46 + nameBytes.length + C.extra.length);
    const cv = new DataView(central.buffer);
    cv.setUint32(0, 0x02014b50, true);
    cv.setUint16(4, e.versionMadeBy ?? 0x0314, true);
    cv.setUint16(6, C.versionNeeded, true);
    cv.setUint16(8, C.flags, true);
    cv.setUint16(10, C.method, true);
    cv.setUint16(12, 0, true);
    cv.setUint16(14, 0x21, true);
    cv.setUint32(16, C.crc, true);
    cv.setUint32(20, C.compressedSize, true);
    cv.setUint32(24, C.uncompressedSize, true);
    cv.setUint16(28, nameBytes.length, true);
    cv.setUint16(30, C.extra.length, true);
    cv.setUint16(32, 0, true);
    cv.setUint16(34, 0, true);
    cv.setUint16(36, 0, true);
    cv.setUint32(38, e.externalAttrs ?? ((0o100644 << 16) >>> 0), true);
    cv.setUint32(42, C.localOffset, true);
    central.set(nameBytes, 46);
    central.set(C.extra, 46 + nameBytes.length);
    centrals.push(central);
    if (options.duplicateCentral) centrals.push(central);
  }

  if (options.gap) push(options.gap);
  const cdOffset = offset;
  const cd = concat(centrals);
  push(cd);
  if (options.beforeEocd) push(options.beforeEocd);
  const comment = options.comment ?? new Uint8Array(0);
  const E = { disk: 0, cdDisk: 0, diskEntries: centrals.length, count: centrals.length, cdSize: cd.length, cdOffset, ...options.eocd };
  const eocd = new Uint8Array(22 + comment.length);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(4, E.disk, true);
  ev.setUint16(6, E.cdDisk, true);
  ev.setUint16(8, E.diskEntries, true);
  ev.setUint16(10, E.count, true);
  ev.setUint32(12, E.cdSize, true);
  ev.setUint32(16, E.cdOffset, true);
  ev.setUint16(20, comment.length, true);
  eocd.set(comment, 22);
  push(eocd);
  if (options.trailing) push(options.trailing);
  return concat(parts);
}

// Small seeded deterministic pseudo-random generator for property tests (no dependencies).
// mulberry32: 32-bit state, period 2^32. The same seed always yields the same sequence, so a
// failure reported with its seed and iteration index reproduces exactly.

export interface Prng {
  /** The seed this generator was created with (for failure messages). */
  readonly seed: number;
  /** Next float in [0, 1). */
  next(): number;
  /** Next unsigned 32-bit integer. */
  nextUint32(): number;
  /** Integer in [min, max] inclusive. */
  int(min: number, max: number): number;
  /** Uniformly chosen element of a non-empty array. */
  pick<T>(items: readonly T[]): T;
  /** True with the given probability (default 0.5). */
  bool(probability?: number): boolean;
  /** String of the given length drawn from the alphabet. */
  string(alphabet: string, length: number): string;
}

export function createPrng(seed: number): Prng {
  if (!Number.isInteger(seed)) throw new TypeError('seed must be an integer');
  let state = seed >>> 0;
  const nextUint32 = (): number => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return (t ^ (t >>> 14)) >>> 0;
  };
  const next = (): number => nextUint32() / 4294967296;
  const int = (min: number, max: number): number => {
    if (!Number.isSafeInteger(min) || !Number.isSafeInteger(max) || max < min) {
      throw new RangeError(`invalid range [${min}, ${max}]`);
    }
    return min + Math.floor(next() * (max - min + 1));
  };
  return {
    seed,
    next,
    nextUint32,
    int,
    pick<T>(items: readonly T[]): T {
      if (items.length === 0) throw new RangeError('cannot pick from an empty array');
      return items[int(0, items.length - 1)]!;
    },
    bool(probability = 0.5): boolean {
      return next() < probability;
    },
    string(alphabet: string, length: number): string {
      if (alphabet.length === 0) throw new RangeError('alphabet must be non-empty');
      let out = '';
      for (let i = 0; i < length; i++) out += alphabet[int(0, alphabet.length - 1)];
      return out;
    },
  };
}

/** Message prefix that identifies a generated case so it can be reproduced. */
export function caseLabel(seed: number, iteration: number, input: unknown): string {
  return `seed=${seed} iteration=${iteration} input=${JSON.stringify(input)}`;
}

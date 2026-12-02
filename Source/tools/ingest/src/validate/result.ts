// Shared result shape for the validators: success carries a value, failure carries a typed ReasonCode.
// Expected rejections are returned, never thrown. `detail` is human-readable and never contains token material.
import type { ReasonCode } from '../config.ts';
import { GatewayError } from '../github/gateway.ts';

export type Validation<T> =
  | { ok: true; value: T }
  | { ok: false; reason: ReasonCode; detail: string };

export const pass = <T>(value: T): Validation<T> => ({ ok: true, value });
export const fail = <T = never>(reason: ReasonCode, detail: string): Validation<T> => ({ ok: false, reason, detail });

export const HEX40 = /^[0-9a-f]{40}$/;

/**
 * Run a gateway read, converting an expected GatewayError into a typed failure. Any other error is a
 * programming error and is rethrown.
 */
export async function read<T>(reason: ReasonCode, what: string, call: () => Promise<T>): Promise<Validation<T>> {
  try {
    return pass(await call());
  } catch (error) {
    if (error instanceof GatewayError) return fail(reason, `${what}: ${error.message}`);
    throw error;
  }
}

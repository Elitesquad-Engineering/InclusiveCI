// Shared execution-error handling for one check (one axe run or one keyboard scenario): a per-check time bound,
// page-health precedence (a crashed, closed, or disconnected page is ERROR regardless of any diagnosis), and short,
// path-free error messages. Diagnoses are produced elsewhere; everything that reaches here is an execution error.
import type { PageHealth } from './browser.ts';

export type CheckErrorCode = 'CHECK_EXCEPTION' | 'CHECK_TIMEOUT' | 'PAGE_CRASHED' | 'STATE_NOT_REACHED';

export interface CheckError {
  code: CheckErrorCode;
  message: string;
}

export class CheckTimeoutError extends Error {
  constructor(timeoutMs: number) {
    super(`The check did not finish within ${timeoutMs} ms.`);
    this.name = 'CheckTimeoutError';
  }
}

/**
 * Runs work with a hard time bound. On timeout the pending work is abandoned (the caller closes the check's
 * browser context, which rejects any outstanding Playwright call) and its later rejection is swallowed.
 */
export async function runWithinCheckTimeout<T>(work: () => Promise<T>, timeoutMs: number): Promise<T> {
  if (!Number.isInteger(timeoutMs) || timeoutMs < 1) throw new RangeError('check timeout must be a positive integer.');
  const running = work();
  running.catch(() => undefined);
  let timer: NodeJS.Timeout | undefined;
  const expired = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new CheckTimeoutError(timeoutMs)), timeoutMs);
  });
  try {
    return await Promise.race([running, expired]);
  } finally {
    clearTimeout(timer);
  }
}

/** ERROR for a page that is no longer usable, or null when the page is healthy. */
export function pageGoneError(health: PageHealth): CheckError | null {
  return health === 'ok' ? null : { code: 'PAGE_CRASHED', message: `The page is ${health}.` };
}

const MAX_MESSAGE = 200;

/** Classifies a thrown error. Page health wins, because a crash or close is the root cause of later errors. */
export function classifyCheckError(error: unknown, health: PageHealth): CheckError {
  const gone = pageGoneError(health);
  if (gone !== null) return gone;
  if (error instanceof CheckTimeoutError) return { code: 'CHECK_TIMEOUT', message: error.message };
  // Only the error class name is recorded: Playwright messages can contain call logs and page content.
  const name = error instanceof Error && /^[A-Za-z]{1,60}$/.test(error.name) ? error.name : 'Error';
  return { code: 'CHECK_EXCEPTION', message: `Unexpected ${name} during the check.`.slice(0, MAX_MESSAGE) };
}

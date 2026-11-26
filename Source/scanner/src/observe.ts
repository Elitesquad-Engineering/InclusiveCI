// The only place where a Playwright TimeoutError becomes a diagnosis. observe() performs exactly one bounded
// Playwright wait; a TimeoutError raised by that wait means the expected condition did not hold (unsatisfied).
// Any other error (closed page, crash, disconnect, bad selector, evaluation failure) is rethrown unchanged,
// so the caller classifies it as an execution error, never as a failure of the behavior under test.
import { errors } from 'playwright';
import type { Locator, Page } from 'playwright';

export type ObserveCondition<A> =
  /** Waits for the locator to reach the state. */
  | { kind: 'locator'; locator: Pick<Locator, 'waitFor'>; state: 'attached' | 'detached' | 'visible' | 'hidden' }
  /** Waits until the in-page predicate returns true. The predicate runs in the page and must be self-contained. */
  | { kind: 'function'; page: Pick<Page, 'waitForFunction'>; predicate: (arg: A) => boolean; arg: A };

/** Upper bound for a single observation; Playwright treats 0 as "no timeout", which would be unbounded. */
export const MAX_OBSERVE_MS = 60_000;

function assertBoundedTimeout(timeoutMs: number): void {
  if (!Number.isInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > MAX_OBSERVE_MS) {
    throw new RangeError(`observe timeout must be an integer in [1, ${MAX_OBSERVE_MS}] ms.`);
  }
}

/** Resolves true when the condition holds within timeoutMs, false when its own wait times out. Rethrows anything else. */
export async function observe<A>(condition: ObserveCondition<A>, timeoutMs: number): Promise<boolean> {
  assertBoundedTimeout(timeoutMs);
  try {
    if (condition.kind === 'locator') {
      await condition.locator.waitFor({ state: condition.state, timeout: timeoutMs });
    } else {
      const predicate = condition.predicate as (arg: unknown) => boolean;
      await condition.page.waitForFunction<boolean, unknown>(predicate, condition.arg as unknown, { timeout: timeoutMs });
    }
    return true;
  } catch (error) {
    if (error instanceof errors.TimeoutError) return false;
    throw error;
  }
}

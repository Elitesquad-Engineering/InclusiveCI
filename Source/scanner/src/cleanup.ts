// Resource cleanup on success, error, and interruption (SIGINT/SIGTERM).
// Every cleanup action runs at most once, in reverse registration order, and one failing action does not stop
// the others. Signal handlers are installed only for the duration of withInterruptCleanup and removed afterwards.

export type CleanupAction = () => void | Promise<void>;

export class CleanupStack {
  #actions: Array<{ action: CleanupAction; done: boolean }> = [];
  #running: Promise<void> | undefined;

  /** Registers an action. The returned function runs that action now (once) and removes it from the stack. */
  add(action: CleanupAction): () => Promise<void> {
    const entry = { action, done: false };
    this.#actions.push(entry);
    return async () => {
      if (entry.done) return;
      entry.done = true;
      this.#actions = this.#actions.filter(e => e !== entry);
      await entry.action();
    };
  }

  /** Runs every pending action once, last registered first. Safe to call repeatedly and concurrently. */
  run(): Promise<void> {
    this.#running ??= (async () => {
      const errors: unknown[] = [];
      while (this.#actions.length > 0) {
        const entry = this.#actions.pop()!;
        if (entry.done) continue;
        entry.done = true;
        try {
          await entry.action();
        } catch (error) {
          errors.push(error);
        }
      }
      this.#running = undefined;
      if (errors.length > 0) throw new AggregateError(errors, 'One or more cleanup actions failed.');
    })();
    return this.#running;
  }
}

const SIGNALS = ['SIGINT', 'SIGTERM'] as const;

/**
 * Runs fn with stack cleanup in finally and on SIGINT/SIGTERM. On a signal the stack is cleaned up, this
 * function's handlers are removed, and the signal is re-raised once no other handler remains, so the process
 * still terminates with the signal's default behavior. Nested uses compose: every handler cleans up its own stack.
 */
export async function withInterruptCleanup<T>(stack: CleanupStack, fn: () => Promise<T>): Promise<T> {
  const handlers = new Map<NodeJS.Signals, () => void>();
  const remove = (): void => {
    for (const [signal, handler] of handlers) process.removeListener(signal, handler);
    handlers.clear();
  };
  for (const signal of SIGNALS) {
    const handler = (): void => {
      void stack.run().catch(() => undefined).finally(() => {
        remove();
        if (process.listenerCount(signal) === 0) process.kill(process.pid, signal);
      });
    };
    handlers.set(signal, handler);
    process.on(signal, handler);
  }
  let result: T;
  try {
    result = await fn();
  } catch (error) {
    // The original error wins over a cleanup failure.
    await stack.run().catch(() => undefined);
    remove();
    throw error;
  }
  try {
    await stack.run();
  } finally {
    remove();
  }
  return result;
}

// Test helper (not a test): opens an output session on argv[2] under withInterruptCleanup, writes one evidence file,
// prints "ready", and waits until it receives SIGINT or SIGTERM. Used by output.test.ts to check lock release.
import { CleanupStack, withInterruptCleanup } from '../../src/cleanup.ts';
import { openOutputSession } from '../../src/output.ts';
import { findRepositoryRoot } from '../../src/provenance.ts';

const outDir = process.argv[2];
if (outDir === undefined) throw new Error('usage: hold-output-session.ts <outDir>');
const stack = new CleanupStack();
await withInterruptCleanup(stack, async () => {
  const session = openOutputSession(outDir, findRepositoryRoot(), stack);
  session.evidence.write('email-field', 'default', 'axe.json', '{}\n');
  process.stdout.write('ready\n');
  // A timer keeps the event loop alive until a signal arrives.
  await new Promise<void>(() => {
    setInterval(() => undefined, 1000);
  });
});

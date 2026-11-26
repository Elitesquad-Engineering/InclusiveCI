// Placeholder for the `scan` and `self-test` commands (implemented in tasks 5 and 6).
// Exits 1 and writes no output, so nothing can be mistaken for a successful scan.

const command = process.argv[2] ?? 'command';
process.stderr.write(`inclusiveci-scanner: '${command}' is not implemented yet (scan: task 5, self-test: task 6). No result was written.\n`);
process.exit(1);

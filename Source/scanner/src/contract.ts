// Single bridge to the InclusiveCI evidence contract validator.
// All scanner code imports contract validation from here; no schema or semantic rule is reimplemented.
// Prerequisite: `npm ci` in Source/contracts (validate.ts resolves ajv from there).

export { validateManifest, validateScanResult } from '../../contracts/src/validate.ts';
export type { ValidationResult } from '../../contracts/src/validate.ts';

// Execution modes. Canonical (default) is evidence that can enter a comparison; diagnostic is local investigation only.
// Canonical requires: a clean trusted tree (scanner revision identifies the code that ran), no browser executable
// override, and a scanner-performed build bound to the source commit. Diagnostic allows each of these, recorded.
import { ConfigurationError } from './errors.ts';
import { MAX_REPORTED_TREE_PROBLEMS } from './provenance.ts';

export type ExecutionMode = 'canonical' | 'diagnostic';

/** How the application under scan is obtained. Only 'scanner-build' is verifiable. */
export type AppInput =
  | { kind: 'scanner-build' }
  | { kind: 'app-dist'; dir: string }
  | { kind: 'base-url'; url: string };

export interface ModeInputs {
  /** --diagnostic */
  diagnostic: boolean;
  /** Source identity only: see TrustedTreeState. Not authentication, and not proof of dependency integrity. */
  trustedTreeClean: boolean;
  /** TrustedTreeState.problems; listed (bounded) in the canonical precondition error. */
  trustedTreeProblems?: readonly string[];
  executableOverride: boolean;
  appInput: AppInput;
}

export interface ModeDecision {
  mode: ExecutionMode;
  /** Value passed to validateScanResult(..., { canonical }). */
  canonical: boolean;
  /** Contract result file name for this mode. */
  resultFileName: 'scan-result.json' | 'diagnostic-scan-result.json';
  /** Canonical preconditions that were not met and were allowed because the run is diagnostic. */
  relaxed: string[];
}

export function resolveMode(inputs: ModeInputs): ModeDecision {
  const unmet: string[] = [];
  if (!inputs.trustedTreeClean) {
    const problems = inputs.trustedTreeProblems ?? [];
    const shown = problems.slice(0, MAX_REPORTED_TREE_PROBLEMS);
    const more = problems.length > shown.length ? `; and ${problems.length - shown.length} more` : '';
    unmet.push('trusted tree (Source/scanner, Source/contracts) has uncommitted changes'
      + (shown.length > 0 ? `: ${shown.join('; ')}${more}` : ''));
  }
  if (inputs.executableOverride) {
    unmet.push('a browser executable override (PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH) is set');
  }
  if (inputs.appInput.kind === 'app-dist') unmet.push('--app-dist serves an unverified build');
  if (inputs.appInput.kind === 'base-url') unmet.push('--base-url scans an unverified server');
  if (!inputs.diagnostic) {
    if (unmet.length > 0) {
      throw new ConfigurationError('CANONICAL_PRECONDITION_FAILED',
        'Canonical mode preconditions are not met (use --diagnostic for a local, non-canonical scan).', unmet);
    }
    return { mode: 'canonical', canonical: true, resultFileName: 'scan-result.json', relaxed: [] };
  }
  return { mode: 'diagnostic', canonical: false, resultFileName: 'diagnostic-scan-result.json', relaxed: unmet };
}

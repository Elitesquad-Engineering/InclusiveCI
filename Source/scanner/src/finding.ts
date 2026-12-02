// Scanner-side TypeScript shapes for the findings it builds (scan result 2.0.0). These are output types only;
// the contract validator (src/contract.ts) remains the single authority on schema and semantic rules.

export type Impact = 'critical' | 'serious' | 'moderate' | 'minor' | 'unknown';

interface FindingBase {
  componentId: string;
  stateId: string;
  /** 1-based ordinal per identity tuple, in DOM order. */
  occurrence: number;
  impact: Impact;
  /** Evidence only, never identity. */
  message: string;
  evidenceRefs: string[];
}

export type AxeFinding = FindingBase & {
  findingType: 'AXE_RULE';
  ruleId: string;
  helpUrl?: string;
} & (
  | { targetMapping: 'DECLARED'; stableTargetId: string; selector?: string }
  | { targetMapping: 'UNMAPPED'; selector: string }
);

export type KeyboardFinding = FindingBase & {
  findingType: 'KEYBOARD_SCENARIO';
  scenarioId: string;
  targetMapping: 'DECLARED';
  stableTargetId: string;
  expected: string;
  observed: string;
};

export type Finding = AxeFinding | KeyboardFinding;

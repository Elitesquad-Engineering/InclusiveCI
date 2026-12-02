// Repeatability projection: repeated scans are compared on this normalized view, never on raw files.
// Timestamps, messages, selectors, and evidenceRefs are excluded.
import type { ScanResult } from './assemble.ts';

export function normalizedProjection(result: Readonly<ScanResult>): unknown {
  return {
    configurationHash: result.configurationHash,
    manifest: { ...result.manifest },
    toolchain: { ...result.toolchain, browser: { ...result.toolchain.browser } },
    environment: { viewport: { ...result.environment.viewport }, locale: result.environment.locale },
    commitSha: result.commitSha,
    runStatus: result.runStatus,
    targets: result.targets.map(t => ({
      componentId: t.componentId,
      stateId: t.stateId,
      status: t.status,
      errorCode: t.error?.code ?? null,
      checks: t.checks.map(c => ({
        checkType: c.checkType, scenarioId: c.scenarioId ?? null, status: c.status, errorCode: c.error?.code ?? null,
      })),
    })),
    findings: result.findings.map(f => ({
      findingType: f.findingType,
      componentId: f.componentId,
      stateId: f.stateId,
      ruleId: f.findingType === 'AXE_RULE' ? f.ruleId : null,
      scenarioId: f.findingType === 'KEYBOARD_SCENARIO' ? f.scenarioId : null,
      targetMapping: f.targetMapping,
      stableTargetId: f.targetMapping === 'DECLARED' ? f.stableTargetId : null,
      occurrence: f.occurrence,
      impact: f.impact,
    })),
  };
}

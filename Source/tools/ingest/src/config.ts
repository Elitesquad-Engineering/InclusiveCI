// Local Ingester configuration: strict validation of the operator-supplied settings.
// The backend must be a numeric loopback HTTP URL. The operator header file path is kept in the
// config object but is never included in log output (see describeConfig).

/** Stable machine-readable outcome codes for every rejection or skip. */
export type ReasonCode =
  | 'CONFIG_INVALID'
  | 'NON_LOOPBACK_BACKEND'
  | 'METADATA_INVALID'
  | 'SCAN_FAILED'
  | 'PR_INVALID'
  | 'STALE'
  | 'PROTECTED_PATH_CHANGED'
  | 'ARTIFACT_INVALID'
  | 'DIGEST_MISMATCH'
  | 'ZIP_UNSAFE'
  | 'DOC_MISMATCH'
  | 'REGISTRATION_CONFLICT'
  | 'BACKEND_ERROR'
  | 'SUPERSEDED'
  | 'LOCK_HELD';

export const REASON_CODES: readonly ReasonCode[] = Object.freeze([
  'CONFIG_INVALID', 'NON_LOOPBACK_BACKEND', 'METADATA_INVALID', 'SCAN_FAILED', 'PR_INVALID', 'STALE',
  'PROTECTED_PATH_CHANGED', 'ARTIFACT_INVALID', 'DIGEST_MISMATCH', 'ZIP_UNSAFE', 'DOC_MISMATCH',
  'REGISTRATION_CONFLICT', 'BACKEND_ERROR', 'SUPERSEDED', 'LOCK_HELD',
]);

export interface IngestLimits {
  maxArtifactBytes: number;
  maxEntryBytes: number;
  maxTotalBytes: number;
}

export interface IngestConfig {
  repositoryFullName: string;
  repositoryId: number;
  installationId: number;
  workflowPath: string;
  trustedRevision: string;
  trustedManifestSha256: string;
  trustedConfigurationHash: string;
  backendUrl: string;
  /** Path to a one-line "Authorization: Bearer ..." file. Never logged. */
  operatorHeaderFile: string;
  statePath: string;
  lockPath: string;
  limits: IngestLimits;
}

export type ConfigResult =
  | { ok: true; config: IngestConfig }
  | { ok: false; reason: ReasonCode; detail: string };

const MIB = 1024 * 1024;
/** Upper bounds from the requirements: artifact and total 5 MiB, each entry 1 MiB. */
export const MAX_LIMITS: Readonly<IngestLimits> = Object.freeze({
  maxArtifactBytes: 5 * MIB,
  maxEntryBytes: 1 * MIB,
  maxTotalBytes: 5 * MIB,
});

const LOOPBACK_HOSTS = new Set(['127.0.0.1', '[::1]']);
const LITERAL_LOOPBACK = /^http:\/\/(127\.0\.0\.1|\[::1\])(:[0-9]{1,5})?(\/.*)?$/;

/**
 * True only for http URLs whose host is written literally as 127.0.0.1 or [::1] (any port up to 65535).
 * The raw-string check rejects spellings that URL would normalize to loopback (127.1, 0x7f.0.0.1,
 * [0:0:0:0:0:0:0:1]); the URL check rejects out-of-range ports and userinfo.
 */
export function isLoopbackBackendUrl(raw: string): boolean {
  if (!LITERAL_LOOPBACK.test(raw)) return false;
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return false;
  }
  return url.protocol === 'http:' && url.username === '' && url.password === ''
    && LOOPBACK_HOSTS.has(url.hostname);
}

const HEX40 = /^[0-9a-f]{40}$/;
const HEX64 = /^[0-9a-f]{64}$/;
const FULL_NAME = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;
const WORKFLOW_PATH = /^\.github\/workflows\/[A-Za-z0-9_.-]+\.ya?ml$/;

const invalid = (detail: string): ConfigResult => ({ ok: false, reason: 'CONFIG_INVALID', detail });
const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);
const isPositiveInt = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v) && v > 0;
const isNonEmptyString = (v: unknown): v is string => typeof v === 'string' && v.length > 0 && !v.includes('\0');

/** Validate raw (already JSON-parsed) configuration. Never throws. */
export function loadConfig(raw: unknown): ConfigResult {
  if (!isRecord(raw)) return invalid('configuration must be a JSON object');

  // Backend URL first: a non-loopback target must always be reported as NON_LOOPBACK_BACKEND.
  const backendUrl = raw.backendUrl;
  if (typeof backendUrl !== 'string' || !isLoopbackBackendUrl(backendUrl)) {
    return { ok: false, reason: 'NON_LOOPBACK_BACKEND', detail: 'backendUrl must be http://127.0.0.1[:port] or http://[::1][:port]' };
  }

  const r = raw;
  if (typeof r.repositoryFullName !== 'string' || !FULL_NAME.test(r.repositoryFullName)
    || r.repositoryFullName.split('/').some(part => part === '.' || part === '..')) {
    return invalid('repositoryFullName must be "<owner>/<repo>"');
  }
  if (!isPositiveInt(r.repositoryId)) return invalid('repositoryId must be a positive integer');
  if (!isPositiveInt(r.installationId)) return invalid('installationId must be a positive integer');
  if (typeof r.workflowPath !== 'string' || !WORKFLOW_PATH.test(r.workflowPath)) {
    return invalid('workflowPath must be .github/workflows/<name>.yml');
  }
  if (typeof r.trustedRevision !== 'string' || !HEX40.test(r.trustedRevision)) {
    return invalid('trustedRevision must be a 40-character lowercase hex commit SHA');
  }
  if (typeof r.trustedManifestSha256 !== 'string' || !HEX64.test(r.trustedManifestSha256)) {
    return invalid('trustedManifestSha256 must be 64 lowercase hex characters');
  }
  if (typeof r.trustedConfigurationHash !== 'string' || !HEX64.test(r.trustedConfigurationHash)) {
    return invalid('trustedConfigurationHash must be 64 lowercase hex characters');
  }
  // Deliberately no echo of the value in the detail: the operator header file path is never logged.
  if (!isNonEmptyString(r.operatorHeaderFile)) return invalid('operatorHeaderFile must be a non-empty path');
  if (!isNonEmptyString(r.statePath)) return invalid('statePath must be a non-empty path');
  if (!isNonEmptyString(r.lockPath)) return invalid('lockPath must be a non-empty path');
  if (r.lockPath === r.statePath) return invalid('lockPath and statePath must differ');

  const limits: IngestLimits = { ...MAX_LIMITS };
  if (r.limits !== undefined) {
    if (!isRecord(r.limits)) return invalid('limits must be an object');
    for (const key of Object.keys(MAX_LIMITS) as (keyof IngestLimits)[]) {
      const value = r.limits[key];
      if (value === undefined) continue;
      if (!isPositiveInt(value) || value > MAX_LIMITS[key]) {
        return invalid(`limits.${key} must be a positive integer at most ${MAX_LIMITS[key]}`);
      }
      limits[key] = value;
    }
  }

  return {
    ok: true,
    config: Object.freeze({
      repositoryFullName: r.repositoryFullName,
      repositoryId: r.repositoryId,
      installationId: r.installationId,
      workflowPath: r.workflowPath,
      trustedRevision: r.trustedRevision,
      trustedManifestSha256: r.trustedManifestSha256,
      trustedConfigurationHash: r.trustedConfigurationHash,
      backendUrl,
      operatorHeaderFile: r.operatorHeaderFile,
      statePath: r.statePath,
      lockPath: r.lockPath,
      limits: Object.freeze(limits),
    }),
  };
}

/** Log-safe summary of a configuration. Omits the operator header file path. */
export function describeConfig(config: IngestConfig): Record<string, unknown> {
  return {
    repositoryFullName: config.repositoryFullName,
    repositoryId: config.repositoryId,
    installationId: config.installationId,
    workflowPath: config.workflowPath,
    trustedRevision: config.trustedRevision,
    trustedManifestSha256: config.trustedManifestSha256,
    trustedConfigurationHash: config.trustedConfigurationHash,
    backendUrl: config.backendUrl,
    statePath: config.statePath,
    lockPath: config.lockPath,
    limits: { ...config.limits },
  };
}

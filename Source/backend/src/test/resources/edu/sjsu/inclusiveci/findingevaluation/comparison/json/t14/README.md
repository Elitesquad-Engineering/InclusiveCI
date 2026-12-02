# T14 real-evidence fixtures

Byte-identical copies of canonical scanner output (`scan-result.json` and
`provenance.json`), produced by `npm run scan` (no `--diagnostic`) from a clean trusted
tree at scanner revision `2bf8956f8e113920293bf7fb6825b55e04c7cf9c`. Nothing here was edited.
`T14RealEvidenceTest` pins the SHA-256 of every file.

| Dir | Side | Candidate commit | Meaning |
|---|---|---|---|
| A-base | BASE | 2bf8956f (R0) | accessible payment button, legacy debt only |
| A-head | HEAD | 91aaf89f (R1) | aria-label removed: `button-name` regression |
| B-base | BASE | 91aaf89f (R1) | same revision as A-head, scanned for run B |
| B-head | HEAD | 550e3550 (R2) | payment button removed: `TARGET_MISSING` |

R1 and R2 are local-only demo commits (branches `demo/t14-button-name-regression`,
`demo/t14-missing-target`). Each run has its own runId, shared by its two sides.

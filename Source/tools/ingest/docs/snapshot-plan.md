# Sandbox snapshot and PR #2 demo plan

> **Documentation only. Not executed.** Nothing in this plan has been run. Carrying it out requires team approval
> first, and every step marked **requires explicit authorization** needs its own separate go-ahead at the time it is
> run, even after the plan as a whole is approved.

This plan has two parts:

1. Build sandbox commit **M** with git plumbing and fast-forward the sandbox `main` to it.
2. Run the PR #2 demo: a regression commit that should get a BLOCK Check, then a fix commit that should get a PASS
   Check on the new head, while the first result stays on the first head only.

PR #1 (`3bf22cf` → `d3c5d75`, branch `demo-button-name`) and Check `141165504889` are left untouched throughout.

## Fixed values

| Name | Value |
|---|---|
| Sandbox repository | `praneeth77777/inclusiveci-sandbox` (id `1476027539`, App installation `186969224`) |
| Sandbox URL | `https://github.com/praneeth77777/inclusiveci-sandbox.git` |
| Sandbox baseline (current `main`, parent of M) | `3bf22cf69354ef137f188f35fcee3fc352c72fab`, tree `a484d5e3c3b713bcde7263b73379c92c53b42348` |
| Team source commit for scanner and contracts | `16d93b61170fe1c71cad05c729f1e5cfe7724dd5` |
| `16d93b6:Source/scanner` tree | `a20bba14febc7eaa563e6f65fec6a4a59332e159` |
| `16d93b6:Source/contracts` tree | `76d2d852e645031efe351e79e6954d609ad8c780` |
| `3bf22cf:Source/examples` tree | `26cbe5d2d5a2917344e92c28fc8233d6c89cbf57` |
| Workflow template | `Source/tools/ingest/sandbox/inclusiveci-scan.yml`, reviewed blob `bed306f9f033db002f944402d8bf2bd3e919c95c` |
| PR #1 regression commit | `d3c5d7523596dbbf41dfc56f29f725cdb170021b` (removes one line from `Source/examples/component-harness/src/main.tsx`) |
| Author and committer | `praneeth77777 <66330949+praneeth77777@users.noreply.github.com>` |
| Check name published by the backend | `InclusiveCI accessibility` |
| Preserved Check | `141165504889` (PR #1) |

The workflow blob id is the value at the time of writing. If the template changes before this plan is run, the new
version must be reviewed again and the blob id in this table updated first.

## Part 1: build commit M

### What M contains

M is a child of `3bf22cf` whose tree is:

- the whole tree of `3bf22cf` (the component harness under `Source/examples/component-harness/`, 11 files);
- `Source/scanner/` and `Source/contracts/`, taken as the **tracked trees** of `16d93b6` (79 files together);
- `.github/workflows/inclusiveci-scan.yml`, the reviewed template (1 file).

Total: 91 files, all mode `100644`. The two source trees come from git objects, not from a working directory, so
`node_modules/`, `out/`, `test-results/`, `playwright-report/`, `.DS_Store`, and any other untracked or ignored file
cannot enter M. Only the subtrees are taken, so nothing else from `16d93b6` (backend, docs, `Source/.DS_Store`) and
none of its history is included. M's only ancestor is `3bf22cf`, which itself has no parent.

All steps run in a clone of the team repository that has both `3bf22cf` and `16d93b6` (this repository has them,
`3bf22cf` through the local branch `sandbox/base`), from the repository root. Steps 1.1 to 1.4 write only to the
local object database. They do not touch the real index, the working tree, any branch, or any remote.

### 1.1 Preconditions (read-only)

```sh
B=3bf22cf69354ef137f188f35fcee3fc352c72fab
S=16d93b61170fe1c71cad05c729f1e5cfe7724dd5
WF=Source/tools/ingest/sandbox/inclusiveci-scan.yml
SANDBOX_URL=https://github.com/praneeth77777/inclusiveci-sandbox.git

git cat-file -e "$B^{commit}" && git cat-file -e "$S^{commit}"
test "$(git rev-parse "$B^{tree}")"          = a484d5e3c3b713bcde7263b73379c92c53b42348
test "$(git rev-parse "$S:Source/scanner")"   = a20bba14febc7eaa563e6f65fec6a4a59332e159
test "$(git rev-parse "$S:Source/contracts")" = 76d2d852e645031efe351e79e6954d609ad8c780
test "$(git hash-object --no-filters "$WF")"  = bed306f9f033db002f944402d8bf2bd3e919c95c
test -z "$(git ls-tree "$B" -- .github Source/scanner Source/contracts)"   # none of these exist in the baseline
test -z "$(git rev-parse "$B^@")"                                           # baseline has no parent
git ls-remote "$SANDBOX_URL" refs/heads/main      # must print 3bf22cf69354ef137f188f35fcee3fc352c72fab
git status --short > /tmp/inclusiveci-status-before.txt                      # to prove later the real index is unchanged
```

Stop if any check fails. In particular, if the sandbox `main` is not `3bf22cf`, the push in 1.5 would not be a
fast-forward from the expected commit; ask the team before going further.

### 1.2 Build the tree in a temporary index

```sh
tmp="$(mktemp -d)"
export GIT_INDEX_FILE="$tmp/index"      # temporary index; the repository's .git/index is never used

git read-tree "$B"                                          # baseline tree
git read-tree --prefix=Source/scanner/   "$S:Source/scanner"
git read-tree --prefix=Source/contracts/ "$S:Source/contracts"

blob="$(git hash-object -w --no-filters "$WF")"            # exact bytes, no filters
test "$blob" = bed306f9f033db002f944402d8bf2bd3e919c95c
git update-index --add --cacheinfo "100644,$blob,.github/workflows/inclusiveci-scan.yml"

tree="$(git write-tree)"
unset GIT_INDEX_FILE
rm -rf -- "$tmp"
echo "tree: $tree"
```

`git read-tree --prefix` refuses to overwrite existing index entries, so a collision with the baseline would stop
here instead of silently replacing a file.

### 1.3 Create commit M

```sh
M="$(GIT_AUTHOR_NAME=praneeth77777 \
     GIT_AUTHOR_EMAIL=66330949+praneeth77777@users.noreply.github.com \
     GIT_COMMITTER_NAME=praneeth77777 \
     GIT_COMMITTER_EMAIL=66330949+praneeth77777@users.noreply.github.com \
     git commit-tree --no-gpg-sign -p "$B" \
       -m "sandbox: add InclusiveCI scan workflow and trusted scanner/contracts snapshot" \
       -m "Source/scanner and Source/contracts are the tracked trees of 16d93b6 (source only, no history)." \
       "$tree")"
echo "M: $M"
```

Optionally keep a local reference so the object is not garbage-collected before the push (local only):
`git update-ref refs/sandbox/M "$M"`.

### 1.4 Verify M (read-only)

```sh
# Parent, author, committer
git cat-file -p "$M"                                   # one "parent 3bf22cf..." line; noreply author and committer
test "$(git rev-parse "$M^@")" = "$B"
test "$(git rev-parse "$M^{tree}")" = "$tree"

# No shared history beyond 3bf22cf
test "$(git rev-list --count "$M")" = 2                # exactly M and 3bf22cf
git rev-list "$M"                                      # prints M, then 3bf22cf
! git merge-base "$M" "$S"                             # no common ancestor with the team history (exit 1, no output)

# Top-level shape
git ls-tree "$M"                                       # exactly: .github (tree), Source (tree)
git ls-tree "$M" Source/                               # exactly: Source/contracts, Source/examples, Source/scanner
git ls-tree -r "$M" -- .github                         # exactly one blob: .github/workflows/inclusiveci-scan.yml

# Subtrees are byte-identical to their sources
test "$(git rev-parse "$M:Source/scanner")"   = "$(git rev-parse "$S:Source/scanner")"
test "$(git rev-parse "$M:Source/contracts")" = "$(git rev-parse "$S:Source/contracts")"
test "$(git rev-parse "$M:Source/examples")"  = "$(git rev-parse "$B:Source/examples")"
test "$(git rev-parse "$M:.github/workflows/inclusiveci-scan.yml")" = "$(git hash-object --no-filters "$WF")"

# Exact path inventory: M = baseline + scanner + contracts + workflow, nothing else
diff <(git ls-tree -r --name-only "$M" | LC_ALL=C sort) \
     <( { git ls-tree -r --name-only "$B"
          git ls-tree -r --name-only "$S" -- Source/scanner Source/contracts
          echo .github/workflows/inclusiveci-scan.yml; } | LC_ALL=C sort)   # no output
test "$(git ls-tree -r --name-only "$M" | wc -l | tr -d ' ')" = 91

# No generated or untracked content, no symlinks or submodules
test -z "$(git ls-tree -r --name-only "$M" | grep -E '(^|/)(node_modules|out|test-results|playwright-report)(/|$)|(^|/)\.DS_Store$|(^|/)\.env')"
test -z "$(git ls-tree -r "$M" | awk '$1 != "100644"')"

# Secret grep (expected: no output; any hit must be inspected before going further)
git grep -nIE 'gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|-----BEGIN [A-Z ]*PRIVATE KEY|AKIA[0-9A-Z]{16}|INCLUSIVECI_OPERATOR_TOKEN=|[Aa]uthorization: *[Bb]earer +[A-Za-z0-9]' "$M"
git grep -n 'secrets\.' "$M" -- .github                # expected: no output

# The real index and working tree were not touched
git status --short | diff /tmp/inclusiveci-status-before.txt -   # no output
```

At the time of writing the same secret patterns, run against `3bf22cf`, the two `16d93b6` subtrees, and the
template, return no matches.

### 1.5 Push M to the sandbox `main` (**requires explicit authorization**)

This is a GitHub write. It must be authorized separately, right before it is run.

```sh
git ls-remote "$SANDBOX_URL" refs/heads/main            # must still print 3bf22cf...
git push "$SANDBOX_URL" "$M:refs/heads/main"            # fast-forward only; no --force, no other refs
git ls-remote "$SANDBOX_URL" refs/heads/main            # must now print M
```

- The push names the sandbox URL explicitly. Never push M to `origin` (the team repository).
- The refspec is explicit, so only `main` is updated. Without `--force`, git refuses anything but a fast-forward
  from `3bf22cf`.
- Pushing files under `.github/workflows/` needs a credential with the `workflow` scope. Check with
  `gh auth status`; adding the scope (`gh auth refresh -s workflow`) is a credential change and also needs
  authorization.
- A push to `main` does not trigger the workflow, which runs only on `pull_request`.

Read-only checks after the push:

```sh
gh api repos/praneeth77777/inclusiveci-sandbox/commits/main --jq .sha                      # M
gh api repos/praneeth77777/inclusiveci-sandbox/actions/workflows --jq '.workflows[] | {path, state}'
gh api repos/praneeth77777/inclusiveci-sandbox/actions/permissions                         # Actions enabled
```

Then set `"trustedRevision": "<M>"` in the ingester configuration to the 40-hex value of M.

## Part 2: PR #2 demo

### 2.0 Before starting (read-only)

Record PR #1 and its Check so they can be compared at the end:

```sh
R=praneeth77777/inclusiveci-sandbox
gh pr view 1 --repo "$R" --json number,state,headRefName,headRefOid,baseRefName > /tmp/pr1-before.json
gh api repos/$R/check-runs/141165504889 \
  --jq '{id, name, head_sha, status, conclusion, completed_at, external_id}' > /tmp/check-141165504889-before.json
```

Expected: PR #1 open, head `demo-button-name` at `d3c5d75...`, base `main`.

Also confirm the prerequisites in `../README.md`: backend running on `127.0.0.1:8080` with the GitHub App settings,
operator header file in place, ingester config with `trustedRevision` = M, and free-usage limits checked.

Work in a separate clone of the sandbox so no branch of the team repository is touched:

```sh
work="$(mktemp -d)"
gh repo clone "$R" "$work/sandbox"                     # read-only
cd "$work/sandbox"
test "$(git rev-parse origin/main)" = "$M"
git cat-file -e d3c5d7523596dbbf41dfc56f29f725cdb170021b^{commit}   # fetched with PR #1's branch
git switch -c demo-regression-fix "$M"                  # created FROM M, not from demo-button-name
```

The branch must start at M. A branch from `demo-button-name` would have `3bf22cf` as its merge base and would not
contain the workflow commit in its own history.

Commits below use the noreply identity without changing any git configuration:

```sh
id=(-c user.name=praneeth77777 -c user.email=66330949+praneeth77777@users.noreply.github.com)
```

### 2.1 Commit 1: remove the payment button accessible name

The same one-line change as `d3c5d75`:

```sh
git diff 3bf22cf69354ef137f188f35fcee3fc352c72fab d3c5d7523596dbbf41dfc56f29f725cdb170021b | git apply --index
git diff --cached --numstat          # 0  1  Source/examples/component-harness/src/main.tsx
test "$(git diff --cached | git patch-id --stable | cut -d' ' -f1)" = \
     "$(git diff 3bf22cf69354ef137f188f35fcee3fc352c72fab d3c5d7523596dbbf41dfc56f29f725cdb170021b | git patch-id --stable | cut -d' ' -f1)"
git "${id[@]}" commit -m "demo: remove payment button accessible name (button-name regression)"
HEAD1="$(git rev-parse HEAD)"
```

### 2.2 Push and open PR #2 (**requires explicit authorization**)

```sh
git push origin refs/heads/demo-regression-fix:refs/heads/demo-regression-fix     # origin = the sandbox clone's remote
gh pr create --repo "$R" --base main --head demo-regression-fix \
  --title "Demo: button-name regression, then fix" \
  --body "InclusiveCI demo. First head removes the payment button accessible name (expected BLOCK); second head restores it (expected PASS)."
```

Pull requests and issues share numbering. If the new PR is not number 2, use its real number below and record it.

Read-only checks:

```sh
gh pr view 2 --repo "$R" --json number,state,headRefOid,baseRefName,baseRefOid   # headRefOid = HEAD1, base main
gh pr diff 2 --repo "$R" --name-only                                             # only .../src/main.tsx
```

### 2.3 First run on HEAD1 (read-only while waiting)

```sh
gh run list --repo "$R" --workflow inclusiveci-scan.yml --event pull_request \
  --json databaseId,headSha,status,conclusion,attempt --limit 5                 # RUN1 with headSha = HEAD1
gh run watch RUN1 --repo "$R" --exit-status
gh api repos/$R/actions/runs/RUN1/artifacts \
  --jq '.artifacts[] | {id, name, size_in_bytes, digest, expired}'              # one inclusiveci-evidence with a digest
```

Expected: the **Actions job** `inclusiveci-scan` concludes `success`. The scanner exits 0 for a complete scan even when
HEAD has a new violation; the BLOCK decision is made by the backend from the BASE and HEAD evidence. If the job fails,
stop: the ingester would only report `SCAN_FAILED`, and the failure points at one of the Linux-only gaps in
`../README.md`. The artifact listing also records, for the first time, the real `upload-artifact` v7 digest field.

### 2.4 Ingest RUN1 (**requires explicit authorization**)

The ingester itself writes only to the local backend, but the backend's publisher then creates a GitHub Check, which
is a GitHub write.

```sh
cd <team repository>/Source/tools/ingest
node src/cli.ts ingest --config <config file> --run RUN1
```

Expected stdout: `"status":"ingested"`, `"registration":"created"`, `"uploadedSides":["BASE","HEAD"]`; exit code 0.
Use `ingest --run`, not `poll`, so exactly the intended run is processed.

### 2.5 Verify the Check on HEAD1 (read-only)

The publisher runs every 15 seconds.

```sh
python3 -c 'import uuid; print(uuid.uuid5(uuid.UUID("f5d1af72-93b8-5eba-8b81-fbdc49bbba23"), "1476027539:RUN1"))'   # RUNID1
gh api "repos/$R/commits/$HEAD1/check-runs?check_name=InclusiveCI%20accessibility" \
  --jq '.check_runs[] | {id, head_sha, status, conclusion, external_id, app: .app.slug}'
```

Expected: exactly one Check, `head_sha` = HEAD1, `status` `completed`, `conclusion` `failure` (BLOCK),
`external_id` `inclusiveci:RUNID1:1`. Record its id as CHECK1:

```sh
gh api repos/$R/check-runs/CHECK1 --jq '{id, head_sha, status, conclusion, completed_at}' > /tmp/check1-before.json
```

**Do not continue until CHECK1 exists.** Pushing commit 2 earlier would cancel RUN1 if it is still running
(`cancel-in-progress`), and registering RUN2 marks RUN1's unpublished outbox row `SUPERSEDED`, so HEAD1 would never
get its Check.

### 2.6 Commit 2: restore the accessible name plus a neutral change

```sh
cd "$work/sandbox"
git diff d3c5d7523596dbbf41dfc56f29f725cdb170021b 3bf22cf69354ef137f188f35fcee3fc352c72fab | git apply --index   # restores the aria-label line
printf '%s\n' '/* demo: accessibility-neutral change for the second PR #2 head */' \
  >> Source/examples/component-harness/src/styles.css
git add Source/examples/component-harness/src/styles.css
git "${id[@]}" commit -m "demo: restore payment button accessible name"
HEAD2="$(git rev-parse HEAD)"
git diff --name-only "$M" "$HEAD2"         # only Source/examples/component-harness/src/styles.css
git diff --quiet "$M" "$HEAD2" -- Source/examples/component-harness/src/main.tsx   # main.tsx identical to M
```

The CSS comment keeps the PR's diff against `main` non-empty and does not change anything the scan checks.

### 2.7 Push commit 2 (**requires explicit authorization**)

```sh
git push origin refs/heads/demo-regression-fix:refs/heads/demo-regression-fix     # fast-forward, no --force
```

Then wait for RUN2 as in 2.3 (`headSha` = HEAD2). Expected: the Actions job concludes `success`.

### 2.8 Ingest RUN2 (**requires explicit authorization**)

```sh
node src/cli.ts ingest --config <config file> --run RUN2
```

Expected: `"status":"ingested"`, `"registration":"created"`, both sides uploaded, exit 0. The backend marks RUN1
superseded; RUN1's Check is already published and is not changed.

Optional local negative check (no GitHub write, no registration): `node src/cli.ts ingest --config <config file> --run RUN1`
now reports `rejected` with reason `STALE`, because the PR head is HEAD2.

### 2.9 Verify HEAD2 and that HEAD1 is unchanged (read-only)

```sh
python3 -c 'import uuid; print(uuid.uuid5(uuid.UUID("f5d1af72-93b8-5eba-8b81-fbdc49bbba23"), "1476027539:RUN2"))'   # RUNID2

# HEAD2: one new Check, PASS
gh api "repos/$R/commits/$HEAD2/check-runs?check_name=InclusiveCI%20accessibility" \
  --jq '.check_runs[] | {id, head_sha, status, conclusion, external_id}'
#   expected: one Check, head_sha HEAD2, conclusion success, external_id inclusiveci:RUNID2:1, id != CHECK1

# HEAD1: still exactly CHECK1, still failure, still on HEAD1
gh api "repos/$R/commits/$HEAD1/check-runs?check_name=InclusiveCI%20accessibility" \
  --jq '.check_runs[] | {id, head_sha, conclusion, external_id}'
gh api repos/$R/check-runs/CHECK1 --jq '{id, head_sha, status, conclusion, completed_at}' | diff /tmp/check1-before.json -

# The PR shows the HEAD2 result only
gh pr view 2 --repo "$R" --json headRefOid,statusCheckRollup     # headRefOid = HEAD2; InclusiveCI accessibility SUCCESS
gh pr checks 2 --repo "$R"                                        # InclusiveCI accessibility pass, inclusiveci-scan pass
```

The demo succeeds only if all of these hold: HEAD1 keeps its single `failure` Check, HEAD2 has its own `success`
Check with a different id and external id, and the PR's checks reflect HEAD2. The first result is attached to HEAD1
only and is not reported as HEAD2's result.

Do not merge PR #2 during or after the demo without team approval: merging moves `main` off M, and later runs would
then fail `DOC_MISMATCH` on `scanner.revision` until the configuration is reviewed and updated.

## PR #1 and Check 141165504889

Both are preserved and must not be touched:

- Do not push to `demo-button-name`, and do not close, reopen, edit, comment on, re-run, re-request checks on, or
  merge PR #1.
- Do not ingest any run for PR #1. PR #1's head `d3c5d75` has no workflow, so no scan run exists for it.
- Once `main` moves to M, GitHub recomputes PR #1's merge ref (`refs/pull/1/merge`) to merge `d3c5d75` into M, so it
  will contain M. A push to the base branch does not send a `pull_request` event, so no run starts for PR #1 and
  Check `141165504889` is not affected. Any future push to `demo-button-name` or reopen of PR #1 would start a run
  from that merge ref; this is one more reason to leave PR #1 alone.
- At the end, compare against the records from 2.0:

```sh
gh pr view 1 --repo "$R" --json number,state,headRefName,headRefOid,baseRefName | diff /tmp/pr1-before.json -
gh api repos/$R/check-runs/141165504889 \
  --jq '{id, name, head_sha, status, conclusion, completed_at, external_id}' | diff /tmp/check-141165504889-before.json -
```

Both diffs must be empty.

## Authorization summary

| Step | GitHub write | Authorization |
|---|---|---|
| 1.1 to 1.4 | none (local objects only) | team approval of this plan |
| 1.5 push M to `main` | yes | **requires explicit authorization** |
| `gh auth refresh -s workflow` (only if needed) | credential change | **requires explicit authorization** |
| 2.2 push branch, open PR #2 | yes | **requires explicit authorization** |
| 2.4 ingest RUN1 (publishes Check on HEAD1) | yes, through the backend's GitHub App | **requires explicit authorization** |
| 2.7 push commit 2 | yes | **requires explicit authorization** |
| 2.8 ingest RUN2 (publishes Check on HEAD2) | yes, through the backend's GitHub App | **requires explicit authorization** |
| all `gh api`, `gh pr view`, `gh run`, `git ls-remote` reads | none | read-only |

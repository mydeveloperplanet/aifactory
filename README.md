# AI Factory — M0 skeleton

A CLI that drives an AI implementation workflow inside a disposable git worktree. This
milestone covers only the skeleton: argument validation, worktree lifecycle, `.factory.yml`
parsing and the gate runner. OpenCode, the REPL and the plan/implement/review loops arrive in
later milestones (see `docs/design.md` §12).

## Requirements

- JDK 25
- git 2.30+
- Maven is provided by the wrapper, so Maven does not have to be installed

## Build

```bash
./mvnw test          # unit + real-git integration tests
./mvnw -DskipTests package
```

The executable jar is `target/aifactory-0.0.1-SNAPSHOT.jar`.

## Usage

```bash
alias factory='java -jar target/aifactory-0.0.1-SNAPSHOT.jar'

factory --repo /data/repos/foo                                   # check (default command)
factory --repo /data/repos/foo worktree create --run 7f3a1c      # branch factory/7f3a1c
factory --repo /data/repos/foo setup --run 7f3a1c                # run setup once in the worktree
factory --repo /data/repos/foo gate --run 7f3a1c --attempt 1     # run the gate
factory --repo /data/repos/foo discard 7f3a1c                    # remove worktree and branch
```

Exit codes: `0` success, `1` repository/gate failure, `2` usage error.

`check`, `worktree create` and `discard` operate on the target repository; `gate` and `setup`
run inside the run's worktree, selected by `--run` or `--worktree`.

## `.factory.yml`

Placed at the target repository root. Unknown keys are rejected, so a typo cannot silently
disable the gate.

```yaml
gate: ./mvnw -q verify                 # optional; absent means no gate (a warning is printed)
setup: ./mvnw -q -DskipTests install   # optional, run once per worktree
timeout: 900s                          # optional, default 900s
```

Both commands run through a shell (`sh -c`, or `cmd.exe /c` on Windows). On timeout the whole
process tree is killed.

## Guarantees

- A run gets a sibling worktree `<repo>.factory-<runId>` on branch `factory/<runId>` based on
  the target's current `HEAD`; your checkout is never modified.
- A dirty target working tree is refused before a worktree is created.
- `.factory/` is excluded via `<git-common-dir>/info/exclude`, never via a tracked `.gitignore`.
- Gate logs are written to `docs/factory/<runId>/gate-<n>.log` (part of the run's committed
  record in later milestones); setup logs stay in the uncommitted `.factory/`.
- `discard` only removes worktrees registered with git, and only deletes the run's branch.

## Commits

`CommitService` creates commits with the required trailers and verifies them afterwards:

```
S3: add Project entity and migration

Factory-Run: 7f3a1c
Phase: implement
Step: S3
```

## Note on the run id

`docs/design.md` describes the run id as `<yyyyMMdd-HHmm>-<4 hex>` but every concrete example
uses six hex characters (`factory/7f3a1c`, `foo.factory-7f3a1c`, `docs/factory/7f3a1c`). The
implementation follows the examples: a run id is exactly six lowercase hex characters.

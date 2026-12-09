# AI Factory — M3 implement loop

A CLI that drives an AI implementation workflow inside a disposable git worktree. This
milestone adds the implement loop on top of M0–M2: one prompt per plan step, per-step
commits with trailers, gate execution, bounded fix retries, implementation feedback files,
and steering during live sessions. The review and durability loops arrive in later
milestones (see `docs/design.md` §12).

## Requirements

- JDK 25
- git 2.30+
- OpenCode 2.4.5 on `PATH` (or an attach URL)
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
factory --repo /data/repos/foo run                               # open the plan loop
factory --repo /data/repos/foo run "Add project management"      # ... with an opening request
factory --repo /data/repos/foo worktree create --run 7f3a1c      # branch factory/7f3a1c
factory --repo /data/repos/foo setup --run 7f3a1c                # run setup once in the worktree
factory --repo /data/repos/foo gate --run 7f3a1c --attempt 1     # run the gate
factory --repo /data/repos/foo discard 7f3a1c                    # remove worktree and branch
```

Exit codes: `0` success, `1` repository/gate failure, `2` usage error.

`check`, `worktree create`, `discard` and `run` operate on the target repository; `gate` and
`setup` run inside the run's worktree, selected by `--run` or `--worktree`.

## The plan loop

`run` refuses a dirty target, creates the sibling worktree, starts OpenCode and opens a REPL.
Anything starting with `/` is a command; every other line is feedback (design D6).

```
factory> Add project management with archive support
factory> /start
factory> /show plan
factory> /comment Q1: archive is a status flag, not a soft delete
factory> /approve
```

| Command | Effect |
|---|---|
| *(plain text)* | Feedback for the current gate. While a phase is running it is steered into the live session (`delivery: steer`). |
| `/start` | Accept the interpreted `RunRequest` and begin planning. |
| `/approve [--force]` | Accept the plan or implementation. Plan approval is refused while `## Open questions` is non-empty or an active step has no acceptance criterion (`--force` does not override the plan's open questions). Implementation approval marks the run ready for manual review (M4 review loop comes later). |
| `/comment <text>` | Explicit feedback; drives a plan revision or an implementation fix+gate pass. |
| `/show plan \| request \| log \| brief [n] \| gate [n] \| diff` | Print an artifact. `/show gate` prints the latest gate log; `/show diff` prints the worktree `git diff`. |
| `/status` | One table: run, repo, worktree, branch, phase, step, attempt, request, plan revision, model, updated. |
| `/gate` | Run the configured gate now and record the log. |
| `/pause`, `/resume` | Later milestones; the REPL says so instead of pretending. |
| `/abort` | End the run, leaving the worktree and transcript in place. |
| `/help`, `/quit` | Vocabulary / exit. |

The REPL reads stdin on the calling thread while a worker runs on a virtual thread, so
typing during planning/implementation steers the active session instead of blocking behind
the prompt.

After plan approval the factory runs the implement loop: it prompts the implementer once per
active step (`S1…Sn`), records a step commit with factory trailers, then runs the configured
gate. A red gate feeds the failing output back to the implementer and retries up to
`factory.attempts.implement` times; after the limit the run moves to `FAILED` and leaves the
worktree/logs intact. A green (or skipped/no-gate) result moves the run to
`IMPLEMENT_REVIEW`; `/comment` records feedback and triggers a fix+gate pass, `/approve`
marks the implementation ready for manual review/merge (the M4 reviewer loop is next).

## Artifacts

Committed under `docs/factory/<runId>/`:

| File | Contents |
|---|---|
| `request.md` | Verbatim request, any correction, and the planner's interpretation. |
| `plan.md` | The anchored plan (`S1…Sn`, acceptance criteria, open questions, assumptions). |
| `feedback/plan-<n>.md` | The feedback that drove plan revision `n`. |
| `feedback/implement-<n>.md` / `feedback/implement-gate-<n>.md` | Implementation review feedback or gate-failure feedback used for a fix pass. |
| `gate-<n>.log` | Gate command, exit code, duration and tail output for attempt `n`. |

Uncommitted under `.factory/`:

| File | Contents |
|---|---|
| `state.json` | Atomic snapshot of run id, paths, phase, step, attempts, request, revision, sessions and feedback counts. |
| `transcript.log` | Append-only human transcript (`/show log`). |
| `briefs/` | The exact prompt sent to the planner for each intake/plan/revision. |
| `opencode.json` | The planner/implementer/reviewer agent profiles passed to OpenCode. |
| `xdg/`, `permissions.log`, `opencode-serve.log` | OpenCode data/state/cache and local audit logs. |

Nothing is written to `$HOME`; OpenCode's XDG directories are pinned under the worktree.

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
- Planning never renumbers steps: a revision may add steps or mark one `~~S4~~ (dropped)`, but
  a missing id is a format error and the old plan is kept.
- The engine, not the model, decides transitions: the planner only produces text, and the
  factory parses and gates it.

## Commits

Commits use descriptive subjects and required trailers:

```
S1: Project entity and migration

Factory-Run: 7f3a1c
Phase: implement
Step: S1
```

Plan/intake commits use `request: ...`, `plan: initial`, `plan: revision <n>`.
Gate/fix records use `gate: attempt <n>` and `fix: gate attempt <n>`.

`CommitService` verifies trailers after commit. For M3 the factory owns step commits
(deterministic/safe): after each implementer prompt it records the step commit with
trailers (including an explicit empty commit when a step produces no file changes) so
step boundaries remain auditable and resumable.

## OpenCode notes

OpenCode 2.4.5 is pinned: `OpenCodeSessionGateway` verifies the server version at startup.
Profiles live in `config/AgentProfiles.java` and are written to `.factory/opencode.json`
(passed via `OPENCODE_CONFIG`; `OPENCODE_CONFIG_CONTENT` is also set). The planner is
read-only; the implementer and reviewer are defined for later milestones.

Set `factory.opencode.attach-url` (and `OPENCODE_PASSWORD`) to attach to an existing server
instead of spawning one.

## Note on the run id

`docs/design.md` describes the run id as `<yyyyMMdd-HHmm>-<4 hex>` but every concrete example
uses six hex characters (`factory/7f3a1c`, `foo.factory-7f3a1c`, `docs/factory/7f3a1c`). The
implementation follows the examples: a run id is exactly six lowercase hex characters.

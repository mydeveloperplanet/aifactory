# AI Factory — M2 plan loop

A CLI that drives an AI implementation workflow inside a disposable git worktree. This
milestone adds the interactive plan loop on top of the M0/M1 skeleton: intake, an anchored
`plan.md`, `/approve`/`/comment`, the open-questions gate, commits and `state.json`. The
implement, review and durability loops arrive in later milestones (see `docs/design.md` §12).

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
| `/approve [--force]` | Accept the plan. Refused while `## Open questions` is non-empty or an active step has no acceptance criterion (`--force` does not override the plan's open questions). |
| `/comment <text>` | Explicit feedback; drives a plan revision with stable step ids. |
| `/show plan \| request \| log \| brief [n]` | Print an artifact. Without `n`, `/show brief` prints the latest brief. |
| `/status` | One table: run, repo, worktree, branch, phase, request, plan revision, model, updated. |
| `/gate`, `/pause`, `/resume` | Later milestones; the REPL says so instead of pretending. |
| `/abort` | End the run, leaving the worktree and transcript in place. |
| `/help`, `/quit` | Vocabulary / exit. |

The REPL reads stdin on the calling thread while the planner runs on a virtual thread, so
typing during planning steers the session instead of blocking behind the prompt. The run
stops in `IMPLEMENTING` after approval; M3 starts the implementation loop from there.

## Artifacts

Committed under `docs/factory/<runId>/`:

| File | Contents |
|---|---|
| `request.md` | Verbatim request, any correction, and the planner's interpretation. |
| `plan.md` | The anchored plan (`S1…Sn`, acceptance criteria, open questions, assumptions). |
| `feedback/plan-<n>.md` | The feedback that drove revision `n`. |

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

Plan-loop commits use the initial-request subjects and the required trailers:

```
request: Add project management

Factory-Run: 7f3a1c
Phase: intake
Step: request
```

```
plan: initial
plan: revision 1
```

`CommitService` verifies the trailers afterwards and allows the empty commits used by request
and plan artifacts.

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

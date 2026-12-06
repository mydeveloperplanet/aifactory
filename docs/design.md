# AI Factory — Design

A small, single-user, local tool that turns a Markdown specification into a reviewed implementation, by driving **OpenCode 2.4.5** (running as a server) through a human-gated loop:

```
spec ──▶ plan ──▶ (you approve / comment) ──▶ implement ──▶ (you approve / comment)
                                                        ──▶ review ──▶ (you approve / comment) ──▶ done
```

Status: agreed design, nothing implemented yet.
Input requirements: [`notes/initial-features.md`](../notes/initial-features.md).
Superseded constraint: Spring AI (see [ADR-0001](adr/0001-drop-spring-ai.md)).
API contract: [`docs/opencode-openapi-2.4.5.json`](opencode-openapi-2.4.5.json) (OpenAPI 3.1.0, 166 paths, captured from a live `opencode serve`).

---

## 1. Decisions

Every decision below was settled deliberately; the rationale matters more than the choice.

| # | Decision | Why |
|---|---|---|
| D1 | Spring Boot 4.2.0, Java 25, Maven. **No Spring AI.** | The orchestrator needs no LLM of its own (D5). Spring AI's only role would have been a model provider layer we no longer have. |
| D2 | OpenCode 2.4.5 runs as a **server spawned and owned by the factory** (`opencode serve`, ephemeral port, generated password, killed on exit). `--server <url>` attaches instead. | Guarantees the running server *is* 2.4.5, keeps factory sessions out of your interactive session list, clean shutdown. |
| D3 | Hand-written thin typed client for the ~12 endpoints used. No code generation. | "Best integration" means knowing the contract and precision on failure modes, not owning 500 generated classes for 7% of a 166-path API. |
| D4 | The state machine is **plain Java**. No LLM in control flow, no LLM decides transitions, gating or consent. | A hallucinating model may waste a turn; it must never corrupt a run or approve on your behalf. |
| D5 | No separate "brain" LLM. The free-form initial request is the **planner session's first prompt**. | OpenCode is already an LLM with file tools — better at parsing than a generic completion call, and it spends no extra quota. |
| D6 | Consent is **mechanical**: reserved `/`-commands. Any other text is feedback. | "Looks good, but change X" must never be read as approval. |
| D7 | One **git worktree per run**, sibling of the target repo. All changes and artifacts live inside it. | Your checkout is untouched; the worktree shares the object DB, so `git merge factory/<runId>` works immediately in your repo. |
| D8 | Nothing is written to `$HOME` by the factory; the spawned server gets `XDG_DATA_HOME` pinned inside the run. | Q35. Self-contained runs, trivially discardable. |
| D9 | One OpenCode **session per phase**; fix iterations continue within the phase's session. Reviewer gets a **fresh session every pass**. | Disk is the source of truth; a 3-hour agent session compacts away its own plan. A fresh reviewer cannot grade its own homework. |
| D10 | Worker roles are **agent profiles owned by the factory**, injected via `OPENCODE_CONFIG_CONTENT` at server spawn. | Tool restrictions are the real safety mechanism: a planner that cannot write, a reviewer that cannot edit. Nothing of the factory ends up in the target repo's history. |
| D11 | Model/provider is **config read from `/api/model`**. A `429` is a **first-class pause**, honouring `retryAfterMs`. | Free `opencode/*` models are rate-limited with ~14 h retry windows. Losing a run to quota would make the tool useless. |
| D12 | Gate command comes from **`.factory.yml`** in the target repo; absent → no gate, said loudly. | `./mvnw verify` ≠ `npm test`. The gate travels with the repo and is reviewable in a PR. |
| D13 | Plans are **anchored**: stable step ids `S1…Sn` with acceptance criteria, plus a blocking `## Open questions` section. | An addressable plan makes review findings and commits checkable; prose plans get rubber-stamped. |
| D14 | Implement runs **one prompt per step**, committing per step with trailers. Gate runs at **phase end** and on demand. | Attribution, resumability at a step boundary, and `git log` that reads like the plan — without paying `verify` ten times. |
| D15 | Reviews produce **addressable findings** `F1…Fn` with severity; `/approve` is refused while a `blocker` is open. | Distinguishes "the agent holds the run hostage over a nitpick" from "you were told". |
| D16 | The REPL is **non-blocking**; text typed during a phase is **steered** into the live session (`delivery: steer`). | Mid-flight correction without discarding an hour of work. |
| D17 | Atomic **`state.json` snapshot** per transition; `factory resume <runId>`. | A 14-hour quota pause cannot require the process to stay alive. |

---

## 2. Architecture

```
┌──────────────────────────────┐
│  factory (Spring Boot jar)   │
│                              │
│  cli/        REPL + parser   │  stdin: /approve /comment /show /status /gate /pause /abort
│  engine/     RunEngine       │  state machine, gates, retries, resume
│  opencode/   OpenCodeClient  │  RestClient (JSON) + SSE reader (/api/event)
│               ServerProcess  │  spawns `opencode serve`, owns the password
│  git/        WorktreeManager │  worktree add/remove, commits, diff
│  gate/       GateRunner      │  runs `.factory.yml` gate, captures exit + tail
└──────────────┬───────────────┘
               │ HTTP + SSE (basic auth, per-request directory)
               ▼
     opencode serve 2.4.5  ──▶  sessions (planner / implementer / reviewer)
               │                    │
               │                    └──▶ model provider (opencode/*, configurable)
               ▼
        worktree: /data/repos/foo.factory-<runId>
```

**Layers are strictly one-way:** `cli → engine → {opencode, git, gate}`. The client never decides anything; the engine never talks HTTP directly.

### 2.1 Packages

```
com.mydeveloperplanet.aifactory
├── AifactoryApplication            @SpringBootApplication, CommandLineRunner → Repl.start()
├── cli/        Repl, CommandParser, Command, Renderer, StatusTable
├── engine/     RunEngine, PhaseExecutor, FeedbackRouter, RunState, ResumeService
├── domain/     Run, Phase, Step, Finding, Severity, GateResult, PhaseOutcome, RunRequest
├── opencode/   OpenCodeClient, OpenCodeProperties, SseReader, ServerProcess, dto/ (records)
├── git/        WorktreeManager, CommitService, DiffService
├── gate/       GateRunner, GateConfig (.factory.yml)
└── config/     FactoryProperties, AgentProfiles
```

`domain` is dependency-free (records + sealed interfaces) so the state machine is unit-testable without Spring.

---

## 3. Run lifecycle

```mermaid
stateDiagram-v2
    [*] --> Intake
    Intake --> Planning: /start
    Intake --> Intake: text = correction
    Planning --> PlanReview
    PlanReview --> Planning: comments (plan-<n>.md)
    PlanReview --> Implementing: /approve
    Implementing --> Gate: last step done
    Gate --> Implementing: red, attempt < N
    Gate --> ImplementReview: green
    Gate --> Failed: red, attempt = N
    ImplementReview --> Fixing: comments
    Fixing --> Gate
    ImplementReview --> Reviewing: /approve
    Reviewing --> ReviewReview
    ReviewReview --> Fixing: comments / open blocker blocks /approve
    ReviewReview --> Done: /approve
    Planning --> Paused: 429 / server down
    Implementing --> Paused: 429 / server down
    Reviewing --> Paused: 429 / server down
    Paused --> Planning: /resume
    Paused --> Implementing: /resume
    Paused --> Reviewing: /resume
    Failed --> [*]
    Done --> [*]
```

| Phase | Worker | Session | Output artifact |
|---|---|---|---|
| `Intake` | planner | `plan` | `request.md` (+ interpreted `RunRequest`) |
| `Planning` | planner | `plan` | `plan.md` |
| `Implementing` | implementer | `implement` | commits `S1…Sn`, `gate-<n>.log` |
| `Fixing` | implementer | `implement` (resumed) | fix commits |
| `Reviewing` | reviewer | **fresh** `review-<n>` | `review-<n>.md` |

Feedback you give at a gate is written to `docs/factory/<runId>/feedback/<phase>-<n>.md`, **committed**, and forwarded verbatim into the next prompt of the relevant session.

---

## 4. Worktree and artifacts

```
/data/repos/foo                         # your checkout — never touched
/data/repos/foo.factory-7f3a1c          # the run's worktree, branch factory/7f3a1c
├── docs/factory/7f3a1c/                # COMMITTED — the run's public record
│   ├── request.md                      # your verbatim request + interpreted RunRequest
│   ├── plan.md                         # anchored plan (S1…Sn, open questions)
│   ├── review-1.md, review-2.md        # findings F1…Fn + gate evidence
│   ├── feedback/
│   │   ├── plan-1.md, plan-2.md        # your comments per iteration
│   │   ├── implement-1.md
│   │   └── review-1.md
│   └── gate-1.log, gate-2.log          # command, exit code, last 50 lines
└── .factory/                           # NOT committed (repo .git/info/exclude)
    ├── state.json                      # atomic snapshot, D17
    ├── events.ndjson                   # raw SSE, append-only
    ├── briefs/plan-1.md, …             # exactly what was sent to the worker
    └── xdg/                            # XDG_DATA_HOME for the spawned server
```

* **runId**: `<yyyyMMdd-HHmm>-<4 hex>`, e.g. `7f3a1c` in branch `factory/7f3a1c`.
* **Branch base**: the target repo's current `HEAD`; the factory **refuses a dirty tree**.
* **`.factory/`** is excluded by appending to `<repo>/.git/info/exclude` — never by editing a tracked `.gitignore`, and never in `$HOME`.
* **End state**: factory exits leaving branch and worktree in place and prints:
  ```
  git merge factory/7f3a1c            # from /data/repos/foo
  git worktree remove /data/repos/foo.factory-7f3a1c   # or: factory discard 7f3a1c
  ```
  The factory never pushes, never merges, never deletes without an explicit command.

### 4.1 Commits

```
S3: add Project entity and migration

Factory-Run: 7f3a1c
Phase: implement
Step: S3
```

Trailers are asserted by `CommitService` before the factory accepts a step as done — a step without its commit is a step that did not happen.

---

## 5. The plan artifact

`plan.md` is human-readable Markdown (requirement: "the AI factory should create a plan in a markdown file") **and** machine-anchorable:

```markdown
# Plan: Add project management to the portal

## Open questions
- Q1: should archive be soft-delete or a status flag?

## Steps
### S1 — Project entity and migration
- Acceptance: `Project` entity, Flyway migration `V12__project.sql`, repository test green
- Files: `src/main/java/…/project/`, `src/main/resources/db/migration/`

### S2 — REST endpoints
- Acceptance: `POST/GET/PUT/DELETE /api/projects` with bean validation and 404 semantics
- Files: `src/main/java/…/project/web/`

## Assumptions
- single tenant
```

* **`/approve` is refused while `## Open questions` is non-empty** — the planner must surface ambiguity instead of silently assuming it. Answering the questions is normal `/comment` feedback and drives a plan revision.
* Step ids are never renumbered across revisions; a dropped step is marked `~~S4~~ (dropped)`.
* A plan revision rewrites `plan.md` and appends `feedback/plan-<n>.md`; the factory commits `plan: revision <n>`.

---

## 6. The review artifact

```markdown
# Review 2

## Verdict
2 blockers, 1 major, 3 minor — 9 of 11 acceptance criteria met.

## Findings
### F1 [blocker] (S3) — migration is not idempotent
`V12__project.sql` fails on re-run; `CREATE TABLE` lacks `IF NOT EXISTS`. …

### F2 [major] (S6) — 404 returns 200 with empty body
…

### F3 [minor] (S2) — naming: `ProjectDto` vs `ProjectResponse`
…

## Gate
./mvnw -q verify → exit 0 (see docs/factory/7f3a1c/gate-2.log)
```

* `/comment F2: use a ProblemDetail response` targets one finding.
* `/approve` is refused while any `[blocker]` is open; `/approve --force` is allowed and recorded in `state.json` and the transcript.
* The reviewer is fed: **the diff** (`/api/session/{id}/diff`, D3), `plan.md`, the spec, and the raw gate output. It is **not** fed the implementer's message history — that would hand it the implementer's rationalisations.

---

## 7. Command vocabulary

Anything starting with `/` is a command; **all other text is feedback** (D6).

| Command | Effect |
|---|---|
| *(plain text)* | Feedback for the current gate. While a phase is **running**: steered into the live session (`delivery: steer`). |
| `/start` | Accept the interpreted `RunRequest`; begin planning. |
| `/approve [--force]` | Accept the current artifact. Refused if open questions (plan) or open blockers (review) exist. |
| `/comment [Fx:] <text>` | Explicit form of plain-text feedback; `Fx:` scopes it to a finding. |
| `/show plan \| diff \| review \| gate \| request \| log \| brief [n]` | Print an artifact, paged. |
| `/status` | One table: run id, repo, worktree, branch, phase, step, attempts (implement 2/3, review 2/3), gate result, model per phase, quota pause ETA, elapsed. |
| `/gate` | Run the gate now and print the result. |
| `/pause` / `/resume` | Suspend / continue. `/resume` also clears a quota pause early (at your risk). |
| `/abort` | End the run; worktree and transcript are left intact. |
| `/help` | The vocabulary above. |
| `/quit` | Exit; a running phase is paused, not killed. |

`/status` during a quota pause:

```
run 7f3a1c   repo /data/repos/foo   branch factory/7f3a1c
phase  IMPLEMENTING (step S4 of 11)   attempts 1/3   gate n/a
model  plan opencode/big-pickle  implement opencode/big-pickle  review opencode/big-pickle
quota  PAUSED — provider rate_limit, resume in 13h 52m (auto)
```

---

## 8. OpenCode integration

### 8.1 Server

* Spawn: `opencode serve --hostname 127.0.0.1 --port 0` with
  `XDG_DATA_HOME=<worktree>/.factory/xdg`,
  `OPENCODE_CONFIG_CONTENT=<agent profiles + provider policy>`.
* The port is read from stdout (`server listening on http://…`); the password from the
  `server password <token>` line and used as **basic auth** (`opencode:<password>`).
* Attach mode: `--server http://127.0.0.1:4096` (+ `OPENCODE_PASSWORD` if set).
* Version is checked against `/api/info`; anything but `2.4.5` is refused (D2).

### 8.2 Endpoints used

All paths verified against `docs/opencode-openapi-2.4.5.json`. The **spec is the truth**, not the SDK's shapes.

| Purpose | Endpoint |
|---|---|
| Version/health | `GET /api/info` |
| Model catalogue | `GET /api/model`, `GET /api/model/default` |
| Create session | `POST /api/session` — body `{agent?, model?, location:{directory}}` |
| Send prompt (async-admitted) | `POST /api/session/{id}/prompt` — `{prompt:{text}, delivery:"steer"\|"queue"}` |
| Wait for idle | `POST /api/experimental/session/{id}/wait` |
| Interrupt | `POST /api/session/{id}/interrupt` |
| Message history | `GET /api/session/{id}/context`, `GET /api/session/{id}/message` |
| Working diff | `GET /api/session/{id}/diff` |
| Permission requests | `GET /api/session/{id}/permission`, `POST /api/session/{id}/permission/{requestID}/reply` `{reply:"once"\|"always"\|"reject"}` |
| Event stream (SSE) | `GET /api/event` |
| Stateless generation (unused by default, D5) | `POST /api/experimental/generate/text` |

Directory scoping: pass `location.directory` on `POST` bodies and the `directory` query parameter on `GET`s. (The v2 JS client rewrites these into `location[directory]` / `x-opencode-directory`; the spec shows which form each route accepts — verify per route, do not assume.)

### 8.3 Agent profiles (D10)

Injected at spawn via `OPENCODE_CONFIG_CONTENT`; never written into the target repo.

| Agent | Tools | Job |
|---|---|---|
| `planner` | read-only (read, glob, grep, webfetch off) | interpret request, produce anchored plan; never edits |
| `implementer` | read + edit + shell | implement steps, commit per step |
| `reviewer` | read-only + gate output | judge diff against plan and spec |

### 8.4 Permissions (Q10)

`permission.v2.asked` events are handled by the factory, not by you:

1. Resolve every requested `resources[]` path against the worktree root.
2. All inside → reply `always` (logged to `.factory/permissions.log`).
3. Any outside (home, main checkout, network) → **deny**, print the request, and block the run
   until you explicitly allow it.

The worktree is the security boundary, not a convention; the blanket `--auto` flag is never used.

### 8.5 Errors and quota (D11)

Errors are discriminated by `_tag` (`ProviderRequestError`, `ServiceUnavailableError`, `UnauthorizedError`, …).

```json
{"_tag":"ProviderRequestError","providerID":"opencode","reason":"rate_limit",
 "message":"Free usage limit reached…","status":429,"retryAfterMs":50417000}
```

| Condition | Factory behaviour |
|---|---|
| `reason: rate_limit` (429) | `PAUSED`, wake at `now + retryAfterMs`, snapshot state, keep the session warm |
| server unreachable | reconnect with backoff (max 5 min), same pause path |
| provider 5xx / 502 | bounded retry (3) within the phase, then pause and report |
| other 4xx | fail the phase, keep the worktree, print the typed error |

---

## 9. Gate

`.factory.yml` at the target repo root:

```yaml
gate: ./mvnw -q verify      # optional; absent → no gate, warning printed
setup: ./mvnw -q -DskipTests install   # optional, run once per worktree
timeout: 900s
```

* Runs in the worktree with a captured exit code, duration and the last 50 lines to `gate-<n>.log`.
* Red gate → the failing output is fed to the implementer as feedback; up to **3 attempts** (configurable) per phase, then `FAILED` with everything on disk.
* The reviewer always sees the raw gate output, whether green or red.

---

## 10. `pom.xml` delta

```xml
<properties>
  <java.version>25</java.version>
</properties>

<dependencies>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-web</artifactId>   <!-- RestClient, SSE, Jackson -->
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-validation</artifactId>
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-test</artifactId>
    <scope>test</scope>
  </dependency>
</dependencies>
```

* No `spring-ai-*` dependency (ADR-0001). No database, no web UI, no auth (D1, Q3).
* Boot 4.2.0 → Spring Framework 7.1, Jackson 3 (`tools.jackson.*`) — confirm the serializer
  package at implementation time; do not assume Jackson 2 imports.
* The REPL needs no extra dependency: stdin is a `BufferedReader`, output goes to the terminal.

### 10.1 Configuration (`application.yml`)

```yaml
factory:
  opencode:
    executable: opencode          # PATH-resolved; version pinned to 2.4.5
    attach-url:                   # empty → spawn and own a server
  models:
    plan: opencode/big-pickle
    implement: opencode/big-pickle
    review: opencode/big-pickle
  attempts:
    implement: 3
    review: 3
  gate-timeout: 900s
```

---

## 11. Testing

| Level | What |
|---|---|
| Unit, no Spring | `RunEngine` transitions (every arrow in §3), `CommandParser`, plan/review Markdown parsing, `_tag` error mapping, gate output parsing |
| Contract | `OpenCodeClient` against a stub server built from the recorded examples in `docs/opencode-openapi-2.4.5.json`; asserts we never send an undocumented field |
| SSE | Replay a recorded `events.ndjson`; assert out-of-order and duplicate events are tolerated |
| Worktree | Real `git` in a temp dir: create, commit with trailers, dirty-tree refusal, discard |
| Live smoke | `scripts/smoke.sh` — real server, one trivial spec, one trivial plan; skipped unless quota is available |

The state machine is pure, so the whole approval logic is testable without any model — that is the point of D4.

---

## 12. Build order

| Milestone | Outcome |
|---|---|
| **M0 — Skeleton** | Boot app, `--repo` validation, worktree create/discard, `.factory.yml` parsing, gate runner. No OpenCode yet. |
| **M1 — Client** | Spawn/attach, auth, `/api/info` version check, session create, prompt, wait, SSE reader, permission handling, `_tag` → exception mapping. Proven by a scripted "hello world" prompt in a temp repo. |
| **M2 — Plan loop** | Intake, anchored plan, `/approve`/`/comment`, open-questions gate, commits, `state.json`, `/status`, `/show`. |
| **M3 — Implement loop** | Per-step prompts and commits, gate, bounded retries, feedback files, steer. |
| **M4 — Review loop** | Fresh reviewer, diff + gate evidence, findings with severity, fix loop, blocker refusal, `/approve --force`. |
| **M5 — Durability** | Quota pause and auto-resume, `factory resume <runId>`, `XDG_DATA_HOME` pinning, discard/cleanup. |

---

## 13. Open spikes

1. **GitHub Copilot as a provider.** Copilot OAuth is stored (`opencode auth list`) but the
   provider is not enabled or exposed by `serve` on this machine; enabling it via
   `OPENCODE_CONFIG_CONTENT` added no models. If it works, the free-tier quota problem (D11)
   disappears for you. Verify before M1 ships anything users depend on.
2. **`XDG_DATA_HOME` honoured by `opencode serve`.** `opencode debug paths` reports
   `~/.local/share/opencode` today. If it is ignored, the spawned server writes to `$HOME`
   and D8 needs a fallback (e.g. a per-run `HOME`).
3. **`delivery: "steer"` semantics** when a session is between steps rather than mid-stream.
4. **Exact SSE event names** for this build (`permission.v2.asked`, session/message lifecycle):
   read them from the spec, then confirm against a recorded stream.

---

## 14. Explicitly not in scope

* Multiple concurrent runs, queues, or multiple users (Q3).
* A web UI, an HTTP API, or authentication for the factory itself.
* Postgres persistence, run history, or analytics (D17 is one JSON file).
* Auto-push, auto-merge, or PR creation; the factory stops at a branch you can review.
* Dependency installation, network policy, or container isolation beyond the worktree boundary.
* Any LLM deciding whether you approved (D6), which phase comes next (D4), or whether the gate passed (D12).

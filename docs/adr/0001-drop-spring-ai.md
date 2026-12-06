# ADR-0001 — Drop Spring AI from the orchestrator

* Status: **Accepted**
* Date: 2026-12-06
* Supersedes: constraint #2 of [`notes/initial-features.md`](../../notes/initial-features.md) ("Spring AI must be used for creating the orchestrator of the factory")
* Related: [`docs/design.md`](../design.md)

## Context

The original constraint asked for two AI stacks in one tool: Spring AI for the orchestrator and OpenCode 2.4.5 as a server. The design work established what each would actually contribute.

**OpenCode owns everything the orchestrator needs from a model:**

* it is the agent runtime — sessions, tools, file edits, shell, permissions, diffs, interrupts;
* it owns model access — `opencode/*` models are usable only *inside* OpenCode; free-tier models return `403` to external clients;
* it exposes a documented OpenAPI 3.1.0 surface (166 paths) at `GET /openapi.json`, including a stateless one-shot generation endpoint (`POST /api/experimental/generate/text`).

**Spring AI would have contributed one thing:** an LLM binding for three narrow text jobs — parsing a request, rewriting feedback, composing briefs. It has no OpenCode adapter, no agent runtime, and no state machine.

**The blocking fact:** no free model endpoint existed for a separate JVM. `opencode serve` exposes no `/v1/chat/completions` (405), `OPENCODE_API_KEY` was unset, only free-tier models were reachable from OpenCode itself, and they were already rate-limited (`429`, ≈14 h). Ollama was installed but not serving. Every option for a Spring AI `ChatModel` required either a paid key, a VPN-only endpoint, or bolting on a local model server.

Even with a model available, the three jobs compete for the *same* quota as the workers, and a separate model is a *worse* parser than the planner session, which has file tools and the repo in front of it.

## Decision

Do not use Spring AI. Use:

* **Spring Boot 4.2.0** (constraint #1 stands) for the process, config and DI;
* a **hand-written thin OpenCode client** (`RestClient` + SSE) for the 12 endpoints actually used, with the OpenAPI spec pinned in the repo as the contract;
* a **plain Java state machine** for orchestration, with no LLM in control flow;
* **OpenCode sessions** for every model interaction, including interpreting the initial free-form request as the planner's first prompt.

## Consequences

**Positive**

* One model access path, one credential, one quota — no second provider to configure or pay for.
* No LLM in control flow: consent, phase transitions and gating are code, therefore testable without a model.
* The integration surface is 12 endpoints we understand, not 500 generated classes.
* Smaller dependency graph; no version-pairing obligation between Spring AI and Boot.

**Negative / accepted risks**

* We own the client: OpenCode API changes require manual work. Mitigated by pinning 2.4.5, committing its spec, and a contract test that fails on undocumented fields.
* Free-tier quota is a real operational constraint: `429` is handled as a first-class pause (`retryAfterMs`), and `factory resume` exists because a pause can outlive the process.
* We lose Spring AI's structured output. Mitigated by plan/review formats being parsed by our own tests, and by `## Open questions` forcing ambiguity to the surface instead of into a JSON schema.

**Reversal cost**

Low. If a second LLM consumer appears (summarising runs, triaging feedback), Spring AI's OpenAI-compatible starter can be added behind the same `engine` boundary without touching the state machine. The pinned spec and the `opencode` package stay as they are.

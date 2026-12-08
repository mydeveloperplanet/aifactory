package com.mydeveloperplanet.aifactory.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.config.AgentProfiles;
import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunRequest;
import com.mydeveloperplanet.aifactory.domain.Step;
import com.mydeveloperplanet.aifactory.git.CommitService;
import com.mydeveloperplanet.aifactory.opencode.SessionGateway;
import tools.jackson.databind.ObjectMapper;

/**
 * The M2 state machine: intake and the plan loop. All transitions are plain Java (D4);
 * the model only produces text, and the engine decides what that text is allowed to
 * change.
 */
public final class RunEngine implements AutoCloseable {

	public static final Duration DEFAULT_PROMPT_TIMEOUT = Duration.ofMinutes(30);

	private final Object lock = new Object();

	private final RunStateStore store;

	private final SessionGateway sessions;

	private final CommitService commits;

	private final FactoryProperties properties;

	private final PhaseScheduler scheduler;

	private final EngineEvents events;

	private final RunTranscript transcript;

	private final Duration promptTimeout;

	private final ObjectMapper mapper = new ObjectMapper();

	private RunState state;

	private volatile Plan plan;

	private volatile boolean busy;

	private volatile boolean closed;

	private String rawRequest;

	public RunEngine(RunState initialState, RunStateStore store, SessionGateway sessions, CommitService commits,
			FactoryProperties properties, PhaseScheduler scheduler, EngineEvents events, RunTranscript transcript) {
		this(initialState, store, sessions, commits, properties, scheduler, events, transcript, DEFAULT_PROMPT_TIMEOUT);
	}

	public RunEngine(RunState initialState, RunStateStore store, SessionGateway sessions, CommitService commits,
			FactoryProperties properties, PhaseScheduler scheduler, EngineEvents events, RunTranscript transcript,
			Duration promptTimeout) {
		this.state = Objects.requireNonNull(initialState, "initialState");
		this.store = Objects.requireNonNull(store, "store");
		this.sessions = Objects.requireNonNull(sessions, "sessions");
		this.commits = Objects.requireNonNull(commits, "commits");
		this.properties = Objects.requireNonNull(properties, "properties");
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.events = Objects.requireNonNull(events, "events");
		this.transcript = Objects.requireNonNull(transcript, "transcript");
		this.promptTimeout = promptTimeout;
		this.store.save(this.state);
	}

	public Run run() {
		return state().run();
	}

	public RunState state() {
		synchronized (this.lock) {
			return this.state;
		}
	}

	public Optional<Plan> plan() {
		return Optional.ofNullable(this.plan);
	}

	public boolean busy() {
		return this.busy;
	}

	/** A free-form line typed before {@code /start}: the initial request, or a correction. */
	public void request(String text) {
		String clean = (text == null) ? "" : text.strip();
		if (clean.isEmpty()) {
			return;
		}
		transcript.append("you", clean);
		RunState current = state();
		if (current.phase() != Phase.INTAKE) {
			feedback(clean);
			return;
		}
		if (this.busy) {
			steer(clean);
			return;
		}
		if (current.request().isPresent()) {
			interpret(clean, true);
		}
		else {
			this.rawRequest = clean;
			interpret(clean, false);
		}
	}

	/** Plain text or {@code /comment}: feedback for the current gate. */
	public void feedback(String text) {
		String clean = (text == null) ? "" : text.strip();
		if (clean.isEmpty()) {
			return;
		}
		transcript.append("you", clean);
		RunState current = state();
		if (this.busy) {
			steer(clean);
			return;
		}
		switch (current.phase()) {
			case INTAKE -> {
				if (current.request().isPresent()) {
					interpret(clean, true);
				}
				else {
					this.rawRequest = clean;
					interpret(clean, false);
				}
			}
			case PLAN_REVIEW -> revise(clean);
			case PLANNING -> steer(clean);
			default -> this.events.warn("feedback for " + current.phase().name().toLowerCase(Locale.ROOT)
					+ " is not handled by this milestone (M2 stops after the plan)");
		}
	}

	public void start() {
		RunState current = state();
		if (this.busy) {
			this.events.warn("the planner is still running; steer it with plain text");
			return;
		}
		if (current.phase() != Phase.INTAKE) {
			this.events.warn("/start is only valid during intake (phase is " + current.phase().name() + ")");
			return;
		}
		if (current.request().isEmpty()) {
			this.events.warn("no interpreted request yet; describe the work first");
			return;
		}
		RunRequest request = current.request().orElseThrow();
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.PLANNING);
			persist();
		}
		beginPlanning(null, request, null, null, 0);
	}

	public void approve(boolean force) {
		RunState current = state();
		if (this.busy) {
			this.events.warn("the planner is still running; wait for the plan to settle");
			return;
		}
		if (current.phase() != Phase.PLAN_REVIEW) {
			this.events.warn("/approve is only valid when the plan is awaiting review (phase is "
					+ current.phase().name() + ")");
			return;
		}
		Plan currentPlan = this.plan;
		if (currentPlan == null) {
			this.events.warn("no plan is available to approve");
			return;
		}
		if (!currentPlan.openQuestions().isEmpty()) {
			this.events.warn("/approve refused: the plan still has " + currentPlan.openQuestions().size()
					+ " open question(s). Answer them with /comment (the planner will revise the plan).");
			if (force) {
				this.events
					.warn("--force only overrides open review blockers (M4); it cannot override the plan's open questions.");
			}
			currentPlan.openQuestions().forEach((question) -> this.events.warn("  " + question));
			return;
		}
		List<Step> missing = currentPlan.activeSteps().stream().filter((step) -> !step.hasAcceptance()).toList();
		if (!missing.isEmpty()) {
			this.events.warn("/approve refused: steps without acceptance criteria: "
					+ String.join(", ", missing.stream().map(Step::id).toList()));
			return;
		}
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.IMPLEMENTING);
			persist();
		}
		this.transcript.append("engine", "plan approved");
		this.events.info("plan approved. Implementation starts in milestone M3; this run stops here.");
	}

	/** D16: steer text into the live planner session without waiting for it to finish. */
	public void steer(String text) {
		String clean = (text == null) ? "" : text.strip();
		if (clean.isEmpty()) {
			return;
		}
		Optional<String> session = state().session(RunState.PLANNER_SESSION);
		if (session.isEmpty()) {
			this.events.warn("no live planner session yet; text was not sent");
			return;
		}
		this.sessions.steer(session.get(), clean);
		this.transcript.append("engine", "steered: " + clean);
		this.events.info("steered into the live planner session");
	}

	public void abort() {
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.FAILED);
			persist();
		}
		this.transcript.append("engine", "run aborted");
		this.events.warn("run aborted; the worktree and transcript are left in place");
	}

	private void interpret(String text, boolean correction) {
		RunState snapshot = state();
		if (snapshot.phase() != Phase.INTAKE) {
			this.events.warn("intake is closed (phase is " + snapshot.phase().name() + ")");
			return;
		}
		this.busy = true;
		this.scheduler.submit(() -> {
			String originalRequest = null;
			boolean captured = false;
			boolean committed = false;
			try {
				originalRequest = readArtifactOrNull("request.md");
				captured = true;
				String session = plannerSession();
				String prompt = correction ? PromptLibrary.reinterpret(this.rawRequest == null ? text : this.rawRequest, text)
						: PromptLibrary.interpret(text);
				int iteration = state().feedbackCount("intake") + 1;
				writeBrief("intake-" + iteration, prompt);
				String reply = this.sessions.prompt(session, prompt, this.promptTimeout);
				RunRequest request = PromptLibrary.parseInterpretation(reply, this.mapper);
				String original = (this.rawRequest == null) ? text : this.rawRequest;
				writeRequest(request, original, correction ? text : null);
				commit("request: " + request.title(), Phase.INTAKE, "request");
				committed = true;
				synchronized (this.lock) {
					this.state = this.state.request(request).feedbackCount("intake", iteration);
					persist();
				}
				this.transcript.append("engine", "interpreted request: " + request.title());
				this.events.info("request  " + request.title());
				if (!request.spec().isBlank()) {
					this.events.info("spec     " + request.spec());
				}
				this.events.info("type /start to plan, or type a correction");
			}
			catch (RuntimeException ex) {
				if (captured && !committed) {
					try {
						restoreArtifact("request.md", originalRequest);
					}
					catch (RuntimeException restoreFailure) {
						this.events.warn("could not restore request.md: " + describe(restoreFailure));
					}
				}
				this.events.warn("intake failed: " + describe(ex));
			}
			finally {
				this.busy = false;
			}
		});
	}

	private void revise(String feedback) {
		int attempt;
		synchronized (this.lock) {
			attempt = this.state.feedbackCount("plan") + 1;
			this.state = this.state.phase(Phase.PLANNING).feedbackCount("plan", attempt);
			persist();
		}
		Path feedbackFile = writeArtifact("feedback/plan-" + attempt + ".md",
				"# Plan feedback " + attempt + "\n\n" + feedback + "\n");
		this.transcript.append("engine", "plan feedback " + attempt);
		RunRequest request = state().request()
			.orElseThrow(() -> new IllegalStateException("planning cannot start without a request"));
		beginPlanning(this.plan, request, feedback, feedbackFile, attempt);
	}

	private void beginPlanning(Plan previous, RunRequest request, String feedback, Path feedbackFile, int revision) {
		this.busy = true;
		this.scheduler.submit(() -> {
			String originalPlan = null;
			boolean captured = false;
			boolean committed = false;
			boolean failed = false;
			try {
				originalPlan = readArtifactOrNull("plan.md");
				captured = true;
				String session = plannerSession();
				String requestMarkdown = readOrBuildRequest(request);
				String previousMarkdown = (previous == null) ? null : readArtifact("plan.md");
				String prompt = PromptLibrary.plan(request, requestMarkdown, previousMarkdown, feedback);
				writeBrief("plan-" + revision, prompt);
				this.events.info(previous == null ? "planning…" : "revising the plan (revision " + revision + ")…");
				String reply = this.sessions.prompt(session, prompt, this.promptTimeout);
				String markdown = PromptLibrary.stripFences(reply);
				Plan candidate = PlanParser.parse(markdown);
				PlanRevisionGuard.check(previous, candidate);
				writeArtifact("plan.md", markdown.endsWith("\n") ? markdown : markdown + "\n");
				String subject = (previous == null) ? "plan: initial" : "plan: revision " + revision;
				commit(subject, Phase.PLANNING, "plan");
				committed = true;
				synchronized (this.lock) {
					// planRevision counts committed plans only; revision names the attempt
					// and matches feedback/plan-<n>.md and .factory/briefs/plan-<n>.md.
					this.state = this.state.phase(Phase.PLAN_REVIEW).planRevision(revision);
					persist();
				}
				this.plan = candidate;
				this.transcript.append("engine", subject);
				this.events.info("plan     " + candidate.title() + "  (" + candidate.activeSteps().size() + " steps, "
						+ candidate.openQuestions().size() + " open question(s))");
				candidate.openQuestions()
					.forEach((question) -> this.events.info("question " + question));
				this.events.info("review the plan with /show plan, then /approve or /comment");
			}
			catch (RuntimeException ex) {
				failed = true;
				String message = describe(ex);
				if (captured && !committed) {
					// A rejected or failed attempt must not leave a half-written plan behind;
					// the previously committed plan stays the artifact of record.
					try {
						restoreArtifact("plan.md", originalPlan);
					}
					catch (RuntimeException restoreFailure) {
						this.events.warn("could not restore plan.md: " + describe(restoreFailure));
					}
				}
				synchronized (this.lock) {
					this.state = this.state.phase(previous == null && !committed ? Phase.INTAKE : Phase.PLAN_REVIEW);
					persist();
				}
				if (feedbackFile != null) {
					// Keep the tree clean even when the revision failed: the comment is still
					// part of the run's public record.
					try {
						commit("plan: comment " + revision, Phase.PLANNING, "plan");
					}
					catch (RuntimeException commitFailure) {
						this.events.warn("could not commit the feedback file: " + describe(commitFailure));
					}
				}
				this.events.warn("planning failed: " + message);
			}
			finally {
				this.busy = false;
				if (!failed) {
					this.events.info("phase    " + state().phase().name());
				}
			}
		});
	}

	private String plannerSession() {
		Optional<String> existing = state().session(RunState.PLANNER_SESSION);
		if (existing.isPresent()) {
			return existing.get();
		}
		String session = this.sessions.openSession("plan " + run().id().value(), AgentProfiles.PLANNER,
				this.properties.models().plan(), run().worktree());
		synchronized (this.lock) {
			this.state = this.state.session(RunState.PLANNER_SESSION, session);
			persist();
		}
		return session;
	}

	private void writeRequest(RunRequest request, String verbatim, String correction) {
		StringBuilder markdown = new StringBuilder();
		markdown.append("# Request: ").append(request.title()).append("\n\n");
		markdown.append("## Your request\n\n").append(verbatim.strip()).append("\n\n");
		if (correction != null && !correction.isBlank()) {
			markdown.append("## Correction\n\n").append(correction.strip()).append("\n\n");
		}
		markdown.append("## Interpreted\n\n");
		markdown.append("- **Title:** ").append(request.title()).append('\n');
		markdown.append("- **Spec:** ").append(request.spec().isBlank() ? "(none)" : request.spec()).append('\n');
		markdown.append("- **Summary:** ").append(request.summary().isBlank() ? "(none)" : request.summary())
			.append('\n');
		writeArtifact("request.md", markdown.toString());
	}

	private String readOrBuildRequest(RunRequest request) {
		String markdown = readArtifactOrNull("request.md");
		if (markdown != null) {
			return markdown;
		}
		writeRequest(request, this.rawRequest == null ? request.summary() : this.rawRequest, null);
		return readArtifact("request.md");
	}

	private Path writeArtifact(String relative, String content) {
		Path file = artifactPath(relative);
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, content, StandardCharsets.UTF_8);
			return file;
		}
		catch (IOException ex) {
			throw new IllegalStateException("cannot write " + file + ": " + ex.getMessage(), ex);
		}
	}

	/** Puts an artifact back the way it was, or removes it if it did not exist. */
	private void restoreArtifact(String relative, String original) {
		if (original != null) {
			writeArtifact(relative, original);
			return;
		}
		Path file = artifactPath(relative);
		try {
			Files.deleteIfExists(file);
		}
		catch (IOException ex) {
			throw new IllegalStateException("cannot delete " + file + ": " + ex.getMessage(), ex);
		}
	}

	private Path artifactPath(String relative) {
		Path file = run().artifacts().resolve(relative).normalize();
		if (!file.startsWith(run().artifacts())) {
			throw new IllegalArgumentException("artifact escapes the run directory: " + relative);
		}
		return file;
	}

	private String readArtifact(String relative) {
		String content = readArtifactOrNull(relative);
		if (content == null) {
			throw new IllegalStateException("missing run artifact: " + relative);
		}
		return content;
	}

	private String readArtifactOrNull(String relative) {
		Path file = run().artifacts().resolve(relative).normalize();
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new IllegalStateException("cannot read " + file + ": " + ex.getMessage(), ex);
		}
	}

	private void writeBrief(String name, String prompt) {
		Path file = run().factoryDir().resolve("briefs").resolve(name + ".md");
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, prompt, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new IllegalStateException("cannot write brief " + file + ": " + ex.getMessage(), ex);
		}
	}

	private void commit(String subject, Phase phase, String step) {
		this.commits.commit(run().worktree(), subject, run().id(), phase, step);
	}

	private void persist() {
		this.store.save(this.state);
	}

	private static String describe(RuntimeException ex) {
		String message = ex.getMessage();
		return (message == null || message.isBlank()) ? ex.getClass().getSimpleName() : message;
	}

	@Override
	public void close() {
		if (this.closed) {
			return;
		}
		this.closed = true;
		this.scheduler.close();
		this.sessions.close();
	}

}

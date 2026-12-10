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
import com.mydeveloperplanet.aifactory.domain.Finding;
import com.mydeveloperplanet.aifactory.domain.GateResult;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.Review;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunRequest;
import com.mydeveloperplanet.aifactory.domain.Step;
import com.mydeveloperplanet.aifactory.gate.GateConfig;
import com.mydeveloperplanet.aifactory.gate.GateConfigLoader;
import com.mydeveloperplanet.aifactory.gate.GateRunner;
import com.mydeveloperplanet.aifactory.git.CommitService;
import com.mydeveloperplanet.aifactory.git.DiffService;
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

	private final GateRunner gateRunner;

	private final GateConfigLoader gateConfigs;

	private final DiffService diffs;

	private final Duration promptTimeout;

	private final ObjectMapper mapper = new ObjectMapper();

	private RunState state;

	private volatile Plan plan;

	private volatile Review review;

	private volatile GateResult lastGateResult;

	private volatile boolean busy;

	private volatile boolean closed;

	private String rawRequest;

	public RunEngine(RunState initialState, RunStateStore store, SessionGateway sessions, CommitService commits,
			FactoryProperties properties, PhaseScheduler scheduler, EngineEvents events, RunTranscript transcript) {
		this(initialState, store, sessions, commits, properties, scheduler, events, transcript, new GateRunner(),
				new GateConfigLoader(properties), new DiffService(), DEFAULT_PROMPT_TIMEOUT);
	}

	public RunEngine(RunState initialState, RunStateStore store, SessionGateway sessions, CommitService commits,
			FactoryProperties properties, PhaseScheduler scheduler, EngineEvents events, RunTranscript transcript,
			Duration promptTimeout) {
		this(initialState, store, sessions, commits, properties, scheduler, events, transcript, new GateRunner(),
				new GateConfigLoader(properties), new DiffService(), promptTimeout);
	}

	public RunEngine(RunState initialState, RunStateStore store, SessionGateway sessions, CommitService commits,
			FactoryProperties properties, PhaseScheduler scheduler, EngineEvents events, RunTranscript transcript,
			GateRunner gateRunner, GateConfigLoader gateConfigs, Duration promptTimeout) {
		this(initialState, store, sessions, commits, properties, scheduler, events, transcript, gateRunner, gateConfigs,
				new DiffService(), promptTimeout);
	}

	public RunEngine(RunState initialState, RunStateStore store, SessionGateway sessions, CommitService commits,
			FactoryProperties properties, PhaseScheduler scheduler, EngineEvents events, RunTranscript transcript,
			GateRunner gateRunner, GateConfigLoader gateConfigs, DiffService diffs, Duration promptTimeout) {
		this.state = Objects.requireNonNull(initialState, "initialState");
		this.store = Objects.requireNonNull(store, "store");
		this.sessions = Objects.requireNonNull(sessions, "sessions");
		this.commits = Objects.requireNonNull(commits, "commits");
		this.properties = Objects.requireNonNull(properties, "properties");
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.events = Objects.requireNonNull(events, "events");
		this.transcript = Objects.requireNonNull(transcript, "transcript");
		this.gateRunner = Objects.requireNonNull(gateRunner, "gateRunner");
		this.gateConfigs = Objects.requireNonNull(gateConfigs, "gateConfigs");
		this.diffs = Objects.requireNonNull(diffs, "diffs");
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

	public Optional<Review> review() {
		return Optional.ofNullable(this.review);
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
			case PLANNING, IMPLEMENTING, FIXING, GATE -> steer(clean);
			case IMPLEMENT_REVIEW -> reviseImplementation(clean);
			default -> this.events.warn("feedback for " + current.phase().name().toLowerCase(Locale.ROOT)
					+ " is not handled in this milestone");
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
			this.events.warn("a phase is still running; wait for it to settle or steer it with plain text");
			return;
		}
		if (current.phase() == Phase.PLAN_REVIEW) {
			approvePlan(force);
			return;
		}
		if (current.phase() == Phase.IMPLEMENT_REVIEW) {
			approveImplementation(force);
			return;
		}
		this.events.warn("/approve is only valid when a plan or implementation is awaiting review (phase is "
				+ current.phase().name() + ")");
	}

	private void approvePlan(boolean force) {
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
		List<Step> active = currentPlan.activeSteps();
		if (active.isEmpty()) {
			this.events.warn("/approve refused: the plan has no active steps");
			return;
		}
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.IMPLEMENTING).step(active.getFirst().id()).attempt(1);
			persist();
		}
		this.transcript.append("engine", "plan approved");
		this.events.info("plan approved; starting implementation");
		beginImplementation();
	}

	private void approveImplementation(boolean force) {
		if (force) {
			this.events.info("--force noted; starting review anyway");
		}
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.REVIEWING).attempt(1);
			persist();
		}
		this.transcript.append("engine", "implementation approved; starting review");
		this.events.info("implementation approved; starting review");
		beginReview();
	}

	private void approveReview(boolean force) {
		Review currentReview = currentReview();
		if (currentReview == null) {
			this.events.warn("no review is available to approve");
			return;
		}
		List<Finding> blockers = currentReview.blockers();
		if (!blockers.isEmpty() && !force) {
			this.events.warn("/approve refused: " + blockers.size() + " blocker finding(s) remain. Address them with /comment or use /approve --force.");
			blockers.forEach((finding) -> this.events.warn("  " + finding.id() + " [" + finding.severity().name().toLowerCase(Locale.ROOT) + "] " + finding.title()));
			return;
		}
		if (!blockers.isEmpty()) {
			this.events.warn("--force used: approving despite " + blockers.size() + " open blocker(s)");
			this.transcript.append("engine", "review approved with --force despite blockers");
		}
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.DONE);
			persist();
		}
		this.transcript.append("engine", "review approved");
		this.events.info("review approved; the worktree is ready for your merge/discard decision");
	}

	/** D16: steer text into the live session without waiting for it to finish. */
	public void steer(String text) {
		String clean = (text == null) ? "" : text.strip();
		if (clean.isEmpty()) {
			return;
		}
		RunState current = state();
		String sessionName = activeSessionName(current.phase());
		Optional<String> session = (sessionName == null) ? Optional.empty() : current.session(sessionName);
		if (session.isEmpty()) {
			this.events.warn("no live worker session for " + current.phase().name().toLowerCase(Locale.ROOT) + " yet; text was not sent");
			return;
		}
		this.sessions.steer(session.get(), clean);
		this.transcript.append("engine", "steered(" + sessionName + "): " + clean);
		this.events.info("steered into the live " + sessionName + " session");
	}

	private static String activeSessionName(Phase phase) {
		return switch (phase) {
			case INTAKE, PLANNING, PLAN_REVIEW -> RunState.PLANNER_SESSION;
			case IMPLEMENTING, IMPLEMENT_REVIEW, FIXING, GATE -> RunState.IMPLEMENTER_SESSION;
			default -> null;
		};
	}

	public void abort() {
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.FAILED);
			persist();
		}
		this.transcript.append("engine", "run aborted");
		this.events.warn("run aborted; the worktree and transcript are left in place");
	}

	public void runGateNow() {
		RunState current = state();
		if (this.busy) {
			this.events.warn("a phase is still running; wait for it to settle before running the gate");
			return;
		}
		if (current.phase() == Phase.INTAKE || current.phase() == Phase.PLANNING || current.phase() == Phase.PLAN_REVIEW) {
			this.events.warn("/gate is only meaningful during or after implementation (phase is " + current.phase().name() + ")");
			return;
		}
		this.busy = true;
		this.scheduler.submit(() -> {
			try {
				int attempt = nextGateAttempt();
				GateResult result = executeGate(attempt);
				commitGateLogIfPresent(attempt, result);
				reportGate(result);
			}
			catch (RuntimeException ex) {
				this.events.warn("gate failed: " + describe(ex));
			}
			finally {
				this.busy = false;
			}
		});
	}

	private void beginImplementation() {
		this.busy = true;
		this.scheduler.submit(() -> {
			try {
				runImplementationLoop();
			}
			catch (RuntimeException ex) {
				failPhase("implementation failed: " + describe(ex));
			}
			finally {
				this.busy = false;
			}
		});
	}

	/** Visible for tests: run gate path with result return. */
	GateResult executeGateForStatus(int attempt) {
		GateResult result = executeGate(attempt);
		commitGateLogIfPresent(attempt, result);
		return result;
	}

	private void reviseImplementation(String feedback) {
		RunState current = state();
		int feedbackIndex = current.feedbackCount("implement") + 1;
		String originalFeedback = null;
		boolean captured = false;
		try {
			originalFeedback = readArtifactOrNull("feedback/implement-" + feedbackIndex + ".md");
			captured = true;
			writeArtifact("feedback/implement-" + feedbackIndex + ".md", "# Implementation feedback " + feedbackIndex + "\n\n" + feedback + "\n");
			commit("implement: feedback " + feedbackIndex, Phase.IMPLEMENTING, "feedback-" + feedbackIndex);
			synchronized (this.lock) {
				this.state = this.state.feedbackCount("implement", feedbackIndex).phase(Phase.IMPLEMENTING).attempt(1);
				persist();
			}
			this.transcript.append("engine", "implementation feedback " + feedbackIndex);
			this.events.info("implementation feedback recorded; fixing…");
			final int index = feedbackIndex;
			this.busy = true;
			this.scheduler.submit(() -> {
				try {
					runFixLoop("feedback/implement-" + index + ".md", readArtifact("feedback/implement-" + index + ".md"));
				}
				catch (RuntimeException ex) {
					failPhase("fix failed: " + describe(ex));
				}
				finally {
					this.busy = false;
				}
			});
		}
		catch (RuntimeException ex) {
			if (captured) {
				try {
					restoreArtifact("feedback/implement-" + feedbackIndex + ".md", originalFeedback);
				}
				catch (RuntimeException restoreFailure) {
					this.events.warn("could not restore feedback artifact: " + describe(restoreFailure));
				}
			}
			this.events.warn("could not record feedback: " + describe(ex));
		}
	}

	private void runImplementationLoop() {
		Plan currentPlan = loadPlan();
		List<Step> active = currentPlan.activeSteps();
		String session = implementerSession();
		String requestMarkdown = readOrBuildRequest(state().request().orElseThrow());
		for (int index = 0; index < active.size(); index++) {
			Step step = active.get(index);
			RunState current = state();
			if (isStepDone(step)) {
				this.events.info("step " + step.id() + " already committed; skipping");
				continue;
			}
			synchronized (this.lock) {
				this.state = this.state.phase(Phase.IMPLEMENTING).step(step.id()).attempt(1);
				persist();
			}
			this.events.info("implementing " + step.id() + " — " + step.title());
			String prompt = PromptLibrary.implementStep(state().request().orElseThrow(), requestMarkdown,
					readArtifact("plan.md"), step, index + 1, active.size());
			writeBrief("implement-" + step.id().toLowerCase(Locale.ROOT) + "-a1", prompt);
			this.sessions.prompt(session, prompt, this.promptTimeout);
			ensureStepCommit(step);
			this.transcript.append("engine", "implemented " + step.id());
			this.events.info("step " + step.id() + " committed");
		}
		runGateWithRetries();
	}

	private void runFixLoop(String feedbackPath, String feedbackContent) {
		int max = Math.max(1, this.properties.attempts().implement());
		int attempt = 1;
		while (true) {
			runFixAttempt(attempt, max, feedbackPath, feedbackContent);
			GateResult result = runAndCommitGate(attempt);
			if (result.success()) {
				markImplementationReady(result, attempt);
				return;
			}
			reportGate(result);
			if (attempt >= max) {
				failPhase("gate failed after " + attempt + " attempt(s); leaving worktree for inspection");
				return;
			}
			feedbackPath = "gate-" + attempt + ".log";
			feedbackContent = gateFeedback(result);
			attempt++;
		}
	}

	private void runGateWithRetries() {
		int max = Math.max(1, this.properties.attempts().implement());
		int attempt = 1;
		while (true) {
			GateResult result = runAndCommitGate(attempt);
			if (result.success()) {
				markImplementationReady(result, attempt);
				return;
			}
			reportGate(result);
			if (attempt >= max) {
				failPhase("gate failed after " + attempt + " attempt(s); leaving worktree for inspection");
				return;
			}
			String feedback = gateFeedback(result);
			String feedbackPath = "feedback/implement-gate-" + attempt + ".md";
			writeArtifact(feedbackPath, "# Gate feedback " + attempt + "\n\n" + feedback + "\n");
			commit("implement: gate feedback " + attempt, Phase.IMPLEMENTING, "gate-feedback-" + attempt);
			synchronized (this.lock) {
				this.state = this.state.feedbackCount("implement", Math.max(state().feedbackCount("implement"), attempt));
				persist();
			}
			runFixAttempt(attempt, max, feedbackPath, feedback);
			attempt++;
		}
	}

	private void runFixAttempt(int attempt, int max, String feedbackPath, String feedbackContent) {
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.FIXING).attempt(attempt);
			persist();
		}
		this.events.info("fix attempt " + attempt + "/" + max);
		String session = implementerSession();
		String requestMarkdown = readOrBuildRequest(state().request().orElseThrow());
		String prompt = PromptLibrary.fixImplementation(state().request().orElseThrow(), requestMarkdown,
				readArtifact("plan.md"), feedbackContent, feedbackPath, attempt, max);
		writeBrief("fix-" + attempt, prompt);
		this.sessions.prompt(session, prompt, this.promptTimeout);
		commitFixIfNeeded(attempt);
	}

	private GateResult runAndCommitGate(int attempt) {
		GateResult result = executeGate(attempt);
		commitGateLogIfPresent(attempt, result);
		return result;
	}

	private void markImplementationReady(GateResult result, int attempt) {
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.IMPLEMENT_REVIEW).attempt(attempt);
			persist();
		}
		this.transcript.append("engine", result.skipped() ? "gate skipped" : "gate passed");
		if (result.skipped()) {
			this.events.warn("no gate configured; review the implementation carefully, then /approve or /comment");
		}
		else {
			this.events.info("gate passed; review the implementation, then /approve or /comment");
		}
	}

	private void commitGateLogIfPresent(int attempt, GateResult result) {
		if (result.logFile().isEmpty()) {
			return;
		}
		Path log = result.logFile().get();
		if (!Files.isRegularFile(log)) {
			return;
		}
		// Gate log lives under docs/factory/<runId>/; commit it as part of the run record.
		try {
			String status = gitOutput("status", "--porcelain", "--", log.toString());
			if (status.isBlank()) {
				return;
			}
		}
		catch (RuntimeException ignored) {
			// fall through and let commit decide
		}
		commit("gate: attempt " + attempt, Phase.GATE, "gate-" + attempt);
	}

	private GateResult executeGate(int attempt) {
		GateConfig config = this.gateConfigs.load(run().worktree());
		Path logFile = artifactPath("gate-" + attempt + ".log");
		GateResult result = this.gateRunner.runGate(run().worktree(), config, logFile);
		this.lastGateResult = result;
		synchronized (this.lock) {
			this.state = this.state.attempt(attempt);
			persist();
		}
		this.transcript.append("engine", "gate " + result.status() + " (attempt " + attempt + ")");
		return result;
	}

	private void reportGate(GateResult result) {
		if (result.skipped()) {
			this.events.warn("gate skipped (no .factory.yml gate configured)");
			return;
		}
		this.events.info("gate " + result.status().toLowerCase(Locale.ROOT) + " (exit " + result.exitCode() + ")");
		result.logFile().ifPresent((file) -> this.events.info("gate log " + file));
		if (!result.success()) {
			List<String> tail = result.tail();
			int from = Math.max(0, tail.size() - 10);
			tail.subList(from, tail.size()).forEach((line) -> this.events.warn("gate: " + line));
		}
	}

	private String gateFeedback(GateResult result) {
		StringBuilder sb = new StringBuilder();
		sb.append("The gate failed. Fix the issues and make the gate pass.\n\n");
		sb.append("Command: ").append(result.command()).append("\n");
		sb.append("Exit: ").append(result.exitCode()).append("\n");
		sb.append("Status: ").append(result.status()).append("\n");
		result.logFile().ifPresent((file) -> sb.append("Log: ").append(file).append("\n"));
		sb.append("\nLast output lines:\n");
		for (String line : result.tail()) {
			sb.append(line).append("\n");
		}
		return sb.toString();
	}

	private void ensureStepCommit(Step step) {
		if (isStepDone(step)) {
			return;
		}
		// Safe/deterministic fallback: the factory owns commits (D14) and verifies trailers.
		// If the agent already committed but missed trailers, we fail loudly rather than
		// inventing a duplicate commit.
		if (!hasUncommittedChanges()) {
			Optional<String> last = this.commits.lastCommit(run().worktree());
			if (last.isPresent() && !isStepDone(step) && commitMentionsStep(last.get(), step)) {
				throw new IllegalStateException("step " + step.id()
						+ " has a commit but missing required factory trailers; commit must be redone with factory trailers");
			}
		}
		commit(stepSubject(step), Phase.IMPLEMENTING, step.id());
	}

	private boolean commitMentionsStep(String commitHash, Step step) {
		try {
			String body = gitOutput("log", "-1", "--format=%B", commitHash);
			return body.contains(step.id());
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	private static String stepSubject(Step step) {
		return "S" + stepNumber(step) + ": " + step.title();
	}

	private void commitFixIfNeeded(int attempt) {
		if (!hasUncommittedChanges()) {
			return;
		}
		commit("fix: gate attempt " + attempt, Phase.FIXING, "fix-" + attempt);
	}

	private boolean isStepDone(Step step) {
		Optional<String> last = this.commits.lastCommit(run().worktree());
		if (last.isEmpty()) {
			return false;
		}
		// Check recent commits for this step trailer (cheap bounded scan).
		try {
			String log = gitOutput("log", "--format=%H%n%B---END---", "-n", "50");
			return log.contains("Step: " + step.id()) && log.contains("Phase: implement")
					&& log.contains("Factory-Run: " + run().id().value());
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	private boolean hasUncommittedChanges() {
		try {
			String status = gitOutput("status", "--porcelain");
			return !status.isBlank();
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	private String gitOutput(String... args) {
		try {
			java.util.List<String> command = new java.util.ArrayList<>();
			command.add("git");
			command.add("-C");
			command.add(run().worktree().toString());
			command.addAll(java.util.List.of(args));
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			int exit = process.waitFor();
			if (exit != 0) {
				throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + output.strip());
			}
			return output;
		}
		catch (IOException ex) {
			throw new IllegalStateException("git failed: " + ex.getMessage(), ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("git interrupted", ex);
		}
	}

	private static int stepNumber(Step step) {
		return Integer.parseInt(step.id().substring(1));
	}

	private int nextGateAttempt() {
		int feedback = state().feedbackCount("implement");
		int base = Math.max(state().attempt(), feedback);
		return Math.max(1, base + 1);
	}

	private Plan loadPlan() {
		if (this.plan != null) {
			return this.plan;
		}
		String markdown = readArtifactOrNull("plan.md");
		if (markdown == null) {
			throw new IllegalStateException("plan.md is missing");
		}
		Plan parsed = PlanParser.parse(markdown);
		this.plan = parsed;
		return parsed;
	}

	private String implementerSession() {
		Optional<String> existing = state().session(RunState.IMPLEMENTER_SESSION);
		if (existing.isPresent()) {
			return existing.get();
		}
		String session = this.sessions.openSession("implement " + run().id().value(), AgentProfiles.IMPLEMENTER,
				this.properties.models().implement(), run().worktree());
		synchronized (this.lock) {
			this.state = this.state.session(RunState.IMPLEMENTER_SESSION, session);
			persist();
		}
		return session;
	}

	private void beginReview() {
		this.busy = true;
		this.scheduler.submit(() -> {
			try {
				runReviewPass();
			}
			catch (RuntimeException ex) {
				failPhase("review failed: " + describe(ex));
			}
			finally {
				this.busy = false;
			}
		});
	}

	private void runReviewPass() {
		RunState current = state();
		int revision = current.reviewRevision() + 1;
		String sessionName = RunState.REVIEWER_SESSION_PREFIX + revision;
		String session = this.sessions.openSession("review " + run().id().value() + " #" + revision,
				AgentProfiles.REVIEWER, this.properties.models().review(), run().worktree());
		synchronized (this.lock) {
			this.state = this.state.session(sessionName, session).session(RunState.REVIEWER_SESSION_PREFIX + "current", session)
					.phase(Phase.REVIEWING).attempt(1).reviewRevision(revision);
			persist();
		}
		this.events.info("reviewing (pass " + revision + ")…");
		String requestMarkdown = readOrBuildRequest(state().request().orElseThrow());
		String diff = this.diffs.diffForReview(run().worktree());
		String gateOutput = latestGateOutput();
		String prompt = PromptLibrary.review(state().request().orElseThrow(), requestMarkdown, readArtifact("plan.md"),
				diff, gateOutput, revision);
		writeBrief("review-" + revision, prompt);
		String reply = this.sessions.prompt(session, prompt, this.promptTimeout);
		Review parsed = parseAndNormalizeReview(reply);
		String markdown = ReviewMarkdown.render(revision, parsed, latestGateResult(), latestGateLogRelative());
		writeArtifact("review-" + revision + ".md", markdown.endsWith("\n") ? markdown : markdown + "\n");
		commit("review: pass " + revision, Phase.REVIEWING, "review-" + revision);
		this.review = parsed;
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.REVIEW_REVIEW);
			persist();
		}
		this.transcript.append("engine", "review pass " + revision + " recorded");
		this.events.info("review   " + revision + " — " + parsed.blockers().size() + " blocker(s), " + parsed.findings().size() + " finding(s)");
		parsed.findings().forEach((f) -> this.events.info("  " + f.id() + " [" + f.severity().name().toLowerCase(Locale.ROOT) + "] " + f.title()));
		if (parsed.hasBlockers()) {
			this.events.warn("review has blockers; /comment to fix or /approve --force to override");
		}
		else {
			this.events.info("review has no blockers; /approve to finish or /comment for changes");
		}
	}

	private void reviseFromReview(String feedback) {
		RunState current = state();
		Review currentReview = currentReview();
		if (currentReview == null) {
			this.events.warn("no review is available to address");
			return;
		}
		int feedbackIndex = current.feedbackCount("review") + 1;
		String feedbackText = feedback;
		Finding targeted = null;
		MatcherRef ref = MatcherRef.parse(feedback);
		if (ref != null) {
			targeted = currentReview.finding(ref.id());
			if (targeted == null) {
				this.events.warn("unknown finding " + ref.id() + "; use /show review to see findings");
				return;
			}
			feedbackText = "Finding " + targeted.id() + " [" + targeted.severity().name().toLowerCase(Locale.ROOT) + "] ("
					+ (targeted.step().isBlank() ? "general" : targeted.step()) + ") — " + targeted.title() + "\n\n"
					+ "Reviewer body:\n" + targeted.body().orElse("(none)") + "\n\n"
					+ "User comment:\n" + ref.comment();
		}
		String originalFeedback = null;
		boolean captured = false;
		try {
			originalFeedback = readArtifactOrNull("feedback/review-" + feedbackIndex + ".md");
			captured = true;
			String body = "# Review feedback " + feedbackIndex + "\n\n" + feedbackText.strip() + "\n";
			writeArtifact("feedback/review-" + feedbackIndex + ".md", body);
			commit("review: feedback " + feedbackIndex, Phase.REVIEWING, "feedback-" + feedbackIndex);
			synchronized (this.lock) {
				this.state = this.state.feedbackCount("review", feedbackIndex).phase(Phase.FIXING).attempt(1);
				persist();
			}
			this.transcript.append("engine", "review feedback " + feedbackIndex);
			this.events.info("review feedback recorded; fixing…");
			final int index = feedbackIndex;
			this.busy = true;
			this.scheduler.submit(() -> {
				try {
					runReviewFixLoop("feedback/review-" + index + ".md", readArtifact("feedback/review-" + index + ".md"));
				}
				catch (RuntimeException ex) {
					failPhase("review fix failed: " + describe(ex));
				}
				finally {
					this.busy = false;
				}
			});
		}
		catch (RuntimeException ex) {
			if (captured) {
				try {
					restoreArtifact("feedback/review-" + feedbackIndex + ".md", originalFeedback);
				}
				catch (RuntimeException restoreFailure) {
					this.events.warn("could not restore feedback artifact: " + describe(restoreFailure));
				}
			}
			this.events.warn("could not record review feedback: " + describe(ex));
		}
	}

	private void runReviewFixLoop(String feedbackPath, String feedbackContent) {
		int max = Math.max(1, this.properties.attempts().review());
		int attempt = 1;
		while (true) {
			runReviewFixAttempt(attempt, max, feedbackPath, feedbackContent);
			GateResult result = runAndCommitGate(attemptForReviewGate(attempt));
			if (!result.success() && !result.skipped()) {
				reportGate(result);
				if (attempt >= max) {
					failPhase("gate failed during review-fix after " + attempt + " attempt(s); leaving worktree for inspection");
					return;
				}
				feedbackPath = "gate-" + attemptForReviewGate(attempt) + ".log";
				feedbackContent = gateFeedback(result);
				attempt++;
				continue;
			}
			// gate green or skipped -> fresh review pass
			runReviewPass();
			return;
		}
	}

	private void runReviewFixAttempt(int attempt, int max, String feedbackPath, String feedbackContent) {
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.FIXING).attempt(attempt);
			persist();
		}
		this.events.info("review-fix attempt " + attempt + "/" + max);
		String session = implementerSession();
		String requestMarkdown = readOrBuildRequest(state().request().orElseThrow());
		Review current = currentReview();
		String reviewMarkdown = (current == null) ? "(no review)" : ReviewMarkdown.render(state().reviewRevision(), current,
				latestGateResult(), latestGateLogRelative());
		String prompt = PromptLibrary.fixReviewFindings(state().request().orElseThrow(), requestMarkdown,
				readArtifact("plan.md"), reviewMarkdown, feedbackContent, attempt, max);
		writeBrief("review-fix-" + state().reviewRevision() + "-a" + attempt, prompt);
		this.sessions.prompt(session, prompt, this.promptTimeout);
		commitFixIfNeededForReview(attempt);
	}

	private void commitFixIfNeededForReview(int attempt) {
		if (!hasUncommittedChanges()) {
			return;
		}
		commit("fix: review attempt " + attempt, Phase.FIXING, "review-fix-" + attempt);
	}

	private int attemptForReviewGate(int fixAttempt) {
		// keep gate logs monotonic across implementation + review-fix passes
		return Math.max(nextGateAttempt(), state().feedbackCount("review") + fixAttempt);
	}

	private Review parseAndNormalizeReview(String reply) {
		String markdown = PromptLibrary.stripFences(reply);
		Review parsed = ReviewMarkdown.parse(markdown);
		// normalize: ensure ids are sequential F1..Fn
		List<Finding> normalized = new java.util.ArrayList<>();
		for (int i = 0; i < parsed.findings().size(); i++) {
			Finding f = parsed.findings().get(i);
			String expected = "F" + (i + 1);
			normalized.add(new Finding(expected, f.severity(), f.step(), f.title(), f.body()));
		}
		return new Review(parsed.verdict(), normalized, parsed.gateSummary());
	}

	private Review currentReview() {
		if (this.review != null) {
			return this.review;
		}
		int rev = state().reviewRevision();
		if (rev <= 0) {
			return null;
		}
		String markdown = readArtifactOrNull("review-" + rev + ".md");
		if (markdown == null) {
			return null;
		}
		try {
			Review parsed = ReviewMarkdown.parse(markdown);
			this.review = parsed;
			return parsed;
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	private String latestGateOutput() {
		GateResult result = latestGateResult();
		if (result == null) {
			return "(no gate run)";
		}
		StringBuilder sb = new StringBuilder();
		sb.append(result.command()).append(" -> ").append(result.status()).append(" (exit ").append(result.exitCode()).append(")\n");
		for (String line : result.tail()) {
			sb.append(line).append('\n');
		}
		return sb.toString();
	}

	private GateResult latestGateResult() {
		if (this.lastGateResult != null) {
			return this.lastGateResult;
		}
		// reconstruct a lightweight view from the latest gate log if present
		int n = latestGateNumber();
		if (n <= 0) {
			return null;
		}
		Path log = artifactPath("gate-" + n + ".log");
		if (!Files.isRegularFile(log)) {
			return null;
		}
		try {
			List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
			String command = "";
			int exit = -1;
			for (String line : lines) {
				if (line.startsWith("command: ")) {
					command = line.substring("command: ".length()).strip();
				}
				else if (line.startsWith("exit: ")) {
					try { exit = Integer.parseInt(line.substring("exit: ".length()).strip()); } catch (NumberFormatException ignored) {}
				}
			}
			List<String> tail = lines.size() > 50 ? lines.subList(lines.size() - 50, lines.size()) : lines;
			return new GateResult(command, exit, Duration.ZERO, false, false, tail, Optional.of(log));
		}
		catch (IOException ex) {
			return null;
		}
	}

	private String latestGateLogRelative() {
		int n = latestGateNumber();
		if (n <= 0) {
			return null;
		}
		Path file = artifactPath("gate-" + n + ".log");
		if (!Files.isRegularFile(file)) {
			return null;
		}
		Path rel = run().worktree().relativize(file);
		return rel.toString().replace('\\', '/');
	}

	private int latestGateNumber() {
		Path dir = run().artifacts();
		if (!Files.isDirectory(dir)) {
			return 0;
		}
		int best = 0;
		try (var stream = Files.list(dir)) {
			for (Path p : (Iterable<Path>) stream::iterator) {
				String name = p.getFileName().toString();
				if (name.startsWith("gate-") && name.endsWith(".log")) {
					String mid = name.substring("gate-".length(), name.length() - ".log".length());
					try {
						int n = Integer.parseInt(mid);
						if (n > best) best = n;
					}
					catch (NumberFormatException ignored) { }
				}
			}
		}
		catch (IOException ex) {
			return best;
		}
		return best;
	}

	private record MatcherRef(String id, String comment) {
		static MatcherRef parse(String feedback) {
			if (feedback == null) return null;
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(F\\d+)\\s*:\\s*(.*)$", java.util.regex.Pattern.DOTALL).matcher(feedback.strip());
			if (!m.matches()) return null;
			String comment = m.group(2).strip();
			if (comment.isEmpty()) return null;
			return new MatcherRef(m.group(1).toUpperCase(Locale.ROOT), comment);
		}
	}

	private void failPhase(String message) {
		synchronized (this.lock) {
			this.state = this.state.phase(Phase.FAILED);
			persist();
		}
		this.transcript.append("engine", message);
		this.events.warn(message);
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

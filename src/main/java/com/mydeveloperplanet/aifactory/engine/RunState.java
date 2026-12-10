package com.mydeveloperplanet.aifactory.engine;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunRequest;

/**
 * The engine's snapshot of a run. Instances are immutable; every transition produces a
 * new value which is written to {@code .factory/state.json} before the next step starts
 * (D17). The state machine never lives in the model.
 */
public record RunState(
		Run run,
		Phase phase,
		String step,
		int attempt,
		Optional<RunRequest> request,
		int planRevision,
		int reviewRevision,
		Map<String, String> sessions,
		Map<String, Integer> feedbackCounts,
		Instant updatedAt) {

	public static final String PLANNER_SESSION = "plan";

	public static final String IMPLEMENTER_SESSION = "implement";

	public static final String REVIEWER_SESSION_PREFIX = "review-";

	public RunState {
		Objects.requireNonNull(run, "run");
		Objects.requireNonNull(phase, "phase");
		step = (step == null) ? "" : step;
		request = (request == null) ? Optional.empty() : request;
		sessions = Map.copyOf(sessions);
		feedbackCounts = Map.copyOf(feedbackCounts);
		Objects.requireNonNull(updatedAt, "updatedAt");
	}

	public static RunState start(Run run) {
		return new RunState(run, Phase.INTAKE, "", 0, Optional.empty(), 0, 0, Map.of(), Map.of(), Instant.now());
	}

	public RunState phase(Phase next) {
		return new RunState(this.run, next, this.step, this.attempt, this.request, this.planRevision, this.reviewRevision, this.sessions,
				this.feedbackCounts, Instant.now());
	}

	public RunState step(String nextStep) {
		return new RunState(this.run, this.phase, nextStep, this.attempt, this.request, this.planRevision, this.reviewRevision,
				this.sessions, this.feedbackCounts, Instant.now());
	}

	public RunState request(RunRequest next) {
		return new RunState(this.run, this.phase, this.step, this.attempt, Optional.of(next), this.planRevision, this.reviewRevision,
				this.sessions, this.feedbackCounts, Instant.now());
	}

	public RunState planRevision(int revision) {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, revision, this.reviewRevision, this.sessions,
				this.feedbackCounts, Instant.now());
	}

	public RunState session(String name, String sessionId) {
		Map<String, String> next = new LinkedHashMap<>(this.sessions);
		next.put(name, sessionId);
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision, this.reviewRevision, next,
				this.feedbackCounts, Instant.now());
	}

	public RunState feedbackCount(String phase, int count) {
		Map<String, Integer> next = new LinkedHashMap<>(this.feedbackCounts);
		next.put(phase, count);
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision, this.reviewRevision, this.sessions,
				next, Instant.now());
	}

	public RunState reviewRevision(int revision) {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision, revision, this.sessions,
				this.feedbackCounts, Instant.now());
	}

	public Optional<String> session(String name) {
		return Optional.ofNullable(this.sessions.get(name));
	}

	public int feedbackCount(String phase) {
		return this.feedbackCounts.getOrDefault(phase, 0);
	}

	public RunState attempt(int nextAttempt) {
		return new RunState(this.run, this.phase, this.step, nextAttempt, this.request, this.planRevision, this.reviewRevision, this.sessions,
				this.feedbackCounts, Instant.now());
	}

	public RunState touched() {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision, this.reviewRevision, this.sessions,
				this.feedbackCounts, Instant.now());
	}

}

package com.mydeveloperplanet.aifactory.engine;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.Pause;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.ResumePoint;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunRequest;

/**
 * The engine's snapshot of a run. Instances are immutable; every transition produces a
 * new value which is written to {@code .factory/state.json} before the next step starts
 * (D17). The state machine never lives in the model.
 *
 * <p>{@code retryPoint} records where a failed phase can be replayed from, so a
 * terminal {@link Phase#FAILED} is not a dead end: {@code /retry} restores the phase
 * and re-runs the recorded engine function.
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
		Optional<Pause> pause,
		ResumePoint retryPoint,
		int retryHintIndex,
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
		pause = (pause == null) ? Optional.empty() : pause;
		retryPoint = (retryPoint == null) ? ResumePoint.NONE : retryPoint;
		Objects.requireNonNull(updatedAt, "updatedAt");
	}

	public static RunState start(Run run) {
		return new RunState(run, Phase.INTAKE, "", 0, Optional.empty(), 0, 0, Map.of(), Map.of(), Optional.empty(),
				ResumePoint.NONE, 0, Instant.now());
	}

	/** A plain phase transition clears any pause; a pause is only set via {@link #paused}. */
	public RunState phase(Phase next) {
		return new RunState(this.run, next, this.step, this.attempt, this.request, this.planRevision, this.reviewRevision,
				this.sessions, this.feedbackCounts, Optional.empty(), this.retryPoint, this.retryHintIndex,
				Instant.now());
	}

	public RunState step(String nextStep) {
		return new RunState(this.run, this.phase, nextStep, this.attempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, this.pause, this.retryPoint, this.retryHintIndex,
				Instant.now());
	}

	public RunState request(RunRequest next) {
		return new RunState(this.run, this.phase, this.step, this.attempt, Optional.of(next), this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, this.pause, this.retryPoint, this.retryHintIndex,
				Instant.now());
	}

	public RunState planRevision(int revision) {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, revision, this.reviewRevision,
				this.sessions, this.feedbackCounts, this.pause, this.retryPoint, this.retryHintIndex, Instant.now());
	}

	public RunState session(String name, String sessionId) {
		Map<String, String> next = new LinkedHashMap<>(this.sessions);
		next.put(name, sessionId);
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision,
				this.reviewRevision, next, this.feedbackCounts, this.pause, this.retryPoint, this.retryHintIndex,
				Instant.now());
	}

	public RunState feedbackCount(String phase, int count) {
		Map<String, Integer> next = new LinkedHashMap<>(this.feedbackCounts);
		next.put(phase, count);
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, next, this.pause, this.retryPoint, this.retryHintIndex,
				Instant.now());
	}

	public RunState reviewRevision(int revision) {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision, revision,
				this.sessions, this.feedbackCounts, this.pause, this.retryPoint, this.retryHintIndex, Instant.now());
	}

	public RunState attempt(int nextAttempt) {
		return new RunState(this.run, this.phase, this.step, nextAttempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, this.pause, this.retryPoint, this.retryHintIndex,
				Instant.now());
	}

	/** Records (or clears) where {@code /retry} should replay from after a failure. */
	public RunState retryPoint(ResumePoint point, int hintIndex) {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, this.pause,
				(point == null) ? ResumePoint.NONE : point, hintIndex, Instant.now());
	}

	public Optional<String> session(String name) {
		return Optional.ofNullable(this.sessions.get(name));
	}

	public int feedbackCount(String phase) {
		return this.feedbackCounts.getOrDefault(phase, 0);
	}

	/** Enters {@link Phase#PAUSED} and records why the run stopped. */
	public RunState paused(Pause next) {
		return new RunState(this.run, Phase.PAUSED, this.step, this.attempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, Optional.of(next), this.retryPoint,
				this.retryHintIndex, Instant.now());
	}

	/** Leaves {@link Phase#PAUSED}, restoring the phase that was active before the pause. */
	public RunState resume() {
		Phase restored = this.pause.map(Pause::resumePhase).orElse(this.phase);
		return new RunState(this.run, restored, this.step, this.attempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, Optional.empty(), this.retryPoint,
				this.retryHintIndex, Instant.now());
	}

	public RunState touched() {
		return new RunState(this.run, this.phase, this.step, this.attempt, this.request, this.planRevision,
				this.reviewRevision, this.sessions, this.feedbackCounts, this.pause, this.retryPoint,
				this.retryHintIndex, Instant.now());
	}

}

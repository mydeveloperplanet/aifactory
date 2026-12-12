package com.mydeveloperplanet.aifactory.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * A durable pause record. It is written together with the {@code state.json} snapshot
 * (D17) so a pause survives a process restart: the run can be continued later with
 * {@code factory resume <runId>} without keeping the factory alive.
 *
 * @param reason why the run paused
 * @param resumePhase the phase that was active when the pause began
 * @param resumePoint the engine function to replay on resume
 * @param hintIndex attempt/feedback index used by the resume point, or {@code 0}
 * @param pausedAt when the pause was recorded
 * @param resumeAt when an automatic pause should wake, or {@code null}
 * @param retryAfter the server-supplied delay, when there was one
 * @param message a human-readable explanation for {@code /status}
 * @param serverAttempt the reconnect attempt that produced a server pause
 */
public record Pause(PauseReason reason, Phase resumePhase, ResumePoint resumePoint, int hintIndex, Instant pausedAt,
		Instant resumeAt, Duration retryAfter, String message, int serverAttempt) {

	public Pause {
		Objects.requireNonNull(reason, "reason");
		Objects.requireNonNull(resumePhase, "resumePhase");
		resumePoint = (resumePoint == null) ? ResumePoint.NONE : resumePoint;
		pausedAt = (pausedAt == null) ? Instant.now() : pausedAt;
		message = (message == null) ? "" : message;
	}

	public boolean automatic() {
		return this.reason == PauseReason.QUOTA || this.reason == PauseReason.SERVER;
	}

	/** True when there is no scheduled wake time or it is at/before {@code now}. */
	public boolean due(Instant now) {
		return this.resumeAt == null || !this.resumeAt.isAfter(now);
	}

}

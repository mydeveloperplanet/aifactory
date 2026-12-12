package com.mydeveloperplanet.aifactory.domain;

/**
 * The engine function that should run when a pause is cleared. The point is chosen by
 * the engine when it pauses, persisted in {@code state.json}, and replayed by
 * {@code factory resume} or {@code /resume}.
 */
public enum ResumePoint {

	/** Nothing to replay: restore the phase and wait for the user (review gates). */
	NONE,

	/** Replay the intake interpretation prompt. */
	INTAKE,

	/** Replay the plan (initial or revision) prompt. */
	PLAN,

	/** Restart the implementation loop; committed steps are skipped. */
	IMPLEMENT,

	/** Replay the implementation-feedback fix loop; {@code hintIndex} names the file. */
	FIX_IMPLEMENT,

	/** Re-run the gate retry loop from the recorded attempt. */
	GATE,

	/** Run a fresh review pass. */
	REVIEW,

	/** Replay the review-feedback fix loop; {@code hintIndex} names the file. */
	FIX_REVIEW

}

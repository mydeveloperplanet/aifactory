package com.mydeveloperplanet.aifactory.domain;

/**
 * Why a run is {@link Phase#PAUSED}. Quota and server pauses are defensive and
 * auto-resume; provider and manual pauses wait for an explicit {@code /resume} (D11).
 */
public enum PauseReason {

	/** A {@code 429} on a session prompt; wake at {@code now + retryAfterMs}. */
	QUOTA,

	/** The OpenCode server became unreachable; reconnect with capped backoff. */
	SERVER,

	/** A provider {@code 5xx} survived the bounded in-phase retries. */
	PROVIDER,

	/** The user asked to suspend the run, or quit while a phase was running. */
	MANUAL

}

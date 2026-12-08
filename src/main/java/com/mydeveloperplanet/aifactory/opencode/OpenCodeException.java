package com.mydeveloperplanet.aifactory.opencode;

import java.time.Duration;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.FactoryException;

/**
 * Failure returned by or encountered while talking to the OpenCode server. Carries the
 * typed error tag from the API when one was present so the engine can decide whether to
 * pause, retry or fail the phase (D11).
 */
public class OpenCodeException extends FactoryException {

	private final String tag;

	private final Integer status;

	private final Duration retryAfter;

	private final boolean retryable;

	public OpenCodeException(String message) {
		this(message, null, null, null, false, null);
	}

	public OpenCodeException(String message, Throwable cause) {
		this(message, null, null, null, false, cause);
	}

	public OpenCodeException(String message, String tag, Integer status, Duration retryAfter, boolean retryable,
			Throwable cause) {
		super(message, cause);
		this.tag = tag;
		this.status = status;
		this.retryAfter = retryAfter;
		this.retryable = retryable;
	}

	public Optional<String> tag() {
		return Optional.ofNullable(this.tag);
	}

	public Optional<Integer> status() {
		return Optional.ofNullable(this.status);
	}

	public Optional<Duration> retryAfter() {
		return Optional.ofNullable(this.retryAfter);
	}

	public boolean retryable() {
		return this.retryable;
	}

	public boolean isRateLimited() {
		return Integer.valueOf(429).equals(this.status) || "rate_limit".equals(this.tag);
	}

}

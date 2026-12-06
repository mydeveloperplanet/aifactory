package com.mydeveloperplanet.aifactory.domain;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Outcome of one gate (or setup) execution.
 *
 * {@code success()} is deliberately separate from the exit code: a skipped gate is
 * not a failure, while a timed-out process has no meaningful exit code.
 */
public record GateResult(
		String command,
		int exitCode,
		Duration duration,
		boolean timedOut,
		boolean skipped,
		List<String> tail,
		Optional<Path> logFile) {

	public GateResult {
		Objects.requireNonNull(command, "command");
		Objects.requireNonNull(duration, "duration");
		tail = List.copyOf(tail);
		Objects.requireNonNull(logFile, "logFile");
	}

	public static GateResult notConfigured() {
		return new GateResult("", 0, Duration.ZERO, false, true, List.of(), Optional.empty());
	}

	public boolean success() {
		return skipped || (!timedOut && exitCode == 0);
	}

	public String status() {
		if (skipped) {
			return "SKIPPED";
		}
		if (timedOut) {
			return "TIMED_OUT";
		}
		return (exitCode == 0) ? "PASSED" : "FAILED";
	}

}

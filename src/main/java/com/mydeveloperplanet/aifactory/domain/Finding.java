package com.mydeveloperplanet.aifactory.domain;

import java.util.Objects;
import java.util.Optional;

/**
 * One addressable review finding ({@code F1…Fn}). M2 only stores/reads the shape; the
 * review loop that produces findings arrives in M4.
 */
public record Finding(String id, Severity severity, String step, String title, Optional<String> body) {

	public Finding {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(severity, "severity");
		step = (step == null) ? "" : step.strip();
		Objects.requireNonNull(title, "title");
		body = (body == null) ? Optional.empty() : body;
		if (!id.matches("F\\d+")) {
			throw new IllegalArgumentException("finding id must look like F1, got '" + id + "'");
		}
	}

	public boolean blocksApproval() {
		return this.severity == Severity.BLOCKER;
	}

}

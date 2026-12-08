package com.mydeveloperplanet.aifactory.domain;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;

/**
 * The immutable identity of one run: where it branches from, which worktree it owns and
 * when it started. Mutable progress lives in {@code engine.RunState}.
 */
public record Run(RunId id, Path repository, Path worktree, String branch, String baseHead, Instant createdAt) {

	public Run {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(repository, "repository");
		Objects.requireNonNull(worktree, "worktree");
		Objects.requireNonNull(branch, "branch");
		Objects.requireNonNull(baseHead, "baseHead");
		Objects.requireNonNull(createdAt, "createdAt");
	}

	public Path artifacts() {
		return this.worktree.resolve("docs").resolve("factory").resolve(this.id.value());
	}

	public Path factoryDir() {
		return this.worktree.resolve(".factory");
	}

}

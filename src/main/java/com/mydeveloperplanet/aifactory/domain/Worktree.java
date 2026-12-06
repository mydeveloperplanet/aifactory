package com.mydeveloperplanet.aifactory.domain;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A run's git worktree: a sibling of the target repository on branch
 * {@code factory/<runId>}.
 */
public record Worktree(Path repository, Path path, String branch, RunId runId) {

	public Worktree {
		Objects.requireNonNull(repository, "repository");
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(branch, "branch");
		Objects.requireNonNull(runId, "runId");
	}

}

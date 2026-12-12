package com.mydeveloperplanet.aifactory.cli;

import java.nio.file.Path;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.RunId;

/**
 * The M0 command vocabulary. M2 replaces the REPL-facing part, but these commands
 * stay useful for inspecting and discarding runs.
 */
public sealed interface CliCommand {

	record Help() implements CliCommand {
	}

	record Check(Path repo) implements CliCommand {
	}

	record Run(Path repo, Optional<String> request) implements CliCommand {
	}

	record Resume(Path repo, RunId runId) implements CliCommand {
	}

	record CreateWorktree(Path repo, Optional<RunId> runId) implements CliCommand {
	}

	record DiscardWorktree(Path repo, RunId runId) implements CliCommand {
	}

	record RunGate(Path repo, Optional<Path> worktree, Optional<RunId> runId, int attempt) implements CliCommand {
	}

	record RunSetup(Path repo, Optional<Path> worktree, Optional<RunId> runId) implements CliCommand {
	}

}

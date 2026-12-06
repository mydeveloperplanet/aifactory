package com.mydeveloperplanet.aifactory.git;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.RunId;
import org.springframework.stereotype.Component;

/**
 * Commits always carry the run, phase and step trailers. The trailers are verified
 * after the commit, so a commit hook that rewrites the message cannot silently break
 * the plan-to-history link.
 */
@Component
public class CommitService {

	private final Git git;

	public CommitService() {
		this(new Git());
	}

	CommitService(Git git) {
		this.git = git;
	}

	public String commit(Path worktree, String subject, RunId runId, Phase phase, String step) {
		Objects.requireNonNull(runId, "runId");
		Objects.requireNonNull(phase, "phase");
		String cleanSubject = requireSingleLine(subject, "commit subject");
		String cleanStep = requireSingleLine(step, "step");

		Git.Result add = git.run(worktree, "add", "--all");
		if (add.exitCode() != 0) {
			throw new GitException("git add failed in " + worktree + " (exit " + add.exitCode() + "):\n"
					+ add.output().strip());
		}

		String message = cleanSubject + "\n\n" + String.join("\n", trailers(runId, phase, cleanStep));
		// --allow-empty: a step with no file changes still has to leave a commit, because
		// the absence of a commit would mean the step did not happen at all.
		Git.Result commit = git.run(worktree, "commit", "--allow-empty", "-m", message);
		if (commit.exitCode() != 0) {
			throw new GitException("git commit failed in " + worktree + " (exit " + commit.exitCode() + "):\n"
					+ commit.output().strip());
		}

		String hash = git.checked(worktree, "rev-parse", "HEAD");
		verifyTrailers(worktree, hash, runId, phase, cleanStep);
		return hash;
	}

	public void verifyTrailers(Path worktree, String commit, RunId runId, Phase phase, String step) {
		Objects.requireNonNull(runId, "runId");
		Objects.requireNonNull(phase, "phase");
		String cleanStep = requireSingleLine(step, "step");
		String message = git.checked(worktree, "log", "-1", "--format=%B", commit);
		Set<String> lines = message.lines().map(String::strip).collect(Collectors.toSet());
		for (String trailer : trailers(runId, phase, cleanStep)) {
			if (!lines.contains(trailer)) {
				throw new GitException("commit " + commit + " is missing trailer '" + trailer + "':\n"
						+ message.strip());
			}
		}
	}

	public Optional<String> lastCommit(Path worktree) {
		Git.Result result = git.run(worktree, "rev-parse", "--verify", "HEAD");
		return (result.exitCode() == 0) ? Optional.of(result.output().strip()) : Optional.empty();
	}

	private static List<String> trailers(RunId runId, Phase phase, String step) {
		return List.of("Factory-Run: " + runId.value(), "Phase: " + phase.trailer(), "Step: " + step);
	}

	private static String requireSingleLine(String value, String what) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(what + " must not be blank");
		}
		if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
			throw new IllegalArgumentException(what + " must be a single line");
		}
		return value.strip();
	}

}

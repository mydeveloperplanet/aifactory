package com.mydeveloperplanet.aifactory.git;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Component;

/** Captures the worktree diff for review (D15/D3 evidence). */
@Component
public class DiffService {

	/**
	 * Run artifacts and build output are factory evidence, not the change under review;
	 * leaving them in floods the reviewer prompt with noise.
	 */
	private static final List<String> REVIEW_EXCLUDES = List.of(":(exclude)docs/factory/**",
			":(exclude)target/**");

	private final Git git;

	public DiffService() {
		this(new Git());
	}

	DiffService(Git git) {
		this.git = git;
	}

	public String diffStat(Path worktree) {
		Objects.requireNonNull(worktree, "worktree");
		return git.run(worktree, "diff", "--stat").output().strip();
	}

	public String diff(Path worktree) {
		Objects.requireNonNull(worktree, "worktree");
		return git.run(worktree, "diff").output().strip();
	}

	/**
	 * The changes the reviewer must judge: everything since the run's base commit,
	 * including the step commits the factory already made. A plain {@code git diff}
	 * only sees unstaged changes, which is empty right after a step commit.
	 */
	public String diffForReview(Path worktree, String baseHead) {
		Objects.requireNonNull(worktree, "worktree");
		List<String> arguments = new ArrayList<>();
		arguments.add(baseHead != null && !baseHead.isBlank() ? baseHead : "HEAD");
		arguments.add("--");
		arguments.add(".");
		arguments.addAll(REVIEW_EXCLUDES);
		String stat = git.run(worktree, withPrefix("--stat", arguments)).output().strip();
		String body = git.run(worktree, withPrefix(null, arguments)).output().strip();
		StringBuilder sb = new StringBuilder();
		sb.append("## git diff --stat\n");
		sb.append(stat.isBlank() ? "(no changes)" : stat).append("\n\n");
		sb.append("## git diff\n");
		sb.append(body.isBlank() ? "(no diff)" : body).append("\n");
		return sb.toString();
	}

	private static String[] withPrefix(String option, List<String> rest) {
		List<String> command = new ArrayList<>();
		command.add("diff");
		if (option != null) {
			command.add(option);
		}
		command.addAll(rest);
		return command.toArray(String[]::new);
	}

}

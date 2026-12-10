package com.mydeveloperplanet.aifactory.git;

import java.nio.file.Path;
import java.util.Objects;

import org.springframework.stereotype.Component;

/** Captures the worktree diff for review (D15/D3 evidence). */
@Component
public class DiffService {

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

	public String diffForReview(Path worktree) {
		String stat = diffStat(worktree);
		String body = diff(worktree);
		StringBuilder sb = new StringBuilder();
		sb.append("## git diff --stat\n");
		sb.append(stat.isBlank() ? "(no changes)" : stat).append("\n\n");
		sb.append("## git diff\n");
		sb.append(body.isBlank() ? "(no diff)" : body).append("\n");
		return sb.toString();
	}
}

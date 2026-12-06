package com.mydeveloperplanet.aifactory.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.mydeveloperplanet.aifactory.domain.Repository;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.Worktree;
import org.springframework.stereotype.Component;

/**
 * Creates and removes the per-run worktree. The worktree is always a sibling of the
 * target repository, so the user's checkout is never touched and
 * {@code git merge factory/<runId>} works immediately from the main repo.
 */
@Component
public class WorktreeManager {

	private static final String EXCLUDE_ENTRY = ".factory/";

	private static final int MAX_DIRTY_PREVIEW = 10;

	private final Git git;

	public WorktreeManager() {
		this(new Git());
	}

	WorktreeManager(Git git) {
		this.git = git;
	}

	/**
	 * Validate {@code candidate} and resolve the repository root. A dirty tree is not
	 * rejected here (so {@code check} and {@code discard} can still inspect a repo);
	 * run creation calls {@link #requireClean(Repository)}.
	 */
	public Repository open(Path candidate) {
		Path path = candidate.toAbsolutePath().normalize();
		if (!Files.isDirectory(path)) {
			throw new GitException("repository path is not a directory: " + path);
		}
		Git.Result topLevel = git.run(path, "rev-parse", "--show-toplevel");
		if (topLevel.exitCode() != 0) {
			throw new GitException("not a git repository: " + path);
		}
		Path root;
		try {
			root = Path.of(topLevel.output().strip()).toRealPath();
		}
		catch (IOException ex) {
			throw new GitException("cannot resolve repository root: " + topLevel.output().strip(), ex);
		}
		if (!"false".equals(git.checked(root, "rev-parse", "--is-bare-repository"))) {
			throw new GitException("bare repositories are not supported: " + root);
		}
		Git.Result head = git.run(root, "rev-parse", "--verify", "HEAD");
		if (head.exitCode() != 0) {
			throw new GitException("repository has no commits: " + root);
		}
		String subject = git.checked(root, "log", "-1", "--format=%s");
		return new Repository(root, head.output().strip(), subject);
	}

	public boolean isClean(Repository repository) {
		return status(repository.root()).isEmpty();
	}

	public void requireClean(Repository repository) {
		List<String> changes = status(repository.root());
		if (changes.isEmpty()) {
			return;
		}
		String preview = String.join("\n", changes.subList(0, Math.min(changes.size(), MAX_DIRTY_PREVIEW)));
		throw new GitException("working tree is dirty; commit or stash changes first ("
				+ changes.size() + (changes.size() == 1 ? " change" : " changes") + "):\n" + preview);
	}

	public Path worktreePath(Path repository, RunId runId) {
		Path root = repository.toAbsolutePath().normalize();
		Path name = root.getFileName();
		Path parent = root.getParent();
		if (name == null || parent == null) {
			throw new GitException("cannot derive a sibling worktree path for " + root);
		}
		return parent.resolve(name + ".factory-" + runId.value()).normalize();
	}

	public String branchName(RunId runId) {
		return "factory/" + runId.value();
	}

	public boolean exists(Repository repository, RunId runId) {
		Path path = worktreePath(repository.root(), runId);
		return Files.exists(path) || branchExists(repository.root(), branchName(runId))
				|| registeredWorktrees(repository.root()).contains(path);
	}

	public Optional<Worktree> find(Repository repository, RunId runId) {
		Path path = worktreePath(repository.root(), runId);
		if (registeredWorktrees(repository.root()).contains(path)) {
			return Optional.of(new Worktree(repository.root(), path, branchName(runId), runId));
		}
		return Optional.empty();
	}

	public Worktree create(Path repository, RunId runId) {
		Repository repo = open(repository);
		return create(repo, runId);
	}

	public Worktree create(Repository repository, RunId runId) {
		requireClean(repository);
		Path path = worktreePath(repository.root(), runId);
		String branch = branchName(runId);
		if (path.equals(repository.root())) {
			throw new GitException("worktree path resolves to the repository itself: " + path);
		}
		if (Files.exists(path)) {
			throw new GitException("worktree path already exists: " + path);
		}
		if (branchExists(repository.root(), branch)) {
			throw new GitException("branch already exists: " + branch);
		}
		ensureFactoryDirectoryExcluded(repository.root());
		Git.Result add = git.run(repository.root(), "worktree", "add", "-b", branch, path.toString(),
				repository.head());
		if (add.exitCode() != 0) {
			throw new GitException("failed to create worktree " + path + " (exit " + add.exitCode() + "):\n"
					+ add.output().strip());
		}
		Path created = path.toAbsolutePath().normalize();
		String checkedOut = git.checked(created, "rev-parse", "--abbrev-ref", "HEAD");
		if (!branch.equals(checkedOut)) {
			throw new GitException("new worktree is on branch '" + checkedOut + "', expected '" + branch + "'");
		}
		return new Worktree(repository.root(), created, branch, runId);
	}

	public DiscardResult discard(Repository repository, RunId runId) {
		Path path = worktreePath(repository.root(), runId);
		String branch = branchName(runId);
		boolean registeredHere = registeredWorktrees(repository.root()).contains(path);
		boolean pathExists = Files.exists(path);
		boolean worktreeRemoved = false;
		if (registeredHere && pathExists) {
			Git.Result remove = git.run(repository.root(), "worktree", "remove", "--force", path.toString());
			if (remove.exitCode() != 0) {
				throw new GitException("failed to remove worktree " + path + " (exit " + remove.exitCode()
						+ "):\n" + remove.output().strip());
			}
			worktreeRemoved = true;
		}
		else if (registeredHere) {
			git.run(repository.root(), "worktree", "prune");
		}
		else if (pathExists) {
			throw new GitException("path exists but is not a registered worktree of " + repository.root()
					+ ": " + path + " (not deleting)");
		}
		boolean branchDeleted = false;
		if (branchExists(repository.root(), branch)) {
			Git.Result delete = git.run(repository.root(), "branch", "-D", branch);
			if (delete.exitCode() != 0) {
				throw new GitException("failed to delete branch " + branch + " (exit " + delete.exitCode()
						+ "):\n" + delete.output().strip());
			}
			branchDeleted = true;
		}
		git.run(repository.root(), "worktree", "prune");
		return new DiscardResult(runId, path, worktreeRemoved, branch, branchDeleted);
	}

	/**
	 * Add {@code .factory/} to the repository's local exclude file, idempotently.
	 * This is deliberately not a tracked {@code .gitignore} edit.
	 */
	public void ensureFactoryDirectoryExcluded(Path repositoryRoot) {
		Path exclude = commonGitDir(repositoryRoot).resolve("info").resolve("exclude");
		try {
			Files.createDirectories(exclude.getParent());
			String existing = Files.exists(exclude) ? Files.readString(exclude, StandardCharsets.UTF_8) : "";
			boolean present = Arrays.stream(existing.split("\\R"))
				.anyMatch((line) -> line.strip().equals(EXCLUDE_ENTRY));
			if (present) {
				return;
			}
			String prefix = existing.isEmpty() || existing.endsWith("\n") ? "" : System.lineSeparator();
			Files.writeString(exclude, prefix + EXCLUDE_ENTRY + System.lineSeparator(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException ex) {
			throw new GitException("cannot update " + exclude, ex);
		}
	}

	private List<String> status(Path root) {
		String output = git.checked(root, "status", "--porcelain=v1", "--untracked-files=normal");
		return output.isBlank() ? List.of() : output.lines().toList();
	}

	private boolean branchExists(Path root, String branch) {
		Git.Result result = git.run(root, "show-ref", "--verify", "--quiet", "refs/heads/" + branch);
		return switch (result.exitCode()) {
			case 0 -> true;
			case 1 -> false;
			default -> throw new GitException("git show-ref failed for " + branch + ":\n" + result.output().strip());
		};
	}

	private Set<Path> registeredWorktrees(Path root) {
		String output = git.checked(root, "worktree", "list", "--porcelain");
		Set<Path> paths = new LinkedHashSet<>();
		output.lines()
			.filter((line) -> line.startsWith("worktree "))
			.forEach((line) -> paths.add(Path.of(line.substring("worktree ".length())).toAbsolutePath().normalize()));
		return paths;
	}

	private Path commonGitDir(Path repositoryRoot) {
		String common = git.checked(repositoryRoot, "rev-parse", "--git-common-dir");
		Path path = Path.of(common);
		return path.isAbsolute() ? path.normalize() : repositoryRoot.resolve(path).normalize();
	}

	public record DiscardResult(RunId runId, Path worktreePath, boolean worktreeRemoved, String branch,
			boolean branchDeleted) {
	}

}

package com.mydeveloperplanet.aifactory.git;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.mydeveloperplanet.aifactory.domain.Repository;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.Worktree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorktreeManagerTest {

	@TempDir
	Path temp;

	private GitFixture fixture;

	private WorktreeManager manager;

	private Repository repository;

	@BeforeEach
	void setUp() throws IOException {
		this.fixture = GitFixture.create(this.temp, "foo");
		this.manager = new WorktreeManager();
		this.repository = this.manager.open(this.fixture.root());
	}

	@Test
	void opensARepository() throws IOException {
		assertThat(this.repository.root()).isEqualTo(this.fixture.root().toRealPath());
		assertThat(this.repository.head()).hasSize(40);
		assertThat(this.repository.headSubject()).isEqualTo("initial");
		assertThat(this.repository.shortHead()).hasSize(7);
	}

	@Test
	void rejectsANonRepository() throws IOException {
		Path notARepo = Files.createDirectories(this.temp.resolve("plain"));
		assertThatThrownBy(() -> this.manager.open(notARepo)).isInstanceOf(GitException.class)
			.hasMessageContaining("not a git repository");
	}

	@Test
	void detectsDirtyTrees() throws IOException {
		Files.writeString(this.fixture.root().resolve("README.md"), "changed");
		assertThat(this.manager.isClean(this.repository)).isFalse();
		assertThatThrownBy(() -> this.manager.requireClean(this.repository))
			.isInstanceOf(GitException.class)
			.hasMessageContaining("dirty");
	}

	@Test
	void detectsUntrackedFilesAsDirty() throws IOException {
		Files.writeString(this.fixture.root().resolve("new.txt"), "untracked");
		assertThat(this.manager.isClean(this.repository)).isFalse();
	}

	@Test
	void createsASiblingWorktreeOnTheRunBranch() {
		RunId runId = RunId.of("abc123");
		Worktree worktree = this.manager.create(this.repository, runId);

		assertThat(worktree.branch()).isEqualTo("factory/abc123");
		assertThat(worktree.path().getFileName().toString()).isEqualTo("foo.factory-abc123");
		assertThat(worktree.path().getParent()).isEqualTo(this.repository.root().getParent());
		assertThat(Files.isDirectory(worktree.path())).isTrue();
		assertThat(this.fixture.git("worktree", "list", "--porcelain")).contains(worktree.path().toString());
		assertThat(new Git().checked(worktree.path(), "rev-parse", "--abbrev-ref", "HEAD"))
			.isEqualTo("factory/abc123");
	}

	@Test
	void excludesTheFactoryDirectoryInTheWorktree() throws IOException {
		Worktree worktree = this.manager.create(this.repository, RunId.of("abc123"));
		Files.createDirectories(worktree.path().resolve(".factory"));
		Files.writeString(worktree.path().resolve(".factory/state.json"), "{}");

		assertThat(new Git().checked(worktree.path(), "status", "--porcelain")).isEmpty();
	}

	@Test
	void refusesToCreateFromADirtyTree() throws IOException {
		Files.writeString(this.fixture.root().resolve("README.md"), "changed");
		assertThatThrownBy(() -> this.manager.create(this.repository, RunId.of("abc123")))
			.isInstanceOf(GitException.class)
			.hasMessageContaining("dirty");
		assertThat(this.manager.worktreePath(this.repository.root(), RunId.of("abc123"))).doesNotExist();
	}

	@Test
	void refusesToOverwriteAnExistingPath() throws IOException {
		Path path = this.manager.worktreePath(this.repository.root(), RunId.of("abc123"));
		Files.createDirectories(path);
		assertThatThrownBy(() -> this.manager.create(this.repository, RunId.of("abc123")))
			.isInstanceOf(GitException.class)
			.hasMessageContaining("already exists");
	}

	@Test
	void discardsWorktreeAndBranch() {
		RunId runId = RunId.of("abc123");
		Worktree worktree = this.manager.create(this.repository, runId);

		WorktreeManager.DiscardResult result = this.manager.discard(this.repository, runId);

		assertThat(result.worktreeRemoved()).isTrue();
		assertThat(result.branchDeleted()).isTrue();
		assertThat(worktree.path()).doesNotExist();
		assertThat(this.fixture.git("branch", "--list", "factory/abc123")).isEmpty();
		assertThat(this.manager.find(this.repository, runId)).isEmpty();
	}

	@Test
	void refusesToDeleteAnUnregisteredDirectory() throws IOException {
		RunId runId = RunId.of("abc123");
		Path path = this.manager.worktreePath(this.repository.root(), runId);
		Files.createDirectories(path);

		assertThatThrownBy(() -> this.manager.discard(this.repository, runId))
			.isInstanceOf(GitException.class)
			.hasMessageContaining("not a registered worktree");
		assertThat(path).isDirectory();
	}

	@Test
	void discardingAnAbsentRunIsANoOp() {
		WorktreeManager.DiscardResult result = this.manager.discard(this.repository, RunId.of("abc123"));
		assertThat(result.worktreeRemoved()).isFalse();
		assertThat(result.branchDeleted()).isFalse();
	}

	@Test
	void reportsWhetherARunExists() {
		RunId runId = RunId.of("abc123");
		assertThat(this.manager.exists(this.repository, runId)).isFalse();
		this.manager.create(this.repository, runId);
		assertThat(this.manager.exists(this.repository, runId)).isTrue();
		assertThat(this.manager.find(this.repository, runId)).isPresent();
	}

}

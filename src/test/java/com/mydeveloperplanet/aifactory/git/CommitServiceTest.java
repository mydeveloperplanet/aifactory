package com.mydeveloperplanet.aifactory.git;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Repository;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.Worktree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommitServiceTest {

	@TempDir
	Path temp;

	private GitFixture fixture;

	private CommitService commits;

	private Worktree worktree;

	@BeforeEach
	void setUp() throws IOException {
		this.fixture = GitFixture.create(this.temp, "foo");
		WorktreeManager worktrees = new WorktreeManager();
		this.commits = new CommitService();
		Repository repository = worktrees.open(this.fixture.root());
		this.worktree = worktrees.create(repository, RunId.of("abc123"));
	}

	@Test
	void commitsWithRunPhaseAndStepTrailers() throws IOException {
		Files.writeString(this.worktree.path().resolve("S1.txt"), "one");

		String hash = this.commits.commit(this.worktree.path(), "S1: add one", this.worktree.runId(),
				Phase.IMPLEMENTING, "S1");

		String message = new Git().checked(this.worktree.path(), "log", "-1", "--format=%B", hash);
		assertThat(message).contains("S1: add one", "Factory-Run: abc123", "Phase: implement", "Step: S1");
		this.commits.verifyTrailers(this.worktree.path(), hash, this.worktree.runId(), Phase.IMPLEMENTING, "S1");
	}

	@Test
	void createsAnEmptyCommitWhenAStepChangedNothing() {
		String hash = this.commits.commit(this.worktree.path(), "S4: verify behaviour", this.worktree.runId(),
				Phase.IMPLEMENTING, "S4");
		assertThat(hash).hasSize(40);
		assertThat(this.commits.lastCommit(this.worktree.path())).hasValue(hash);
	}

	@Test
	void rejectsAMultilineSubject() {
		assertThatThrownBy(() -> this.commits.commit(this.worktree.path(), "S1: add\nmore", this.worktree.runId(),
				Phase.IMPLEMENTING, "S1"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("single line");
	}

	@Test
	void verificationFailsForTheWrongPhase() throws IOException {
		Files.writeString(this.worktree.path().resolve("S1.txt"), "one");
		String hash = this.commits.commit(this.worktree.path(), "S1: add one", this.worktree.runId(),
				Phase.IMPLEMENTING, "S1");

		assertThatThrownBy(() -> this.commits.verifyTrailers(this.worktree.path(), hash, this.worktree.runId(),
				Phase.REVIEWING, "S1"))
			.isInstanceOf(GitException.class)
			.hasMessageContaining("missing trailer 'Phase: review'");
	}

	@Test
	void verificationFailsForTheWrongStep() throws IOException {
		Files.writeString(this.worktree.path().resolve("S1.txt"), "one");
		String hash = this.commits.commit(this.worktree.path(), "S1: add one", this.worktree.runId(),
				Phase.IMPLEMENTING, "S1");

		assertThatThrownBy(() -> this.commits.verifyTrailers(this.worktree.path(), hash, this.worktree.runId(),
				Phase.IMPLEMENTING, "S2"))
			.isInstanceOf(GitException.class)
			.hasMessageContaining("missing trailer 'Step: S2'");
	}

}

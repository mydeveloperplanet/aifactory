package com.mydeveloperplanet.aifactory.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.gate.GateConfigLoader;
import com.mydeveloperplanet.aifactory.gate.GateRunner;
import com.mydeveloperplanet.aifactory.git.GitFixture;
import com.mydeveloperplanet.aifactory.git.WorktreeManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class FactoryCliTest {

	@TempDir
	Path temp;

	private GitFixture fixture;

	private FactoryCli cli;

	private ByteArrayOutputStream out;

	private ByteArrayOutputStream err;

	@BeforeEach
	void setUp() throws IOException {
		this.fixture = GitFixture.create(this.temp, "foo");
		this.out = new ByteArrayOutputStream();
		this.err = new ByteArrayOutputStream();
		FactoryProperties properties = FactoryProperties.defaults();
		Renderer renderer = new Renderer(new PrintStream(this.out, true, StandardCharsets.UTF_8),
				new PrintStream(this.err, true, StandardCharsets.UTF_8));
		this.cli = new FactoryCli(new CommandParser(), new WorktreeManager(),
				new GateConfigLoader(properties), new GateRunner(), renderer, new com.mydeveloperplanet.aifactory.engine.RunEngineFactory() {
					@Override
					public com.mydeveloperplanet.aifactory.engine.RunSession create(Path repo,
							com.mydeveloperplanet.aifactory.engine.EngineEvents events) {
						throw new com.mydeveloperplanet.aifactory.FactoryException("no REPL in this test");
					}

					@Override
					public com.mydeveloperplanet.aifactory.engine.RunSession resume(Path repo,
							com.mydeveloperplanet.aifactory.domain.RunId runId,
							com.mydeveloperplanet.aifactory.engine.EngineEvents events) {
						throw new com.mydeveloperplanet.aifactory.FactoryException("no run " + runId.value() + " under " + repo);
					}
				}, properties);
	}

	@Test
	void checkReportsRepositoryAndWarnsAboutMissingGate() throws IOException {
		int exitCode = this.cli.execute("--repo", this.fixture.root().toString());

		assertThat(exitCode).isZero();
		assertThat(output()).contains("repo      " + this.fixture.root().toRealPath(),
				"status    clean", "gate      (none)", "timeout   15m");
		assertThat(errors()).contains("no .factory.yml");
	}

	@Test
	void checkReportsGateSettings() throws IOException {
		this.fixture.write(".factory.yml", "gate: echo ok\nsetup: echo setup\ntimeout: 12m\n");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString());

		assertThat(exitCode).isZero();
		assertThat(output()).contains("config", ".factory.yml", "gate      echo ok", "setup     echo setup",
				"timeout   12m");
	}

	@Test
	void createsAndDiscardsAWorktree() {
		int createExit = this.cli.execute("--repo", this.fixture.root().toString(), "worktree", "create", "--run",
				"abc123");

		assertThat(createExit).isZero();
		assertThat(output()).contains("run       abc123", "branch    factory/abc123", "foo.factory-abc123");
		Path worktree = this.temp.resolve("foo.factory-abc123");
		assertThat(worktree).isDirectory();

		int discardExit = this.cli.execute("--repo", this.fixture.root().toString(), "discard", "abc123");

		assertThat(discardExit).isZero();
		assertThat(output()).contains("removed", "factory/abc123 (deleted)");
		assertThat(worktree).doesNotExist();
	}

	@Test
	void refusesToCreateFromADirtyCheckout() throws IOException {
		Files.writeString(this.fixture.root().resolve("README.md"), "changed");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "worktree", "create");

		assertThat(exitCode).isEqualTo(1);
		assertThat(errors()).contains("dirty");
	}

	@Test
	void runsAFailingGateInTheCheckout() throws IOException {
		this.fixture.write(".factory.yml", "gate: echo boom >&2; exit 3\ntimeout: 10s\n");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "gate");

		assertThat(exitCode).isEqualTo(1);
		assertThat(output()).contains("status    FAILED (exit 3", "--- last 50 lines ---", "boom");
		assertThat(this.fixture.root().resolve(".factory/gate-1.log")).exists();
	}

	@Test
	void runsTheGateInsideARunWorktreeWithARunArtifact() throws IOException {
		this.fixture.write(".factory.yml", "gate: echo hello-from-worktree\n");
		this.fixture.git("add", "--all");
		this.fixture.git("commit", "-m", "add gate config");
		this.cli.execute("--repo", this.fixture.root().toString(), "worktree", "create", "--run", "abc123");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "gate", "--run", "abc123");

		assertThat(exitCode).isZero();
		assertThat(output()).contains("status    PASSED", "hello-from-worktree");
		assertThat(this.temp.resolve("foo.factory-abc123/docs/factory/abc123/gate-1.log")).exists();
	}

	@Test
	void skippedGateIsNotAFailure() throws IOException {
		this.fixture.write(".factory.yml", "timeout: 10s\n");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "gate");

		assertThat(exitCode).isZero();
		assertThat(output()).contains("gate      (none)");
		assertThat(errors()).contains("no gate configured");
	}

	@Test
	void runsSetupInTheCheckout() throws IOException {
		this.fixture.write(".factory.yml", "setup: echo setup-ok\n");
		this.fixture.git("add", "--all");
		this.fixture.git("commit", "-m", "add factory config");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "setup");

		assertThat(exitCode).isZero();
		assertThat(output()).contains("setup     echo setup-ok", "status    PASSED", "setup-ok");
		assertThat(this.fixture.root().resolve(".factory/setup.log")).exists();
		assertThat(this.fixture.git("status", "--porcelain")).isEmpty();
	}

	@Test
	void setupIsSkippedWhenNotConfigured() throws IOException {
		this.fixture.write(".factory.yml", "gate: echo gate-only\n");

		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "setup");

		assertThat(exitCode).isZero();
		assertThat(output()).contains("setup     (none)");
		assertThat(errors()).contains("no setup command configured");
	}

	@Test
	void resumeDefaultsTheRepositoryToTheCurrentDirectory() {
		int exitCode = this.cli.execute("resume", "abc123");

		assertThat(exitCode).isEqualTo(1);
		assertThat(errors()).contains("no run abc123");
	}

	@Test
	void resumeAcceptsAnExplicitRepository() {
		int exitCode = this.cli.execute("resume", "abc123", "--repo", this.fixture.root().toString());

		assertThat(exitCode).isEqualTo(1);
		assertThat(errors()).contains("no run abc123", this.fixture.root().toString());
	}

	@Test
	void resumeRequiresARunId() {
		int exitCode = this.cli.execute("resume");

		assertThat(exitCode).isEqualTo(2);
		assertThat(errors()).contains("usage: factory resume <runId>");
	}

	@Test
	void usageErrorsExitWithTwo() {
		int exitCode = this.cli.execute();

		assertThat(exitCode).isEqualTo(2);
		assertThat(errors()).contains("missing --repo", "Usage:");
	}

	@Test
	void unknownCommandsExitWithTwo() {
		int exitCode = this.cli.execute("--repo", this.fixture.root().toString(), "deploy");

		assertThat(exitCode).isEqualTo(2);
		assertThat(errors()).contains("unknown command: deploy");
	}

	@Test
	void helpExitsZero() {
		assertThat(this.cli.execute("--help")).isZero();
		assertThat(output()).contains("AI Factory", "worktree create");
	}

	private String output() {
		return this.out.toString(StandardCharsets.UTF_8);
	}

	private String errors() {
		return this.err.toString(StandardCharsets.UTF_8);
	}

}

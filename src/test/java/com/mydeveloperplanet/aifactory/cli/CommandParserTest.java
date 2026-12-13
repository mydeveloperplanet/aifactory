package com.mydeveloperplanet.aifactory.cli;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommandParserTest {

	private final CommandParser parser = new CommandParser();

	@Test
	void parsesDefaultCheck() {
		CliCommand command = parser.parse("--repo", "/tmp/repo");
		assertThat(command).isInstanceOf(CliCommand.Check.class);
		assertThat(((CliCommand.Check) command).repo()).isEqualTo(Path.of("/tmp/repo"));
	}

	@Test
	void parsesEqualsForm() {
		CliCommand command = parser.parse("--repo=/tmp/repo");
		assertThat(((CliCommand.Check) command).repo()).isEqualTo(Path.of("/tmp/repo"));
	}

	@Test
	void parsesWorktreeCreateWithOptionalRunId() {
		CliCommand command = parser.parse("--repo", "/tmp/repo", "worktree", "create", "--run", "abc123");
		assertThat(command).isInstanceOf(CliCommand.CreateWorktree.class);
		CliCommand.CreateWorktree create = (CliCommand.CreateWorktree) command;
		assertThat(create.runId()).contains(com.mydeveloperplanet.aifactory.domain.RunId.of("abc123"));
	}

	@Test
	void parsesWorktreeCreateWithoutRunId() {
		CliCommand.CreateWorktree create = (CliCommand.CreateWorktree) parser.parse("--repo", "/tmp/repo",
				"worktree", "create");
		assertThat(create.runId()).isEmpty();
	}

	@Test
	void parsesDiscard() {
		CliCommand.DiscardWorktree discard = (CliCommand.DiscardWorktree) parser.parse("--repo", "/tmp/repo",
				"discard", "abc123");
		assertThat(discard.runId()).isEqualTo(com.mydeveloperplanet.aifactory.domain.RunId.of("abc123"));
	}

	@Test
	void parsesGateWithRunAndAttempt() {
		CliCommand.RunGate gate = (CliCommand.RunGate) parser.parse("--repo", "/tmp/repo", "gate", "--run",
				"abc123", "--attempt", "2");
		assertThat(gate.runId()).contains(com.mydeveloperplanet.aifactory.domain.RunId.of("abc123"));
		assertThat(gate.attempt()).isEqualTo(2);
		assertThat(gate.worktree()).isEmpty();
	}

	@Test
	void defaultsGateAttemptToOne() {
		CliCommand.RunGate gate = (CliCommand.RunGate) parser.parse("--repo", "/tmp/repo", "gate");
		assertThat(gate.attempt()).isEqualTo(1);
	}

	@Test
	void parsesSetup() {
		CliCommand.RunSetup setup = (CliCommand.RunSetup) parser.parse("--repo", "/tmp/repo", "setup", "--run",
				"abc123");
		assertThat(setup.runId()).contains(com.mydeveloperplanet.aifactory.domain.RunId.of("abc123"));
		assertThat(setup.worktree()).isEmpty();
	}

	@Test
	void rejectsAttemptForSetup() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "setup", "--attempt", "2"))
			.isInstanceOf(CliUsageException.class);
	}

	@Test
	void helpWinsAnywhere() {
		assertThat(parser.parse("--help")).isInstanceOf(CliCommand.Help.class);
		assertThat(parser.parse("--repo", "/tmp/repo", "-h")).isInstanceOf(CliCommand.Help.class);
	}

	@Test
	void rejectsMissingRepo() {
		assertThatThrownBy(() -> parser.parse()).isInstanceOf(CliUsageException.class)
			.hasMessageContaining("missing --repo");
	}

	@Test
	void rejectsUnknownOption() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "--nope"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("unknown option");
	}

	@Test
	void rejectsMissingOptionValue() {
		assertThatThrownBy(() -> parser.parse("--repo")).isInstanceOf(CliUsageException.class)
			.hasMessageContaining("--repo requires a value");
	}

	@Test
	void rejectsInvalidRunId() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "discard", "nope"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("six lowercase hex");
	}

	@Test
	void rejectsInvalidAttempt() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "gate", "--attempt", "0"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("positive integer");
	}

	@Test
	void rejectsDuplicateOption() {
		assertThatThrownBy(() -> parser.parse("--repo", "/a", "--repo", "/b"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("more than once");
	}

	@Test
	void rejectsOptionsForCheck() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "check", "--run", "abc123"))
			.isInstanceOf(CliUsageException.class);
	}

	@Test
	void rejectsUnknownCommand() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "deploy"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("unknown command");
	}

	@Test
	void rejectsExtraGateArguments() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "gate", "now"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("no positional arguments");
	}

	@Test
	void parsesRunWithAnOptionalInlineRequest() {
		CliCommand.Run run = (CliCommand.Run) parser.parse("--repo", "/tmp/repo", "run", "Add", "projects");

		assertThat(run.repo()).isEqualTo(Path.of("/tmp/repo"));
		assertThat(run.request()).contains("Add projects");
		assertThat(((CliCommand.Run) parser.parse("--repo", "/tmp/repo", "run")).request()).isEmpty();
	}

	@Test
	void parsesResumeWithAnExplicitRepository() {
		CliCommand.Resume resume = (CliCommand.Resume) parser.parse("--repo", "/tmp/repo", "resume", "abc123");

		assertThat(resume.repo()).isEqualTo(Path.of("/tmp/repo"));
		assertThat(resume.runId()).isEqualTo(com.mydeveloperplanet.aifactory.domain.RunId.of("abc123"));
	}

	@Test
	void resumeDefaultsTheRepositoryToTheCurrentDirectory() {
		CliCommand.Resume resume = (CliCommand.Resume) parser.parse("resume", "abc123");

		assertThat(resume.repo()).isEqualTo(Path.of(""));
		assertThat(resume.runId()).isEqualTo(com.mydeveloperplanet.aifactory.domain.RunId.of("abc123"));
	}

	@Test
	void rejectsResumeWithoutARunId() {
		assertThatThrownBy(() -> parser.parse("--repo", "/tmp/repo", "resume"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("usage: factory resume <runId>");
	}

	@Test
	void plainReplTextIsFeedback() {
		ReplCommand command = parser.parseRepl("looks good, but change X");

		assertThat(command).isInstanceOf(ReplCommand.Feedback.class);
		assertThat(((ReplCommand.Feedback) command).text()).isEqualTo("looks good, but change X");
	}

	@Test
	void parsesReplApprovalAndForce() {
		assertThat(parser.parseRepl("/approve")).isEqualTo(new ReplCommand.Approve(false));
		assertThat(parser.parseRepl("/approve --force")).isEqualTo(new ReplCommand.Approve(true));
	}

	@Test
	void parsesReplCommentAndShow() {
		assertThat(parser.parseRepl("/comment F2: use ProblemDetail"))
			.isEqualTo(new ReplCommand.Comment("F2: use ProblemDetail"));

		ReplCommand.Show show = (ReplCommand.Show) parser.parseRepl("/show plan 2");
		assertThat(show.artifact()).isEqualTo("plan");
		assertThat(show.index()).hasValue(2);
		assertThat(((ReplCommand.Show) parser.parseRepl("/show brief")).index()).isEmpty();
	}

	@Test
	void parsesReplRetryAsItsOwnCommand() {
		assertThat(parser.parseRepl("/retry")).isEqualTo(new ReplCommand.Retry());
		assertThatThrownBy(() -> parser.parseRepl("/retry now"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("/retry");
	}

	@Test
	void rejectsUnknownSlashCommandBecauseOnlySlashCommandsAct() {
		assertThatThrownBy(() -> parser.parseRepl("/deploy"))
			.isInstanceOf(CliUsageException.class)
			.hasMessageContaining("unknown command");
	}

	@Test
	void blankLineIsNotFeedback() {
		assertThat(parser.parseRepl("   ")).isInstanceOf(ReplCommand.Blank.class);
	}

}

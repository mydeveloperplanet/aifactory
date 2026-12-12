package com.mydeveloperplanet.aifactory.cli;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.FactoryException;
import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.GateResult;
import com.mydeveloperplanet.aifactory.domain.Repository;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.Worktree;
import com.mydeveloperplanet.aifactory.engine.RunEngineFactory;
import com.mydeveloperplanet.aifactory.gate.GateConfig;
import com.mydeveloperplanet.aifactory.gate.GateConfigLoader;
import com.mydeveloperplanet.aifactory.gate.GateRunner;
import com.mydeveloperplanet.aifactory.git.WorktreeManager;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * CLI command dispatcher: the M0 repository/worktree/gate commands plus the M2 plan
 * loop. It is an {@link ApplicationRunner} so the REPL starts inside Spring Boot, and an
 * {@link ExitCodeGenerator} so shell scripts get a meaningful exit status.
 */
@Component
@ConditionalOnProperty(prefix = "factory.cli", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FactoryCli implements ApplicationRunner, ExitCodeGenerator {

	private final CommandParser parser;

	private final WorktreeManager worktrees;

	private final GateConfigLoader gateConfigs;

	private final GateRunner gates;

	private final Renderer renderer;

	private final RunEngineFactory engineFactory;

	private final FactoryProperties properties;

	private volatile int exitCode;

	public FactoryCli(CommandParser parser, WorktreeManager worktrees, GateConfigLoader gateConfigs,
			GateRunner gates, Renderer renderer, RunEngineFactory engineFactory, FactoryProperties properties) {
		this.parser = parser;
		this.worktrees = worktrees;
		this.gateConfigs = gateConfigs;
		this.gates = gates;
		this.renderer = renderer;
		this.engineFactory = engineFactory;
		this.properties = properties;
	}

	@Override
	public void run(ApplicationArguments args) {
		this.exitCode = execute(args.getSourceArgs());
	}

	public int execute(String... args) {
		try {
			return dispatch(parser.parse(args));
		}
		catch (CliUsageException ex) {
			renderer.error("%s", ex.getMessage());
			renderer.blank();
			renderer.errorPrint(CommandParser.USAGE);
			return 2;
		}
		catch (FactoryException ex) {
			renderer.error("%s", ex.getMessage());
			return 1;
		}
		catch (RuntimeException ex) {
			String message = (ex.getMessage() == null) ? ex.getClass().getSimpleName() : ex.getMessage();
			renderer.error("unexpected failure: %s", message);
			renderer.exception(ex);
			return 1;
		}
	}

	@Override
	public int getExitCode() {
		return this.exitCode;
	}

	private int dispatch(CliCommand command) {
		return switch (command) {
			case CliCommand.Help ignored -> {
				renderer.print(CommandParser.USAGE);
				yield 0;
			}
			case CliCommand.Check check -> {
				check(check.repo());
				yield 0;
			}
			case CliCommand.Run run -> runRepl(run);
			case CliCommand.Resume resume -> runReplResume(resume);
			case CliCommand.CreateWorktree create -> {
				createWorktree(create);
				yield 0;
			}
			case CliCommand.DiscardWorktree discard -> {
				discard(discard);
				yield 0;
			}
			case CliCommand.RunGate gate -> gate(gate);
			case CliCommand.RunSetup setup -> setup(setup);
		};
	}

	private int runRepl(CliCommand.Run command) {
		BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
		return new Repl(this.renderer, this.engineFactory, this.properties, input).run(command.repo(),
				command.request());
	}

	private int runReplResume(CliCommand.Resume command) {
		BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
		return new Repl(this.renderer, this.engineFactory, this.properties, input).resume(command.repo(),
				command.runId());
	}

	private void check(Path candidate) {
		Repository repository = worktrees.open(candidate);
		boolean clean = worktrees.isClean(repository);
		GateConfig config = gateConfigs.load(repository.root());
		Optional<Path> configFile = gateConfigs.configFile(repository.root());

		renderer.line("repo      %s", repository.root());
		renderer.line("head      %s %s", repository.shortHead(), repository.headSubject());
		renderer.line("status    %s", clean ? "clean" : "DIRTY");
		configFile.ifPresentOrElse((file) -> renderer.line("config    %s", file), () -> renderer
			.warning("no .factory.yml found in %s; no gate is configured", repository.root()));
		renderer.line("gate      %s", config.gate().orElse("(none)"));
		renderer.line("setup     %s", config.setup().orElse("(none)"));
		renderer.line("timeout   %s", human(config.timeout()));
	}

	private void createWorktree(CliCommand.CreateWorktree command) {
		Repository repository = worktrees.open(command.repo());
		RunId runId = command.runId().orElseGet(() -> nextRunId(repository));
		Worktree worktree = worktrees.create(repository, runId);

		renderer.line("run       %s", runId);
		renderer.line("branch    %s", worktree.branch());
		renderer.line("worktree  %s", worktree.path());
		renderer.line("base      %s %s", repository.shortHead(), repository.headSubject());
		renderer.blank();
		renderer.line("next      git -C %s merge %s", repository.root(), worktree.branch());
		renderer.line("          factory --repo %s discard %s", repository.root(), runId);
	}

	private void discard(CliCommand.DiscardWorktree command) {
		Repository repository = worktrees.open(command.repo());
		WorktreeManager.DiscardResult result = worktrees.discard(repository, command.runId());
		if (!result.worktreeRemoved() && !result.branchDeleted()) {
			renderer.line("nothing to discard for run %s", command.runId());
			return;
		}
		if (result.worktreeRemoved()) {
			renderer.line("removed   %s", result.worktreePath());
		}
		if (result.branchDeleted()) {
			renderer.line("branch    %s (deleted)", result.branch());
		}
	}

	private int gate(CliCommand.RunGate command) {
		Repository repository = worktrees.open(command.repo());
		Path worktree = resolveWorktree(repository, command.worktree(), command.runId(), "gate");
		if (!Files.isDirectory(worktree)) {
			throw new FactoryException("worktree not found: " + worktree);
		}
		GateConfig config = gateConfigs.load(worktree);
		Path logFile = artifactOrStateFile(worktree, command.runId(), "gate-" + command.attempt() + ".log");
		if (command.runId().isEmpty()) {
			worktrees.ensureFactoryDirectoryExcluded(worktree);
		}
		GateResult result = gates.runGate(worktree, config, logFile);

		renderer.line("gate      %s", result.skipped() ? "(none)" : result.command());
		renderer.line("worktree  %s", worktree);
		if (result.skipped()) {
			renderer.warning("no gate configured in %s; nothing to run", worktree);
			return 0;
		}
		renderer.line("status    %s (exit %d, %s)", result.status(), result.exitCode(),
				human(result.duration()));
		result.logFile().ifPresent((file) -> renderer.line("log       %s", file));
		if (!result.success()) {
			renderer.blank();
			renderer.line("--- last %d lines ---", GateRunner.TAIL_LINES);
			result.tail().forEach(renderer::line);
		}
		return result.success() ? 0 : 1;
	}

	/**
	 * Runs {@code setup} once in a worktree. Unlike gate output, setup output is
	 * plumbing rather than part of the run's public record, so its log lives under
	 * the uncommitted {@code .factory/} directory.
	 */
	private int setup(CliCommand.RunSetup command) {
		Repository repository = worktrees.open(command.repo());
		Path worktree = resolveWorktree(repository, command.worktree(), command.runId(), "setup");
		if (!Files.isDirectory(worktree)) {
			throw new FactoryException("worktree not found: " + worktree);
		}
		worktrees.ensureFactoryDirectoryExcluded(worktree);
		GateConfig config = gateConfigs.load(worktree);
		Path logFile = worktree.resolve(".factory").resolve("setup.log");
		GateResult result = gates.runSetup(worktree, config, logFile);

		renderer.line("setup     %s", result.skipped() ? "(none)" : result.command());
		renderer.line("worktree  %s", worktree);
		if (result.skipped()) {
			renderer.warning("no setup command configured in %s; nothing to run", worktree);
			return 0;
		}
		renderer.line("status    %s (exit %d, %s)", result.status(), result.exitCode(),
				human(result.duration()));
		result.logFile().ifPresent((file) -> renderer.line("log       %s", file));
		if (!result.success()) {
			renderer.blank();
			renderer.line("--- last %d lines ---", GateRunner.TAIL_LINES);
			result.tail().forEach(renderer::line);
		}
		return result.success() ? 0 : 1;
	}

	private Path resolveWorktree(Repository repository, Optional<Path> explicit, Optional<RunId> runId,
			String purpose) {
		if (explicit.isPresent()) {
			return explicit.get().toAbsolutePath().normalize();
		}
		if (runId.isPresent()) {
			return worktrees.worktreePath(repository.root(), runId.get());
		}
		renderer.warning("running %s in the repository checkout; it normally runs in a run worktree", purpose);
		return repository.root();
	}

	/**
	 * A run's artifacts are committed under {@code docs/factory/<runId>/}; anything
	 * else (including a gate in the user's checkout) goes to {@code .factory/}.
	 */
	private static Path artifactOrStateFile(Path worktree, Optional<RunId> runId, String fileName) {
		if (runId.isPresent()) {
			return worktree.resolve("docs").resolve("factory").resolve(runId.get().value()).resolve(fileName);
		}
		return worktree.resolve(".factory").resolve(fileName);
	}

	private RunId nextRunId(Repository repository) {
		for (int attempt = 0; attempt < 10; attempt++) {
			RunId candidate = RunId.generate();
			if (!worktrees.exists(repository, candidate)) {
				return candidate;
			}
		}
		throw new FactoryException("could not allocate a unique run id");
	}

	private static String human(Duration duration) {
		long millis = duration.toMillis();
		if (millis < 1000) {
			return millis + "ms";
		}
		if (duration.toSeconds() < 60) {
			if (millis % 1000 == 0) {
				return duration.toSeconds() + "s";
			}
			return String.format(Locale.ROOT, "%.1fs", millis / 1000.0);
		}
		if (duration.toMinutes() < 60) {
			return duration.toMinutes() + "m";
		}
		return duration.toHours() + "h";
	}

}

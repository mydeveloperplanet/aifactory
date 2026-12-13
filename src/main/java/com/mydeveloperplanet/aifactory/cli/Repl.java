package com.mydeveloperplanet.aifactory.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.mydeveloperplanet.aifactory.FactoryException;
import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.engine.EngineEvents;
import com.mydeveloperplanet.aifactory.engine.RunEngine;
import com.mydeveloperplanet.aifactory.engine.RunEngineFactory;
import com.mydeveloperplanet.aifactory.engine.RunSession;
import com.mydeveloperplanet.aifactory.engine.RunState;
import com.mydeveloperplanet.aifactory.engine.RunTranscript;

/**
 * The interactive plan loop. Input is read on the calling thread while a phase prompt
 * runs on a virtual thread (D16), so text typed during planning is steered, not queued
 * behind the prompt.
 */
public final class Repl {

	private static final Pattern PLAN_BRIEF = Pattern.compile("plan-(\\d+)\\.md");

	private static final Pattern INTAKE_BRIEF = Pattern.compile("intake-(\\d+)\\.md");

	private final Renderer renderer;

	private final RunEngineFactory engineFactory;

	private final FactoryProperties properties;

	private final BufferedReader input;

	private final CommandParser parser = new CommandParser();

	public Repl(Renderer renderer, RunEngineFactory engineFactory, FactoryProperties properties, BufferedReader input) {
		this.renderer = renderer;
		this.engineFactory = engineFactory;
		this.properties = properties;
		this.input = input;
	}

	public int run(Path repository, Optional<String> initialRequest) {
		RunSession session;
		try {
			session = this.engineFactory.create(repository, events());
		}
		catch (FactoryException | IllegalStateException ex) {
			this.renderer.error("%s", ex.getMessage());
			return 1;
		}
		session.transcript().append("engine", "run started");
		return drive(session, initialRequest, false);
	}

	public int resume(Path repository, com.mydeveloperplanet.aifactory.domain.RunId runId) {
		RunSession session;
		try {
			session = this.engineFactory.resume(repository, runId, events());
		}
		catch (FactoryException | IllegalStateException ex) {
			this.renderer.error("%s", ex.getMessage());
			return 1;
		}
		session.transcript().append("engine", "run resumed");
		return drive(session, Optional.empty(), true);
	}

	private EngineEvents events() {
		return new EngineEvents() {
			@Override
			public void info(String message) {
				synchronized (Repl.this.renderer) {
					Repl.this.renderer.line("%s", message);
				}
			}

			@Override
			public void warn(String message) {
				synchronized (Repl.this.renderer) {
					Repl.this.renderer.warning("%s", message);
				}
			}
		};
	}

	private int drive(RunSession session, Optional<String> initialRequest, boolean resumed) {
		RunEngine engine = session.engine();
		RunTranscript transcript = session.transcript();
		RunState state = engine.state();
		this.renderer.line("run       %s", state.run().id());
		this.renderer.line("branch    %s", state.run().branch());
		this.renderer.line("worktree  %s", state.run().worktree());
		this.renderer.line(resumed ? "resumed   %s" : "type the work you want, then /start (or /help)",
				state.phase().name());

		int exitCode = 0;
		try {
			if (resumed) {
				engine.resumeAfterRestart();
			}
			else if (initialRequest.isPresent()) {
				engine.request(initialRequest.get());
			}
			exitCode = loop(engine);
		}
		finally {
			RunState finalState = engine.state();
			try {
				transcript.append("engine", "repl closed in phase " + finalState.phase().name());
				engine.close();
			}
			catch (RuntimeException ex) {
				this.renderer.warning("could not close the run cleanly: %s", ex.getMessage());
			}
			this.renderer.blank();
			this.renderer.line("run       %s (%s)", finalState.run().id(), finalState.phase().name());
			this.renderer.line("worktree  %s", finalState.run().worktree());
			if (finalState.phase() == Phase.PAUSED) {
				this.renderer.line("next      factory --repo %s resume %s", finalState.run().repository(),
						finalState.run().id());
			}
			else if (finalState.phase() != Phase.FAILED) {
				this.renderer.line("next      git -C %s merge %s", finalState.run().repository(),
						finalState.run().branch());
			}
			if (finalState.phase() != Phase.PAUSED) {
				this.renderer.line("          factory --repo %s discard %s", finalState.run().repository(),
						finalState.run().id());
			}
		}
		return exitCode;
	}

	private int loop(RunEngine engine) {
		while (true) {
			this.renderer.print("factory> ");
			this.renderer.flush();
			String line;
			try {
				line = this.input.readLine();
			}
			catch (IOException ex) {
				this.renderer.error("cannot read stdin: %s", ex.getMessage());
				return 1;
			}
			if (line == null) {
				engine.pauseForQuit();
				return 0;
			}
			ReplCommand command;
			try {
				command = this.parser.parseRepl(line);
			}
			catch (CliUsageException ex) {
				this.renderer.error("%s", ex.getMessage());
				continue;
			}
			try {
				if (dispatch(engine, command)) {
					return 0;
				}
			}
			catch (CliUsageException ex) {
				this.renderer.error("%s", ex.getMessage());
			}
			catch (FactoryException ex) {
				this.renderer.error("%s", ex.getMessage());
			}
			catch (RuntimeException ex) {
				this.renderer.error("unexpected failure: %s", (ex.getMessage() == null) ? ex.getClass().getSimpleName()
						: ex.getMessage());
				this.renderer.exception(ex);
			}
		}
	}

	/** @return true when the REPL should stop */
	private boolean dispatch(RunEngine engine, ReplCommand command) {
		switch (command) {
			case ReplCommand.Blank ignored -> {
				return false;
			}
			case ReplCommand.Feedback feedback -> {
				engine.request(feedback.text());
				return false;
			}
			case ReplCommand.Start ignored -> {
				engine.start();
				return false;
			}
			case ReplCommand.Approve approve -> {
				engine.approve(approve.force());
				return false;
			}
			case ReplCommand.Comment comment -> {
				engine.feedback(comment.text());
				return false;
			}
			case ReplCommand.Show show -> {
				show(engine, show);
				return false;
			}
			case ReplCommand.Status ignored -> {
				status(engine);
				return false;
			}
			case ReplCommand.Gate ignored -> {
				engine.runGateNow();
				return false;
			}
			case ReplCommand.Pause ignored -> {
				engine.pause();
				return false;
			}
			case ReplCommand.Resume ignored -> {
				engine.resume(true);
				return false;
			}
			case ReplCommand.Retry ignored -> {
				engine.retry();
				return false;
			}
			case ReplCommand.Abort ignored -> {
				engine.abort();
				return true;
			}
			case ReplCommand.Help ignored -> {
				this.renderer.print(CommandParser.REPL_USAGE);
				return false;
			}
			case ReplCommand.Quit ignored -> {
				engine.pauseForQuit();
				return true;
			}
		}
	}

	private void status(RunEngine engine) {
		RunState state = engine.state();
		this.renderer.print(StatusTable.render(state, engine.plan(), this.properties, engine.busy()));
	}

	private void showDiff(RunState state) {
		try {
			String base = state.run().baseHead();
			java.util.List<String> command = java.util.List.of("git", "-C", state.run().worktree().toString(), "diff",
					"--stat", base);
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			String out = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			int exit = process.waitFor();
			if (exit != 0) {
				this.renderer.error("git diff failed: %s", out.strip());
				return;
			}
			this.renderer.line("--- git diff --stat (since " + base + ") ---");
			if (out.isBlank()) {
				this.renderer.line("(no changes since the base commit)");
			}
			else {
				this.renderer.print(out);
				if (!out.endsWith("\n")) {
					this.renderer.blank();
				}
			}
			Process diff = new ProcessBuilder(
					java.util.List.of("git", "-C", state.run().worktree().toString(), "diff", base))
				.redirectErrorStream(true).start();
			String body = new String(diff.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			diff.waitFor();
			if (!body.isBlank()) {
				this.renderer.line("--- git diff ---");
				this.renderer.print(body);
				if (!body.endsWith("\n")) {
					this.renderer.blank();
				}
			}
		}
		catch (IOException | InterruptedException ex) {
			if (ex instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			this.renderer.error("cannot show diff: %s", ex.getMessage());
		}
	}

	private static Path latestArtifact(Path directory, String prefix, String suffix, OptionalInt index) {
		if (index.isPresent()) {
			return directory.resolve(prefix + index.getAsInt() + suffix);
		}
		if (!Files.isDirectory(directory)) {
			return null;
		}
		try (Stream<Path> files = Files.list(directory)) {
			return files.filter(Files::isRegularFile)
				.map(Path::getFileName)
				.map(Path::toString)
				.filter((name) -> name.startsWith(prefix) && name.endsWith(suffix))
				.map((name) -> name.substring(prefix.length(), name.length() - suffix.length()))
				.filter((n) -> n.matches("\\d+"))
				.mapToInt(Integer::parseInt)
				.max()
				.stream()
				.mapToObj((n) -> directory.resolve(prefix + n + suffix))
				.findFirst()
				.orElse(null);
		}
		catch (IOException ex) {
			return null;
		}
	}

	private void show(RunEngine engine, ReplCommand.Show show) {
		RunState state = engine.state();
		Path file;
		switch (show.artifact()) {
			case "plan" -> file = state.run().artifacts().resolve("plan.md");
			case "request" -> file = state.run().artifacts().resolve("request.md");
			case "log" -> file = state.run().factoryDir().resolve("transcript.log");
			case "brief" -> file = brief(state, show.index());
			case "gate" -> file = latestArtifact(state.run().artifacts(), "gate-", ".log", show.index());
			case "review" -> file = latestArtifact(state.run().artifacts(), "review-", ".md", show.index());
			case "diff" -> {
				showDiff(state);
				return;
			}
			default -> {
				this.renderer.warning("unknown artifact '%s'; try plan, request, log, brief, gate, review or diff", show.artifact());
				return;
			}
		}
		if (file == null || !Files.isRegularFile(file)) {
			this.renderer.warning("no %s artifact yet", show.artifact());
			return;
		}
		this.renderer.line("--- %s ---", file);
		try {
			String content = Files.readString(file, StandardCharsets.UTF_8);
			this.renderer.print(content);
			if (!content.endsWith("\n")) {
				this.renderer.blank();
			}
		}
		catch (IOException ex) {
			this.renderer.error("cannot read %s: %s", file, ex.getMessage());
		}
	}

	private Path brief(RunState state, OptionalInt index) {
		Path directory = state.run().factoryDir().resolve("briefs");
		if (index.isPresent()) {
			Path named = directory.resolve("plan-" + index.getAsInt() + ".md");
			return Files.isRegularFile(named) ? named : directory.resolve("intake-" + index.getAsInt() + ".md");
		}
		Path latestPlan = latest(directory, PLAN_BRIEF);
		return (latestPlan != null) ? latestPlan : latest(directory, INTAKE_BRIEF);
	}

	private static Path latest(Path directory, Pattern pattern) {
		if (!Files.isDirectory(directory)) {
			return null;
		}
		AtomicReference<Path> latest = new AtomicReference<>();
		try (Stream<Path> files = Files.list(directory)) {
			files.filter(Files::isRegularFile)
				.filter((file) -> pattern.matcher(file.getFileName().toString()).matches())
				.sorted(Comparator.comparingInt((Path file) -> number(pattern, file)))
				.forEach(latest::set);
		}
		catch (IOException ex) {
			return null;
		}
		return latest.get();
	}

	private static int number(Pattern pattern, Path file) {
		Matcher matcher = pattern.matcher(file.getFileName().toString());
		return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
	}

}

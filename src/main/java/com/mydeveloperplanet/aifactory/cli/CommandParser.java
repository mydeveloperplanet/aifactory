package com.mydeveloperplanet.aifactory.cli;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.RunId;
import org.springframework.stereotype.Component;

/**
 * Pure argument parser. Anything that is not a known command line shape is a
 * {@link CliUsageException}; the REPL's {@code /}-commands are a separate vocabulary
 * and arrive in M2.
 */
@Component
public class CommandParser {

	public static final String USAGE = """
			AI Factory — M0 skeleton

			Usage:
			  factory --repo <path> [check]
			  factory --repo <path> worktree create [--run <runId>]
			  factory --repo <path> discard <runId>
			  factory --repo <path> gate [--worktree <path>] [--run <runId>] [--attempt <n>]
			  factory --repo <path> setup [--worktree <path>] [--run <runId>]
			  factory --help

			Global options:
			  --repo <path>      target git repository (required)
			  --help, -h         show this help

			Commands:
			  check              validate the repository and show .factory.yml settings (default)
			  worktree create    create branch factory/<runId> in a sibling worktree
			  discard <runId>    remove the run's worktree and branch
			  gate               run the configured gate; --run picks the run's worktree and log
			  setup              run the configured setup command once for a worktree

			The gate is read from .factory.yml at the repository root:

			  gate: ./mvnw -q verify
			  setup: ./mvnw -q -DskipTests install
			  timeout: 900s
			""";

	public CliCommand parse(String... args) {
		Path repo = null;
		Path worktree = null;
		RunId runId = null;
		Integer attempt = null;
		List<String> positionals = new ArrayList<>();

		for (int index = 0; index < args.length; index++) {
			String argument = args[index];
			switch (argument) {
				case "--help", "-h" -> {
					return new CliCommand.Help();
				}
				case "--repo" -> repo = once(repo, path(value(args, ++index, "--repo"), "--repo"), "--repo");
				case "--worktree" ->
					worktree = once(worktree, path(value(args, ++index, "--worktree"), "--worktree"),
							"--worktree");
				case "--run" -> runId = once(runId, runId(value(args, ++index, "--run")), "--run");
				case "--attempt" -> attempt = once(attempt, attempt(value(args, ++index, "--attempt")), "--attempt");
				default -> {
					if (argument.startsWith("--repo=")) {
						repo = once(repo, path(argument.substring("--repo=".length()), "--repo"), "--repo");
					}
					else if (argument.startsWith("--worktree=")) {
						worktree = once(worktree,
								path(argument.substring("--worktree=".length()), "--worktree"), "--worktree");
					}
					else if (argument.startsWith("--run=")) {
						runId = once(runId, runId(argument.substring("--run=".length())), "--run");
					}
					else if (argument.startsWith("--attempt=")) {
						attempt = once(attempt, attempt(argument.substring("--attempt=".length())), "--attempt");
					}
					else if (argument.startsWith("-")) {
						throw new CliUsageException("unknown option: " + argument);
					}
					else {
						positionals.add(argument);
					}
				}
			}
		}

		if (positionals.isEmpty()) {
			reject("check", worktree, runId, attempt);
			return new CliCommand.Check(requireRepo(repo));
		}

		String command = positionals.getFirst();
		return switch (command) {
			case "help" -> new CliCommand.Help();
			case "check" -> {
				if (positionals.size() != 1) {
					throw new CliUsageException("check takes no arguments");
				}
				reject("check", worktree, runId, attempt);
				yield new CliCommand.Check(requireRepo(repo));
			}
			case "worktree" -> {
				if (positionals.size() != 2 || !"create".equals(positionals.get(1))) {
					throw new CliUsageException(
							"usage: factory --repo <path> worktree create [--run <runId>]");
				}
				reject("worktree create", worktree, attempt);
				yield new CliCommand.CreateWorktree(requireRepo(repo), Optional.ofNullable(runId));
			}
			case "discard" -> {
				if (positionals.size() != 2) {
					throw new CliUsageException("usage: factory --repo <path> discard <runId>");
				}
				reject("discard", worktree, runId, attempt);
				yield new CliCommand.DiscardWorktree(requireRepo(repo), runId(positionals.get(1)));
			}
			case "gate" -> {
				if (positionals.size() != 1) {
					throw new CliUsageException("gate takes no positional arguments");
				}
				yield new CliCommand.RunGate(requireRepo(repo), Optional.ofNullable(worktree),
						Optional.ofNullable(runId), (attempt == null) ? 1 : attempt);
			}
			case "setup" -> {
				if (positionals.size() != 1) {
					throw new CliUsageException("setup takes no positional arguments");
				}
				reject("setup", attempt);
				yield new CliCommand.RunSetup(requireRepo(repo), Optional.ofNullable(worktree),
						Optional.ofNullable(runId));
			}
			default -> throw new CliUsageException("unknown command: " + command);
		};
	}

	private static String value(String[] args, int index, String option) {
		if (index >= args.length) {
			throw new CliUsageException(option + " requires a value");
		}
		String value = args[index];
		if (value.startsWith("--")) {
			throw new CliUsageException(option + " requires a value");
		}
		return value;
	}

	private static Path path(String value, String option) {
		if (value.isBlank()) {
			throw new CliUsageException(option + " must not be blank");
		}
		try {
			return Path.of(value);
		}
		catch (InvalidPathException ex) {
			throw new CliUsageException("invalid path for " + option + ": " + value);
		}
	}

	private static RunId runId(String value) {
		try {
			return RunId.of(value);
		}
		catch (IllegalArgumentException ex) {
			throw new CliUsageException(ex.getMessage());
		}
	}

	private static int attempt(String value) {
		try {
			int parsed = Integer.parseInt(value);
			if (parsed < 1) {
				throw new NumberFormatException("not positive");
			}
			return parsed;
		}
		catch (NumberFormatException ex) {
			throw new CliUsageException("--attempt must be a positive integer");
		}
	}

	private static Path requireRepo(Path repo) {
		if (repo == null) {
			throw new CliUsageException("missing --repo <path>");
		}
		return repo;
	}

	private static void reject(String command, Object... options) {
		for (Object option : options) {
			if (option != null) {
				throw new CliUsageException(command + " does not accept the supplied option");
			}
		}
	}

	private static <T> T once(T current, T value, String option) {
		if (current != null) {
			throw new CliUsageException(option + " specified more than once");
		}
		return value;
	}

}

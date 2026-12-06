package com.mydeveloperplanet.aifactory.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal, non-interactive git runner. All commands are scoped with {@code git -C}
 * so the factory never depends on the process working directory.
 */
final class Git {

	record Result(int exitCode, String output) {
	}

	private final String executable;

	Git() {
		this("git");
	}

	Git(String executable) {
		this.executable = executable;
	}

	Result run(Path directory, String... arguments) {
		List<String> command = new ArrayList<>();
		command.add(executable);
		command.add("-C");
		command.add(directory.toString());
		command.addAll(List.of(arguments));
		ProcessBuilder builder = new ProcessBuilder(command)
			.directory(directory.toFile())
			.redirectErrorStream(true);
		// Never let a missing credential turn a local command into an interactive prompt.
		builder.environment().put("GIT_TERMINAL_PROMPT", "0");
		try {
			Process process = builder.start();
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			int exitCode = process.waitFor();
			return new Result(exitCode, output);
		}
		catch (IOException ex) {
			throw new GitException("failed to run: " + String.join(" ", command), ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new GitException("interrupted while running: " + String.join(" ", command), ex);
		}
	}

	String checked(Path directory, String... arguments) {
		Result result = run(directory, arguments);
		if (result.exitCode() != 0) {
			String detail = result.output().isBlank() ? "" : ":\n" + result.output().strip();
			throw new GitException("git " + String.join(" ", arguments) + " failed in " + directory
					+ " (exit " + result.exitCode() + ")" + detail);
		}
		return result.output().strip();
	}

}

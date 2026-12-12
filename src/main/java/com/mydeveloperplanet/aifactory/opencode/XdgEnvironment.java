package com.mydeveloperplanet.aifactory.opencode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Verifies the D8 promise that nothing resolves under the user's {@code $HOME}.
 *
 * <p>{@code opencode debug paths} prints the directories the server will use. When it
 * reports a path under {@code $HOME} that is not under the run's pinned XDG root, the
 * caller falls back to a per-run {@code HOME} (open spike 2).
 */
public final class XdgEnvironment {

	private XdgEnvironment() {
	}

	/**
	 * @param xdgRoot the {@code <worktree>/.factory/xdg} directory
	 * @param home the user's home directory
	 * @param debugPaths the output of {@code opencode debug paths}
	 * @return true when any absolute path escapes the run's XDG root into {@code home}
	 */
	public static boolean escapesHome(Path xdgRoot, Path home, String debugPaths) {
		if (debugPaths == null || debugPaths.isBlank()) {
			return false;
		}
		Path root = xdgRoot.toAbsolutePath().normalize();
		Path homePath = home.toAbsolutePath().normalize();
		for (String raw : debugPaths.split("\\R")) {
			String line = raw.strip();
			if (line.isEmpty()) {
				continue;
			}
			int colon = line.indexOf(':');
			String value = (colon >= 0) ? line.substring(colon + 1).strip() : line;
			if (value.isEmpty() || value.equalsIgnoreCase("false")) {
				continue;
			}
			if (!value.startsWith("/") && !value.matches("^[A-Za-z]:[\\\\/].*")) {
				continue;
			}
			Path resolved;
			try {
				resolved = Path.of(value).toAbsolutePath().normalize();
			}
			catch (RuntimeException ex) {
				continue;
			}
			if (resolved.startsWith(homePath) && !resolved.startsWith(root)) {
				return true;
			}
		}
		return false;
	}

	/** Runs {@code opencode debug paths}; empty when the command is missing or slow. */
	public static Optional<String> probe(String executable, Path workDirectory, Map<String, String> environment,
			Duration timeout) {
		try {
			ProcessBuilder builder = new ProcessBuilder(executable, "debug", "paths");
			builder.directory(workDirectory.toFile());
			builder.redirectErrorStream(true);
			builder.environment().putAll(environment);
			Process process = builder.start();
			boolean finished = process.waitFor(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
			if (!finished) {
				process.destroyForcibly();
				return Optional.empty();
			}
			byte[] output = process.getInputStream().readAllBytes();
			return Optional.of(new String(output, StandardCharsets.UTF_8));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
		catch (Exception ex) {
			return Optional.empty();
		}
	}

}

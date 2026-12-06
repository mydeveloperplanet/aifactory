package com.mydeveloperplanet.aifactory.gate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import com.mydeveloperplanet.aifactory.domain.GateResult;
import org.springframework.stereotype.Component;

/**
 * Runs the configured gate/setup command in a worktree. Output is read on a virtual
 * thread (so a chatty command cannot fill the pipe), only the last
 * {@value #TAIL_LINES} lines are kept, and a timeout kills the whole process tree.
 */
@Component
public class GateRunner {

	public static final int TAIL_LINES = 50;

	private static final long KILL_GRACE_SECONDS = 5;

	private static final long READER_JOIN_SECONDS = 10;

	public GateResult runGate(Path worktree, GateConfig config, Path logFile) {
		return config.gate()
			.map((command) -> execute("gate", worktree, command, config.timeout(), logFile))
			.orElseGet(GateResult::notConfigured);
	}

	public GateResult runSetup(Path worktree, GateConfig config, Path logFile) {
		return config.setup()
			.map((command) -> execute("setup", worktree, command, config.timeout(), logFile))
			.orElseGet(GateResult::notConfigured);
	}

	private GateResult execute(String kind, Path worktree, String command, Duration timeout, Path logFile) {
		Path absoluteWorktree = worktree.toAbsolutePath().normalize();
		Path absoluteLog = logFile.toAbsolutePath().normalize();
		Instant started = Instant.now();
		long startNanos = System.nanoTime();
		Deque<String> tail = new ArrayDeque<>();

		Process process;
		try {
			process = new ProcessBuilder(shellCommand(command)).directory(absoluteWorktree.toFile())
				.redirectErrorStream(true)
				.start();
		}
		catch (IOException ex) {
			throw new GateException("cannot start " + kind + " command '" + command + "' in " + absoluteWorktree,
					ex);
		}

		Thread reader = Thread.ofVirtual().name("factory-gate-output").start(() -> read(process, tail));
		boolean finished;
		try {
			finished = process.waitFor(Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			destroyTree(process);
			throw new GateException("interrupted while waiting for the " + kind + " command", ex);
		}
		boolean timedOut = !finished;
		if (timedOut) {
			destroyTree(process);
			try {
				process.waitFor(KILL_GRACE_SECONDS, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
		joinQuietly(reader);

		int exitCode = timedOut ? -1 : process.exitValue();
		Duration duration = Duration.ofNanos(System.nanoTime() - startNanos);
		String status = timedOut ? "TIMED_OUT" : (exitCode == 0 ? "PASSED" : "FAILED");
		List<String> tailLines;
		synchronized (tail) {
			tailLines = List.copyOf(tail);
		}
		writeLog(absoluteLog, kind, command, absoluteWorktree, started, timeout, duration, exitCode, status,
				tailLines);
		return new GateResult(command, exitCode, duration, timedOut, false, tailLines, Optional.of(absoluteLog));
	}

	private static void read(Process process, Deque<String> tail) {
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				synchronized (tail) {
					if (tail.size() == TAIL_LINES) {
						tail.removeFirst();
					}
					tail.addLast(line);
				}
			}
		}
		catch (IOException ex) {
			// A destroyed process closes its stream; that is expected on timeout.
			if (process.isAlive()) {
				synchronized (tail) {
					if (tail.size() == TAIL_LINES) {
						tail.removeFirst();
					}
					tail.addLast("!! failed to read process output: " + ex.getMessage());
				}
			}
		}
	}

	private static void joinQuietly(Thread thread) {
		try {
			thread.join(TimeUnit.SECONDS.toMillis(READER_JOIN_SECONDS));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private static void destroyTree(Process process) {
		List<ProcessHandle> descendants = process.descendants().toList();
		descendants.forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
	}

	private static List<String> shellCommand(String command) {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) {
			return List.of("cmd.exe", "/c", command);
		}
		return List.of("sh", "-c", command);
	}

	private static void writeLog(Path logFile, String kind, String command, Path worktree, Instant started,
			Duration timeout, Duration duration, int exitCode, String status, List<String> tail) {
		StringBuilder log = new StringBuilder();
		log.append("# ").append(kind).append('\n');
		log.append("command: ").append(command).append('\n');
		log.append("worktree: ").append(worktree).append('\n');
		log.append("started: ").append(started).append('\n');
		log.append("timeout: ").append(timeout).append('\n');
		log.append("duration: ").append(format(duration)).append('\n');
		log.append("exit: ").append(exitCode).append('\n');
		log.append("status: ").append(status).append('\n');
		log.append("--- last ").append(TAIL_LINES).append(" lines ---\n");
		if (tail.isEmpty()) {
			log.append("(no output)\n");
		}
		else {
			tail.forEach((line) -> log.append(line).append('\n'));
		}
		try {
			Path parent = logFile.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.writeString(logFile, log, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
		}
		catch (IOException ex) {
			throw new GateException("cannot write gate log " + logFile, ex);
		}
	}

	private static String format(Duration duration) {
		return String.format(Locale.ROOT, "%.3fs", duration.toMillis() / 1000.0);
	}

}

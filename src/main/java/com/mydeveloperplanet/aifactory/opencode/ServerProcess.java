package com.mydeveloperplanet.aifactory.opencode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mydeveloperplanet.aifactory.opencode.dto.ServerInfo;

/**
 * Owns a spawned {@code opencode serve} process. The factory spawns the server so it can
 * pin XDG dirs, inject agent config, and guarantee version 2.4.5 (D2/D8/D10).
 */
public final class ServerProcess implements AutoCloseable {

	private static final Pattern LISTENING = Pattern.compile("server listening on (http://\\S+)");
	private static final Pattern PASSWORD = Pattern.compile("server password\\s+(\\S+)");

	private final Process process;
	private final URI baseUri;
	private final String password;
	private final Path logFile;
	private final Thread outputPump;
	private final Thread shutdownHook;

	private ServerProcess(Process process, URI baseUri, String password, Path logFile, Thread outputPump,
			Thread shutdownHook) {
		this.process = process;
		this.baseUri = baseUri;
		this.password = password;
		this.logFile = logFile;
		this.outputPump = outputPump;
		this.shutdownHook = shutdownHook;
	}

	public URI baseUri() {
		return this.baseUri;
	}

	public String password() {
		return this.password;
	}

	public Path logFile() {
		return this.logFile;
	}

	public static ServerProcess attach(URI baseUri, String password) {
		Objects.requireNonNull(baseUri, "baseUri");
		return new ServerProcess(null, baseUri, (password == null || password.isBlank()) ? null : password, null, null,
				null);
	}

	public boolean isSpawned() {
		return this.process != null;
	}

	public static ServerProcess spawn(String executable, Path workDirectory, Path xdgRoot, String configContent,
			Path logFile, Duration startupTimeout) {
		Objects.requireNonNull(executable, "executable");
		Objects.requireNonNull(workDirectory, "workDirectory");
		Objects.requireNonNull(xdgRoot, "xdgRoot");
		Objects.requireNonNull(logFile, "logFile");
		Objects.requireNonNull(startupTimeout, "startupTimeout");
		Path configFile = workDirectory.toAbsolutePath().normalize().resolve(".factory").resolve("opencode.json");
		try {
			Files.createDirectories(xdgRoot.resolve("data"));
			Files.createDirectories(xdgRoot.resolve("state"));
			Files.createDirectories(xdgRoot.resolve("cache"));
			Path parent = logFile.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			if (configContent != null && !configContent.isBlank()) {
				Files.createDirectories(configFile.getParent());
				Files.writeString(configFile, configContent, StandardCharsets.UTF_8);
			}
		}
		catch (IOException ex) {
			throw new OpenCodeException("cannot prepare OpenCode runtime directories: " + ex.getMessage(), ex);
		}

		List<String> command = List.of(executable, "serve", "--hostname", "127.0.0.1", "--port", "0");
		ProcessBuilder builder = new ProcessBuilder(command);
		builder.directory(workDirectory.toFile());
		builder.redirectErrorStream(true);
		Map<String, String> env = builder.environment();
		// D8: pin XDG dirs inside the run; leave HOME untouched.
		env.put("XDG_DATA_HOME", xdgRoot.resolve("data").toString());
		env.put("XDG_STATE_HOME", xdgRoot.resolve("state").toString());
		env.put("XDG_CACHE_HOME", xdgRoot.resolve("cache").toString());
		applyHomeFallback(executable, workDirectory, xdgRoot, env);
		if (configContent != null && !configContent.isBlank()) {
			// The pinned OpenCode 2.4.5 build does not pick up agent profiles from
			// OPENCODE_CONFIG_CONTENT, so the profiles are written to the uncommitted
			// .factory/ directory and passed with OPENCODE_CONFIG. Both variables are set
			// for builds that honour the content variant.
			env.put("OPENCODE_CONFIG", configFile.toString());
			env.put("OPENCODE_CONFIG_CONTENT", configContent);
		}

		Process process;
		try {
			process = builder.start();
		}
		catch (IOException ex) {
			throw new OpenCodeException("cannot start opencode server '" + executable + "': " + ex.getMessage(), ex);
		}

		CompletableFuture<URI> uriFuture = new CompletableFuture<>();
		CompletableFuture<String> passwordFuture = new CompletableFuture<>();
		List<String> lines = new ArrayList<>();
		Thread pump = Thread.ofVirtual().name("opencode-serve-output").start(() -> {
			try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					synchronized (lines) {
						if (lines.size() < 400) {
							lines.add(line);
						}
					}
					appendLog(logFile, line);
					Matcher listen = LISTENING.matcher(line);
					if (listen.find()) {
						uriFuture.complete(URI.create(listen.group(1)));
					}
					Matcher pass = PASSWORD.matcher(line);
					if (pass.find() && !passwordFuture.isDone()) {
						passwordFuture.complete(pass.group(1));
					}
				}
			}
			catch (IOException ignored) {
				// process closed
			}
			finally {
				uriFuture.completeExceptionally(new OpenCodeException("opencode server exited before advertising a port"));
				passwordFuture.complete(null);
			}
		});

		try {
			URI uri = uriFuture.get(Math.max(1, startupTimeout.toMillis()), TimeUnit.MILLISECONDS);
			String password = passwordFuture.getNow(null);
			// Password may appear after listening line; give it a brief chance.
			if (password == null) {
				password = passwordFuture.orTimeout(2, TimeUnit.SECONDS).exceptionally(ex -> null).join();
			}
			Thread shutdownHook = new Thread(() -> terminate(process), "opencode-server-shutdown");
			Runtime.getRuntime().addShutdownHook(shutdownHook);
			return new ServerProcess(process, uri, password, logFile, pump, shutdownHook);
		}
		catch (Exception ex) {
			process.destroyForcibly();
			pump.interrupt();
			String tail;
			synchronized (lines) {
				tail = String.join(System.lineSeparator(), lines);
			}
			String message = "opencode server did not become ready within " + startupTimeout.toSeconds() + "s";
			if (!tail.isBlank()) {
				message = message + System.lineSeparator() + tail;
			}
			if (ex instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			throw new OpenCodeException(message, ex);
		}
	}

	/**
	 * D8 / open spike 2: if {@code opencode debug paths} still resolves anything under
	 * the real home, pin a per-run {@code HOME} inside {@code .factory/}. Best effort:
	 * an unavailable or slow probe leaves the XDG variables in charge.
	 */
	private static void applyHomeFallback(String executable, Path workDirectory, Path xdgRoot, Map<String, String> env) {
		Map<String, String> probeEnv = new HashMap<>(env);
		String debugPaths = XdgEnvironment.probe(executable, workDirectory, probeEnv, Duration.ofSeconds(5))
			.orElse(null);
		if (debugPaths == null) {
			return;
		}
		String homeValue = env.getOrDefault("HOME", System.getProperty("user.home", "."));
		Path home = Path.of(homeValue).toAbsolutePath().normalize();
		if (!XdgEnvironment.escapesHome(xdgRoot, home, debugPaths)) {
			return;
		}
		Path runHome = workDirectory.toAbsolutePath().normalize().resolve(".factory/home");
		try {
			Files.createDirectories(runHome);
		}
		catch (IOException ex) {
			return;
		}
		env.put("HOME", runHome.toString());
		env.put("USERPROFILE", runHome.toString());
	}

	private static void terminate(Process process) {
		if (process == null || !process.isAlive()) {
			return;
		}
		process.descendants().forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
	}

	private static void appendLog(Path logFile, String line) {
		try {
			Files.writeString(logFile, line + System.lineSeparator(), StandardCharsets.UTF_8,
					java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		}
		catch (IOException ignored) {
			// best effort diagnostics
		}
	}

	public void verifyVersion(OpenCodeClient client, String expectedVersion) {
		ServerInfo info = client.info();
		String actual = (info == null) ? null : info.version();
		if (actual == null || !expectedVersion.equals(actual.strip())) {
			throw new OpenCodeException("OpenCode server version mismatch: expected " + expectedVersion + " but got "
					+ (actual == null ? "<unknown>" : actual) + " from " + this.baseUri);
		}
	}

	public boolean isRunning() {
		return this.process != null && this.process.isAlive();
	}

	public Optional<Integer> exitCode() {
		if (this.process == null || this.process.isAlive()) {
			return Optional.empty();
		}
		return Optional.of(this.process.exitValue());
	}

	@Override
	public void close() {
		if (this.process == null) {
			return;
		}
		if (this.shutdownHook != null) {
			try {
				Runtime.getRuntime().removeShutdownHook(this.shutdownHook);
			}
			catch (IllegalStateException ignored) {
				// JVM is already shutting down; the hook will run.
			}
		}
		this.process.destroy();
		try {
			if (!this.process.waitFor(5, TimeUnit.SECONDS)) {
				this.process.descendants().forEach(ProcessHandle::destroyForcibly);
				this.process.destroyForcibly();
				this.process.waitFor(3, TimeUnit.SECONDS);
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			this.process.destroyForcibly();
		}
		if (this.outputPump != null) {
			this.outputPump.interrupt();
		}
	}

}

package com.mydeveloperplanet.aifactory.opencode;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Objects;

import com.mydeveloperplanet.aifactory.config.AgentProfiles;
import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.opencode.dto.CreateSessionRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.ModelRef;
import com.mydeveloperplanet.aifactory.opencode.dto.PromptRequest;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link SessionGateway} backed by a (spawned or attached) OpenCode 2.4.5 server.
 * This is the only place where the plan loop touches HTTP.
 */
public final class OpenCodeSessionGateway implements SessionGateway {

	public static final String EXPECTED_VERSION = "2.4.5";

	/** Planner prompts can legitimately run for a while; the engine can interrupt earlier. */
	private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(30);

	private final FactoryProperties properties;

	private final ObjectMapper mapper;

	private final Path worktree;

	private final Path permissionLog;

	private final Path eventsFile;

	private ServerProcess server;

	private OpenCodeClient client;

	private SessionRunner runner;

	private OpenCodeSessionGateway(FactoryProperties properties, ServerProcess server, OpenCodeClient client,
			SessionRunner runner, Path worktree, Path permissionLog, Path eventsFile, ObjectMapper mapper) {
		this.properties = properties;
		this.server = server;
		this.client = client;
		this.runner = runner;
		this.worktree = worktree;
		this.permissionLog = permissionLog;
		this.eventsFile = eventsFile;
		this.mapper = mapper;
	}

	public static OpenCodeSessionGateway open(FactoryProperties properties, Path worktree) {
		Objects.requireNonNull(properties, "properties");
		Objects.requireNonNull(worktree, "worktree");
		Path root = worktree.toAbsolutePath().normalize();
		Path permissionLog = root.resolve(".factory/permissions.log");
		Path eventsFile = root.resolve(".factory/events.ndjson");
		ObjectMapper mapper = new ObjectMapper();
		ServerProcess server = startServer(properties, root);
		OpenCodeClient client = new OpenCodeClient(server.baseUri(), server.password(), mapper);
		try {
			server.verifyVersion(client, EXPECTED_VERSION);
		}
		catch (RuntimeException ex) {
			client.close();
			server.close();
			throw ex;
		}
		SessionRunner runner = new SessionRunner(client, new PermissionPolicy(root), permissionLog,
				(event) -> appendEvent(eventsFile, mapper, event));
		return new OpenCodeSessionGateway(properties, server, client, runner, root, permissionLog, eventsFile, mapper);
	}

	private static ServerProcess startServer(FactoryProperties properties, Path root) {
		String attachUrl = properties.opencode().attachUrl();
		if (attachUrl == null || attachUrl.isBlank()) {
			return ServerProcess.spawn(properties.opencode().executable(), root, root.resolve(".factory/xdg"),
					AgentProfiles.configContent(), root.resolve(".factory/opencode-serve.log"),
					Duration.ofSeconds(30));
		}
		return ServerProcess.attach(URI.create(attachUrl), System.getenv("OPENCODE_PASSWORD"));
	}

	@Override
	public String openSession(String title, String agent, String model, Path directory) {
		CreateSessionRequest request = CreateSessionRequest.forDirectory(title, agent, ModelRef.parse(model),
				directory.toAbsolutePath().normalize().toString());
		return this.client.createSession(request).id();
	}

	@Override
	public String prompt(String sessionId, String text, Duration timeout) {
		Duration effective = (timeout == null || timeout.isZero() || timeout.isNegative()) ? DEFAULT_TIMEOUT : timeout;
		this.runner.runPrompt(sessionId, text, effective);
		return this.client.lastAssistantText(sessionId).orElse("");
	}

	@Override
	public void steer(String sessionId, String text) {
		this.client.prompt(sessionId, PromptRequest.steer(text));
	}

	@Override
	public boolean exists(String sessionId) {
		try {
			this.client.getSession(sessionId);
			return true;
		}
		catch (OpenCodeException ex) {
			if (ex.status().filter((status) -> status == 404).isPresent()) {
				return false;
			}
			throw ex;
		}
	}

	@Override
	public void interrupt(String sessionId) {
		try {
			this.client.interrupt(sessionId);
		}
		catch (OpenCodeException ignored) {
			// A pause must never fail because the server already moved on.
		}
	}

	@Override
	public synchronized void reconnect() {
		if (this.server.isRunning()) {
			try {
				this.client.info();
				return;
			}
			catch (RuntimeException ignored) {
				// fall through and respawn when we own the process
			}
		}
		if (!this.server.isSpawned()) {
			// Attach mode: we cannot restart someone else's server; surface the failure.
			this.client.info();
			return;
		}
		this.client.close();
		this.server.close();
		ServerProcess replacement = startServer(this.properties, this.worktree);
		OpenCodeClient replacementClient = new OpenCodeClient(replacement.baseUri(), replacement.password(),
				this.mapper);
		try {
			replacement.verifyVersion(replacementClient, EXPECTED_VERSION);
		}
		catch (RuntimeException ex) {
			replacementClient.close();
			replacement.close();
			throw ex;
		}
		this.server = replacement;
		this.client = replacementClient;
		this.runner = new SessionRunner(replacementClient, new PermissionPolicy(this.worktree), this.permissionLog,
				(event) -> appendEvent(this.eventsFile, this.mapper, event));
	}

	public Path worktree() {
		return this.worktree;
	}

	private static void appendEvent(Path file, ObjectMapper mapper, SseEvent event) {
		try {
			Files.writeString(file, mapper.writeValueAsString(event) + System.lineSeparator(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException | RuntimeException ignored) {
			// diagnostics must never break a run
		}
	}

	@Override
	public void close() {
		this.client.close();
		this.server.close();
	}

}

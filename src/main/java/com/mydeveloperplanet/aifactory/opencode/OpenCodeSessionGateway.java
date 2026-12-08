package com.mydeveloperplanet.aifactory.opencode;

import java.net.URI;
import java.nio.file.Path;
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

	private final ServerProcess server;

	private final OpenCodeClient client;

	private final SessionRunner runner;

	private final Path worktree;

	private OpenCodeSessionGateway(ServerProcess server, OpenCodeClient client, SessionRunner runner, Path worktree) {
		this.server = server;
		this.client = client;
		this.runner = runner;
		this.worktree = worktree;
	}

	public static OpenCodeSessionGateway open(FactoryProperties properties, Path worktree) {
		Objects.requireNonNull(properties, "properties");
		Objects.requireNonNull(worktree, "worktree");
		Path root = worktree.toAbsolutePath().normalize();
		ServerProcess server;
		String attachUrl = properties.opencode().attachUrl();
		if (attachUrl == null || attachUrl.isBlank()) {
			server = ServerProcess.spawn(properties.opencode().executable(), root, root.resolve(".factory/xdg"),
					AgentProfiles.configContent(), root.resolve(".factory/opencode-serve.log"), Duration.ofSeconds(30));
		}
		else {
			server = ServerProcess.attach(URI.create(attachUrl), System.getenv("OPENCODE_PASSWORD"));
		}
		OpenCodeClient client = new OpenCodeClient(server.baseUri(), server.password(), new ObjectMapper());
		try {
			server.verifyVersion(client, EXPECTED_VERSION);
		}
		catch (RuntimeException ex) {
			client.close();
			server.close();
			throw ex;
		}
		SessionRunner runner = new SessionRunner(client, new PermissionPolicy(root),
				root.resolve(".factory/permissions.log"));
		return new OpenCodeSessionGateway(server, client, runner, root);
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

	public Path worktree() {
		return this.worktree;
	}

	@Override
	public void close() {
		this.client.close();
		this.server.close();
	}

}

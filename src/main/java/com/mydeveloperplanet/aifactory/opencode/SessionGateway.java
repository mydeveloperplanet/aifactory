package com.mydeveloperplanet.aifactory.opencode;

import java.nio.file.Path;
import java.time.Duration;

/**
 * The engine's port to OpenCode sessions. Keeping it in the {@code opencode} package
 * lets the engine depend on a typed, model-free contract and lets tests run the whole
 * plan loop without a server.
 */
public interface SessionGateway extends AutoCloseable {

	String openSession(String title, String agent, String model, Path directory);

	/** Send {@code text} and block until the session is idle; returns the reply text. */
	String prompt(String sessionId, String text, Duration timeout);

	/** Send {@code text} into a live session without waiting for it to finish (D16). */
	void steer(String sessionId, String text);

	/** True when the server still knows this session; used to reuse sessions on resume. */
	boolean exists(String sessionId);

	/** Best-effort interrupt of a running session ({@code /pause}). */
	void interrupt(String sessionId);

	/** Ensure the server is reachable, respawning a spawned server if it died. */
	void reconnect();

	@Override
	void close();

}

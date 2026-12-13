package com.mydeveloperplanet.aifactory.opencode;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.mydeveloperplanet.aifactory.opencode.dto.PermissionReplyRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.PermissionRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.PromptRequest;

/**
 * Runs one prompt to completion while handling permission requests for the session.
 *
 * <p>It opens the global event stream, answers in-worktree permissions automatically,
 * denies outside-worktree requests, and waits for the server-side idle signal.
 */
public final class SessionRunner {

	private final OpenCodeClient client;

	private final PermissionPolicy permissionPolicy;

	private final Path permissionLog;

	private final Consumer<SseEvent> eventSink;

	public SessionRunner(OpenCodeClient client, PermissionPolicy permissionPolicy, Path permissionLog) {
		this(client, permissionPolicy, permissionLog, null);
	}

	public SessionRunner(OpenCodeClient client, PermissionPolicy permissionPolicy, Path permissionLog,
			Consumer<SseEvent> eventSink) {
		this.client = Objects.requireNonNull(client, "client");
		this.permissionPolicy = Objects.requireNonNull(permissionPolicy, "permissionPolicy");
		this.permissionLog = permissionLog;
		this.eventSink = eventSink;
	}

	public RunResult runPrompt(String sessionId, String text, Duration timeout) {
		Objects.requireNonNull(sessionId, "sessionId");
		Objects.requireNonNull(text, "text");
		Objects.requireNonNull(timeout, "timeout");

		CountDownLatch done = new CountDownLatch(1);
		AtomicBoolean stop = new AtomicBoolean(false);
		AtomicReference<Throwable> streamError = new AtomicReference<>();
		AtomicReference<OpenCodeException> executionFailure = new AtomicReference<>();
		List<SseEvent> events = new CopyOnWriteArrayList<>();
		List<PermissionDecision> decisions = new CopyOnWriteArrayList<>();

		Thread streamThread = Thread.ofVirtual().name("opencode-events-" + sessionId).start(() -> {
			try {
				this.client.streamEvents(event -> {
					events.add(event);
					if (this.eventSink != null) {
						this.eventSink.accept(event);
					}
					if (!sessionId.equals(event.sessionId()) && !"permission.asked".equals(event.type())) {
						return;
					}
					if ("permission.asked".equals(event.type()) && sessionId.equals(event.sessionId())) {
						handlePermission(sessionId, event, decisions);
					}
					if (sessionId.equals(event.sessionId()) && "session.execution.failed".equals(event.type())) {
						executionFailure.compareAndSet(null, OpenCodeErrors.executionFailed(sessionId, event.data()));
						done.countDown();
					}
					else if (sessionId.equals(event.sessionId()) && "session.execution.interrupted".equals(event.type())) {
						executionFailure.compareAndSet(null, OpenCodeErrors.executionInterrupted(sessionId));
						done.countDown();
					}
					else if (sessionId.equals(event.sessionId()) && isTerminal(event.type())) {
						done.countDown();
					}
					if (stop.get()) {
						throw new RuntimeException("stop");
					}
				});
			}
			catch (RuntimeException ex) {
				if (!stop.get()) {
					streamError.set(ex);
					done.countDown();
				}
			}
		});

		try {
			this.client.prompt(sessionId, PromptRequest.steer(text));
			boolean finished = done.await(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
			if (!finished) {
				this.client.interrupt(sessionId);
				throw new OpenCodeException("Timed out waiting for OpenCode session " + sessionId + " after " + timeout);
			}
			Throwable error = streamError.get();
			if (error instanceof RuntimeException runtime) {
				throw runtime;
			}
			if (error != null) {
				throw new OpenCodeException("OpenCode event stream failed: " + error.getMessage(), error);
			}
			OpenCodeException failure = executionFailure.get();
			if (failure != null) {
				// The provider/session error is the real cause; never let it be mistaken
				// for an empty model reply (which would fail the phase as a format error).
				throw failure;
			}
			// Ensure server considers session idle before caller inspects files/diff.
			try {
				this.client.waitForIdle(sessionId);
			}
			catch (OpenCodeException ex) {
				// If the event said idle/succeeded we already got the signal; don't fail on a flaky wait.
				if (!sawTerminal(events, sessionId)) {
					throw ex;
				}
			}
			return new RunResult(sessionId, List.copyOf(events), List.copyOf(decisions));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new OpenCodeException("Interrupted while waiting for OpenCode session " + sessionId, ex);
		}
		finally {
			stop.set(true);
			streamThread.interrupt();
		}
	}

	private void handlePermission(String sessionId, SseEvent event, List<PermissionDecision> decisions) {
		String requestId = event.requestId();
		if (requestId == null) {
			return;
		}
		@SuppressWarnings("unchecked")
		List<String> resources = event.data() != null && event.data().get("resources") instanceof List<?> list
				? (List<String>) list.stream().map(String::valueOf).toList() : List.of();
		String action = event.data() != null && event.data().get("action") != null
				? String.valueOf(event.data().get("action")) : "";
		PermissionRequest request = new PermissionRequest(requestId, sessionId, action, resources, List.of(), java.util.Map.of(),
				null);
		PermissionPolicy.Result result = this.permissionPolicy.evaluate(request);
		PermissionReplyRequest reply = this.permissionPolicy.replyFor(request);
		if (this.permissionLog != null) {
			this.permissionPolicy.appendLog(this.permissionLog, request, result);
		}
		this.client.replyPermission(sessionId, requestId, reply);
		decisions.add(new PermissionDecision(request, result));
	}

	private static boolean isTerminal(String type) {
		return "session.idle".equals(type) || "session.execution.succeeded".equals(type)
				|| "session.execution.failed".equals(type) || "session.execution.interrupted".equals(type);
	}

	private static boolean sawTerminal(List<SseEvent> events, String sessionId) {
		return events.stream().anyMatch(e -> sessionId.equals(e.sessionId()) && isTerminal(e.type()));
	}

	public record PermissionDecision(PermissionRequest request, PermissionPolicy.Result result) {
	}

	public record RunResult(String sessionId, List<SseEvent> events, List<PermissionDecision> permissionDecisions) {
	}

}

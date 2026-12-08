package com.mydeveloperplanet.aifactory.opencode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import com.mydeveloperplanet.aifactory.opencode.dto.CreateSessionRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.ModelRef;
import com.mydeveloperplanet.aifactory.opencode.dto.PermissionReplyRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.PromptRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenCodeClientTest {

	private HttpServer server;

	private OpenCodeClient client;

	private final ObjectMapper mapper = new ObjectMapper();

	private final AtomicReference<String> lastAuth = new AtomicReference<>();

	private final AtomicReference<String> lastBody = new AtomicReference<>();

	private final AtomicReference<String> lastPath = new AtomicReference<>();

	@BeforeEach
	void setUp() throws IOException {
		this.lastAuth.set(null);
		this.lastBody.set(null);
		this.lastPath.set(null);
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.start();
		this.client = new OpenCodeClient(URI.create("http://127.0.0.1:" + this.server.getAddress().getPort()),
				"secret", this.mapper);
	}

	@AfterEach
	void tearDown() {
		this.client.close();
		this.server.stop(0);
	}

	@Test
	void readsServerInfoWithBasicAuth() {
		this.server.createContext("/api/info", exchange -> {
			capture(exchange);
			respondJson(exchange, 200, """
					{"version":"2.4.5","pid":123,"hostname":"127.0.0.1","urls":["http://127.0.0.1:4096"],"paths":{"tmp":"/tmp"}}
					""");
		});

		var info = this.client.info();

		assertThat(info.version()).isEqualTo("2.4.5");
		assertThat(info.pid()).isEqualTo(123);
		assertThat(this.lastAuth.get()).isEqualTo("Basic b3BlbmNvZGU6c2VjcmV0");
	}

	@Test
	void createsSessionWithExplicitModelRef() {
		this.server.createContext("/api/session", exchange -> {
			capture(exchange);
			respondJson(exchange, 200, """
					{"data":{"id":"ses_123","title":"plan","projectID":"p1","time":{"created":1,"updated":2},"cost":0,"tokens":{"input":0,"output":0,"reasoning":0,"cache":{"read":0,"write":0}},"location":{"directory":"/tmp/repo"}}}
					""");
		});

		var session = this.client.createSession(CreateSessionRequest.forDirectory("plan", "planner",
				ModelRef.parse("opencode/big-pickle"), "/tmp/repo"));

		assertThat(session.id()).isEqualTo("ses_123");
		assertThat(this.lastBody.get()).contains("\"providerID\":\"opencode\"");
		assertThat(this.lastBody.get()).contains("\"id\":\"big-pickle\"");
		assertThat(this.lastBody.get()).contains("\"title\":\"plan\"");
		assertThat(this.lastBody.get()).contains("\"location\":{\"directory\":\"/tmp/repo\"}");
		// spec says `id` not `modelID`
		assertThat(this.lastBody.get()).doesNotContain("modelID");
	}

	@Test
	void sendsPromptAndWaits() {
		AtomicReference<String> promptBody = new AtomicReference<>();
		this.server.createContext("/api/session/ses_123/prompt", exchange -> {
			capture(exchange);
			promptBody.set(this.lastBody.get());
			respondJson(exchange, 200, """
					{"data":{"id":"msg_1","sessionID":"ses_123","type":"user","delivery":"steer"}}
					""");
		});
		this.server.createContext("/api/experimental/session/ses_123/wait", exchange -> {
			capture(exchange);
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});

		var inbox = this.client.prompt("ses_123", PromptRequest.steer("hello"));
		this.client.waitForIdle("ses_123");

		assertThat(inbox.sessionID()).isEqualTo("ses_123");
		assertThat(promptBody.get()).contains("\"delivery\":\"steer\"");
		assertThat(this.lastPath.get()).contains("/wait");
	}

	@Test
	void mapsRateLimitErrorWithRetryAfter() {
		this.server.createContext("/api/session/ses_123/prompt", exchange -> {
			capture(exchange);
			respondJson(exchange, 429, """
					{"_tag":"ProviderRequestError","providerID":"opencode","reason":"rate_limit","message":"Free usage limit reached","status":429,"retryAfterMs":5000}
					""");
		});

		assertThatThrownBy(() -> this.client.prompt("ses_123", PromptRequest.steer("hello")))
			.isInstanceOfSatisfying(OpenCodeException.class, ex -> {
				assertThat(ex.status()).contains(429);
				assertThat(ex.tag()).contains("ProviderRequestError");
				assertThat(ex.retryAfter()).contains(Duration.ofSeconds(5));
				assertThat(ex.retryable()).isTrue();
				assertThat(ex.isRateLimited()).isTrue();
				assertThat(ex.getMessage()).contains("rate_limit").contains("Free usage limit reached");
			});
	}

	@Test
	void mapsUnauthorizedError() {
		this.server.createContext("/api/info", exchange -> {
			capture(exchange);
			respondJson(exchange, 401, """
					{"_tag":"UnauthorizedError","message":"bad credentials"}
					""");
		});

		assertThatThrownBy(() -> this.client.info()).isInstanceOfSatisfying(OpenCodeException.class, ex -> {
			assertThat(ex.status()).contains(401);
			assertThat(ex.tag()).contains("UnauthorizedError");
			assertThat(ex.retryable()).isFalse();
		});
	}

	@Test
	void readsPermissionsAndReplies() {
		this.server.createContext("/api/session/ses_123/permission", exchange -> {
			capture(exchange);
			if ("GET".equals(exchange.getRequestMethod())) {
				respondJson(exchange, 200, """
						{"data":[{"id":"per_1","sessionID":"ses_123","action":"file.read","resources":["/tmp/repo/src/Main.java"]}]}
						""");
			}
			else {
				respondJson(exchange, 404, "{}");
			}
		});
		this.server.createContext("/api/session/ses_123/permission/per_1/reply", exchange -> {
			capture(exchange);
			respondJson(exchange, 204, "");
		});

		var permissions = this.client.permissions("ses_123");
		assertThat(permissions).hasSize(1);
		assertThat(permissions.getFirst().action()).isEqualTo("file.read");
		assertThat(permissions.getFirst().resources()).containsExactly("/tmp/repo/src/Main.java");

		this.client.replyPermission("ses_123", "per_1", PermissionReplyRequest.always());
		assertThat(this.lastBody.get()).contains("\"decision\":\"always\"");
	}

	@Test
	void readsDiff() {
		this.server.createContext("/api/session/ses_123/diff", exchange -> {
			capture(exchange);
			respondJson(exchange, 200, """
					{"data":[{"file":"src/Main.java","patch":"@@","additions":2,"deletions":1,"status":"modified"}]}
					""");
		});

		var diff = this.client.diff("ses_123");
		assertThat(diff).hasSize(1);
		assertThat(diff.getFirst().file()).isEqualTo("src/Main.java");
		assertThat(diff.getFirst().additions()).isEqualTo(2);
	}

	@Test
	void parsesModelRef() {
		ModelRef ref = ModelRef.parse("opencode/big-pickle");
		assertThat(ref.providerID()).isEqualTo("opencode");
		assertThat(ref.id()).isEqualTo("big-pickle");
		assertThat(ref.variant()).isNull();

		ModelRef variant = ModelRef.parse("opencode/big-pickle#default");
		assertThat(variant.variant()).isEqualTo("default");

		assertThatThrownBy(() -> ModelRef.parse("bad")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void streamsSseEvents() throws Exception {
		this.server.createContext("/api/event", exchange -> {
			capture(exchange);
			exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
			exchange.sendResponseHeaders(200, 0);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write("event: permission.asked\n".getBytes(StandardCharsets.UTF_8));
				os.write(("data: {\"type\":\"permission.asked\",\"data\":{\"id\":\"per_1\",\"sessionID\":\"ses_123\",\"action\":\"shell\"}}\n\n")
					.getBytes(StandardCharsets.UTF_8));
				os.write(("data: {\"type\":\"session.idle\",\"data\":{\"sessionID\":\"ses_123\"}}\n\n")
					.getBytes(StandardCharsets.UTF_8));
				os.flush();
			}
		});

		List<SseEvent> events = new CopyOnWriteArrayList<>();
		Thread thread = Thread.startVirtualThread(() -> this.client.streamEvents(events::add));
		thread.join(Duration.ofSeconds(5));
		if (thread.isAlive()) {
			thread.interrupt();
			thread.join(Duration.ofSeconds(2));
		}

		assertThat(events).extracting(SseEvent::type).contains("permission.asked", "session.idle");
		assertThat(events.get(0).sessionId()).isEqualTo("ses_123");
		assertThat(events.get(0).requestId()).isEqualTo("per_1");
	}

	private void capture(HttpExchange exchange) throws IOException {
		this.lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
		this.lastPath.set(exchange.getRequestURI().toString());
		this.lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
	}

	private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		if (status == 204) {
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
			return;
		}
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream os = exchange.getResponseBody()) {
			os.write(bytes);
		}
	}

}

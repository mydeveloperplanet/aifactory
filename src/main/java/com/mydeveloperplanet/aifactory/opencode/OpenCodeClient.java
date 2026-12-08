package com.mydeveloperplanet.aifactory.opencode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.mydeveloperplanet.aifactory.opencode.dto.ContextEnvelope;
import com.mydeveloperplanet.aifactory.opencode.dto.CreateSessionRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.FileDiff;
import com.mydeveloperplanet.aifactory.opencode.dto.FileDiffEnvelope;
import com.mydeveloperplanet.aifactory.opencode.dto.InboxEnvelope;
import com.mydeveloperplanet.aifactory.opencode.dto.InboxUser;
import com.mydeveloperplanet.aifactory.opencode.dto.ModelInfo;
import com.mydeveloperplanet.aifactory.opencode.dto.ModelsEnvelope;
import com.mydeveloperplanet.aifactory.opencode.dto.PermissionDataEnvelope;
import com.mydeveloperplanet.aifactory.opencode.dto.PermissionReplyRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.PermissionRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.PromptRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.ServerInfo;
import com.mydeveloperplanet.aifactory.opencode.dto.SessionEnvelope;
import com.mydeveloperplanet.aifactory.opencode.dto.SessionInfo;
import com.mydeveloperplanet.aifactory.opencode.dto.SessionInterruptResponse;
import com.mydeveloperplanet.aifactory.opencode.dto.SessionMessage;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Thin typed client for the small subset of the OpenCode 2.4.5 API the factory uses.
 * The OpenAPI spec ({@code docs/opencode-openapi-2.4.5.json}) is the source of truth.
 */
public class OpenCodeClient implements AutoCloseable {

	private final URI baseUri;

	private final String password;

	private final RestClient rest;

	private final HttpClient httpClient;

	private final ObjectMapper mapper;

	private final AtomicBoolean closed = new AtomicBoolean();

	public OpenCodeClient(URI baseUri, String password, ObjectMapper mapper) {
		this.baseUri = Objects.requireNonNull(baseUri, "baseUri");
		this.password = password;
		this.mapper = (mapper != null) ? mapper : new ObjectMapper();
		this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(this.httpClient);
		requestFactory.setReadTimeout(Duration.ofSeconds(120));
		RestClient.Builder builder = RestClient.builder().baseUrl(baseUri.toString()).requestFactory(requestFactory)
			.defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE);
		if (password != null && !password.isBlank()) {
			String token = Base64.getEncoder()
				.encodeToString(("opencode:" + password).getBytes(StandardCharsets.UTF_8));
			builder.defaultHeader("Authorization", "Basic " + token);
		}
		this.rest = builder.build();
	}

	public URI baseUri() {
		return this.baseUri;
	}

	public ServerInfo info() {
		return get("/api/info", ServerInfo.class, "get server info");
	}

	public List<ModelInfo> models() {
		ModelsEnvelope envelope = get("/api/model", ModelsEnvelope.class, "list models");
		return (envelope == null || envelope.data() == null) ? List.of() : envelope.data();
	}

	public SessionInfo createSession(CreateSessionRequest request) {
		SessionEnvelope envelope = post("/api/session", request, SessionEnvelope.class, "create session");
		if (envelope == null || envelope.data() == null || envelope.data().id() == null) {
			throw new OpenCodeException("OpenCode session.create returned no session id");
		}
		return envelope.data();
	}

	public SessionInfo getSession(String sessionId) {
		SessionEnvelope envelope = get("/api/session/" + encode(sessionId), SessionEnvelope.class, "get session");
		if (envelope == null || envelope.data() == null) {
			throw new OpenCodeException("OpenCode session.get returned no session for " + sessionId);
		}
		return envelope.data();
	}

	public InboxUser prompt(String sessionId, PromptRequest request) {
		InboxEnvelope envelope = post("/api/session/" + encode(sessionId) + "/prompt", request, InboxEnvelope.class,
				"send prompt");
		return (envelope == null) ? null : envelope.data();
	}

	public void waitForIdle(String sessionId) {
		postNoContent("/api/experimental/session/" + encode(sessionId) + "/wait", null, "wait for session");
	}

	public SessionInterruptResponse interrupt(String sessionId) {
		SessionInterruptResponse response = post("/api/session/" + encode(sessionId) + "/interrupt", Map.of(),
				SessionInterruptResponse.class, "interrupt session");
		return (response == null) ? new SessionInterruptResponse(false) : response;
	}

	public List<FileDiff> diff(String sessionId) {
		FileDiffEnvelope envelope = get("/api/session/" + encode(sessionId) + "/diff", FileDiffEnvelope.class,
				"get session diff");
		return (envelope == null || envelope.data() == null) ? List.of() : envelope.data();
	}

	public List<SessionMessage> context(String sessionId) {
		ContextEnvelope envelope = get("/api/session/" + encode(sessionId) + "/context", ContextEnvelope.class,
				"get session context");
		return (envelope == null || envelope.data() == null) ? List.of() : envelope.data();
	}

	/** Text of the most recent assistant turn, empty when the session has not replied yet. */
	public Optional<String> lastAssistantText(String sessionId) {
		List<SessionMessage> messages = context(sessionId);
		for (int index = messages.size() - 1; index >= 0; index--) {
			SessionMessage message = messages.get(index);
			if (message != null && "assistant".equals(message.type())) {
				return Optional.of(message.assistantText());
			}
		}
		return Optional.empty();
	}

	public List<PermissionRequest> permissions(String sessionId) {
		PermissionDataEnvelope envelope = get("/api/session/" + encode(sessionId) + "/permission",
				PermissionDataEnvelope.class, "list permissions");
		return (envelope == null || envelope.data() == null) ? List.of() : envelope.data();
	}

	public void replyPermission(String sessionId, String requestId, PermissionReplyRequest request) {
		postNoContent("/api/session/" + encode(sessionId) + "/permission/" + encode(requestId) + "/reply", request,
				"reply to permission");
	}

	/**
	 * Open the global SSE event stream and deliver parsed events to {@code consumer}
	 * until the stream ends, the thread is interrupted, or this client is closed.
	 */
	public void streamEvents(Consumer<SseEvent> consumer) {
		Objects.requireNonNull(consumer, "consumer");
		HttpRequest.Builder builder = HttpRequest.newBuilder(this.baseUri.resolve("/api/event"))
			.GET()
			.header("Accept", "text/event-stream");
		applyAuth(builder);
		HttpRequest request = builder.timeout(Duration.ofMinutes(30)).build();
		try {
			HttpResponse<java.io.InputStream> response = this.httpClient.send(request,
					HttpResponse.BodyHandlers.ofInputStream());
			if (response.statusCode() >= 400) {
				String body = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
				throw mapHttpError("open event stream", response.statusCode(), body, null);
			}
			try (var reader = new java.io.BufferedReader(
					new java.io.InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
				readSse(reader, consumer);
			}
		}
		catch (OpenCodeException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			if (!this.closed.get()) {
				throw new OpenCodeException("interrupted while reading OpenCode event stream", ex);
			}
		}
		catch (IOException ex) {
			if (!this.closed.get()) {
				throw new OpenCodeException("cannot read OpenCode event stream: " + ex.getMessage(), null, null, null,
						true, ex);
			}
		}
	}

	private void readSse(java.io.BufferedReader reader, Consumer<SseEvent> consumer) throws IOException {
		String eventName = null;
		StringBuilder data = new StringBuilder();
		String line;
		while ((line = reader.readLine()) != null) {
			if (Thread.currentThread().isInterrupted() || this.closed.get()) {
				return;
			}
			if (line.isEmpty()) {
				dispatchSse(eventName, data.toString(), consumer);
				eventName = null;
				data.setLength(0);
				continue;
			}
			if (line.startsWith(":")) {
				continue; // comment / keepalive
			}
			if (line.startsWith("event:")) {
				eventName = line.substring("event:".length()).trim();
				continue;
			}
			if (line.startsWith("data:")) {
				if (!data.isEmpty()) {
					data.append('\n');
				}
				String value = line.substring("data:".length());
				if (value.startsWith(" ")) {
					value = value.substring(1);
				}
				data.append(value);
			}
		}
		dispatchSse(eventName, data.toString(), consumer);
	}

	private void dispatchSse(String eventName, String payload, Consumer<SseEvent> consumer) {
		if (payload.isBlank()) {
			return;
		}
		try {
			JsonNode node = this.mapper.readTree(payload);
			String type = node.hasNonNull("type") ? node.get("type").asText() : eventName;
			Map<String, Object> data = node.has("data") && node.get("data").isObject()
					? this.mapper.convertValue(node.get("data"), Map.class) : Map.of();
			Map<String, Object> location = node.has("location") && node.get("location").isObject()
					? this.mapper.convertValue(node.get("location"), Map.class) : null;
			consumer.accept(new SseEvent(type, data, location));
		}
		catch (RuntimeException ex) {
			// Tolerate unknown/malformed events; the run must not die on a log line.
			consumer.accept(new SseEvent(eventName == null ? "unknown" : eventName, Map.of("raw", payload), null));
		}
	}

	private <T> T get(String path, Class<T> type, String action) {
		try {
			return this.rest.get().uri(path).retrieve().body(type);
		}
		catch (RestClientResponseException ex) {
			throw mapRestError(action, ex);
		}
		catch (RuntimeException ex) {
			throw mapTransport(action, ex);
		}
	}

	private <T> T post(String path, Object body, Class<T> type, String action) {
		try {
			RestClient.RequestBodySpec spec = this.rest.post().uri(path).contentType(MediaType.APPLICATION_JSON);
			if (body != null) {
				spec.body(body);
			}
			else {
				spec.contentLength(0);
			}
			return spec.retrieve().body(type);
		}
		catch (RestClientResponseException ex) {
			throw mapRestError(action, ex);
		}
		catch (RuntimeException ex) {
			throw mapTransport(action, ex);
		}
	}

	private void postNoContent(String path, Object body, String action) {
		try {
			RestClient.RequestBodySpec spec = this.rest.post().uri(path);
			if (body != null) {
				spec.contentType(MediaType.APPLICATION_JSON).body(body);
			}
			else {
				spec.contentLength(0);
			}
			spec.retrieve().toBodilessEntity();
		}
		catch (RestClientResponseException ex) {
			throw mapRestError(action, ex);
		}
		catch (RuntimeException ex) {
			throw mapTransport(action, ex);
		}
	}

	private OpenCodeException mapRestError(String action, RestClientResponseException ex) {
		return mapHttpError(action, ex.getStatusCode().value(), ex.getResponseBodyAsString(StandardCharsets.UTF_8), ex);
	}

	private OpenCodeException mapHttpError(String action, int status, String body, Throwable cause) {
		String tag = null;
		String message = null;
		String reason = null;
		Duration retryAfter = null;
		try {
			JsonNode node = this.mapper.readTree(body);
			tag = text(node, "_tag");
			message = text(node, "message");
			reason = text(node, "reason");
			if (tag == null && reason != null) {
				tag = reason;
			}
			if (node.hasNonNull("retryAfterMs")) {
				retryAfter = Duration.ofMillis(node.get("retryAfterMs").asLong());
			}
		}
		catch (RuntimeException ignored) {
			// not JSON or not the shape we expect
		}
		boolean retryable = status == 429 || status >= 500;
		String detail = (message != null && !message.isBlank()) ? message : bodySnippet(body);
		String prefix = "OpenCode " + action + " failed";
		String label = tag != null ? tag : reason;
		String rendered = prefix + " (HTTP " + status + (label != null ? ", " + label : "") + ")"
				+ (reason != null && !reason.equals(label) ? " [" + reason + "]" : "")
				+ (detail.isBlank() ? "" : ": " + detail);
		return new OpenCodeException(rendered, tag, status, retryAfter, retryable, cause);
	}

	private OpenCodeException mapTransport(String action, RuntimeException ex) {
		Throwable root = rootCause(ex);
		if (root instanceof InterruptedException) {
			Thread.currentThread().interrupt();
		}
		return new OpenCodeException("OpenCode " + action + " failed: " + root.getMessage(), null, null, null, true,
				ex);
	}

	private static Throwable rootCause(Throwable throwable) {
		Throwable current = throwable;
		while (current.getCause() != null && current.getCause() != current) {
			current = current.getCause();
		}
		return current;
	}

	private static String text(JsonNode node, String field) {
		return (node != null && node.hasNonNull(field)) ? node.get(field).asText() : null;
	}

	private static String bodySnippet(String body) {
		if (body == null) {
			return "";
		}
		String trimmed = body.strip();
		if (trimmed.length() > 400) {
			return trimmed.substring(0, 400) + "...";
		}
		return trimmed;
	}

	private void applyAuth(HttpRequest.Builder builder) {
		if (this.password != null && !this.password.isBlank()) {
			String token = Base64.getEncoder()
				.encodeToString(("opencode:" + this.password).getBytes(StandardCharsets.UTF_8));
			builder.header("Authorization", "Basic " + token);
		}
	}

	private static String encode(String value) {
		return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	@Override
	public void close() {
		this.closed.set(true);
	}

}

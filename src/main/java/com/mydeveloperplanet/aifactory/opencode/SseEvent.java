package com.mydeveloperplanet.aifactory.opencode;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Minimal SSE event envelope. We keep the raw data map so callers can read the fields
 * they care about without modeling the entire 2.4.5 event union.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SseEvent(String type, Map<String, Object> data, Map<String, Object> location) {

	public String sessionId() {
		if (this.data == null) {
			return null;
		}
		Object value = this.data.get("sessionID");
		return (value instanceof String s) ? s : null;
	}

	public String requestId() {
		if (this.data == null) {
			return null;
		}
		Object value = this.data.get("id");
		return (value instanceof String s) ? s : null;
	}

}

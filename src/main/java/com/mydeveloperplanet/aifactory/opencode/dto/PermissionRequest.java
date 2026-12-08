package com.mydeveloperplanet.aifactory.opencode.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PermissionRequest(String id, String sessionID, String action, List<String> resources,
		List<String> save, Map<String, Object> metadata, String message) {
}

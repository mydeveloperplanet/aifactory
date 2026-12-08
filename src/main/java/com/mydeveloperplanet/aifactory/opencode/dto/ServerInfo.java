package com.mydeveloperplanet.aifactory.opencode.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** {@code GET /api/info}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ServerInfo(String version, Integer pid, String hostname, List<String> urls, Paths paths) {

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Paths(String tmp) {
	}

}

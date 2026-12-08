package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Session.Info (subset we need). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SessionInfo(String id, String parentID, String title, String projectID, String agent, ModelRef model,
		Time time, LocationRef location) {

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Time(Long created, Long updated, Long archived) {
	}

}

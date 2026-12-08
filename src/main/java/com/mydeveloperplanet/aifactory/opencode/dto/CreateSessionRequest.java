package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Request body for POST /api/session. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CreateSessionRequest(String title, String agent, ModelRef model, LocationRef location) {

	public static CreateSessionRequest forDirectory(String title, String agent, ModelRef model, String directory) {
		return new CreateSessionRequest(title, agent, model, new LocationRef(directory));
	}

}

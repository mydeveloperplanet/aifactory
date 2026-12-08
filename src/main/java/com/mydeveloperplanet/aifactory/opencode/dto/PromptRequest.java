package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PromptRequest(String text, String delivery) {

	public static PromptRequest steer(String text) {
		return new PromptRequest(text, "steer");
	}

	public static PromptRequest queue(String text) {
		return new PromptRequest(text, "queue");
	}

}

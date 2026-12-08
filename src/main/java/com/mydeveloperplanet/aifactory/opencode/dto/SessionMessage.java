package com.mydeveloperplanet.aifactory.opencode.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One entry of {@code GET /api/session/{id}/context}. Only the fields the factory
 * reads are modelled; assistant turns carry {@code content[]} parts.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SessionMessage(String id, String type, String text, List<Content> content) {

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Content(String type, String text) {
	}

	/** Concatenated text of this assistant turn, ignoring reasoning and tool parts. */
	public String assistantText() {
		if (this.content == null) {
			return (this.text == null) ? "" : this.text;
		}
		StringBuilder text = new StringBuilder();
		for (Content part : this.content) {
			if (part != null && "text".equals(part.type()) && part.text() != null) {
				if (!text.isEmpty()) {
					text.append('\n');
				}
				text.append(part.text());
			}
		}
		return text.toString();
	}

}

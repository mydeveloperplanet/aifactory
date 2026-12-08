package com.mydeveloperplanet.aifactory.domain;

import java.util.Objects;

/**
 * The interpreted form of the user's free-form intake request. The verbatim text lives
 * beside this record in {@code request.md}; this is the machine-readable part the engine
 * and the planner use afterwards.
 *
 * @param title a short human title for the work
 * @param spec repository-relative path to the main specification file, empty if none
 * @param summary one or two sentences describing the interpreted request
 */
public record RunRequest(String title, String spec, String summary) {

	public RunRequest {
		Objects.requireNonNull(title, "title");
		Objects.requireNonNull(spec, "spec");
		Objects.requireNonNull(summary, "summary");
		title = title.strip();
		spec = spec.strip();
		summary = summary.strip();
		if (title.isEmpty()) {
			throw new IllegalArgumentException("request title must not be blank");
		}
	}

}

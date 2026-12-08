package com.mydeveloperplanet.aifactory.domain;

import java.util.List;
import java.util.Objects;

/**
 * One anchored, addressable plan step ({@code S1…Sn}). Dropped steps keep their id so a
 * revision never renumbers the steps that survive.
 */
public record Step(String id, String title, String acceptance, List<String> files, boolean dropped) {

	public Step {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(title, "title");
		Objects.requireNonNull(acceptance, "acceptance");
		files = List.copyOf(files);
		if (!id.matches("S\\d+")) {
			throw new IllegalArgumentException("step id must look like S1, got '" + id + "'");
		}
	}

	public boolean hasAcceptance() {
		return !acceptance.isBlank();
	}

}

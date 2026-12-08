package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Model reference used in session creation/prompting. Spec name: Model.Ref (uses `id`, not `modelID`). */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ModelRef(String providerID, String id, String variant) {

	public ModelRef(String providerID, String id) {
		this(providerID, id, null);
	}

	/**
	 * Parse the factory config form {@code providerID/modelID} (optionally {@code #variant}).
	 */
	public static ModelRef parse(String value) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("model reference must not be blank");
		}
		String raw = value.strip();
		String variant = null;
		int hash = raw.indexOf('#');
		if (hash >= 0) {
			variant = raw.substring(hash + 1);
			raw = raw.substring(0, hash);
		}
		int slash = raw.indexOf('/');
		if (slash <= 0 || slash == raw.length() - 1) {
			throw new IllegalArgumentException("model reference must be providerID/modelID, got '" + value + "'");
		}
		String provider = raw.substring(0, slash);
		String id = raw.substring(slash + 1);
		return new ModelRef(provider, id, (variant == null || variant.isBlank()) ? null : variant);
	}

}

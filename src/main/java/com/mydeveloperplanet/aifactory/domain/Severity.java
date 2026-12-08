package com.mydeveloperplanet.aifactory.domain;

/** Finding severity from the design's review artifact (D15). */
public enum Severity {

	BLOCKER, MAJOR, MINOR;

	public static Severity parse(String value) {
		if (value == null || value.isBlank()) {
			return MINOR;
		}
		return switch (value.strip().toLowerCase(java.util.Locale.ROOT)) {
			case "blocker", "blocking" -> BLOCKER;
			case "major" -> MAJOR;
			default -> MINOR;
		};
	}

}

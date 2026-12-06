package com.mydeveloperplanet.aifactory.domain;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Identifier of one factory run.
 *
 * <p>The design document's format line says {@code <yyyyMMdd-HHmm>-<4 hex>}, but every
 * concrete example uses a six-character id such as {@code 7f3a1c} — in the branch, the
 * worktree suffix and the artifact directory. The examples win until the design says
 * otherwise, so a run id is exactly six lowercase hex characters.
 */
public record RunId(String value) {

	private static final Pattern FORMAT = Pattern.compile("[0-9a-f]{6}");

	private static final SecureRandom RANDOM = new SecureRandom();

	public RunId {
		Objects.requireNonNull(value, "value");
		if (!FORMAT.matcher(value).matches()) {
			throw new IllegalArgumentException("run id must be six lowercase hex characters, got '" + value + "'");
		}
	}

	public static RunId generate() {
		byte[] bytes = new byte[3];
		RANDOM.nextBytes(bytes);
		return new RunId(HexFormat.of().formatHex(bytes));
	}

	public static RunId of(String value) {
		return new RunId(value);
	}

	@Override
	public String toString() {
		return value;
	}

}

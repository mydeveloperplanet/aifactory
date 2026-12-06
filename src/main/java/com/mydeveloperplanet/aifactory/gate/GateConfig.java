package com.mydeveloperplanet.aifactory.gate;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Contents of a target repository's {@code .factory.yml}. Both commands are optional:
 * an absent gate is not an error, but the CLI says so loudly.
 */
public record GateConfig(Optional<String> gate, Optional<String> setup, Duration timeout) {

	public GateConfig {
		gate = normalize(gate);
		setup = normalize(setup);
		Objects.requireNonNull(timeout, "timeout");
		if (timeout.isZero() || timeout.isNegative()) {
			throw new IllegalArgumentException("timeout must be positive");
		}
	}

	public static GateConfig absent(Duration timeout) {
		return new GateConfig(Optional.empty(), Optional.empty(), timeout);
	}

	public boolean hasGate() {
		return gate.isPresent();
	}

	public boolean hasSetup() {
		return setup.isPresent();
	}

	private static Optional<String> normalize(Optional<String> value) {
		Objects.requireNonNull(value, "value");
		return value.map(String::strip).filter((text) -> !text.isEmpty());
	}

}

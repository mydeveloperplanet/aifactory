package com.mydeveloperplanet.aifactory.config;

import java.time.Duration;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed view of the factory's own {@code application.yml}. The model strings are not
 * validated here (that happens against {@code /api/model} in M1); this class only
 * guarantees that the process has usable defaults.
 */
@ConfigurationProperties("factory")
public record FactoryProperties(
		@DefaultValue Opencode opencode,
		@DefaultValue Models models,
		@DefaultValue Attempts attempts,
		@DefaultValue("900s") Duration gateTimeout) {

	public FactoryProperties {
		Objects.requireNonNull(opencode, "factory.opencode");
		Objects.requireNonNull(models, "factory.models");
		Objects.requireNonNull(attempts, "factory.attempts");
		if (gateTimeout == null || gateTimeout.isZero() || gateTimeout.isNegative()) {
			throw new IllegalArgumentException("factory.gate-timeout must be positive");
		}
	}

	public record Opencode(@DefaultValue("opencode") String executable, @DefaultValue("") String attachUrl) {

		public Opencode {
			Objects.requireNonNull(executable, "factory.opencode.executable");
			Objects.requireNonNull(attachUrl, "factory.opencode.attach-url");
			if (executable.isBlank()) {
				throw new IllegalArgumentException("factory.opencode.executable must not be blank");
			}
		}

	}

	public record Models(
			@DefaultValue("opencode/big-pickle") String plan,
			@DefaultValue("opencode/big-pickle") String implement,
			@DefaultValue("opencode/big-pickle") String review) {

		public Models {
			Objects.requireNonNull(plan, "factory.models.plan");
			Objects.requireNonNull(implement, "factory.models.implement");
			Objects.requireNonNull(review, "factory.models.review");
		}

	}

	public record Attempts(@DefaultValue("3") int implement, @DefaultValue("3") int review) {

		public Attempts {
			if (implement < 1) {
				throw new IllegalArgumentException("factory.attempts.implement must be at least 1");
			}
			if (review < 1) {
				throw new IllegalArgumentException("factory.attempts.review must be at least 1");
			}
		}

	}

	public static FactoryProperties defaults() {
		return new FactoryProperties(
				new Opencode("opencode", ""),
				new Models("opencode/big-pickle", "opencode/big-pickle", "opencode/big-pickle"),
				new Attempts(3, 3),
				Duration.ofSeconds(900));
	}

}

package com.mydeveloperplanet.aifactory.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunIdTest {

	@Test
	void generatesSixLowercaseHexCharacters() {
		for (int i = 0; i < 100; i++) {
			assertThat(RunId.generate().value()).matches("[0-9a-f]{6}");
		}
	}

	@Test
	void acceptsAValidRunId() {
		assertThat(RunId.of("7f3a1c").value()).isEqualTo("7f3a1c");
	}

	@Test
	void rejectsUppercase() {
		assertThatThrownBy(() -> RunId.of("7F3A1C")).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("six lowercase hex");
	}

	@Test
	void rejectsWrongLength() {
		assertThatThrownBy(() -> RunId.of("abc12")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> RunId.of("abc1234")).isInstanceOf(IllegalArgumentException.class);
	}

}

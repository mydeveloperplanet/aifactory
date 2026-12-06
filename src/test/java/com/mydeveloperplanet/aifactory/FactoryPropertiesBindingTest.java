package com.mydeveloperplanet.aifactory;

import java.time.Duration;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = { "factory.cli.enabled=false", "factory.gate-timeout=2m",
		"factory.models.plan=opencode/plan-x", "factory.attempts.implement=5" })
class FactoryPropertiesBindingTest {

	@Autowired
	private FactoryProperties properties;

	@Test
	void bindsOverrides() {
		assertThat(this.properties.gateTimeout()).isEqualTo(Duration.ofMinutes(2));
		assertThat(this.properties.models().plan()).isEqualTo("opencode/plan-x");
		assertThat(this.properties.attempts().implement()).isEqualTo(5);
		assertThat(this.properties.models().implement()).isEqualTo("opencode/big-pickle");
	}

}

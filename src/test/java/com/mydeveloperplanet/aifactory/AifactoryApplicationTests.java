package com.mydeveloperplanet.aifactory;

import java.time.Duration;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "factory.cli.enabled=false")
class AifactoryApplicationTests {

	@Autowired
	private FactoryProperties properties;

	@Test
	void contextLoadsAndBindsFactoryDefaults() {
		assertThat(this.properties.gateTimeout()).isEqualTo(Duration.ofMinutes(15));
		assertThat(this.properties.opencode().executable()).isEqualTo("opencode");
		assertThat(this.properties.opencode().attachUrl()).isEmpty();
		assertThat(this.properties.models().plan()).isEqualTo("opencode/big-pickle");
		assertThat(this.properties.attempts().implement()).isEqualTo(3);
		assertThat(this.properties.attempts().review()).isEqualTo(3);
	}

}

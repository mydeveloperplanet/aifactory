package com.mydeveloperplanet.aifactory.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GateConfigLoaderTest {

	@TempDir
	Path temp;

	private final GateConfigLoader loader = new GateConfigLoader(FactoryProperties.defaults());

	@Test
	void absentConfigMeansNoGateAndDefaultTimeout() {
		GateConfig config = loader.load(temp);
		assertThat(config.gate()).isEmpty();
		assertThat(config.setup()).isEmpty();
		assertThat(config.timeout()).isEqualTo(Duration.ofMinutes(15));
		assertThat(loader.configFile(temp)).isEmpty();
	}

	@Test
	void parsesGateSetupAndTimeout() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), """
				gate: ./mvnw -q verify
				setup: ./mvnw -q -DskipTests install
				timeout: 12m
				""");
		GateConfig config = loader.load(temp);
		assertThat(config.gate()).contains("./mvnw -q verify");
		assertThat(config.setup()).contains("./mvnw -q -DskipTests install");
		assertThat(config.timeout()).isEqualTo(Duration.ofMinutes(12));
	}

	@Test
	void timeoutFallsBackToFactoryDefault() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: ./mvnw -q verify\n");
		assertThat(loader.load(temp).timeout()).isEqualTo(Duration.ofMinutes(15));
	}

	@Test
	void supportsYamlExtension() throws IOException {
		Files.writeString(temp.resolve(".factory.yaml"), "gate: echo ok\n");
		assertThat(loader.configFile(temp)).hasValue(temp.resolve(".factory.yaml"));
		assertThat(loader.load(temp).gate()).contains("echo ok");
	}

	@Test
	void rejectsUnknownKey() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gates: ./mvnw verify\n");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("unknown key 'gates'");
	}

	@Test
	void rejectsBlankGate() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: \" \"\n");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("must not be blank");
	}

	@Test
	void rejectsNonStringGate() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), """
				gate:
				  command: ./mvnw verify
				""");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("must be a string");
	}

	@Test
	void rejectsInvalidTimeout() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: echo ok\ntimeout: nope\n");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("invalid 'timeout'");
	}

	@Test
	void rejectsAUnitlessTimeout() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: echo ok\ntimeout: 900\n");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("must include a unit");
	}

	@Test
	void acceptsIsoTimeout() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: echo ok\ntimeout: PT5M\n");
		assertThat(loader.load(temp).timeout()).isEqualTo(Duration.ofMinutes(5));
	}

	@Test
	void rejectsNonPositiveTimeout() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: echo ok\ntimeout: 0s\n");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("must be positive");
	}

	@Test
	void rejectsMalformedYaml() throws IOException {
		Files.writeString(temp.resolve(".factory.yml"), "gate: [unclosed\n");
		assertThatThrownBy(() -> loader.load(temp)).isInstanceOf(GateConfigException.class)
			.hasMessageContaining("invalid .factory.yml");
	}

}

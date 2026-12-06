package com.mydeveloperplanet.aifactory.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.GateResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

class GateRunnerTest {

	@TempDir
	Path temp;

	private final GateRunner runner = new GateRunner();

	@BeforeEach
	void requireUnixShell() {
		assumeThat(System.getProperty("os.name", "").toLowerCase(Locale.ROOT)).doesNotContain("win");
	}

	@Test
	void passesAndCapturesTail() throws IOException {
		Path log = temp.resolve("docs/factory/abc123/gate-1.log");
		GateResult result = runner.runGate(temp, config("printf 'hello\\nworld\\n'"), log);

		assertThat(result.success()).isTrue();
		assertThat(result.status()).isEqualTo("PASSED");
		assertThat(result.exitCode()).isZero();
		assertThat(result.tail()).contains("hello", "world");
		assertThat(result.logFile()).hasValue(log.toAbsolutePath().normalize());

		String content = Files.readString(log);
		assertThat(content).contains("status: PASSED", "command: printf");
	}

	@Test
	void capturesStderrAndFailingExitCode() throws IOException {
		Path log = temp.resolve("gate-1.log");
		GateResult result = runner.runGate(temp, config("echo boom >&2; exit 7"), log);

		assertThat(result.success()).isFalse();
		assertThat(result.status()).isEqualTo("FAILED");
		assertThat(result.exitCode()).isEqualTo(7);
		assertThat(result.tail()).contains("boom");
		assertThat(Files.readString(log)).contains("status: FAILED", "exit: 7");
	}

	@Test
	void timesOutAndKillsTheProcessTree() {
		Path log = temp.resolve("gate-1.log");
		GateResult result = runner.runGate(temp, config("sleep 10", Duration.ofMillis(200)), log);

		assertThat(result.timedOut()).isTrue();
		assertThat(result.success()).isFalse();
		assertThat(result.status()).isEqualTo("TIMED_OUT");
		assertThat(result.exitCode()).isEqualTo(-1);
		assertThat(result.duration()).isLessThan(Duration.ofSeconds(5));
	}

	@Test
	void keepsOnlyTheLastFiftyLines() {
		Path log = temp.resolve("gate-1.log");
		String command = "i=1; while [ $i -le 60 ]; do echo line$i; i=$((i+1)); done";
		GateResult result = runner.runGate(temp, config(command), log);

		assertThat(result.tail()).hasSize(GateRunner.TAIL_LINES);
		assertThat(result.tail().getFirst()).isEqualTo("line11");
		assertThat(result.tail().getLast()).isEqualTo("line60");
	}

	@Test
	void skippedWhenNoGateIsConfigured() {
		GateResult result = runner.runGate(temp, GateConfig.absent(Duration.ofSeconds(1)),
				temp.resolve("gate-1.log"));
		assertThat(result.skipped()).isTrue();
		assertThat(result.success()).isTrue();
		assertThat(result.status()).isEqualTo("SKIPPED");
		assertThat(result.logFile()).isEmpty();
	}

	@Test
	void runsSetup() {
		GateConfig config = new GateConfig(Optional.empty(), Optional.of("echo setup-ok"),
				Duration.ofSeconds(10));
		GateResult result = runner.runSetup(temp, config, temp.resolve("setup.log"));

		assertThat(result.success()).isTrue();
		assertThat(result.tail()).contains("setup-ok");
	}

	private static GateConfig config(String gate) {
		return config(gate, Duration.ofSeconds(10));
	}

	private static GateConfig config(String gate, Duration timeout) {
		return new GateConfig(Optional.of(gate), Optional.empty(), timeout);
	}

}

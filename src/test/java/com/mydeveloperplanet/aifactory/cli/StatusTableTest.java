package com.mydeveloperplanet.aifactory.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Pause;
import com.mydeveloperplanet.aifactory.domain.PauseReason;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.ResumePoint;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.engine.RunState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StatusTableTest {

	private static final FactoryProperties PROPERTIES = FactoryProperties.defaults();

	@Test
	void rendersTheRunWithoutAPauseLine() {
		RunState state = RunState.start(run()).phase(Phase.PLAN_REVIEW);

		String table = StatusTable.render(state, Optional.empty(), PROPERTIES, false);

		assertThat(table).contains("run       abc123", "phase     PLAN_REVIEW", "elapsed");
		assertThat(table).doesNotContain("pause");
	}

	@Test
	void rendersAQuotaPauseWithItsResetTime() {
		Pause pause = new Pause(PauseReason.QUOTA, Phase.PLANNING, ResumePoint.PLAN, 0,
				Instant.parse("2026-12-12T10:00:00Z"), Instant.parse("2026-12-12T10:05:00Z"),
				Duration.ofMinutes(5), "provider rate_limit", 0);
		RunState state = RunState.start(run()).phase(Phase.PLANNING).paused(pause);

		String table = StatusTable.render(state, Optional.empty(), PROPERTIES, false);

		assertThat(table).contains("phase     PAUSED", "pause     quota (retry after 300s)",
				"resume at 2026-12-12T10:05:00Z");
	}

	@Test
	void rendersAManualPauseWithoutAResumeTime() {
		Pause pause = new Pause(PauseReason.MANUAL, Phase.PLAN_REVIEW, ResumePoint.NONE, 0, Instant.now(), null, null,
				"paused by user", 0);
		RunState state = RunState.start(run()).phase(Phase.PLAN_REVIEW).paused(pause);

		String table = StatusTable.render(state, Optional.empty(), PROPERTIES, false);

		assertThat(table).contains("pause     manual", "paused by user");
		assertThat(table).doesNotContain("resume at");
	}

	private static Run run() {
		return new Run(RunId.of("abc123"), Path.of("/tmp/repo"), Path.of("/tmp/repo.factory-abc123"),
				"factory/abc123", "deadbeef", Instant.now().minus(Duration.ofMinutes(2)));
	}

}

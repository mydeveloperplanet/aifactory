package com.mydeveloperplanet.aifactory.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.Pause;
import com.mydeveloperplanet.aifactory.domain.PauseReason;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.ResumePoint;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.RunRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RunStateStoreTest {

	@TempDir
	Path temp;

	@Test
	void writesAndReadsAnAtomicSnapshot() throws Exception {
		Run run = new Run(RunId.of("abc123"), this.temp.resolve("repo"), this.temp.resolve("repo.factory-abc123"),
				"factory/abc123", "deadbeef", Instant.parse("2026-12-08T10:00:00Z"));
		RunState state = RunState.start(run)
			.phase(Phase.PLAN_REVIEW)
			.request(new RunRequest("Add projects", "docs/spec.md", "Add project management"))
			.planRevision(2)
			.session(RunState.PLANNER_SESSION, "ses_1")
			.feedbackCount("plan", 2);

		RunStateStore store = new RunStateStore(run.factoryDir().resolve("state.json"));
		store.save(state);

		assertThat(store.stateFile()).exists();
		String json = Files.readString(store.stateFile());
		assertThat(json).contains("\"runId\":\"abc123\"", "\"phase\":\"PLAN_REVIEW\"", "\"planRevision\":2");

		RunState loaded = store.load().orElseThrow();
		assertThat(loaded.run().id()).isEqualTo(RunId.of("abc123"));
		assertThat(loaded.phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(loaded.request()).contains(new RunRequest("Add projects", "docs/spec.md", "Add project management"));
		assertThat(loaded.planRevision()).isEqualTo(2);
		assertThat(loaded.session(RunState.PLANNER_SESSION)).contains("ses_1");
		assertThat(loaded.feedbackCount("plan")).isEqualTo(2);
		assertThat(loaded.sessions()).isEqualTo(Map.of("plan", "ses_1"));
	}

	@Test
	void writesAndReadsTheRetryPointOfAFailedPhase() throws Exception {
		Run run = new Run(RunId.of("abc123"), this.temp.resolve("repo"), this.temp.resolve("repo.factory-abc123"),
				"factory/abc123", "deadbeef", Instant.parse("2026-12-08T10:00:00Z"));
		RunState state = RunState.start(run).phase(Phase.FAILED).retryPoint(ResumePoint.REVIEW, 3);

		RunStateStore store = new RunStateStore(run.factoryDir().resolve("state.json"));
		store.save(state);

		String json = Files.readString(store.stateFile());
		assertThat(json).contains("\"retryPoint\":\"REVIEW\"", "\"retryHintIndex\":3");
		RunState loaded = store.load().orElseThrow();
		assertThat(loaded.retryPoint()).isEqualTo(ResumePoint.REVIEW);
		assertThat(loaded.retryHintIndex()).isEqualTo(3);
	}

	@Test
	void loadToleratesASnapshotWithoutARetryPoint() throws Exception {
		Run run = new Run(RunId.of("abc123"), this.temp.resolve("repo"), this.temp.resolve("repo.factory-abc123"),
				"factory/abc123", "deadbeef", Instant.parse("2026-12-08T10:00:00Z"));
		Path file = run.factoryDir().resolve("state.json");
		Files.createDirectories(file.getParent());
		Files.writeString(file, """
				{"runId":"abc123","repository":"%s","worktree":"%s","branch":"factory/abc123","baseHead":"deadbeef",
				 "createdAt":"2026-12-08T10:00:00Z","updatedAt":"2026-12-08T10:00:00Z","phase":"FAILED",
				 "step":"","attempt":1,"planRevision":0,"reviewRevision":0,"sessions":{},"feedbackCounts":{}}
				""".formatted(run.repository(), run.worktree()));

		RunState loaded = new RunStateStore(file).load().orElseThrow();

		assertThat(loaded.retryPoint()).isEqualTo(ResumePoint.NONE);
		assertThat(loaded.retryHintIndex()).isZero();
	}

	@Test
	void loadIsEmptyWhenNoSnapshotExists() {
		RunStateStore store = new RunStateStore(this.temp.resolve(".factory/state.json"));

		assertThat(store.load()).isEmpty();
	}

	@Test
	void writesAndReadsAPauseRecord() throws Exception {
		Run run = new Run(RunId.of("abc123"), this.temp.resolve("repo"), this.temp.resolve("repo.factory-abc123"),
				"factory/abc123", "deadbeef", Instant.parse("2026-12-08T10:00:00Z"));
		Pause pause = new Pause(PauseReason.QUOTA, Phase.PLANNING, ResumePoint.PLAN, 2,
				Instant.parse("2026-12-08T10:05:00Z"), Instant.parse("2026-12-08T10:10:00Z"),
				java.time.Duration.ofMinutes(5), "provider rate_limit", 0);
		RunState state = RunState.start(run).phase(Phase.PLANNING).paused(pause);

		RunStateStore store = new RunStateStore(run.factoryDir().resolve("state.json"));
		store.save(state);

		String json = Files.readString(store.stateFile());
		assertThat(json).contains("\"phase\":\"PAUSED\"", "\"pauseReason\":\"QUOTA\"",
				"\"pauseResumePhase\":\"PLANNING\"", "\"pauseResumePoint\":\"PLAN\"", "\"pauseRetryAfterMs\":300000");
		RunState loaded = store.load().orElseThrow();
		assertThat(loaded.phase()).isEqualTo(Phase.PAUSED);
		assertThat(loaded.pause()).contains(pause);
		assertThat(loaded.resume().phase()).isEqualTo(Phase.PLANNING);
	}

	@Test
	void aSaveRemovesStaleTemporaryFiles() throws Exception {
		Run run = new Run(RunId.of("abc123"), this.temp.resolve("repo"), this.temp.resolve("repo.factory-abc123"),
				"factory/abc123", "deadbeef", Instant.parse("2026-12-08T10:00:00Z"));
		Files.createDirectories(run.factoryDir());
		Path stale = run.factoryDir().resolve("state-crashed.json.tmp");
		Files.writeString(stale, "half a snapshot");
		RunStateStore store = new RunStateStore(run.factoryDir().resolve("state.json"));

		store.save(RunState.start(run));

		assertThat(stale).doesNotExist();
		assertThat(store.load()).isPresent();
	}

}

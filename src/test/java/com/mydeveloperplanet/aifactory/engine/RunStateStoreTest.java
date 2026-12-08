package com.mydeveloperplanet.aifactory.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.Phase;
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
	void loadIsEmptyWhenNoSnapshotExists() {
		RunStateStore store = new RunStateStore(this.temp.resolve(".factory/state.json"));

		assertThat(store.load()).isEmpty();
	}

}

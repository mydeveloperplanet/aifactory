package com.mydeveloperplanet.aifactory.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Pause;
import com.mydeveloperplanet.aifactory.domain.PauseReason;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.ResumePoint;
import com.mydeveloperplanet.aifactory.git.GitFixture;
import com.mydeveloperplanet.aifactory.opencode.OpenCodeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RunEngineDurabilityTest {

	private static final String REQUEST_REPLY = """
			```json
			{"title":"Add project management","spec":"docs/spec.md","summary":"Add project management to the portal"}
			```
			""";

	private static final String PLAN = """
			# Plan: Add project management

			## Open questions

			## Steps
			### S1 — Project entity
			- Acceptance: entity and migration exist
			- Files: `src/main/java/project/`

			## Assumptions
			- single tenant
			""";

	@TempDir
	Path temp;

	private final FactoryProperties properties = FactoryProperties.defaults();

	private GitFixture fixture;

	@BeforeEach
	void setUp() throws Exception {
		this.fixture = GitFixture.create(this.temp, "foo");
	}

	@Test
	void quotaFailurePausesTheRunAndPersistsTheResetTime() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);

		run.gateway().failWith(rateLimited(Duration.ofMinutes(5)));
		run.engine().start();

		RunState state = run.engine().state();
		assertThat(state.phase()).isEqualTo(Phase.PAUSED);
		Pause pause = state.pause().orElseThrow();
		assertThat(pause.reason()).isEqualTo(PauseReason.QUOTA);
		assertThat(pause.resumePhase()).isEqualTo(Phase.PLANNING);
		assertThat(pause.resumePoint()).isEqualTo(ResumePoint.PLAN);
		assertThat(pause.retryAfter()).isEqualTo(Duration.ofMinutes(5));
		assertThat(pause.resumeAt()).isAfter(Instant.now());
		assertThat(run.store().load().orElseThrow().pause()).contains(pause);
		assertThat(run.warnings()).anySatisfy((warning) -> assertThat(warning).contains("auto-resume at"));
	}

	@Test
	void resumeBeforeTheQuotaResetKeepsTheRunPaused() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().failWith(rateLimited(Duration.ofMinutes(5)));
		run.engine().start();

		run.engine().resume(false);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PAUSED);
		assertThat(run.gateway().prompts).hasSize(2);
	}

	@Test
	void forcedResumeClearsTheQuotaPauseAndReplaysThePrompt() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().failWith(rateLimited(Duration.ofMinutes(5)));
		run.engine().start();
		run.gateway().replies.add(PLAN);

		run.engine().resume(true);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(run.engine().state().pause()).isEmpty();
		assertThat(run.gateway().prompts.getLast()).contains("Produce an anchored implementation plan");
		assertThat(run.run().artifacts().resolve("plan.md")).exists();
	}

	@Test
	void provider5xxIsRetriedThreeTimesThenPausesForAManualResume() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().failWith(serverError());
		run.gateway().failWith(serverError());
		run.gateway().failWith(serverError());

		run.engine().start();

		RunState state = run.engine().state();
		assertThat(state.phase()).isEqualTo(Phase.PAUSED);
		Pause pause = state.pause().orElseThrow();
		assertThat(pause.reason()).isEqualTo(PauseReason.PROVIDER);
		assertThat(pause.resumeAt()).isNull();
		assertThat(pause.automatic()).isFalse();
		assertThat(run.gateway().prompts.stream().filter((p) -> p.contains("Produce an anchored implementation plan"))).hasSize(3);

		run.gateway().replies.add(PLAN);
		run.engine().resume(true);
		assertThat(run.engine().state().phase()).isEqualTo(Phase.PLAN_REVIEW);
	}

	@Test
	void transportFailurePausesForAServerReconnect() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().failWith(new OpenCodeException("connection refused", null, null, null, true, null));

		run.engine().start();

		Pause pause = run.engine().state().pause().orElseThrow();
		assertThat(pause.reason()).isEqualTo(PauseReason.SERVER);
		assertThat(pause.resumeAt()).isAfter(Instant.now());
		assertThat(pause.serverAttempt()).isEqualTo(1);

		run.gateway().replies.add(PLAN);
		run.engine().resume(true);
		assertThat(run.gateway().reconnects).isEqualTo(1);
		assertThat(run.engine().state().phase()).isEqualTo(Phase.PLAN_REVIEW);
	}

	@Test
	void manualPauseAtAGateLeavesThePhaseAndResumesInPlace() throws Exception {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().replies.add(PLAN);
		run.engine().start();

		int prompts = run.gateway().prompts.size();
		run.engine().pause();

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PAUSED);
		Pause pause = run.engine().state().pause().orElseThrow();
		assertThat(pause.reason()).isEqualTo(PauseReason.MANUAL);
		assertThat(pause.resumePoint()).isEqualTo(ResumePoint.NONE);

		run.engine().resume(false);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(run.gateway().prompts).hasSize(prompts);
	}

	@Test
	void quotaPauseDuringIntakeReplaysTheStoredInput() {
		RunEngineTest.EngineFixture run = start();
		run.gateway().failWith(rateLimited(Duration.ofSeconds(30)));

		run.engine().request("Please add project management to the portal");

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PAUSED);
		assertThat(run.engine().state().pause().orElseThrow().resumePoint()).isEqualTo(ResumePoint.INTAKE);
		assertThat(run.run().factoryDir().resolve("intake.json")).exists();

		run.gateway().replies.add(REQUEST_REPLY);
		run.engine().resume(true);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.INTAKE);
		assertThat(run.engine().state().request()).isPresent();
		assertThat(run.run().factoryDir().resolve("intake.json")).doesNotExist();
		assertThat(run.gateway().prompts.getLast()).contains("Please add project management to the portal");
	}

	@Test
	void aPersistedManualPauseIsClearedAfterRehydration() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().replies.add(PLAN);
		run.engine().start();
		run.engine().pause();

		RunState persisted = run.store().load().orElseThrow();
		assertThat(persisted.phase()).isEqualTo(Phase.PAUSED);

		RunEngineTest.FakeGateway gateway = new RunEngineTest.FakeGateway();
		RunEngine restarted = new RunEngine(persisted,
				new RunStateStore(run.run().factoryDir().resolve("state.json")), gateway,
				new com.mydeveloperplanet.aifactory.git.CommitService(), this.properties, PhaseScheduler.direct(),
				noopEvents(), new RunTranscript(run.run().factoryDir().resolve("transcript.log")));

		restarted.resumeAfterRestart();

		assertThat(restarted.state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(restarted.state().pause()).isEmpty();
	}

	@Test
	void aManualPauseDuringAPromptStopsThePhaseFromCommitting() throws Exception {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().onPrompt("Produce an anchored implementation plan", (prompt, count) -> {
			run.engine().pause();
			return PLAN;
		});

		run.engine().start();

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PAUSED);
		Pause pause = run.engine().state().pause().orElseThrow();
		assertThat(pause.reason()).isEqualTo(PauseReason.MANUAL);
		assertThat(pause.resumePoint()).isEqualTo(ResumePoint.PLAN);
		assertThat(run.gateway().interrupts).isEqualTo(1);
		assertThat(run.run().artifacts().resolve("plan.md")).doesNotExist();
		assertThat(RunEngineTest.git(run.worktree(), "status", "--porcelain")).isEmpty();
	}

	@Test
	void anAncillaryRateLimitIsLoggedAndRetriedWithoutPausing() {
		RunEngineTest.EngineFixture run = start();
		run.gateway().openFailures.add(rateLimited(Duration.ofSeconds(2)));
		run.gateway().replies.add(REQUEST_REPLY);

		run.engine().request("Please add project management to the portal");

		assertThat(run.engine().state().phase()).isEqualTo(Phase.INTAKE);
		assertThat(run.engine().state().request()).isPresent();
		assertThat(run.warnings()).anySatisfy((warning) -> assertThat(warning).contains("ancillary rate limit"));
		assertThat(run.engine().state().pause()).isEmpty();
	}

	@Test
	void aFailedRunIsNotResumedButPointsAtRetry() {
		RunEngineTest.EngineFixture run = start();
		run.engine().abort();

		run.engine().resume(false);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.FAILED);
		assertThat(run.warnings()).anySatisfy((warning) -> assertThat(warning).contains("/retry"));
	}

	@Test
	void retryWithoutARecordedResumePointRefuses() {
		RunEngineTest.EngineFixture run = start();
		run.engine().abort();

		// /abort records no retry point: /retry must refuse instead of guessing.
		run.engine().retry();

		assertThat(run.engine().state().phase()).isEqualTo(Phase.FAILED);
		assertThat(run.warnings()).anySatisfy((warning) -> assertThat(warning).contains("no retry point"));
	}

	@Test
	void aQuotaFailureDuringReviewPausesAtTheReviewResumePoint() throws Exception {
		RunEngineTest.EngineFixture run = readyForReview();

		run.gateway().failWith(rateLimited(Duration.ofMinutes(5)));
		run.engine().approve(false);

		RunState state = run.engine().state();
		assertThat(state.phase()).isEqualTo(Phase.PAUSED);
		Pause pause = state.pause().orElseThrow();
		assertThat(pause.reason()).isEqualTo(PauseReason.QUOTA);
		assertThat(pause.resumePhase()).isEqualTo(Phase.REVIEWING);
		assertThat(pause.resumePoint()).isEqualTo(ResumePoint.REVIEW);
		assertThat(state.reviewRevision()).isZero();
		assertThat(run.run().artifacts().resolve("review-1.md")).doesNotExist();
	}

	@Test
	void aPausedReviewPassKeepsItsNumberWhenResumed() throws Exception {
		RunEngineTest.EngineFixture run = readyForReview();
		run.gateway().failWith(rateLimited(Duration.ofMinutes(5)));
		run.engine().approve(false);
		run.gateway().replies.add(REVIEW_REPLY);

		run.engine().resume(true);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.REVIEW_REVIEW);
		assertThat(run.engine().state().reviewRevision()).isEqualTo(1);
		assertThat(run.run().artifacts().resolve("review-1.md")).exists();
	}

	@Test
	void anEmptyReviewReplyIsRepairedInTheSameSession() throws Exception {
		RunEngineTest.EngineFixture run = readyForReview();

		run.gateway().replies.add("");
		run.gateway().replies.add(REVIEW_REPLY);
		run.engine().approve(false);

		assertThat(run.engine().state().phase()).isEqualTo(Phase.REVIEW_REVIEW);
		assertThat(run.engine().state().reviewRevision()).isEqualTo(1);
		assertThat(run.run().artifacts().resolve("review-1.md")).exists();
		assertThat(run.warnings()).anySatisfy((warning) -> assertThat(warning).contains("empty"));
		assertThat(run.gateway().prompts).filteredOn((prompt) -> prompt.contains("previous reply"))
			.hasSize(1);
	}

	@Test
	void aFailedReviewRecordsARetryPointAndRetryReplaysTheSamePass() throws Exception {
		RunEngineTest.EngineFixture run = readyForReview();

		run.gateway().replies.add("");
		run.gateway().replies.add("");
		run.engine().approve(false);

		RunState failed = run.engine().state();
		assertThat(failed.phase()).isEqualTo(Phase.FAILED);
		assertThat(failed.retryPoint()).isEqualTo(ResumePoint.REVIEW);
		assertThat(failed.reviewRevision()).isZero();

		run.gateway().replies.add(REVIEW_REPLY);
		run.engine().retry();

		assertThat(run.engine().state().phase()).isEqualTo(Phase.REVIEW_REVIEW);
		assertThat(run.engine().state().reviewRevision()).isEqualTo(1);
		assertThat(run.run().artifacts().resolve("review-1.md")).exists();
	}

	private RunEngineTest.EngineFixture readyForReview() throws Exception {
		RunEngineTest.EngineFixture run = start();
		Files.writeString(run.worktree().resolve(".factory.yml"), "gate: exit 0\n");
		queueRequest(run);
		run.gateway().replies.add(PLAN);
		run.engine().start();
		run.gateway().onPrompt("CURRENT STEP", (prompt, count) -> {
			try {
				Files.writeString(run.worktree().resolve("step" + count + ".txt"), "x");
			}
			catch (java.io.IOException ex) {
				throw new RuntimeException(ex);
			}
			return "ok";
		});
		run.engine().approve(false);
		assertThat(run.engine().state().phase()).isEqualTo(Phase.IMPLEMENT_REVIEW);
		return run;
	}

	private static final String REVIEW_REPLY = """
			# Review 1

			## Verdict
			No blockers, no findings.

			## Findings
			- None

			## Gate
			gate passed
			""";

	@Test
	void pauseForQuitLeavesAnIdleGateUntouched() {
		RunEngineTest.EngineFixture run = start();
		queueRequest(run);
		run.gateway().replies.add(PLAN);
		run.engine().start();

		run.engine().pauseForQuit();

		assertThat(run.engine().state().phase()).isEqualTo(Phase.PLAN_REVIEW);
	}

	private void queueRequest(RunEngineTest.EngineFixture run) {
		run.gateway().replies.add(REQUEST_REPLY);
		run.engine().request("Please add project management to the portal");
		assertThat(run.engine().state().phase()).isEqualTo(Phase.INTAKE);
	}

	private static OpenCodeException rateLimited(Duration retryAfter) {
		return new OpenCodeException("provider rate_limit", "rate_limit", 429, retryAfter, true, null);
	}

	private static OpenCodeException serverError() {
		return new OpenCodeException("provider exploded", null, 503, null, true, null);
	}

	private RunEngineTest.EngineFixture start() {
		return RunEngineTest.startFixture(this.fixture.root(), this.properties);
	}

	private static EngineEvents noopEvents() {
		List<String> messages = new ArrayList<>();
		return new EngineEvents() {
			@Override
			public void info(String message) {
				messages.add(message);
			}

			@Override
			public void warn(String message) {
				messages.add(message);
			}
		};
	}

}

package com.mydeveloperplanet.aifactory.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.Repository;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.Worktree;
import com.mydeveloperplanet.aifactory.git.CommitService;
import com.mydeveloperplanet.aifactory.git.GitFixture;
import com.mydeveloperplanet.aifactory.git.WorktreeManager;
import com.mydeveloperplanet.aifactory.opencode.SessionGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RunEngineTest {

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

			### S2 — REST endpoints
			- Acceptance: CRUD endpoints return 404 for unknown ids
			- Files: `src/main/java/project/web/`

			## Assumptions
			- single tenant
			""";

	private static final String PLAN_WITH_QUESTION = """
			# Plan: Add project management

			## Open questions
			- Q1: should archive be a soft-delete or a status flag?

			## Steps
			### S1 — Project entity
			- Acceptance: entity exists
			""";

	@TempDir
	Path temp;

	private GitFixture fixture;

	private final FactoryProperties properties = FactoryProperties.defaults();

	@BeforeEach
	void setUp() throws IOException {
		this.fixture = GitFixture.create(this.temp, "foo");
	}

	@Test
	void interpretsTheRequestAndCommitsRequestMd() throws Exception {
		EngineFixture run = start();

		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");

		assertThat(run.engine.state().phase()).isEqualTo(Phase.INTAKE);
		assertThat(run.engine.state().request()).isPresent();
		assertThat(run.engine.state().request().orElseThrow().title()).isEqualTo("Add project management");
		assertThat(run.engine.state().session(RunState.PLANNER_SESSION)).contains("ses_1");
		assertThat(run.engine.state().planRevision()).isZero();
		assertThat(run.run.artifacts().resolve("request.md")).exists();
		assertThat(Files.readString(run.run.artifacts().resolve("request.md")))
			.contains("Please add project management", "Add project management", "docs/spec.md");
		assertThat(run.gateway.prompts).hasSize(1);
		assertThat(git(run.worktree, "log", "-1", "--format=%B"))
			.contains("request: Add project management", "Factory-Run: abc123", "Phase: intake", "Step: request");
		assertThat(run.store.load().orElseThrow().request()).isPresent();
	}

	@Test
	void startProducesAnAnchoredPlanAndCommitsIt() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");

		run.gateway.replies.add(PLAN);
		run.engine.start();

		assertThat(run.engine.state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		Plan plan = run.engine.plan().orElseThrow();
		assertThat(plan.title()).isEqualTo("Add project management");
		assertThat(plan.steps()).extracting((step) -> step.id()).containsExactly("S1", "S2");
		assertThat(plan.openQuestions()).isEmpty();
		assertThat(run.run.artifacts().resolve("plan.md")).exists();
		assertThat(run.run.worktree().resolve(".factory/briefs/plan-0.md")).exists();
		assertThat(git(run.worktree, "log", "-1", "--format=%B"))
			.contains("plan: initial", "Factory-Run: abc123", "Phase: plan", "Step: plan");
		assertThat(run.store.load().orElseThrow().phase()).isEqualTo(Phase.PLAN_REVIEW);
	}

	@Test
	void approveIsRefusedWhileOpenQuestionsRemain() {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN_WITH_QUESTION);
		run.engine.start();

		run.engine.approve(false);

		assertThat(run.engine.state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(run.warnings).anySatisfy((warning) -> assertThat(warning).contains("/approve refused")
			.contains("open question"));
	}

	@Test
	void forceDoesNotOverrideThePlansOpenQuestions() {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN_WITH_QUESTION);
		run.engine.start();

		run.engine.approve(true);

		assertThat(run.engine.state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(run.warnings).anySatisfy((warning) -> assertThat(warning).contains("--force")
			.contains("cannot override"));
	}

	@Test
	void approvalMovesTheRunIntoImplementation() {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();

		run.engine.approve(false);

		assertThat(run.engine.state().phase()).isEqualTo(Phase.IMPLEMENTING);
		assertThat(run.infos).anySatisfy((info) -> assertThat(info).contains("plan approved"));
	}

	@Test
	void feedbackRewritesThePlanAndKeepsStepIdsStable() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();

		run.gateway.replies.add(PLAN.replace("## Assumptions", """
				### S3 — Audit log
				- Acceptance: every mutation is logged
				- Files: `src/main/java/project/audit/`

				## Assumptions"""));
		run.engine.feedback("Please add an audit log step");

		assertThat(run.engine.state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(run.engine.state().planRevision()).isEqualTo(1);
		assertThat(run.engine.plan().orElseThrow().steps()).extracting((step) -> step.id())
			.containsExactly("S1", "S2", "S3");
		assertThat(run.run.artifacts().resolve("feedback/plan-1.md")).exists();
		assertThat(Files.readString(run.run.artifacts().resolve("feedback/plan-1.md")))
			.contains("Please add an audit log step");
		assertThat(run.run.worktree().resolve(".factory/briefs/plan-1.md")).exists();
		assertThat(git(run.worktree, "log", "-1", "--format=%B")).contains("plan: revision 1");
	}

	@Test
	void aRevisionThatRemovesAStepFailsAndKeepsTheOldPlan() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();

		run.gateway.replies.add("""
				# Plan: Add project management
				## Open questions
				## Steps
				### S1 — Project entity
				- Acceptance: entity exists
				""");
		run.engine.feedback("drop the REST step");

		assertThat(run.engine.state().phase()).isEqualTo(Phase.PLAN_REVIEW);
		assertThat(run.engine.state().planRevision()).isZero();
		assertThat(run.engine.plan().orElseThrow().steps()).extracting((step) -> step.id())
			.containsExactly("S1", "S2");
		assertThat(run.warnings).anySatisfy((warning) -> assertThat(warning).contains("dropped step id S2"));
		assertThat(run.run.artifacts().resolve("feedback/plan-1.md")).exists();
		assertThat(git(run.worktree, "status", "--porcelain")).isEmpty();
		assertThat(git(run.worktree, "log", "-1", "--format=%B")).contains("plan: comment 1");
	}

	@Test
	void approvalIsRecordedInStateJson() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();
		run.engine.approve(false);

		String state = Files.readString(run.run.factoryDir().resolve("state.json"));
		assertThat(state).contains("\"phase\":\"IMPLEMENTING\"", "\"runId\":\"abc123\"");
	}

	private EngineFixture start() {
		Repository repository = new WorktreeManager().open(this.fixture.root());
		Worktree worktree = new WorktreeManager().create(repository, RunId.of("abc123"));
		Run run = new Run(RunId.of("abc123"), repository.root(), worktree.path(), worktree.branch(),
				repository.head(), Instant.now());
		FakeGateway gateway = new FakeGateway();
		RunStateStore store = new RunStateStore(run.factoryDir().resolve("state.json"));
		RunTranscript transcript = new RunTranscript(run.factoryDir().resolve("transcript.log"));
		List<String> infos = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		EngineEvents events = new EngineEvents() {
			@Override
			public void info(String message) {
				infos.add(message);
			}

			@Override
			public void warn(String message) {
				warnings.add(message);
			}
		};
		RunEngine engine = new RunEngine(RunState.start(run), store, gateway, new CommitService(), this.properties,
				PhaseScheduler.direct(), events, transcript);
		return new EngineFixture(run, engine, gateway, store, infos, warnings, worktree.path());
	}

	private static String git(Path directory, String... arguments) throws Exception {
		List<String> command = new ArrayList<>();
		command.add("git");
		command.add("-C");
		command.add(directory.toString());
		command.addAll(List.of(arguments));
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
		int exit = process.waitFor();
		if (exit != 0) {
			throw new IllegalStateException("git " + String.join(" ", arguments) + " failed: " + output);
		}
		return output;
	}

	private record EngineFixture(Run run, RunEngine engine, FakeGateway gateway, RunStateStore store,
			List<String> infos, List<String> warnings, Path worktree) {
	}

	private static final class FakeGateway implements SessionGateway {

		private final Deque<String> replies = new ArrayDeque<>();

		private final List<String> prompts = new ArrayList<>();

		private final List<String> steered = new ArrayList<>();

		@Override
		public String openSession(String title, String agent, String model, Path directory) {
			return "ses_1";
		}

		@Override
		public String prompt(String sessionId, String text, java.time.Duration timeout) {
			this.prompts.add(text);
			if (this.replies.isEmpty()) {
				throw new AssertionError("no fake reply queued for prompt: " + text);
			}
			return this.replies.removeFirst();
		}

		@Override
		public void steer(String sessionId, String text) {
			this.steered.add(text);
		}

		@Override
		public void close() {
		}

	}

}

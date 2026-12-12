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
	void approvalMovesTheRunIntoImplementationAndRunsSteps() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: exit 0\n");

		run.gateway.replies.add("implemented S1");
		run.gateway.replies.add("implemented S2");
		run.engine.approve(false);

		assertThat(run.engine.state().phase()).isEqualTo(Phase.IMPLEMENT_REVIEW);
		assertThat(run.infos).anySatisfy((info) -> assertThat(info).contains("plan approved"));
		assertThat(git(run.worktree, "log", "--format=%s")).contains("S1: Project entity", "S2: REST endpoints");
		assertThat(run.gateway.prompts.stream().filter((p) -> p.contains("CURRENT STEP (1 of 2)"))).hasSize(1);
		assertThat(run.gateway.prompts.stream().filter((p) -> p.contains("CURRENT STEP (2 of 2)"))).hasSize(1);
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
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: exit 0\n");
		run.gateway.replies.add("implemented S1");
		run.gateway.replies.add("implemented S2");
		run.engine.approve(false);

		String state = Files.readString(run.run.factoryDir().resolve("state.json"));
		assertThat(state).contains("\"phase\":\"IMPLEMENT_REVIEW\"", "\"runId\":\"abc123\"");
	}

	@Test
	void gateFailureTriggersFixPromptAndRetries() throws Exception {
		EngineFixture run = start();
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: test -f fixed.txt\n");
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();

		run.gateway.replies.add("implemented S1");
		run.gateway.replies.add("implemented S2");
		// fix attempt 1 will be prompted; fake gateway reply consumed as prompt response
		run.gateway.onPrompt("CURRENT STEP", (prompt, count) -> {
			// simulate agent changes so step commit has content when appropriate
			if (prompt.contains("CURRENT STEP (1 of 2)")) {
				write(run.worktree.resolve("s1.txt"), "s1");
			}
			if (prompt.contains("CURRENT STEP (2 of 2)")) {
				write(run.worktree.resolve("s2.txt"), "s2");
			}
			return "ok";
		});
		run.gateway.onPrompt("The previous implementation did not pass review/gate", (prompt, count) -> {
			write(run.worktree.resolve("fixed.txt"), "fixed");
			return "fixed";
		});
		run.engine.approve(false);

		assertThat(run.engine.state().phase()).isEqualTo(Phase.IMPLEMENT_REVIEW);
		assertThat(run.engine.state().attempt()).isEqualTo(2);
		assertThat(run.gateway.prompts.stream().anyMatch((p) -> p.contains("The previous implementation did not pass review/gate"))).isTrue();
		assertThat(run.run.artifacts().resolve("gate-1.log")).exists();
		assertThat(git(run.worktree, "log", "--format=%s")).contains("gate: attempt 1");
	}

	@Test
	void gateFailureExhaustsAttemptsAndFails() throws Exception {
		EngineFixture run = start();
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: exit 1\n");
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();
		run.gateway.defaultReply = "ok";
		run.engine.approve(false);

		assertThat(run.engine.state().phase()).isEqualTo(Phase.FAILED);
		assertThat(run.warnings).anySatisfy((w) -> assertThat(w).contains("gate failed after"));
		assertThat(run.run.artifacts().resolve("gate-3.log")).exists();
	}

	@Test
	void implementReviewCommentRunsFixAndGate() throws Exception {
		EngineFixture run = start();
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: test -f fixed.txt\n");
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();
		run.gateway.onPrompt("CURRENT STEP", (prompt, count) -> {
			if (prompt.contains("CURRENT STEP (1 of 2)")) write(run.worktree.resolve("s1.txt"), "s1");
			if (prompt.contains("CURRENT STEP (2 of 2)")) write(run.worktree.resolve("s2.txt"), "s2");
			return "ok";
		});
		run.gateway.onPrompt("The previous implementation did not pass review/gate", (prompt, count) -> {
			// make the fix satisfy whichever gate is currently configured
			if (Files.exists(run.worktree.resolve(".factory.yml")) && read(run.worktree.resolve(".factory.yml")).contains("fixed2")) {
				write(run.worktree.resolve("fixed2.txt"), "fixed2");
				return "fixed2";
			}
			write(run.worktree.resolve("fixed.txt"), "fixed");
			return "fixed";
		});
		// first approve: gate fails, fix makes it pass
		run.engine.approve(false);
		assertThat(run.engine.state().phase()).isEqualTo(Phase.IMPLEMENT_REVIEW);

		// now simulate review comment after manual change/gate red by forcing a red gate; easiest: make gate fail by removing fixed
		Files.deleteIfExists(run.worktree.resolve("fixed.txt"));
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: test -f fixed2.txt\n");
		run.engine.runGateNow();
		assertThat(run.engine.state().phase()).isEqualTo(Phase.IMPLEMENT_REVIEW);
		run.engine.feedback("please fix the missing file");
		if (run.engine.state().phase() != Phase.IMPLEMENT_REVIEW) {
			throw new RuntimeException("WARNINGS: " + run.warnings + " INFOS: " + run.infos);
		}
		assertThat(run.engine.state().phase()).isEqualTo(Phase.IMPLEMENT_REVIEW);
		assertThat(run.run.artifacts().resolve("feedback/implement-2.md")).exists();
		assertThat(Files.readString(run.run.artifacts().resolve("feedback/implement-2.md"))).contains("please fix the missing file");
	}

	@Test
	void runGateNowRecordsResult() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: echo hello\n");
		run.gateway.onPrompt("CURRENT STEP", (prompt, count) -> { write(run.worktree.resolve("s" + count + ".txt"), "x"); return "ok"; });
		run.engine.approve(false);
		// after approve it already ran gate; run again
		run.engine.runGateNow();
		assertThat(run.run.artifacts().resolve("gate-2.log")).exists();
	}

	@Test
	void steerDuringImplementationUsesImplementerSession() throws Exception {
		EngineFixture run = start();
		run.gateway.replies.add(REQUEST_REPLY);
		run.engine.request("Please add project management to the portal");
		run.gateway.replies.add(PLAN);
		run.engine.start();
		Files.writeString(run.worktree.resolve(".factory.yml"), "gate: exit 0\n");
		run.gateway.defaultReply = "ok";
		run.engine.approve(false);
		// after completion busy false; steer should still use implementer session name when phase is implement review? phase is IMPLEMENT_REVIEW
		run.engine.steer("please keep naming consistent");
		assertThat(run.gateway.steered).contains("please keep naming consistent");
	}

	private static void write(Path file, String content) {
		try {
			Files.writeString(file, content);
		}
		catch (IOException ex) {
			throw new RuntimeException(ex);
		}
	}

	static String read(Path file) {
		try {
			return Files.readString(file);
		}
		catch (IOException ex) {
			throw new RuntimeException(ex);
		}
	}

	private EngineFixture start() {
		return startFixture(this.fixture.root(), this.properties);
	}

	static EngineFixture startFixture(Path repositoryRoot, FactoryProperties properties) {
		Repository repository = new WorktreeManager().open(repositoryRoot);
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
		RunEngine engine = new RunEngine(RunState.start(run), store, gateway, new CommitService(), properties,
				PhaseScheduler.direct(), events, transcript);
		return new EngineFixture(run, engine, gateway, store, infos, warnings, worktree.path());
	}

	static String git(Path directory, String... arguments) throws Exception {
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

	record EngineFixture(Run run, RunEngine engine, FakeGateway gateway, RunStateStore store,
			List<String> infos, List<String> warnings, Path worktree) {
	}

	static final class FakeGateway implements SessionGateway {

		final Deque<String> replies = new ArrayDeque<>();

		final List<String> prompts = new ArrayList<>();

		final List<String> steered = new ArrayList<>();

		final List<java.util.function.BiFunction<String, Integer, String>> handlers = new ArrayList<>();

		final Deque<RuntimeException> failures = new ArrayDeque<>();

		final Deque<RuntimeException> openFailures = new ArrayDeque<>();

		String defaultReply;

		boolean sessionExists = true;

		int interrupts;

		int reconnects;

		@Override
		public String openSession(String title, String agent, String model, Path directory) {
			if (!this.openFailures.isEmpty()) {
				throw this.openFailures.removeFirst();
			}
			return "ses_1";
		}

		@Override
		public String prompt(String sessionId, String text, java.time.Duration timeout) {
			this.prompts.add(text);
			if (!this.failures.isEmpty()) {
				throw this.failures.removeFirst();
			}
			for (var handler : this.handlers) {
				String result = handler.apply(text, this.prompts.size());
				if (result != null) {
					return result;
				}
			}
			if (!this.replies.isEmpty()) {
				return this.replies.removeFirst();
			}
			if (this.defaultReply != null) {
				return this.defaultReply;
			}
			throw new AssertionError("no fake reply queued for prompt: " + text);
		}

		void onPrompt(String contains, java.util.function.BiFunction<String, Integer, String> fn) {
			this.handlers.add((text, count) -> text.contains(contains) ? fn.apply(text, count) : null);
		}

		void failWith(RuntimeException ex) {
			this.failures.addLast(ex);
		}

		@Override
		public void steer(String sessionId, String text) {
			this.steered.add(text);
		}

		@Override
		public boolean exists(String sessionId) {
			return this.sessionExists;
		}

		@Override
		public void interrupt(String sessionId) {
			this.interrupts++;
		}

		@Override
		public void reconnect() {
			this.reconnects++;
		}

		@Override
		public void close() {
		}

	}

}

package com.mydeveloperplanet.aifactory.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import com.mydeveloperplanet.aifactory.FactoryException;
import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Repository;
import com.mydeveloperplanet.aifactory.domain.ResumePoint;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.Worktree;
import com.mydeveloperplanet.aifactory.git.CommitService;
import com.mydeveloperplanet.aifactory.git.WorktreeManager;
import com.mydeveloperplanet.aifactory.opencode.OpenCodeSessionGateway;
import com.mydeveloperplanet.aifactory.opencode.SessionGateway;
import org.springframework.stereotype.Component;

/**
 * Spring wiring for a real run: clean checkout check, sibling worktree, atomic state
 * file, spawned OpenCode server and planner session.
 */
@Component
public class DefaultRunEngineFactory implements RunEngineFactory {

	private final WorktreeManager worktrees;

	private final CommitService commits;

	private final FactoryProperties properties;

	public DefaultRunEngineFactory(WorktreeManager worktrees, CommitService commits, FactoryProperties properties) {
		this.worktrees = worktrees;
		this.commits = commits;
		this.properties = properties;
	}

	@Override
	public RunSession create(Path repositoryPath, EngineEvents events) {
		Repository repository = this.worktrees.open(repositoryPath);
		this.worktrees.requireClean(repository);
		RunId runId = nextRunId(repository);
		Worktree worktree = this.worktrees.create(repository, runId);
		Run run = new Run(runId, repository.root(), worktree.path(), worktree.branch(), repository.head(),
				Instant.now());

		RunStateStore store = new RunStateStore(run.factoryDir().resolve("state.json"));
		RunState initial = RunState.start(run);
		store.save(initial);
		RunTranscript transcript = new RunTranscript(run.factoryDir().resolve("transcript.log"));
		SessionGateway gateway = OpenCodeSessionGateway.open(this.properties, run.worktree());
		RunEngine engine = new RunEngine(initial, store, gateway, this.commits, this.properties,
				PhaseScheduler.async(), events, transcript);
		return new RunSession(engine, transcript);
	}

	@Override
	public RunSession resume(Path repositoryPath, RunId runId, EngineEvents events) {
		Repository repository = this.worktrees.open(repositoryPath);
		Worktree worktree = this.worktrees.find(repository, runId)
			.orElseThrow(() -> new FactoryException("no worktree found for run " + runId + " under " + repository.root()));
		RunStateStore store = new RunStateStore(worktree.path().resolve(".factory/state.json"));
		RunState state = store.load()
			.orElseThrow(() -> new FactoryException("no state.json found for run " + runId + " at " + worktree.path()));
		if (!state.run().id().equals(runId)) {
			throw new FactoryException("state.json at " + worktree.path() + " belongs to run " + state.run().id()
					+ ", not " + runId);
		}
		if (state.phase() == Phase.DONE) {
			throw new FactoryException("run " + runId + " is done; there is nothing to resume");
		}
		if (state.phase() == Phase.FAILED) {
			state = recoverFailedState(state, store);
		}
		Run run = state.run();
		RunTranscript transcript = new RunTranscript(run.factoryDir().resolve("transcript.log"));
		SessionGateway gateway = OpenCodeSessionGateway.open(this.properties, run.worktree());
		RunEngine engine = new RunEngine(state, store, gateway, this.commits, this.properties,
				PhaseScheduler.async(), events, transcript);
		return new RunSession(engine, transcript);
	}

	/**
	 * A run that failed under an older factory build has no recorded retry point. Seed
	 * one from the artifacts on disk so {@code /retry} works without hand-editing
	 * {@code state.json}.
	 */
	private static RunState recoverFailedState(RunState state, RunStateStore store) {
		if (state.retryPoint() != ResumePoint.NONE) {
			return state;
		}
		RunState recovered = state.retryPoint(legacyRetryPoint(state.run().factoryDir(), state.sessions()), 0);
		store.save(recovered);
		return recovered;
	}

	/**
	 * Infers the replay point of a legacy failure: intake without a request, planning
	 * without a plan, review when a reviewer session was already opened (the failure
	 * happened after implementation), otherwise implementation, which skips the steps
	 * that are already committed.
	 */
	static ResumePoint legacyRetryPoint(Path artifacts, Map<String, String> sessions) {
		if (!Files.isRegularFile(artifacts.resolve("request.md"))) {
			return ResumePoint.INTAKE;
		}
		if (!Files.isRegularFile(artifacts.resolve("plan.md"))) {
			return ResumePoint.PLAN;
		}
		boolean reviewStarted = sessions.keySet()
			.stream()
			.anyMatch((name) -> name.startsWith(RunState.REVIEWER_SESSION_PREFIX));
		return reviewStarted ? ResumePoint.REVIEW : ResumePoint.IMPLEMENT;
	}

	private RunId nextRunId(Repository repository) {
		for (int attempt = 0; attempt < 10; attempt++) {
			RunId candidate = RunId.generate();
			if (!this.worktrees.exists(repository, candidate)) {
				return candidate;
			}
		}
		throw new FactoryException("could not allocate a unique run id");
	}

}

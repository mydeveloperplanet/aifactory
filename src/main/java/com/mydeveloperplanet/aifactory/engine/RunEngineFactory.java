package com.mydeveloperplanet.aifactory.engine;

import java.nio.file.Path;

import com.mydeveloperplanet.aifactory.domain.RunId;

/**
 * Creates a run (worktree, state, OpenCode server and engine) and rehydrates a paused
 * or interrupted one. The CLI depends on this interface so the REPL can be tested with a
 * fake engine.
 */
public interface RunEngineFactory {

	RunSession create(Path repository, EngineEvents events);

	/** Reopens an existing run from its persisted worktree and {@code state.json}. A failed run is
	 * reopened too, so {@code /retry} can replay the recorded step. */
	RunSession resume(Path repository, RunId runId, EngineEvents events);

}

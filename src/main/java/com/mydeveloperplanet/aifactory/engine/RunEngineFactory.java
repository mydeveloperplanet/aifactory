package com.mydeveloperplanet.aifactory.engine;

import java.nio.file.Path;

/**
 * Creates a run (worktree, state, OpenCode server and engine). The CLI depends on this
 * interface so the REPL can be tested with a fake engine.
 */
public interface RunEngineFactory {

	RunSession create(Path repository, EngineEvents events);

}

package com.mydeveloperplanet.aifactory.engine;

/** Output channel from the engine to the CLI. The engine never touches a PrintStream. */
public interface EngineEvents {

	void info(String message);

	void warn(String message);

}

package com.mydeveloperplanet.aifactory.engine;

/** The engine plus the transcript file the REPL exposes through {@code /show log}. */
public record RunSession(RunEngine engine, RunTranscript transcript) {
}

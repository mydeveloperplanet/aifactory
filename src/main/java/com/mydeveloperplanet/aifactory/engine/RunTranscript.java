package com.mydeveloperplanet.aifactory.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/** Append-only human transcript under the uncommitted {@code .factory/} directory. */
public final class RunTranscript {

	private final Path file;

	public RunTranscript(Path file) {
		this.file = file.toAbsolutePath().normalize();
	}

	public Path file() {
		return this.file;
	}

	public synchronized void append(String source, String text) {
		String line = Instant.now() + " " + source + ": " + text.replace("\r", "").replace("\n", "\\n")
				+ System.lineSeparator();
		try {
			Path parent = this.file.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.writeString(this.file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND);
		}
		catch (IOException ex) {
			throw new IllegalStateException("cannot write " + this.file + ": " + ex.getMessage(), ex);
		}
	}

}

package com.mydeveloperplanet.aifactory.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Run;
import com.mydeveloperplanet.aifactory.domain.RunId;
import com.mydeveloperplanet.aifactory.domain.RunRequest;
import tools.jackson.databind.ObjectMapper;

/**
 * Atomic {@code .factory/state.json} writer (D17). A crash must leave either the old
 * snapshot or the new one, never a half-written file.
 */
public final class RunStateStore {

	private final Path stateFile;

	private final ObjectMapper mapper;

	public RunStateStore(Path stateFile) {
		this(stateFile, new ObjectMapper());
	}

	public RunStateStore(Path stateFile, ObjectMapper mapper) {
		this.stateFile = stateFile.toAbsolutePath().normalize();
		this.mapper = mapper;
	}

	public Path stateFile() {
		return this.stateFile;
	}

	public void save(RunState state) {
		try {
			Path directory = this.stateFile.getParent();
			Files.createDirectories(directory);
			Path temporary = Files.createTempFile(directory, "state-", ".json.tmp");
			Files.writeString(temporary, this.mapper.writeValueAsString(Snapshot.of(state)) + System.lineSeparator(),
					StandardCharsets.UTF_8);
			try {
				Files.move(temporary, this.stateFile, StandardCopyOption.REPLACE_EXISTING,
						StandardCopyOption.ATOMIC_MOVE);
			}
			catch (AtomicMoveNotSupportedException ex) {
				Files.move(temporary, this.stateFile, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		catch (IOException ex) {
			throw new IllegalStateException("cannot write " + this.stateFile + ": " + ex.getMessage(), ex);
		}
	}

	public Optional<RunState> load() {
		if (!Files.isRegularFile(this.stateFile)) {
			return Optional.empty();
		}
		try {
			Snapshot snapshot = this.mapper.readValue(Files.readString(this.stateFile, StandardCharsets.UTF_8),
					Snapshot.class);
			return Optional.of(snapshot.toState());
		}
		catch (IOException | RuntimeException ex) {
			throw new IllegalStateException("cannot read " + this.stateFile + ": " + ex.getMessage(), ex);
		}
	}

	record Snapshot(
			String runId,
			String repository,
			String worktree,
			String branch,
			String baseHead,
			String createdAt,
			String updatedAt,
			String phase,
			String step,
			int attempt,
			String requestTitle,
			String requestSpec,
			String requestSummary,
			int planRevision,
			int reviewRevision,
			Map<String, String> sessions,
			Map<String, Integer> feedbackCounts) {

		static Snapshot of(RunState state) {
			Run run = state.run();
			RunRequest request = state.request().orElse(null);
			return new Snapshot(run.id().value(), run.repository().toString(), run.worktree().toString(), run.branch(),
					run.baseHead(), run.createdAt().toString(), state.updatedAt().toString(), state.phase().name(),
					state.step(), state.attempt(), (request == null) ? null : request.title(),
					(request == null) ? null : request.spec(), (request == null) ? null : request.summary(),
					state.planRevision(), state.reviewRevision(), new LinkedHashMap<>(state.sessions()),
					new LinkedHashMap<>(state.feedbackCounts()));
		}

		RunState toState() {
			RunId id = RunId.of(this.runId);
			Run run = new Run(id, Path.of(this.repository), Path.of(this.worktree), this.branch, this.baseHead,
					Instant.parse(this.createdAt));
			RunRequest request = (this.requestTitle == null) ? null
					: new RunRequest(this.requestTitle, nullToEmpty(this.requestSpec), nullToEmpty(this.requestSummary));
			return new RunState(run, Phase.valueOf(this.phase), (this.step == null) ? "" : this.step, this.attempt,
					Optional.ofNullable(request), this.planRevision, this.reviewRevision,
					(this.sessions == null) ? Map.of() : this.sessions,
					(this.feedbackCounts == null) ? Map.of() : this.feedbackCounts, Instant.parse(this.updatedAt));
		}

		private static String nullToEmpty(String value) {
			return (value == null) ? "" : value;
		}

	}

}

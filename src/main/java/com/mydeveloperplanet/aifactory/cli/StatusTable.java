package com.mydeveloperplanet.aifactory.cli;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import com.mydeveloperplanet.aifactory.domain.Phase;
import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.ResumePoint;
import com.mydeveloperplanet.aifactory.engine.RunState;

/** Builds the one-table answer to {@code /status}. */
public final class StatusTable {

	private StatusTable() {
	}

	public static String render(RunState state, Optional<Plan> plan, FactoryProperties properties, boolean busy) {
		StringBuilder table = new StringBuilder();
		line(table, "run", state.run().id().value());
		line(table, "repo", state.run().repository().toString());
		line(table, "worktree", state.run().worktree().toString());
		line(table, "branch", state.run().branch());
		line(table, "phase", state.phase().name() + (busy ? " (running)" : ""));
		state.pause().ifPresent((pause) -> {
			String value = pause.reason().name().toLowerCase(java.util.Locale.ROOT);
			if (pause.retryAfter() != null) {
				value += " (retry after " + pause.retryAfter().toSeconds() + "s)";
			}
			if (pause.resumeAt() != null) {
				value += " — resume at " + pause.resumeAt();
			}
			if (!pause.message().isBlank()) {
				value += " — " + pause.message();
			}
			line(table, "pause", value);
		});
		if (state.phase() == Phase.FAILED && state.retryPoint() != ResumePoint.NONE) {
			line(table, "retry", "/retry replays " + state.retryPoint().name().toLowerCase(java.util.Locale.ROOT)
					+ (state.retryHintIndex() > 0 ? " (hint " + state.retryHintIndex() + ")" : ""));
		}
		if (state.step() != null && !state.step().isBlank()) {
			String step = state.step();
			if (plan.isPresent()) {
				int total = plan.get().activeSteps().size();
				int index = indexOf(plan.get(), state.step());
				if (index > 0 && total > 0) {
					step = state.step() + " of " + total;
				}
			}
			line(table, "step", step);
		}
		if (state.attempt() > 0) {
			String max = (state.phase().name().contains("REVIEW") || state.phase().name().contains("FIX"))
					? String.valueOf(properties.attempts().review()) : String.valueOf(properties.attempts().implement());
			line(table, "attempt", state.attempt() + "/" + max);
		}
		state.request().ifPresent((request) -> line(table, "request", request.title()));
		plan.ifPresentOrElse((current) -> {
				line(table, "plan", "revision " + state.planRevision() + " — " + current.activeSteps().size() + " steps ("
					+ ids(current) + "), " + current.openQuestions().size() + " open question(s)");
		}, () -> line(table, "plan", "(none yet)"));
		if (state.reviewRevision() > 0) {
			line(table, "review", "revision " + state.reviewRevision());
		}
		line(table, "model", "plan " + properties.models().plan() + "  implement " + properties.models().implement()
				+ "  review " + properties.models().review());
		line(table, "elapsed", elapsed(state.run().createdAt()));
		line(table, "updated", state.updatedAt().toString());
		return table.toString();
	}

	private static int indexOf(Plan plan, String stepId) {
		int i = 1;
		for (var step : plan.activeSteps()) {
			if (step.id().equals(stepId)) {
				return i;
			}
			i++;
		}
		return -1;
	}

	private static String elapsed(Instant createdAt) {
		Duration duration = Duration.between(createdAt, Instant.now());
		if (duration.isNegative()) {
			duration = Duration.ZERO;
		}
		long hours = duration.toHours();
		long minutes = duration.toMinutesPart();
		long seconds = duration.toSecondsPart();
		if (hours > 0) {
			return hours + "h " + minutes + "m";
		}
		if (minutes > 0) {
			return minutes + "m " + seconds + "s";
		}
		return seconds + "s";
	}

	private static String ids(Plan plan) {
		return String.join(" ", plan.steps().stream().map((step) -> step.id()).toList());
	}

	private static void line(StringBuilder table, String label, String value) {
		table.append(String.format("%-9s %s%n", label, value));
	}

}

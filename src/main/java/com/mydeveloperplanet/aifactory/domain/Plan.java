package com.mydeveloperplanet.aifactory.domain;

import java.util.List;
import java.util.Objects;

/**
 * The machine-anchorable view of {@code plan.md}. Prose lives in the file; this is what
 * the engine can gate on (open questions, step ids, acceptance criteria).
 */
public record Plan(String title, List<String> openQuestions, List<Step> steps, List<String> assumptions) {

	public Plan {
		Objects.requireNonNull(title, "title");
		openQuestions = List.copyOf(openQuestions);
		steps = List.copyOf(steps);
		assumptions = List.copyOf(assumptions);
	}

	public List<Step> activeSteps() {
		return this.steps.stream().filter((step) -> !step.dropped()).toList();
	}

}

package com.mydeveloperplanet.aifactory.engine;

import com.mydeveloperplanet.aifactory.domain.RunRequest;
import com.mydeveloperplanet.aifactory.domain.Step;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The prompts sent to the planner, and the small parsers for the shapes the factory
 * asks for. Keeping them in one place makes the briefs reproducible.
 */
public final class PromptLibrary {

	private PromptLibrary() {
	}

	public static String interpret(String userText) {
		return """
				You are the planner for a software change. Interpret the user's request below.
				Do not modify any files.

				Reply with exactly one fenced json block and no other text, using this shape:
				```json
				{"title": "short human title", "spec": "repository-relative path to the main spec, or empty", "summary": "one or two sentences"}
				```

				USER REQUEST:
				%s
				""".formatted(userText.strip());
	}

	public static String reinterpret(String userText, String correction) {
		return """
				The user corrected their request. Revise the interpretation. Do not modify any files.

				Reply with exactly one fenced json block and no other text:
				```json
				{"title": "short human title", "spec": "repository-relative path to the main spec, or empty", "summary": "one or two sentences"}
				```

				ORIGINAL REQUEST:
				%s

				CORRECTION:
				%s
				""".formatted(userText.strip(), correction.strip());
	}

	public static String plan(RunRequest request, String requestMarkdown, String previousPlan, String feedback) {
		StringBuilder prompt = new StringBuilder();
		prompt.append("""
				You are the planner for a software change. Produce an anchored implementation plan.
				Do not modify any files. Read the repository and the specification if one is named.

				Reply with only the Markdown of plan.md, using exactly this structure:

				# Plan: <title>

				## Open questions
				- Q1: <a real ambiguity the user must settle>

				## Steps
				### S1 — <title>
				- Acceptance: <observable, testable outcome>
				- Files: <comma-separated repository paths>

				### S2 — <title>
				- Acceptance: ...
				- Files: ...

				## Assumptions
				- <assumption you made>

				Rules:
				- Step ids are stable and run S1, S2, ... with no gaps and never change across revisions.
				- If a step disappears in a revision, keep it as '### ~~S4~~ (dropped)' instead of removing it.
				- Surface every real ambiguity under Open questions; leave the section empty if there is none.
				- Every active step needs an acceptance criterion.

				""");
		prompt.append("INTERPRETED REQUEST\n").append(request).append("\n\n");
		prompt.append("request.md\n").append(requestMarkdown.strip()).append("\n");
		if (previousPlan != null && !previousPlan.isBlank()) {
			prompt.append("\nPREVIOUS PLAN (revise it; do not renumber step ids)\n")
				.append(previousPlan.strip())
				.append("\n");
		}
		if (feedback != null && !feedback.isBlank()) {
			prompt.append("\nFEEDBACK TO ADDRESS\n").append(feedback.strip()).append("\n");
		}
		return prompt.toString();
	}

	public static String implementStep(RunRequest request, String requestMarkdown, String planMarkdown, Step step,
			int index, int total) {
		return """
				You are the implementer for a software change. Implement exactly ONE plan step in the current worktree.
				Do not start other steps. Do not renumber or rewrite plan step ids.
				Make the smallest correct code changes for this step and leave the worktree ready for the factory to commit.

				INTERPRETED REQUEST
				%s

				request.md
				%s

				plan.md
				%s

				CURRENT STEP (%d of %d)
				- ID: %s
				- Title: %s
				- Acceptance: %s
				- Files: %s

				Rules:
				- Work only on this step.
				- Satisfy the acceptance criterion.
				- Do not run destructive git commands.
				- Do not commit; the factory records the step commit.
				- When done, reply briefly with what changed.
				""".formatted(request, requestMarkdown.strip(), planMarkdown.strip(), index, total, step.id(), step.title(),
				step.acceptance(), step.files().isEmpty() ? "(not specified)" : String.join(", ", step.files()));
	}

	public static String fixImplementation(RunRequest request, String requestMarkdown, String planMarkdown,
			String feedback, String feedbackPath, int attempt, int maxAttempts) {
		return """
				You are the implementer for a software change. The previous implementation did not pass review/gate.
				Fix the issues in the current worktree. Do not renumber or rewrite plan step ids.

				INTERPRETED REQUEST
				%s

				request.md
				%s

				plan.md
				%s

				FEEDBACK (%s), attempt %d of %d
				%s

				Rules:
				- Fix only what is needed for the reported issue.
				- Do not run destructive git commands.
				- Do not commit; the factory records the fix commit if needed.
				- When done, reply briefly with what changed.
				""".formatted(request, requestMarkdown.strip(), planMarkdown.strip(), feedbackPath, attempt, maxAttempts,
				feedback.strip());
	}

	public static String review(RunRequest request, String requestMarkdown, String planMarkdown, String diff,
			String gateOutput, int revision) {
		return """
				You are the reviewer for a software change. Review the implementation against the plan and the spec.
				Do not modify any files. Do not trust the implementer; judge the diff and gate evidence.

				Reply with only Markdown using exactly this structure:

				# Review %d

				## Verdict
				<one short paragraph, include blocker/major/minor counts>

				## Findings
				### F1 [blocker] (S1) — <short title>
				<evidence and required fix>

				### F2 [major] (S2) — <short title>
				...

				## Gate
				<one line summary; the factory records the authoritative gate log>

				Rules:
				- Use stable finding ids F1..Fn in order.
				- Severity must be one of: blocker, major, minor.
				- Put the related step id in parentheses when known, e.g. (S3), or (general).
				- If there are no findings, write `- None` under Findings and do not invent issues.
				- Be concrete: cite file paths, behavior, or missing acceptance criteria.
				- The session directory is the worktree: use relative paths only and never read outside it.
				- The DIFF already contains every change since the run's base commit; treat a non-empty DIFF as the implementation under review even if the working tree looks clean.

				INTERPRETED REQUEST
				%s

				request.md
				%s

				plan.md
				%s

				DIFF
				%s

				GATE
				%s
				""".formatted(revision, request, requestMarkdown.strip(), planMarkdown.strip(),
				(diff == null || diff.isBlank()) ? "(no diff)" : diff.strip(),
				(gateOutput == null || gateOutput.isBlank()) ? "(no gate output)" : gateOutput.strip());
	}

	/**
	 * Sent in the same reviewer session when the first reply was empty or malformed. It
	 * restates only the contract, so a formatting slip costs one prompt instead of the run.
	 */
	public static String reviewRepair(boolean empty) {
		String problem = empty ? "Your previous reply was empty." : "Your previous reply did not match the required format.";
		return """
				%s The review was not recorded, so nothing has been accepted or rejected yet.
				Reply again with only the Markdown review, using exactly this structure:

				# Review <pass number>

				## Verdict
				<one short paragraph, include blocker/major/minor counts>

				## Findings
				### F1 [blocker|major|minor] (S1|general) — <short title>
				<evidence and required fix>

				## Gate
				<one line summary>

				Rules:
				- Use only the severities blocker, major and minor.
				- If there are no findings, write `- None` under Findings.
				- Do not add prose before or after the Markdown, and do not modify any files.
				- Use worktree-relative paths only; never read outside the session directory.
				""".formatted(problem);
	}

	public static String fixReviewFindings(RunRequest request, String requestMarkdown, String planMarkdown,
			String reviewMarkdown, String feedback, int attempt, int maxAttempts) {
		return """
				You are the implementer for a software change. The reviewer found issues.
				Fix the findings in the current worktree. Do not renumber plan step ids and do not invent new finding ids.

				INTERPRETED REQUEST
				%s

				request.md
				%s

				plan.md
				%s

				CURRENT REVIEW
				%s

				FEEDBACK / FINDINGS TO ADDRESS (attempt %d of %d)
				%s

				Rules:
				- Address the reported findings, especially blockers.
				- Do not run destructive git commands.
				- Do not commit; the factory records the fix commit if needed.
				- When done, reply briefly with what changed.
				""".formatted(request, requestMarkdown.strip(), planMarkdown.strip(), reviewMarkdown.strip(),
				attempt, maxAttempts, feedback.strip());
	}

	public static RunRequest parseInterpretation(String reply, ObjectMapper mapper) {
		String payload = stripFences(reply);
		JsonNode node = readObject(payload, mapper);
		if (node == null) {
			node = readObject(jsonObject(payload), mapper);
		}
		if (node == null || !node.isObject()) {
			throw new RequestFormatException("the planner did not return a JSON object: " + excerpt(reply));
		}
		String title = text(node, "title");
		if (title.isBlank()) {
			throw new RequestFormatException("the interpreted request has no title: " + excerpt(reply));
		}
		return new RunRequest(title, text(node, "spec"), text(node, "summary"));
	}

	private static JsonNode readObject(String payload, ObjectMapper mapper) {
		if (payload == null || payload.isBlank()) {
			return null;
		}
		try {
			return mapper.readTree(payload);
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	/** The first {@code {} … {@code }} span, for replies that wrap JSON in prose. */
	private static String jsonObject(String text) {
		int start = text.indexOf('{');
		int end = text.lastIndexOf('}');
		return (start >= 0 && end > start) ? text.substring(start, end + 1) : null;
	}

	/** Removes the first fenced block, even when the model added a sentence before it. */
	public static String stripFences(String reply) {
		if (reply == null) {
			return "";
		}
		String text = reply.strip();
		int fence = text.indexOf("```");
		if (fence < 0) {
			return text;
		}
		int start = text.indexOf('\n', fence);
		if (start < 0) {
			return text;
		}
		int closing = text.indexOf("```", start + 1);
		String body = (closing < 0) ? text.substring(start + 1) : text.substring(start + 1, closing);
		return body.strip();
	}

	private static String text(JsonNode node, String field) {
		return (node.hasNonNull(field)) ? node.get(field).asText().strip() : "";
	}

	private static String excerpt(String reply) {
		String text = (reply == null) ? "" : reply.strip();
		return (text.length() > 300) ? text.substring(0, 300) + "..." : text;
	}

}

package com.mydeveloperplanet.aifactory.engine;

import com.mydeveloperplanet.aifactory.domain.RunRequest;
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

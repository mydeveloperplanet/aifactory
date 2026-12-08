package com.mydeveloperplanet.aifactory.engine;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.Step;

/**
 * Parses the anchored plan format from design §5. The parser is deliberately small and
 * strict about the machine-anchorable parts (open questions, step ids, acceptance) while
 * leaving the prose alone.
 */
public final class PlanParser {

	private static final Pattern STEP_ID = Pattern.compile("S(\\d+)");

	private static final Pattern LIST_ITEM = Pattern.compile("^\\s*[-*+]\\s+(.*)$");

	private static final Pattern NUMBERED_ITEM = Pattern.compile("^\\s*\\d+[.)]\\s+(.*)$");

	private static final Pattern ACCEPTANCE = Pattern.compile("^\\s*[-*+]\\s*acceptance(?: criteria)?\\s*:\\s*(.*)$",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern FILES = Pattern.compile("^\\s*[-*+]\\s*files?\\s*:\\s*(.*)$",
			Pattern.CASE_INSENSITIVE);

	private static final Set<String> NO_QUESTIONS = Set.of("none", "none.", "no open questions", "n/a", "-");

	private PlanParser() {
	}

	public static Plan parse(String markdown) {
		if (markdown == null || markdown.isBlank()) {
			throw new PlanFormatException("the planner returned an empty plan");
		}
		List<String> lines = markdown.replace("\r\n", "\n").replace('\r', '\n').lines().toList();
		String title = title(lines);
		if (!hasSection(lines, "open questions")) {
			throw new PlanFormatException(
					"the plan has no '## Open questions' section (write '- None' when there are none)");
		}
		List<String> openQuestions = openQuestions(lines);
		List<String> assumptions = listSection(lines, "assumptions");
		List<Step> steps = steps(lines);
		if (steps.isEmpty()) {
			throw new PlanFormatException("the plan has no '## Steps' section with '### S1 …' entries");
		}
		Set<String> seen = new LinkedHashSet<>();
		for (Step step : steps) {
			if (!seen.add(step.id())) {
				throw new PlanFormatException("duplicate step id " + step.id());
			}
		}
		return new Plan(title, openQuestions, steps, assumptions);
	}

	private static String title(List<String> lines) {
		for (String line : lines) {
			if (line.startsWith("# ") && !line.startsWith("## ")) {
				String title = line.substring(2).strip();
				if (title.toLowerCase(Locale.ROOT).startsWith("plan:")) {
					title = title.substring("plan:".length()).strip();
				}
				if (!title.isEmpty()) {
					return title;
				}
			}
		}
		return "Plan";
	}

	private static List<String> openQuestions(List<String> lines) {
		List<String> text = listSection(lines, "open questions");
		return text.stream().filter((question) -> !NO_QUESTIONS.contains(question.toLowerCase(Locale.ROOT))).toList();
	}

	/** Extracts list items (including indented continuations) from a {@code ##} section. */
	private static List<String> listSection(List<String> lines, String heading) {
		List<String> section = section(lines, heading);
		List<String> items = new ArrayList<>();
		StringBuilder current = null;
		for (String line : section) {
			Matcher list = LIST_ITEM.matcher(line);
			Matcher numbered = NUMBERED_ITEM.matcher(line);
			if (list.matches()) {
				flush(items, current);
				current = new StringBuilder(list.group(1).strip());
			}
			else if (numbered.matches()) {
				flush(items, current);
				current = new StringBuilder(numbered.group(1).strip());
			}
			else if (!line.isBlank() && current != null && Character.isWhitespace(line.charAt(0))) {
				current.append(' ').append(line.strip());
			}
			else if (!line.isBlank()) {
				flush(items, current);
				// Plain prose inside a machine-gated section still counts as content: an
				// unbulleted open question must block /approve rather than disappear.
				current = new StringBuilder(line.strip());
			}
		}
		flush(items, current);
		return items;
	}

	private static void flush(List<String> items, StringBuilder current) {
		if (current != null) {
			String item = current.toString().strip();
			if (!item.isEmpty()) {
				items.add(item);
			}
		}
	}

	private static List<String> section(List<String> lines, String heading) {
		List<String> section = new ArrayList<>();
		boolean inside = false;
		for (String line : lines) {
			if (line.startsWith("## ")) {
				if (inside) {
					break;
				}
				inside = line.substring(3).strip().toLowerCase(Locale.ROOT).startsWith(heading);
				continue;
			}
			if (inside) {
				section.add(line);
			}
		}
		return section;
	}

	private static boolean hasSection(List<String> lines, String heading) {
		for (String line : lines) {
			if (line.startsWith("## ") && line.substring(3).strip().toLowerCase(Locale.ROOT).startsWith(heading)) {
				return true;
			}
		}
		return false;
	}

	private static List<Step> steps(List<String> lines) {
		List<Step> steps = new ArrayList<>();
		boolean inside = false;
		String id = null;
		String stepTitle = null;
		boolean dropped = false;
		StringBuilder acceptance = null;
		StringBuilder files = null;
		StringBuilder continuation = null;

		for (String line : lines) {
			if (line.startsWith("## ")) {
				if (inside && id != null) {
					steps.add(step(id, stepTitle, dropped, acceptance, files));
				}
				inside = line.substring(3).strip().toLowerCase(Locale.ROOT).startsWith("steps");
				id = null;
				stepTitle = null;
				dropped = false;
				acceptance = null;
				files = null;
				continuation = null;
				continue;
			}
			if (!inside) {
				continue;
			}
			if (line.startsWith("### ")) {
				if (id != null) {
					steps.add(step(id, stepTitle, dropped, acceptance, files));
				}
				String heading = line.substring(4).strip();
				Matcher matcher = STEP_ID.matcher(heading);
				if (!matcher.find()) {
					throw new PlanFormatException("step heading has no anchored id: " + line.strip());
				}
				id = matcher.group();
				dropped = heading.contains("~~") || heading.toLowerCase(Locale.ROOT).contains("(dropped)");
				stepTitle = cleanTitle(heading, id);
				acceptance = null;
				files = null;
				continuation = null;
				continue;
			}
			if (id == null) {
				continue;
			}
			Matcher acceptanceMatcher = ACCEPTANCE.matcher(line);
			Matcher filesMatcher = FILES.matcher(line);
			if (acceptanceMatcher.matches()) {
				acceptance = new StringBuilder(acceptanceMatcher.group(1).strip());
				continuation = acceptance;
			}
			else if (filesMatcher.matches()) {
				files = new StringBuilder(filesMatcher.group(1).strip());
				continuation = files;
			}
			else if (line.isBlank() || line.startsWith("#") || line.strip().startsWith("- ")
					|| line.strip().startsWith("* ")) {
				if (line.startsWith("#") || line.strip().startsWith("- ") || line.strip().startsWith("* ")) {
					continuation = null;
				}
			}
			else if (continuation != null) {
				continuation.append(' ').append(line.strip());
			}
		}
		if (inside && id != null) {
			steps.add(step(id, stepTitle, dropped, acceptance, files));
		}
		return steps;
	}

	private static Step step(String id, String title, boolean dropped, StringBuilder acceptance, StringBuilder files) {
		String acceptanceText = (acceptance == null) ? "" : acceptance.toString().strip();
		List<String> fileList = splitFiles(files == null ? "" : files.toString());
		return new Step(id, (title == null || title.isBlank()) ? id : title, acceptanceText, fileList, dropped);
	}

	private static String cleanTitle(String heading, String id) {
		String title = heading.replace("~~", "").replaceAll("(?i)\\(dropped\\)", "").strip();
		if (title.equals(id)) {
			return id;
		}
		title = title.substring(title.indexOf(id) + id.length()).strip();
		title = title.replaceFirst("^[—\\-–:]+\\s*", "").strip();
		return title;
	}

	private static List<String> splitFiles(String value) {
		if (value == null || value.isBlank()) {
			return List.of();
		}
		List<String> files = new ArrayList<>();
		for (String candidate : value.split("[,;]")) {
			String file = candidate.strip().replace("`", "").strip();
			if (!file.isEmpty()) {
				files.add(file);
			}
		}
		return files;
	}

}

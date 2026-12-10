package com.mydeveloperplanet.aifactory.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mydeveloperplanet.aifactory.domain.Finding;
import com.mydeveloperplanet.aifactory.domain.GateResult;
import com.mydeveloperplanet.aifactory.domain.Review;
import com.mydeveloperplanet.aifactory.domain.Severity;

/** Parses and renders the anchored review format from design §6. */
public final class ReviewMarkdown {

	private static final Pattern FINDING_HEADING = Pattern.compile(
			"^###\\s+(F\\d+)\\s*\\[(blocker|major|minor)\\]\\s*(?:\\(([^)]+)\\))?\\s*[—–-]\\s*(.*)$",
			Pattern.CASE_INSENSITIVE);

	private ReviewMarkdown() {
	}

	public static Review parse(String markdown) {
		if (markdown == null || markdown.isBlank()) {
			throw new PlanFormatException("the reviewer returned an empty review");
		}
		List<String> lines = markdown.replace("\r\n", "\n").replace('\r', '\n').lines().toList();
		String verdict = sectionText(lines, "verdict");
		String gate = sectionText(lines, "gate");
		List<Finding> findings = findings(lines);
		return new Review(verdict, findings, gate);
	}

	public static String render(int revision, Review review, GateResult gateResult, String gateLogRelative) {
		StringBuilder sb = new StringBuilder();
		sb.append("# Review ").append(revision).append("\n\n");
		sb.append("## Verdict\n");
		sb.append(review.verdict().isBlank() ? "(no verdict)" : review.verdict()).append("\n\n");
		sb.append("## Findings\n");
		if (review.findings().isEmpty()) {
			sb.append("- None\n\n");
		}
		else {
			for (Finding finding : review.findings()) {
				sb.append("### ").append(finding.id()).append(" [").append(finding.severity().name().toLowerCase(Locale.ROOT))
					.append("]");
				if (finding.step() != null && !finding.step().isBlank()) {
					sb.append(" (").append(finding.step()).append(")");
				}
				sb.append(" — ").append(finding.title()).append("\n");
				finding.body().filter((b) -> !b.isBlank()).ifPresent((b) -> sb.append(b.strip()).append("\n"));
				sb.append("\n");
			}
		}
		sb.append("## Gate\n");
		if (gateResult == null || gateResult.skipped()) {
			sb.append("No gate configured.\n");
		}
		else {
			sb.append(gateResult.command()).append(" → exit ").append(gateResult.exitCode());
			if (gateLogRelative != null && !gateLogRelative.isBlank()) {
				sb.append(" (see ").append(gateLogRelative).append(")");
			}
			sb.append("\n");
		}
		return sb.toString();
	}

	private static List<Finding> findings(List<String> lines) {
		List<Finding> findings = new ArrayList<>();
		String id = null;
		Severity severity = null;
		String step = "";
		String title = "";
		StringBuilder body = new StringBuilder();
		for (String line : lines) {
			Matcher matcher = FINDING_HEADING.matcher(line.strip());
			if (matcher.matches()) {
				if (id != null) {
					findings.add(new Finding(id, severity, step, title, optionalBody(body)));
				}
				id = matcher.group(1).toUpperCase(Locale.ROOT);
				severity = Severity.parse(matcher.group(2));
				step = matcher.group(3) == null ? "" : matcher.group(3).strip();
				title = matcher.group(4).strip();
				body = new StringBuilder();
				continue;
			}
			if (id != null) {
				if (line.startsWith("## ") || line.startsWith("# ")) {
					findings.add(new Finding(id, severity, step, title, optionalBody(body)));
					id = null;
					body = new StringBuilder();
					// do not continue; section boundary handled by loop end
					if (line.startsWith("## Gate")) {
						// stop parsing findings
					}
					continue;
				}
				if (!line.isBlank() || !body.isEmpty()) {
					if (!body.isEmpty()) {
						body.append('\n');
					}
					body.append(line);
				}
			}
		}
		if (id != null) {
			findings.add(new Finding(id, severity, step, title, optionalBody(body)));
		}
		return findings;
	}

	private static Optional<String> optionalBody(StringBuilder body) {
		String value = body.toString().strip();
		return value.isEmpty() ? Optional.empty() : Optional.of(value);
	}

	private static String sectionText(List<String> lines, String heading) {
		StringBuilder sb = new StringBuilder();
		boolean inside = false;
		for (String line : lines) {
			if (line.startsWith("## ")) {
				String name = line.substring(3).strip().toLowerCase(Locale.ROOT);
				if (inside) {
					break;
				}
				inside = name.startsWith(heading);
				continue;
			}
			if (inside) {
				if (!sb.isEmpty()) {
					sb.append('\n');
				}
				sb.append(line);
			}
		}
		return sb.toString().strip();
	}
}

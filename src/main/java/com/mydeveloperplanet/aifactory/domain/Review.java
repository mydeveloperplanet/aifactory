package com.mydeveloperplanet.aifactory.domain;

import java.util.List;
import java.util.Objects;

/**
 * A parsed review artifact ({@code review-<n>.md}). Findings are addressable as F1..Fn
 * and only blocker findings prevent approval (D15).
 */
public record Review(String verdict, List<Finding> findings, String gateSummary) {

	public Review {
		verdict = (verdict == null) ? "" : verdict.strip();
		findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
		gateSummary = (gateSummary == null) ? "" : gateSummary.strip();
	}

	public List<Finding> blockers() {
		return this.findings.stream().filter(Finding::blocksApproval).toList();
	}

	public boolean hasBlockers() {
		return !blockers().isEmpty();
	}

	public Finding finding(String id) {
		if (id == null) {
			return null;
		}
		for (Finding finding : this.findings) {
			if (finding.id().equalsIgnoreCase(id.strip())) {
				return finding;
			}
		}
		return null;
	}
}

package com.mydeveloperplanet.aifactory.opencode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.mydeveloperplanet.aifactory.opencode.dto.PermissionReplyRequest;
import com.mydeveloperplanet.aifactory.opencode.dto.PermissionRequest;

/**
 * Enforces the worktree-as-security-boundary rule (D10/Q10). Any requested resource that
 * resolves outside the worktree is denied.
 */
public final class PermissionPolicy {

	public enum Decision {
		ALLOW_ALWAYS,
		DENY
	}

	private final Path worktreeRoot;

	public PermissionPolicy(Path worktreeRoot) {
		this.worktreeRoot = worktreeRoot.toAbsolutePath().normalize();
	}

	public Result evaluate(PermissionRequest request) {
		Objects.requireNonNull(request, "request");
		List<String> resources = request.resources() == null ? List.of() : request.resources();
		if (resources.isEmpty()) {
			// No concrete resource to validate; fail closed.
			return new Result(Decision.DENY, "no resources declared for action '" + request.action() + "'");
		}
		List<String> outside = new ArrayList<>();
		for (String resource : resources) {
			if (!isInsideWorktree(resource)) {
				outside.add(resource);
			}
		}
		if (outside.isEmpty()) {
			return new Result(Decision.ALLOW_ALWAYS, "all resources inside worktree");
		}
		return new Result(Decision.DENY, "resources outside worktree: " + String.join(", ", outside));
	}

	public boolean isInsideWorktree(String resource) {
		if (resource == null || resource.isBlank()) {
			return false;
		}
		// Non-path resources (e.g. URLs, tool names) are not file-system paths we can
		// safely whitelist; deny unless they are clearly inside the worktree.
		Path candidate;
		try {
			candidate = Path.of(resource);
		}
		catch (RuntimeException ex) {
			return false;
		}
		if (!candidate.isAbsolute()) {
			// Relative paths are resolved against the worktree root.
			candidate = this.worktreeRoot.resolve(candidate);
		}
		Path normalized = candidate.normalize();
		return normalized.equals(this.worktreeRoot) || normalized.startsWith(this.worktreeRoot);
	}

	public PermissionReplyRequest replyFor(PermissionRequest request) {
		Result result = evaluate(request);
		return switch (result.decision()) {
			case ALLOW_ALWAYS -> PermissionReplyRequest.always();
			case DENY -> PermissionReplyRequest.reject("Denied by factory: " + result.reason());
		};
	}

	public void appendLog(Path logFile, PermissionRequest request, Result result) {
		Objects.requireNonNull(logFile, "logFile");
		StringBuilder line = new StringBuilder();
		line.append(Instant.now())
			.append(" decision=")
			.append(result.decision())
			.append(" action=")
			.append(safe(request.action()))
			.append(" session=")
			.append(safe(request.sessionID()))
			.append(" request=")
			.append(safe(request.id()))
			.append(" reason=")
			.append(result.reason());
		List<String> resources = request.resources() == null ? List.of() : request.resources();
		if (!resources.isEmpty()) {
			line.append(" resources=").append(String.join("|", resources));
		}
		line.append(System.lineSeparator());
		try {
			Path parent = logFile.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.writeString(logFile, line.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND);
		}
		catch (IOException ex) {
			throw new OpenCodeException("cannot write permission log " + logFile + ": " + ex.getMessage(), ex);
		}
	}

	private static String safe(String value) {
		return (value == null) ? "" : value.replace('\n', ' ').replace('\r', ' ');
	}

	public record Result(Decision decision, String reason) {
	}

}

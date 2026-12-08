package com.mydeveloperplanet.aifactory.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.ObjectMapper;

/**
 * Agent profiles owned by the factory (D10). They are written to
 * {@code .factory/opencode.json} inside the run worktree and passed to the spawned
 * OpenCode server through {@code OPENCODE_CONFIG}; they are never added to the target
 * repository's tracked files.
 *
 * <p>Permissions are ordered; OpenCode applies the last matching rule, so a broad
 * {@code deny} is followed by the narrow {@code allow}s the role needs.
 */
public final class AgentProfiles {

	public static final String PLANNER = "factory-planner";

	public static final String IMPLEMENTER = "factory-implementer";

	public static final String REVIEWER = "factory-reviewer";

	private AgentProfiles() {
	}

	public static String configContent() {
		Map<String, Object> agents = new LinkedHashMap<>();
		agents.put(PLANNER, agent("Read-only planner: interpret requests and produce anchored plans.",
				List.of(rule("*", "*", "deny"), rule("read", "*", "allow"), rule("glob", "*", "allow"),
						rule("grep", "*", "allow"))));
		agents.put(IMPLEMENTER, agent("Implements approved plan steps, committing one step at a time.",
				List.of(rule("*", "*", "allow"))));
		agents.put(REVIEWER, agent("Read-only reviewer: judge the diff against the plan and gate output.",
				List.of(rule("*", "*", "deny"), rule("read", "*", "allow"), rule("glob", "*", "allow"),
						rule("grep", "*", "allow"))));

		Map<String, Object> config = new LinkedHashMap<>();
		config.put("$schema", "https://opencode.ai/config.json");
		config.put("agents", agents);
		try {
			return new ObjectMapper().writeValueAsString(config);
		}
		catch (RuntimeException ex) {
			throw new IllegalStateException("cannot render agent profile configuration", ex);
		}
	}

	private static Map<String, Object> agent(String description, List<Map<String, String>> permissions) {
		Map<String, Object> agent = new LinkedHashMap<>();
		agent.put("description", description);
		agent.put("mode", "primary");
		agent.put("system", "You are a worker for the AI Factory. The factory, not the model, owns the run "
				+ "state, transitions and approvals. Do not assume approval and do not change the plan's step ids.");
		agent.put("permissions", permissions);
		return agent;
	}

	private static Map<String, String> rule(String action, String resource, String effect) {
		Map<String, String> rule = new LinkedHashMap<>();
		rule.put("action", action);
		rule.put("resource", resource);
		rule.put("effect", effect);
		return rule;
	}

}

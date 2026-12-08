package com.mydeveloperplanet.aifactory.engine;

import java.util.LinkedHashMap;
import java.util.Map;

import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.Step;

/**
 * Enforces design §5: a revision may drop or rewrite steps but never renumbers or
 * silently loses a step id that already existed.
 */
public final class PlanRevisionGuard {

	private PlanRevisionGuard() {
	}

	public static void check(Plan previous, Plan next) {
		if (previous == null) {
			requireAnchoredFromOne(next);
			return;
		}
		Map<String, Step> byId = new LinkedHashMap<>();
		next.steps().forEach((step) -> byId.put(step.id(), step));
		for (Step old : previous.steps()) {
			if (!byId.containsKey(old.id())) {
				throw new PlanFormatException("revision dropped step id " + old.id()
						+ "; mark it as '~~" + old.id() + "~~ (dropped)' instead of removing it");
			}
		}
		requireAnchoredFromOne(next);
		if (next.activeSteps().isEmpty()) {
			throw new PlanFormatException("revision has no active steps");
		}
	}

	private static void requireAnchoredFromOne(Plan plan) {
		int expected = 1;
		for (Step step : plan.steps()) {
			int number = Integer.parseInt(step.id().substring(1));
			if (number != expected) {
				throw new PlanFormatException(
						"step ids must run S1…Sn without gaps, expected S" + expected + " but got " + step.id());
			}
			expected++;
		}
	}

}

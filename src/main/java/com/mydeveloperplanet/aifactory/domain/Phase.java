package com.mydeveloperplanet.aifactory.domain;

/**
 * Lifecycle phases from the design. The trailer value is what appears in commit
 * messages ({@code Phase: implement}); the worker phases use the short artifact names.
 */
public enum Phase {

	INTAKE("intake"),
	PLANNING("plan"),
	PLAN_REVIEW("plan-review"),
	IMPLEMENTING("implement"),
	GATE("gate"),
	IMPLEMENT_REVIEW("implement-review"),
	FIXING("fix"),
	REVIEWING("review"),
	REVIEW_REVIEW("review-review"),
	PAUSED("paused"),
	FAILED("failed"),
	DONE("done");

	private final String trailer;

	Phase(String trailer) {
		this.trailer = trailer;
	}

	public String trailer() {
		return trailer;
	}

}

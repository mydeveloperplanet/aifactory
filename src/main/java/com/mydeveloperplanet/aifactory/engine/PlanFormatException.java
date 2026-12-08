package com.mydeveloperplanet.aifactory.engine;

import com.mydeveloperplanet.aifactory.FactoryException;

/** A planner reply that is not an anchored plan in the shape described by design §5. */
public class PlanFormatException extends FactoryException {

	public PlanFormatException(String message) {
		super(message);
	}

}

package com.mydeveloperplanet.aifactory.engine;

import com.mydeveloperplanet.aifactory.FactoryException;

/** The planner's intake reply is not the small JSON object the factory asked for. */
public class RequestFormatException extends FactoryException {

	public RequestFormatException(String message) {
		super(message);
	}

}

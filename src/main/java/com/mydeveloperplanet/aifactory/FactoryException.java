package com.mydeveloperplanet.aifactory;

/**
 * Base type for failures the factory can explain to the user. The CLI prints the
 * message (and exits non-zero) instead of dumping a stack trace.
 */
public class FactoryException extends RuntimeException {

	public FactoryException(String message) {
		super(message);
	}

	public FactoryException(String message, Throwable cause) {
		super(message, cause);
	}

}

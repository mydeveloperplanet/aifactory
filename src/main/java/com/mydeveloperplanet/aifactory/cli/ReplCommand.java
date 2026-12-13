package com.mydeveloperplanet.aifactory.cli;

import java.util.OptionalInt;

/**
 * The REPL vocabulary. Anything starting with {@code /} is a command; every other
 * non-empty line is feedback (D6), so "looks good" can never be mistaken for approval.
 */
public sealed interface ReplCommand {

	record Blank() implements ReplCommand {
	}

	record Feedback(String text) implements ReplCommand {
	}

	record Start() implements ReplCommand {
	}

	record Approve(boolean force) implements ReplCommand {
	}

	record Comment(String text) implements ReplCommand {
	}

	record Show(String artifact, OptionalInt index) implements ReplCommand {
	}

	record Status() implements ReplCommand {
	}

	record Gate() implements ReplCommand {
	}

	record Pause() implements ReplCommand {
	}

	record Resume() implements ReplCommand {
	}

	record Retry() implements ReplCommand {
	}

	record Abort() implements ReplCommand {
	}

	record Help() implements ReplCommand {
	}

	record Quit() implements ReplCommand {
	}

}

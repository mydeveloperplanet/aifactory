package com.mydeveloperplanet.aifactory.cli;

import java.io.PrintStream;
import java.util.Locale;

import org.springframework.stereotype.Component;

/**
 * The CLI's only output surface. Keeping it here (rather than sprinkling
 * {@code System.out}) makes command-level tests able to capture output without
 * replacing global streams.
 */
@Component
public class Renderer {

	private final PrintStream out;

	private final PrintStream err;

	public Renderer() {
		this(System.out, System.err);
	}

	public Renderer(PrintStream out, PrintStream err) {
		this.out = out;
		this.err = err;
	}

	public void line(String text) {
		out.println(text);
	}

	public void line(String format, Object... arguments) {
		out.printf(Locale.ROOT, format + "%n", arguments);
	}

	public void blank() {
		out.println();
	}

	public void print(String text) {
		out.print(text);
	}

	public void flush() {
		out.flush();
	}

	public void errorPrint(String text) {
		err.print(text);
	}

	public void warning(String format, Object... arguments) {
		err.printf(Locale.ROOT, "warning: " + format + "%n", arguments);
	}

	public void error(String format, Object... arguments) {
		err.printf(Locale.ROOT, "error: " + format + "%n", arguments);
	}

	public void exception(Throwable throwable) {
		throwable.printStackTrace(err);
	}

}

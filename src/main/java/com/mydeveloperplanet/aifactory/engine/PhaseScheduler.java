package com.mydeveloperplanet.aifactory.engine;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs a phase prompt off the REPL's input thread (D16). Tests use {@link #direct()} so
 * transitions can be asserted without waiting on another thread.
 */
public final class PhaseScheduler implements AutoCloseable {

	private final ExecutorService executor;

	private final boolean direct;

	private PhaseScheduler(ExecutorService executor, boolean direct) {
		this.executor = executor;
		this.direct = direct;
	}

	public static PhaseScheduler async() {
		return new PhaseScheduler(Executors.newVirtualThreadPerTaskExecutor(), false);
	}

	public static PhaseScheduler direct() {
		return new PhaseScheduler(null, true);
	}

	public void submit(Runnable task) {
		if (this.direct) {
			task.run();
		}
		else {
			this.executor.submit(task);
		}
	}

	@Override
	public void close() {
		if (this.executor != null) {
			this.executor.shutdownNow();
		}
	}

}

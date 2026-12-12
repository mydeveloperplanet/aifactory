package com.mydeveloperplanet.aifactory.engine;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Runs a phase prompt off the REPL's input thread (D16) and schedules delayed work such
 * as an automatic quota resume. Tests use {@link #direct()} so transitions can be
 * asserted without waiting on another thread; in that mode delayed tasks are not fired
 * and {@link #sleep} is a no-op, so tests drive {@code resume()} explicitly.
 */
public final class PhaseScheduler implements AutoCloseable {

	private final ExecutorService executor;

	private final ScheduledExecutorService scheduled;

	private final boolean direct;

	private PhaseScheduler(ExecutorService executor, ScheduledExecutorService scheduled, boolean direct) {
		this.executor = executor;
		this.scheduled = scheduled;
		this.direct = direct;
	}

	public static PhaseScheduler async() {
		return new PhaseScheduler(Executors.newVirtualThreadPerTaskExecutor(),
				Executors.newSingleThreadScheduledExecutor((runnable) -> {
					Thread thread = new Thread(runnable, "factory-scheduler");
					thread.setDaemon(true);
					return thread;
				}), false);
	}

	public static PhaseScheduler direct() {
		return new PhaseScheduler(null, null, true);
	}

	public boolean isDirect() {
		return this.direct;
	}

	public void submit(Runnable task) {
		if (this.direct) {
			task.run();
		}
		else {
			this.executor.submit(task);
		}
	}

	/** Runs {@code task} after {@code delay}. Direct mode records nothing; tests call resume. */
	public void schedule(Duration delay, Runnable task) {
		if (this.direct || this.scheduled == null) {
			return;
		}
		long millis = Math.max(0, delay.toMillis());
		this.scheduled.schedule(task, millis, TimeUnit.MILLISECONDS);
	}

	/** Backoff between bounded in-phase retries; skipped in direct (test) mode. */
	public void sleep(Duration delay) {
		if (this.direct) {
			return;
		}
		try {
			Thread.sleep(Math.max(0, delay.toMillis()));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public void close() {
		if (this.executor != null) {
			this.executor.shutdownNow();
		}
		if (this.scheduled != null) {
			this.scheduled.shutdownNow();
		}
	}

}

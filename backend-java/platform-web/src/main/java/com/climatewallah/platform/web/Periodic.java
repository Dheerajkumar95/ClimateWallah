package com.climatewallah.platform.web;

import java.time.Duration;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;

/** Repeats a check in the background. A failed run is logged and does not stop the next one. */
public final class Periodic implements AutoCloseable {
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("periodic").factory());

    public Periodic(String name,Duration first,Duration every,Runnable work) {
        timer.scheduleWithFixedDelay(() -> {
            try { work.run(); }
            catch (RuntimeException failure) {
                LoggerFactory.getLogger(Periodic.class).warn("{} failed ({})",name,failure.getClass().getSimpleName());
            }
        },first.toMillis(),every.toMillis(),TimeUnit.MILLISECONDS);
    }

    @Override public void close() { timer.shutdownNow(); }
}

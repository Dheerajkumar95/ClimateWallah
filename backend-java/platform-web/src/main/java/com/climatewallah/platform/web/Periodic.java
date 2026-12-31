package com.climatewallah.platform.web;

import io.micrometer.core.instrument.*;
import java.time.Duration;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;

/** Repeats a check in the background. A failed run is logged and does not stop the next one. */
public final class Periodic implements AutoCloseable {
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("periodic").factory());

    public Periodic(String name,Duration first,Duration every,Runnable work) {
        var row=new java.util.concurrent.atomic.AtomicInteger();
        Gauge.builder("cw.periodic.failures",row,Number::doubleValue).tag("task",name).strongReference(true)
                .description("Failed runs since the last good one").register(Metrics.globalRegistry);
        timer.scheduleWithFixedDelay(() -> {
            try { work.run(); row.set(0); }
            catch (RuntimeException failure) {
                row.incrementAndGet();
                LoggerFactory.getLogger(Periodic.class).warn("{} failed ({})",name,failure.getClass().getSimpleName());
            }
        },first.toMillis(),every.toMillis(),TimeUnit.MILLISECONDS);
    }

    @Override public void close() { timer.shutdownNow(); }
}

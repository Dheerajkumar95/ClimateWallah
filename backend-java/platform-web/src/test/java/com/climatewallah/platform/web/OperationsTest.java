package com.climatewallah.platform.web;

import com.mongodb.client.*;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.*;

/** Limits, failure handling and numbers that the operator relies on. */
class OperationsTest {
    static final class Hand extends Clock {
        Instant now=Instant.parse("2026-12-01T00:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }

    @Test void quotaCountsEachAddressPerWindow() {
        var clock=new Hand();
        var quota=new Quota(2,Duration.ofMinutes(1),clock);
        quota.take("a");
        quota.take("a");
        assertEquals(429,assertThrows(ResponseStatusException.class,() -> quota.take("a")).getStatusCode().value());
        quota.take("b");
        clock.now=clock.now.plusSeconds(60);
        quota.take("a");
    }

    @Test void databaseOutageIsTemporaryAndFast() throws Exception {
        int port;
        try (var socket=new java.net.ServerSocket(0)) { port=socket.getLocalPort(); }
        try (var client=Mongo.open("mongodb://127.0.0.1:"+port)) {
            long began=System.nanoTime();
            var failure=assertThrows(RuntimeException.class,() -> client.getDatabase("x").getCollection("x").find().first());
            assertTrue(Duration.ofNanos(System.nanoTime()-began).toSeconds()<8);
            assertTrue(Mongo.unavailable(failure));
            assertEquals(503,new ApiErrors().unexpected(failure).getStatusCode().value());
            assertEquals(500,new ApiErrors().unexpected(new IllegalStateException()).getStatusCode().value());
            var beans=new StaticListableBeanFactory();
            beans.addBean("client",client);
            assertFalse(new DatabaseHealth.Ping(beans.getBeanProvider(MongoClient.class)).up());
        }
    }

    @Test void failedRunsAreCountedUntilTheNextGoodOne() throws Exception {
        var registry=new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        var fail=new java.util.concurrent.atomic.AtomicBoolean(true);
        var runs=new AtomicInteger();
        try (var timer=new Periodic("Count test",Duration.ZERO,Duration.ofMillis(5),() -> {
            runs.incrementAndGet();
            if (fail.get()) throw new IllegalStateException();
        })) {
            var gauge=registry.get("cw.periodic.failures").tag("task","Count test").gauge();
            while (runs.get()<4) Thread.sleep(5);
            assertTrue(gauge.value()>=2);
            fail.set(false);
            int seen=runs.get();
            while (runs.get()<seen+3) Thread.sleep(5);
            assertEquals(0,gauge.value());
        } finally { Metrics.removeRegistry(registry); }
    }

    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
    void openWorkIsCountedInTheDatabase() {
        var registry=new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try (var client=Mongo.open("mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"))) {
            var db=client.getDatabase("cw_open_work_"+UUID.randomUUID().toString().substring(0,8));
            try {
                var rows=db.getCollection("rows");
                rows.insertMany(java.util.List.of(new Document("state","FAILED"),new Document("state","SENT"),new Document("state","FAILED")));
                OpenWork.gauge("cw.test.open","state","failed",rows,() -> eq("state","FAILED"));
                assertEquals(2,registry.get("cw.test.open").gauge().value());
            } finally { db.drop(); }
        } finally { Metrics.removeRegistry(registry); }
    }
}

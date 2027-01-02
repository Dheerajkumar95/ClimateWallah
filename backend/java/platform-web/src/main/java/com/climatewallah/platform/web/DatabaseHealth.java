package com.climatewallah.platform.web;

import com.mongodb.client.MongoClient;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.health.contributor.*;
import org.springframework.context.annotation.*;

/** Readiness includes the database. A service without a database is ready as soon as it runs. */
@Configuration(proxyBeanMethods=false)
class DatabaseHealth {
    @Bean("database")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass("com.mongodb.client.MongoClient")
    HealthIndicator none() { return () -> Health.up().build(); }

    @Configuration(proxyBeanMethods=false)
    @ConditionalOnClass(name="com.mongodb.client.MongoClient")
    static class Connected {
        @Bean("database") Ping database(ObjectProvider<MongoClient> clients) { return new Ping(clients); }
    }

    static final class Ping implements HealthIndicator, MeterBinder {
        private static final long KEEP=TimeUnit.SECONDS.toNanos(2);
        private final ObjectProvider<MongoClient> clients;
        private long checked=System.nanoTime()-KEEP;
        private boolean up;

        Ping(ObjectProvider<MongoClient> clients) { this.clients=clients; }

        /** Callers share one answer for two seconds, so checks cannot pile up on a database in trouble. */
        synchronized boolean up() {
            if (System.nanoTime()-checked<KEEP) return up;
            try {
                clients.orderedStream().forEach(client -> client.withTimeout(1,TimeUnit.SECONDS).getDatabase("admin").runCommand(new Document("ping",1)));
                up=true;
            } catch (RuntimeException unavailable) { up=false; }
            checked=System.nanoTime();
            return up;
        }

        @Override public Health health() { return up() ? Health.up().build() : Health.down().build(); }

        @Override public void bindTo(MeterRegistry registry) {
            Gauge.builder("cw.database.up",this,ping -> ping.up() ? 1 : 0)
                    .description("1 if the database answers within a second").register(registry);
        }
    }
}

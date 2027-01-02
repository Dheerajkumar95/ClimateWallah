package com.climatewallah.jobs;

import com.mongodb.client.*;
import com.mongodb.client.model.CountOptions;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import static com.mongodb.client.model.Filters.*;

/** Numbers for Prometheus on a loopback port. Without a port the worker only remembers its last round. */
final class Status {
    private final MongoCollection<Document> jobs;
    private final Clock clock;
    private volatile long last;

    Status(MongoDatabase db,Clock clock) {
        jobs=db.getCollection("inbox");
        this.clock=clock;
        last=clock.millis();
    }

    static Status start(String port,MongoDatabase db,Clock clock) throws java.io.IOException {
        var status=new Status(db,clock);
        if (port!=null && !port.isBlank()) status.listen(Integer.parseInt(port));
        return status;
    }

    HttpServer listen(int port) throws java.io.IOException {
        var server=HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),port),8);
        server.createContext("/metrics",exchange -> {
            byte[] body=text().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/plain; version=0.0.4; charset=utf-8");
            exchange.sendResponseHeaders(200,body.length);
            try (var out=exchange.getResponseBody()) { out.write(body); }
        });
        server.setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("metrics").factory()));
        server.start();
        return server;
    }

    /** A whole round without an error: the queue, the database and the handlers answered. */
    void alive() { last=clock.millis(); }

    private String count(org.bson.conversions.Bson filter) {
        try { return Long.toString(jobs.countDocuments(filter,new CountOptions().limit(1000).maxTime(2,TimeUnit.SECONDS))); }
        catch (RuntimeException unavailable) { return "NaN"; }
    }

    String text() {
        var late=Date.from(clock.instant().minusSeconds(900));
        return """
                # HELP cw_jobs Jobs that need attention
                # TYPE cw_jobs gauge
                cw_jobs{state="dead"} %s
                cw_jobs{state="overdue"} %s
                # HELP cw_worker_silence_seconds Seconds since the last complete round
                # TYPE cw_worker_silence_seconds gauge
                cw_worker_silence_seconds %d
                """.formatted(count(eq("state","DEAD")),count(and(in("state","READY","RUNNING"),lt("due",late))),(clock.millis()-last)/1000);
    }
}

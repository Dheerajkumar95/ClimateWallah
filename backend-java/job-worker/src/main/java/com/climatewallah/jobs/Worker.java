package com.climatewallah.jobs;

import com.mongodb.client.*;
import java.time.Clock;
import java.util.*;
import org.bson.Document;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Updates.*;

public final class Worker {
    private Worker() {}

    static void preview(MongoDatabase db, Job job) {
        String destination=switch(job.kind()) {
            case EMAIL, OTP -> "mail_preview";
            case NOTIFICATION -> "notifications";
            case AI_REPORT -> "analysis_requests";
        };
        db.getCollection(destination).updateOne(eq("_id",job.key()),
                combine(setOnInsert("request",job.encode()),setOnInsert("received",new Date())),
                new com.mongodb.client.model.UpdateOptions().upsert(true));
    }

    static boolean tick(MongoDatabase db, QueueBus bus, Inbox inbox) throws Exception {
        return tick(db,bus,inbox,null);
    }

    static boolean tick(MongoDatabase db, QueueBus bus, Inbox inbox, AnalysisBridge bridge) throws Exception {
        boolean active=Outbox.relay(db.getCollection("requests"),bus)>0;
        for (Job.Kind kind: Job.Kind.values()) active |= bus.receive(kind,inbox);
        active |= inbox.work(job -> {
            if (bridge!=null && job.kind()==Job.Kind.AI_REPORT) bridge.run(job);
            else if (job.kind()==Job.Kind.AI_REPORT && db.getCollection("requests")
                    .countDocuments(eq("analysisEvent",job.eventId().toString()))>0) {
                throw new IllegalStateException("AI bridge disabled");
            } else preview(db,job);
        });
        active |= inbox.quarantine(bus);
        return active;
    }

    public static void main(String[] args) throws Exception {
        String name=System.getenv("CW_JOB_DATABASE");
        if (name==null || !name.matches("cw_jobs_preview_[a-z0-9_]{1,25}"))
            throw new IllegalArgumentException("Specify an isolated job preview database");
        var settings=com.mongodb.MongoClientSettings.builder()
                .applyConnectionString(new com.mongodb.ConnectionString(Objects.requireNonNull(System.getenv("CW_JOB_MONGO_URI"))))
                .writeConcern(com.mongodb.WriteConcern.MAJORITY.withJournal(true)).readPreference(com.mongodb.ReadPreference.primary()).build();
        try (var client=MongoClients.create(settings)) {
            MongoDatabase db=client.getDatabase(name);
            var inbox=new Inbox(db,Clock.systemUTC());
            if (args.length==3 && "replay".equals(args[0])) {
                if (!inbox.replay(Job.Kind.valueOf(args[1]),UUID.fromString(args[2])))
                    throw new IllegalStateException("Only unexpired dead jobs may be replayed");
                return;
            }
            String aiPort=System.getenv("CW_AI_BRIDGE_PORT");
            var bridge=aiPort==null ? null : new AnalysisBridge(db.getCollection("requests"),
                    Integer.parseInt(aiPort),System.getenv("CW_AI_BRIDGE_TOKEN"));
            if (args.length==3 && "analysis".equals(args[0]) && bridge!=null) {
                var job=bridge.submit(UUID.fromString(args[1]),Long.parseLong(args[2]));
                System.out.println(job.eventId());
                return;
            }
            if (args.length!=0) throw new IllegalArgumentException("Expected replay KIND UUID or analysis UUID REVISION with bridge enabled");
            String uri=Objects.requireNonNull(System.getenv("CW_JOB_AMQP_URI"));
            var requests=db.getCollection("requests");
            requests.createIndex(new Document("pendingJobs.0",1),new com.mongodb.client.model.IndexOptions().sparse(true));
            var status=Status.start(System.getenv("CW_JOB_METRICS_PORT"),db,Clock.systemUTC());
            while (!Thread.currentThread().isInterrupted()) {
                try (var bus=new QueueBus(uri,name)) {
                    while (!Thread.currentThread().isInterrupted()) {
                        boolean active=tick(db,bus,inbox,bridge);
                        status.alive();
                        if (!active) Thread.sleep(500);
                    }
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                } catch (Exception unavailable) {
                    System.err.println("Worker unavailable, retrying in 5 seconds ("+unavailable.getClass().getSimpleName()+")");
                    Thread.sleep(5000);
                }
            }
        }
    }
}

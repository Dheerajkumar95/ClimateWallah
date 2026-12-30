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
        boolean active=Outbox.relay(db.getCollection("requests"),bus)>0;
        for (Job.Kind kind: Job.Kind.values()) active |= bus.receive(kind,inbox);
        active |= inbox.work(job -> preview(db,job));
        active |= inbox.quarantine(bus);
        return active;
    }

    public static void main(String[] args) throws Exception {
        String name=System.getenv("CW_JOB_DATABASE");
        if (name==null || !name.matches("cw_jobs_preview_[a-z0-9_]{1,25}"))
            throw new IllegalArgumentException("Specify an isolated job preview database");
        var settings=com.mongodb.MongoClientSettings.builder()
                .applyConnectionString(new com.mongodb.ConnectionString(Objects.requireNonNull(System.getenv("CW_JOB_MONGO_URI"))))
                .writeConcern(com.mongodb.WriteConcern.MAJORITY).readPreference(com.mongodb.ReadPreference.primary()).build();
        try (var client=MongoClients.create(settings)) {
            MongoDatabase db=client.getDatabase(name);
            var inbox=new Inbox(db,Clock.systemUTC());
            if (args.length==3 && "replay".equals(args[0])) {
                if (!inbox.replay(Job.Kind.valueOf(args[1]),UUID.fromString(args[2])))
                    throw new IllegalStateException("Only unexpired dead jobs may be replayed");
                return;
            }
            if (args.length!=0) throw new IllegalArgumentException("Expected no arguments or replay KIND UUID");
            String uri=Objects.requireNonNull(System.getenv("CW_JOB_AMQP_URI"));
            var requests=db.getCollection("requests");
            requests.createIndex(new Document("pendingJobs.0",1),new com.mongodb.client.model.IndexOptions().sparse(true));
            while (!Thread.currentThread().isInterrupted()) {
                try (var bus=new QueueBus(uri,name)) {
                    while (!Thread.currentThread().isInterrupted()) {
                        if (!tick(db,bus,inbox)) Thread.sleep(500);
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

package com.climatewallah.jobs;

import com.mongodb.client.*;
import com.mongodb.client.model.*;
import java.time.*;
import java.util.*;
import org.bson.Document;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

final class Inbox {
    private static final int MAX_ATTEMPTS=4;
    private final MongoCollection<Document> jobs;
    private final Clock clock;

    @FunctionalInterface interface Handler {
        // Replays after lease loss must use job.key() as the provider's idempotency key.
        void handle(Job job) throws Exception;
    }

    Inbox(MongoDatabase database,Clock clock) {
        this.clock=clock;
        jobs=database.getCollection("inbox");
        jobs.createIndex(new Document("state",1).append("due",1).append("_id",1));
    }

    boolean accept(Job job) {
        var result=jobs.findOneAndUpdate(eq("_id",job.key()),combine(setOnInsert("event",job.encode()),
                setOnInsert("state","READY"),setOnInsert("attempts",0),setOnInsert("due",Date.from(clock.instant()))),
                new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        return job.equals(Job.decode(result.get("event",Document.class)));
    }

    private Document claim(List<String> states, String next, String token) {
        var now=clock.instant();
        var update=combine(set("lease",token),set("state",next),set("due",Date.from(now.plusSeconds(60))));
        if (next.equals("RUNNING")) update=combine(update,inc("attempts",1));
        return jobs.findOneAndUpdate(and(in("state",states),lte("due",Date.from(now))),update,
                new FindOneAndUpdateOptions().sort(new Document("due",1).append("_id",1)).returnDocument(ReturnDocument.AFTER));
    }

    boolean work(Handler handler) throws InterruptedException {
        String token=UUID.randomUUID().toString();
        var row=claim(List.of("READY","RUNNING"),"RUNNING",token);
        if (row==null) return false;
        var job=Job.decode(row.get("event",Document.class));
        int attempts=row.getInteger("attempts");
        String state="DONE",reason="";
        Instant next=clock.instant();
        if (job.expires()!=null && !job.expires().isAfter(next)) {
            state="FAILED";
            reason="EXPIRED";
        } else if (attempts>MAX_ATTEMPTS) {
            state="FAILED";
            reason="LEASE_EXHAUSTED";
        } else {
            try {
                handler.handle(job);
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception retryable) {
                if (attempts>=MAX_ATTEMPTS) {
                    state="FAILED";
                    reason="RETRY_EXHAUSTED";
                } else {
                    state="READY";
                    reason="RETRY";
                    next=clock.instant().plusSeconds(5L << (attempts-1));
                }
            }
        }
        jobs.updateOne(and(eq("_id",job.key()),eq("lease",token)),combine(
                set("state",state),set("reason",reason),set("due",Date.from(next)),unset("lease")));
        return true;
    }

    boolean quarantine(QueueBus bus) throws Exception {
        String token=UUID.randomUUID().toString();
        var row=claim(List.of("FAILED","REPORTING"),"REPORTING",token);
        if (row==null) return false;
        Job job=Job.decode(row.get("event",Document.class));
        bus.failed(job,row.getString("reason"));
        jobs.updateOne(and(eq("_id",job.key()),eq("lease",token)),combine(set("state","DEAD"),unset("lease")));
        return true;
    }

    boolean replay(Job.Kind kind,UUID id) {
        Date now=Date.from(clock.instant());
        return jobs.updateOne(and(eq("_id",kind.name()+":"+id),eq("state","DEAD"),
                or(eq("event.expires",null),gt("event.expires",now.getTime()))),
                combine(set("state","READY"),set("attempts",0),set("due",now),inc("replays",1),unset("reason")))
                .getModifiedCount()==1;
    }
}

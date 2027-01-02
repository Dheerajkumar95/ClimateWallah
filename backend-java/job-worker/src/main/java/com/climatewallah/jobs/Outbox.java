package com.climatewallah.jobs;

import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.bson.conversions.Bson;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/** The domain owner supplies its own collection, authorization/revision predicate and update. */
public final class Outbox {
    private Outbox() {}

    public static boolean commit(MongoCollection<Document> source, Bson predicate, Bson update, Job job) {
        return source.updateOne(and(predicate,ne("pendingJobs.eventId",job.eventId().toString()),
                exists("pendingJobs.99",false)),combine(update,push("pendingJobs",job.encode())))
                .getModifiedCount()==1;
    }

    public interface Publisher { void publish(Job job) throws Exception; }

    public static int relay(MongoCollection<Document> source, Publisher broker) throws Exception {
        int sent=0;
        try (var rows=source.find(exists("pendingJobs.0"))
                .projection(new Document("_id",1).append("pendingJobs",new Document("$slice",1))).limit(32).iterator()) {
            while (rows.hasNext()) {
                Document doc=rows.next();
                Job job=Job.decode(doc.getList("pendingJobs",Document.class).getFirst());
                broker.publish(job);
                // A crash after confirmation can duplicate delivery. The inbox uses the same event ID.
                source.updateOne(eq("_id",doc.get("_id")),pull("pendingJobs",
                        new Document("eventId",job.eventId().toString())));
                sent++;
            }
        }
        return sent;
    }
}

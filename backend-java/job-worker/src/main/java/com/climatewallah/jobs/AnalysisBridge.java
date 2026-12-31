package com.climatewallah.jobs;

import com.mongodb.client.MongoCollection;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/** Only server-owned rehearsal snapshots are eligible. RabbitMQ carries the job reference alone. */
final class AnalysisBridge {
    // The Python worker accepts HTTP/1.1. An upgrade offer makes production uvicorn drop the request body.
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final MongoCollection<Document> requests;
    private final URI endpoint;
    private final String token;

    AnalysisBridge(MongoCollection<Document> requests, int port, String token) {
        if (port<1 || port>65535 || token==null || !token.matches("[a-zA-Z0-9_-]{32,256}"))
            throw new IllegalArgumentException("Invalid local AI settings");
        this.requests=requests;
        this.endpoint=URI.create("http://127.0.0.1:"+port+"/internal/v1/analysis");
        this.token=token;
    }

    Job submit(UUID reference, long revision) {
        Job job=new Job(UUID.randomUUID(), Job.Kind.AI_REPORT, reference, revision, null);
        var guard=and(eq("_id",reference.toString()),eq("revision",revision),
                eq("input.audit.id",reference.toString()),eq("input.audit.input_revision",revision),
                ne("input.audit.status","deleted"),ne("analysisRevision",revision));
        if (!Outbox.commit(requests,guard,combine(set("analysisRevision",revision),
                set("analysisEvent",job.eventId().toString()),set("analysisState","QUEUED"),unset("report")),job))
            throw new IllegalStateException("Missing, duplicate or stale analysis request");
        return job;
    }

    private Bson current(Job job) {
        return and(eq("_id",job.reference().toString()),eq("revision",job.revision()),
                eq("analysisEvent",job.eventId().toString()),eq("analysisState","QUEUED"),
                eq("analysisRevision",job.revision()),
                ne("input.audit.status","deleted"));
    }

    void run(Job job) throws Exception {
        if (job.kind()!=Job.Kind.AI_REPORT) throw new IllegalArgumentException("Unexpected kind");
        var row=requests.find(current(job)).projection(new Document("input",1)).first();
        if (row==null) return;
        var snapshot=row.get("input",Document.class);
        var guard=and(current(job),eq("input",snapshot));
        if (!eligible(snapshot, job)) {
            requests.updateOne(guard, set("analysisState","INPUT_REJECTED"));
            return;
        }
        var body=new Document(snapshot).append("eventId",job.eventId().toString())
                .append("reference",job.reference().toString()).append("revision",job.revision());
        var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(35))
                .header("Content-Type","application/json").header("Authorization","Bearer "+token)
                .POST(HttpRequest.BodyPublishers.ofString(body.toJson())).build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofString());
        if (response.statusCode()==422 || response.statusCode()==413) {
            requests.updateOne(guard,set("analysisState","INPUT_REJECTED"));
            return;
        }
        if (response.statusCode()!=200 || response.body().length()>2_000_000)
            throw new IOException("Analysis unavailable");
        var result=Document.parse(response.body());
        if (!job.eventId().toString().equals(result.get("id"))
                || !job.reference().toString().equals(result.get("audit_id"))
                || !Long.toString(job.revision()).equals(String.valueOf(result.get("input_revision")))
                || !"ready".equals(result.get("status")) || !(result.get("summary") instanceof Document)
                || !(result.get("input_fingerprint") instanceof String fingerprint)
                || !fingerprint.matches("[0-9a-f]{64}")) throw new IOException("Unexpected AI response");
        // Changes to assignment, consent or bills while Python was running invalidate this result.
        requests.updateOne(guard,combine(set("report",result),set("analysisState","READY")));
    }

    static boolean eligible(Document input, Job job) {
        if (input == null || !(input.get("audit") instanceof Document audit)
                || !(input.get("actor") instanceof Document actor)
                || !(input.get("consent") instanceof Boolean)
                || !Boolean.TRUE.equals(actor.getOrDefault("active", true))
                || !(actor.get("id") instanceof String id) || id.isBlank()
                || !job.reference().toString().equals(audit.get("id"))
                || "deleted".equals(audit.get("status"))) return false;
        var revision = audit.get("input_revision");
        if (!(revision instanceof Integer || revision instanceof Long)
                || ((Number)revision).longValue() != job.revision()) return false;
        return ("client".equals(actor.get("role")) && id.equals(audit.get("client_id")))
                || ("auditor".equals(actor.get("role")) && id.equals(audit.get("auditor_id")));
    }

}

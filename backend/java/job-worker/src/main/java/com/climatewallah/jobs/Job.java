package com.climatewallah.jobs;

import java.time.Instant;
import java.util.*;
import org.bson.Document;

/** Wire payloads contain opaque references only. Secrets and report inputs stay with their owner. */
public record Job(UUID eventId, Kind kind, UUID reference, long revision, Instant expires) {
    public enum Kind { OTP, EMAIL, NOTIFICATION, AI_REPORT }

    public Job {
        Objects.requireNonNull(eventId);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(reference);
        if (revision<0 || (kind==Kind.OTP && expires==null)) throw new IllegalArgumentException("Invalid job");
        if (expires!=null) expires=Instant.ofEpochMilli(expires.toEpochMilli());
    }

    Document encode() {
        return new Document("v",1).append("eventId",eventId.toString()).append("kind",kind.name())
                .append("reference",reference.toString()).append("revision",revision)
                .append("expires",expires==null ? null : expires.toEpochMilli());
    }

    static Job decode(Document raw) {
        if (!Integer.valueOf(1).equals(raw.get("v")) || !raw.keySet().equals(
                Set.of("v","eventId","kind","reference","revision","expires")))
            throw new IllegalArgumentException("Unknown job schema");
        return new Job(UUID.fromString(raw.getString("eventId")),Kind.valueOf(raw.getString("kind")),
                UUID.fromString(raw.getString("reference")),integer(raw.get("revision")),
                raw.get("expires")==null ? null : Instant.ofEpochMilli(integer(raw.get("expires"))));
    }

    private static long integer(Object value) {
        if (value instanceof Long n) return n;
        if (value instanceof Integer n) return n;
        throw new IllegalArgumentException("Expected whole number");
    }

    String key() { return kind.name()+":"+eventId; }
}

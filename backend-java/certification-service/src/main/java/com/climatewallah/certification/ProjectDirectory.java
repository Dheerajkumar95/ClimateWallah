package com.climatewallah.certification;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Projections.*;
import static com.mongodb.client.model.Sorts.ascending;

/** Internal queries only. Actor IDs must come from a verified identity, never request parameters. */
final class ProjectDirectory {
    enum Scope { CLIENT, REVIEWER }
    record Cursor(String id, Object key) {}
    record Entry(String id, String name, String status) {}
    record Page(List<Entry> items, Cursor next) {}

    private final MongoCollection<Document> projects;

    ProjectDirectory(MongoDatabase database) {
        projects = database.getCollection("certification_projects");
    }

    FindIterable<Document> query(Scope scope, String actor, Cursor after, int limit) {
        if (actor == null || actor.isBlank() || limit < 1 || limit > 100) throw new IllegalArgumentException();
        String field = switch (scope) {
            case CLIENT -> "client_id";
            case REVIEWER -> "reviewer_id";
        };
        var filter = and(eq(field, actor), ne("status", "deleted"));
        if (after != null) {
            Objects.requireNonNull(after.key());
            Objects.requireNonNull(after.id());
            filter = and(filter, or(gt("id", after.id()), and(eq("id", after.id()), gt("_id", after.key()))));
        }
        return projects.find(filter).projection(include("_id", "id", "name", "status"))
                .sort(ascending("id", "_id")).limit(limit + 1).maxTime(3, TimeUnit.SECONDS);
    }

    Page page(Scope scope, String actor, Cursor after, int limit) {
        var rows = query(scope, actor, after, limit).into(new ArrayList<>());
        Cursor next = null;
        if (rows.size() > limit) {
            rows.removeLast();
            var last = rows.getLast();
            next = new Cursor(Objects.requireNonNull(last.getString("id")), last.get("_id"));
        }
        return new Page(rows.stream().map(row -> new Entry(row.getString("id"),
                row.getString("name"), row.getString("status"))).toList(), next);
    }
}

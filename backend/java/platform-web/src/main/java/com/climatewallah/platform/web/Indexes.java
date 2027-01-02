package com.climatewallah.platform.web;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.bson.conversions.Bson;

public final class Indexes {
    private Indexes() {}

    /**
     * Ensures uniqueness and keeps an existing unique index on the same fields. A migrated collection carries the
     * index of the existing application, whose options can differ. Creating a second definition would stop the service.
     * Pass {@code gt(field,"")} for text fields: MongoDB does not use a partial index on a type condition for lookups.
     */
    public static void unique(MongoCollection<Document> rows, Document fields, Bson partial) {
        for (var index : rows.listIndexes())
            if (Boolean.TRUE.equals(index.getBoolean("unique")) && index.get("key", Document.class).toJson().equals(fields.toJson())) return;
        var options = new IndexOptions().unique(true);
        if (partial != null) options.partialFilterExpression(partial);
        rows.createIndex(fields, options);
    }
}

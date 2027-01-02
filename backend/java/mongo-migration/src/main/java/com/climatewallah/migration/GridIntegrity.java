package com.climatewallah.migration;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.bson.types.Binary;
import static com.mongodb.client.model.Projections.include;

/** A frozen snapshot permits a sorted merge without a per-file round trip. */
final class GridIntegrity {
    private GridIntegrity() {}

    static void check(MongoDatabase db, String bucket) {
        var files = db.getCollection(bucket + ".files").find()
                .projection(include("_id", "chunkSize", "length")).sort(new Document("_id", 1));
        var chunks = db.getCollection(bucket + ".chunks").find()
                .projection(include("files_id", "n", "data"))
                .sort(new Document("files_id", 1).append("n", 1)).allowDiskUse(true);
        try (var metadata = files.batchSize(128).iterator(); var data = chunks.batchSize(16).iterator()) {
            while (metadata.hasNext()) {
                var file = metadata.next();
                long remaining = whole(file.get("length"));
                long size = whole(file.get("chunkSize"));
                if (size <= 0 || remaining < 0 || file.get("_id") == null) throw invalid();
                long expected = 0;
                while (remaining > 0) {
                    if (!data.hasNext()) throw invalid();
                    var chunk = data.next();
                    long length = Math.min(size, remaining);
                    if (!file.get("_id").equals(chunk.get("files_id")) || whole(chunk.get("n")) != expected
                            || !(chunk.get("data") instanceof Binary bytes) || bytes.length() != length) throw invalid();
                    remaining -= length;
                    expected++;
                }
            }
            if (data.hasNext()) throw invalid();
        }
    }

    private static long whole(Object value) {
        if (value instanceof Long n) return n;
        if (value instanceof Integer n) return n;
        throw invalid();
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Invalid GridFS metadata or chunk sequence");
    }
}

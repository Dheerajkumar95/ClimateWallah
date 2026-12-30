package com.climatewallah.migration;

import com.mongodb.client.MongoClients;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.migration.Migration.Mode.*;

class MigrationTest {
    @Test void restrictedDestinations() {
        assertEquals(69, Ownership.OWNERS.size());
        assertEquals(10, new HashSet<>(Ownership.OWNERS.values()).size());
        for (String key : List.of("users", "team_members", "other")) {
            assertThrows(IllegalArgumentException.class, () -> Ownership.destination(key, "demo"));
        }
        assertThrows(IllegalArgumentException.class, () -> Ownership.destination("admins", "../prod"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
    void roundTrip() {
        String run = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        try (var client = MongoClients.create("mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT", "27017"))) {
            var db = client.getDatabase("fixture_" + run);
            var target = client.getDatabase(Ownership.destination("certification_projects", run));
            var docs = client.getDatabase(Ownership.destination("uploads_fs.files", run));
            try {
                var projects = db.getCollection("certification_projects");
                projects.createIndex(new Document("id", 1), new IndexOptions().unique(true));
                projects.insertMany(IntStream.range(0, 300).mapToObj(i -> new Document("id", "p" + i)
                        .append("details", new Document("count", (long)i))).toList());
                db.createCollection("users");
                db.getCollection("uploads_fs.files").insertOne(new Document("_id", 1).append("length", 3L).append("chunkSize", 255));
                Migration.execute(client, db.getName(), run, PLAN);
                assertNull(target.listCollectionNames().first());
                assertThrows(IllegalStateException.class, () -> Migration.execute(client, db.getName(), run, COPY));
                db.getCollection("uploads_fs.chunks").insertOne(new Document("files_id", 1)
                        .append("n", 0).append("data", new Binary(new byte[]{1,2,3})));
                var chunks = db.getCollection("uploads_fs.chunks");
                for (var bad : List.of(new Document("n", 1), new Document("files_id", 2),
                        new Document("data", new Binary(new byte[]{1,2})))) {
                    chunks.updateOne(new Document(), new Document("$set", bad));
                    assertThrows(IllegalStateException.class, () -> Migration.execute(client, db.getName(), run, COPY));
                    assertNull(target.listCollectionNames().first());
                    chunks.updateOne(new Document(), new Document("$set", new Document("files_id",1)
                            .append("n",0).append("data",new Binary(new byte[]{1,2,3}))));
                }
                Migration.execute(client, db.getName(), run, COPY);
                Migration.execute(client, db.getName(), run, VERIFY);
                assertThrows(IllegalStateException.class, () -> Migration.execute(client, db.getName(), run, COPY));
                var copy = target.getCollection("certification_projects");
                assertEquals(300, copy.countDocuments());
                assertEquals(5, copy.listIndexes().into(new ArrayList<>()).size());
                assertEquals(1, docs.getCollection("uploads_fs.chunks").countDocuments());
                copy.updateOne(new Document("id", "p1"), new Document("$set", new Document("details.count", 1)));
                assertThrows(IllegalStateException.class, () -> Migration.execute(client, db.getName(), run, VERIFY));
                assertEquals(300, projects.countDocuments());
            } finally {
                db.drop();
                target.drop();
                docs.drop();
            }
        }
    }
}

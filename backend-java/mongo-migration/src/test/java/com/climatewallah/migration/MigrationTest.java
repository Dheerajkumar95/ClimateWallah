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

    @Test
    @EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
    void reconciliationReportsProblemsAndWritesNothing() {
        String name = "fixture_r" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        try (var client = MongoClients.create("mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT", "27017"))) {
            var db = client.getDatabase(name);
            try {
                String hash = "$2b$12$" + "a".repeat(53);
                db.getCollection("users").insertMany(List.of(new Document("id", "u1").append("password_hash", hash),
                        new Document("id", "u2").append("password_hash", "pbkdf2:private-value")));
                db.getCollection("admins").insertOne(new Document("id", "a1").append("password_hash", hash));
                var bucket = com.mongodb.client.gridfs.GridFSBuckets.create(db, "uploads_fs");
                bucket.uploadFromStream("evidence/p1/one.pdf", new java.io.ByteArrayInputStream(new byte[]{1, 2, 3}));
                var energy = com.mongodb.client.gridfs.GridFSBuckets.create(db, "energy_files");
                var bill = energy.uploadFromStream("b1", new java.io.ByteArrayInputStream(new byte[]{4}));
                energy.uploadFromStream("b2", new java.io.ByteArrayInputStream(new byte[]{5}));
                db.getCollection("certification_projects").insertMany(List.of(
                        new Document("id", "p1").append("client_id", "u1").append("reviewer_id", null)
                                .append("evidence", new Document("credit", List.of(new Document("filename", "one.pdf"),
                                        new Document("filename", "lost.pdf")))),
                        new Document("id", "p1").append("client_id", "private-missing-user")));
                db.getCollection("energy_audits").insertOne(new Document("id", "e1").append("client_id", "u1"));
                db.getCollection("energy_bills").insertMany(List.of(
                        new Document("id", "b1").append("audit_id", "e1").append("file_id", bill.toHexString()),
                        new Document("id", "b2").append("audit_id", "gone").append("file_id", "ffffffffffffffffffffffff")));
                db.getCollection("notifications").insertMany(List.of(new Document("id", "n1").append("user_id", "a1"),
                        new Document("id", "n2").append("user_id", "gone")));
                db.getCollection("energy_ai_settings").insertOne(new Document("id", "s").append("encrypted_key", "gAAAAprivate"));
                db.getCollection("energy_files.chunks").deleteOne(new Document("files_id", new Document("$ne", bill)));
                var before = db.runCommand(new Document("dbHash", 1)).get("md5");

                var found = new HashMap<String, List<Long>>();
                for (var row : Reconcile.run(db)) found.put(row.check() + " " + row.subject().split(" ")[0], List.of(row.total(), row.problems()));

                assertEquals(before, db.runCommand(new Document("dbHash", 1)).get("md5"));
                assertEquals(List.of(2L, 2L), found.get("OWNER users->unresolved"));
                assertEquals(List.of(2L, 0L), found.get("OWNER certification_projects->cw_cert"));
                assertEquals(List.of(2L, 1L), found.get("DUPLICATE_ID certification_projects"));
                assertEquals(List.of(1L, 0L), found.get("FILE_DIGEST uploads_fs"));
                assertEquals(List.of(2L, 1L), found.get("FILE_DIGEST energy_files"));
                assertEquals(List.of(2L, 1L), found.get("REFERENCE certification_projects.client_id->users"));
                assertEquals(List.of(0L, 0L), found.get("REFERENCE certification_projects.reviewer_id->users"));
                assertEquals(List.of(2L, 1L), found.get("REFERENCE notifications.user_id->users/admins"));
                assertEquals(List.of(2L, 1L), found.get("REFERENCE energy_bills.audit_id->energy_audits"));
                assertEquals(List.of(2L, 1L), found.get("FILE_REFERENCE energy_bills.file_id"));
                assertEquals(List.of(2L, 1L), found.get("FILE_REFERENCE certification_projects.evidence"));
                assertEquals(List.of(2L, 1L), found.get("PASSWORD_FORMAT users"));
                assertEquals(List.of(1L, 1L), found.get("ENCRYPTED_FIELD energy_ai_settings.encrypted_key"));
                assertFalse(Reconcile.run(db).toString().contains("private"));
            } finally {
                db.drop();
            }
        }
    }
}

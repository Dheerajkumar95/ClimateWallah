package com.climatewallah.migration;

import static org.junit.jupiter.api.Assertions.*;

import com.mongodb.client.*;
import com.mongodb.client.gridfs.GridFSBuckets;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import com.mongodb.client.model.IndexOptions;
import java.io.ByteArrayInputStream;
import java.security.SecureRandom;
import java.util.*;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
class ReleaseTest {
    private final String run = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final MongoClient client = MongoClients.create("mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT", "27017"));
    private final MongoDatabase old = client.getDatabase("fixture_" + run), again = client.getDatabase("fixture_return_" + run);
    private final Sealed keys = new Sealed(Base64.getUrlEncoder().encodeToString(random()), Base64.getEncoder().encodeToString(random()));
    private String token;

    private static byte[] random() { var key = new byte[32]; new SecureRandom().nextBytes(key); return key; }
    private MongoDatabase to(String owner) { return client.getDatabase(Release.database(owner, run)); }
    private Release release() { return new Release(client, old.getName(), run, () -> keys); }
    private ObjectId file(String key, String text, Document meta) {
        return GridFSBuckets.create(old, "uploads_fs").uploadFromStream(key, new ByteArrayInputStream(text.getBytes()), new GridFSUploadOptions().metadata(meta));
    }

    @BeforeEach void records() throws Exception {
        // back() gives a token in the format of Python for a value that the payments service sealed.
        token = keys.back("profile:u1", keys.seal("profile:u1", "{\"account_number\":\"1234567890\"}".getBytes()));
        old.getCollection("users").insertMany(List.of(new Document("id", "u1").append("email", "a@example.com").append("payout_profile", new Document("bank_last4", "7890").append("encrypted", token)),
                new Document("id", "u2").append("email", "b@example.com").append("points", 5L)));
        old.getCollection("users").createIndex(new Document("email", 1), new IndexOptions().unique(true));
        old.getCollection("auth_sessions").insertOne(new Document("uid", "u1"));
        old.getCollection("team_members").insertMany(List.of(new Document("id", "s1").append("name", "Public person"), new Document("_id", "u1|b@example.com").append("id", "i1").append("owner", "u1")));
        old.getCollection("marketplace_settings").insertOne(new Document("id", "billing").append("paid_mode", true).append("gst_rate", 18)
                .append("gateway", new Document("key_id", "masked").append("credentials_encrypted", "gAAAAsecret")));
        old.getCollection("certification_projects").insertOne(new Document("id", "p1").append("evidence", new Document("c1", List.of(new Document("id", "f1").append("filename", "f1.pdf").append("original_name", "Plan.pdf")))
                        .append("c2", List.of(new Document("id", "f1-again").append("filename", "f1.pdf"))))
                .append("media", List.of(new Document("id", "gone").append("filename", "gone.png"))).append("authority_award", new Document("id", "a1")).append("official_record", new Document("finalized_at", "2026-10-01")));
        file("evidence/p1/f1.pdf", "plan", new Document("project_id", "p1").append("originalName", "Plan.pdf"));
        file("certificates/p1-certificate.pdf", "certificate", new Document("originalName", "RES-Certificate.pdf"));
        file("awards/p1/a1.pdf", "award", new Document("uploaded_by", "admin"));
        file("checklist-guides/0123.pdf", "guide", new Document());
        file("images/site.png", "x".repeat(600_000), new Document("originalName", "site.png"));
        file("elsewhere/a/b/c.bin", "kept", null);
        file("room/p1/m1.pdf", "chat", new Document("project_id", "p1"));
        old.getCollection("room_messages").insertMany(List.of(new Document("id", "m1").append("project", "p1").append("filename", "Talk.pdf").append("key", "room/p1/m1.pdf"), new Document("id", "m2").append("project", "p1")));
        for (String id : List.of("d1", "d2")) {
            file("reviewer-documents/u1/" + id + ".png", id, new Document("reviewer_id", "u1").append("document_type", "identity"));
            old.getCollection("reviewer_documents").insertOne(new Document("id", id).append("reviewer_id", "u1").append("document_type", "identity").append("original_name", "ID.png")
                    .append("key", "reviewer-documents/u1/" + id + ".png").append("uploaded_at", id.equals("d1") ? "2026-01-01" : "2026-02-01"));
        }
    }

    @AfterEach void drop() {
        for (String name : client.listDatabaseNames()) if (name.contains(run)) client.getDatabase(name).drop();
        client.close();
    }

    @Test void everyRecordAndFileArrivesWhereTheServicesLook() throws Exception {
        var report = release().bring(Set.of());
        assertTrue(report.contains("SKIPPED auth_sessions 1"));
        assertTrue(report.contains("ATTACHMENTS 7, without a file already in FastAPI 1"), report.toString());
        assertTrue(report.contains("VERIFIED uploads_fs 9"), report.toString());
        assertEquals("{\"account_number\":\"1234567890\"}", new String(keys.open(keys.back("profile:u1",
                to("identity").getCollection("users").find(new Document("id", "u1")).first().get("payout_profile", Document.class).getString("encrypted")))));
        assertEquals(2, to("identity").getCollection("users").listIndexes().into(new ArrayList<>()).size());
        assertEquals("Public person", to("public").getCollection("public_staff").find().first().get("name"));
        assertEquals("i1", to("identity").getCollection("team_members").find().first().get("id"));
        var billing = to("pay").getCollection("marketplace_settings").find().first();
        assertEquals(false, billing.get("paid_mode"));
        assertEquals(new Document("key_id", "masked"), billing.get("gateway"));
        var file = to("cert").getCollection("certification_files.files").find(new Document("metadata.project_id", "p1").append("metadata.id", "f1").append("filename", "f1.pdf")).first();
        assertNotNull(file);
        // Two records name this file. Both find it.
        assertEquals(file, to("cert").getCollection("certification_files.files").find(new Document("metadata.project_id", "p1").append("metadata.id", "f1-again").append("filename", "f1.pdf")).first());
        var message = to("cert").getCollection("room_messages").find(new Document("id", "m1")).first();
        assertEquals("m1", to("cert").getCollection("room_files.files").find(new Document("_id", message.get("key")).append("metadata.project", "p1")).first().get("filename"));
        assertEquals("2026-10-01", to("cert").getCollection("issued_documents.files").find().first().get("metadata", Document.class).get("finalized_at"));
        // The newest document has the place that the next upload replaces.
        assertEquals("d2", to("pay").getCollection("reviewer_documents").find(new Document("_id", "u1|identity")).first().get("id"));
        assertEquals(2, to("docs").getCollection("uploads_fs.files").countDocuments());
        assertThrows(Release.Stop.class, () -> release().bring(Set.of()), "A release is never overwritten");
    }

    @Test void aChangedOrMissingRecordIsFound() {
        release().bring(Set.of());
        to("cert").getCollection("room_files.chunks").updateOne(new Document(), new Document("$set", new Document("data", new org.bson.types.Binary("CHAT".getBytes()))));
        assertTrue(assertThrows(Release.Stop.class, () -> release().prove(Set.of())).getMessage().contains("content of a file"));
        to("identity").getCollection("users").updateOne(new Document("id", "u2"), new Document("$set", new Document("points", 5)));
        assertTrue(assertThrows(Release.Stop.class, () -> release().prove(Set.of())).getMessage().contains("users"));
        to("public").getCollection("public_staff").deleteMany(new Document());
        assertTrue(assertThrows(Release.Stop.class, () -> release().prove(Set.of())).getMessage().contains("team_members"));
    }

    @Test void anUnknownCollectionStopsTheMoveBeforeTheFirstWrite() {
        old.getCollection("new_feature").insertOne(new Document("id", 1));
        assertTrue(assertThrows(Release.Stop.class, () -> release().bring(Set.of())).getMessage().contains("new_feature"));
        assertNull(to("identity").listCollectionNames().first());
        assertTrue(release().bring(Set.of("new_feature")).contains("IGNORED new_feature 1"));
    }

    @Test void theWayBackGivesTheOldRecordsAndTheNewOnes() throws Exception {
        release().bring(Set.of());
        to("identity").getCollection("users").insertOne(new Document("id", "u3").append("email", "c@example.com"));
        var fresh = GridFSBuckets.create(to("cert"), "room_files").uploadFromStream("m3", new ByteArrayInputStream("new".getBytes()), new GridFSUploadOptions().metadata(new Document("project", "p1")));
        to("cert").getCollection("room_messages").insertOne(new Document("id", "m3").append("project", "p1").append("filename", "New.PDF").append("key", fresh));
        to("identity").getCollection("outgoing_mail").insertOne(new Document("id", "x"));
        var report = release().carryBack(again.getName());
        assertTrue(report.contains("JAVA ONLY identity.outgoing_mail 1"), report.toString());
        assertTrue(report.contains("RETURNED uploads_fs 10"), report.toString());
        for (String name : List.of("users", "team_members", "room_messages", "marketplace_settings", "certification_projects", "uploads_fs.files")) for (var row : old.getCollection(name).find()) {
            var now = again.getCollection(name).find(new Document("_id", row.get("_id"))).first();
            if (name.equals("users") && row.get("id").equals("u1")) {
                assertArrayEquals(keys.open(token), keys.open(now.get("payout_profile", Document.class).getString("encrypted")));
                continue;
            }
            if (name.equals("uploads_fs.files")) { assertEquals(row.get("filename"), now.get("filename")); continue; }
            assertEquals(row, now);
        }
        assertEquals("room/p1/m3.pdf", again.getCollection("room_messages").find(new Document("id", "m3")).first().get("key"));
        assertEquals("New.PDF", again.getCollection("uploads_fs.files").find(new Document("filename", "room/p1/m3.pdf")).first().get("metadata", Document.class).get("originalName"));
        assertEquals("reviewer-documents/u1/d1.png", again.getCollection("reviewer_documents").find(new Document("id", "d1")).first().get("key"));
        assertEquals(3, again.getCollection("users").countDocuments());
        assertThrows(Release.Stop.class, () -> release().carryBack(again.getName()));
    }

    @Test void verificationAndEditsSurviveTheWayBackAndASecondMove() {
        release().bring(Set.of());
        var id = GridFSBuckets.create(to("pay"), "professional_files").uploadFromStream("k1", new ByteArrayInputStream("masked".getBytes()),
                new GridFSUploadOptions().metadata(new Document("owner", "u2").append("type", "kyc_identity")));
        to("pay").getCollection("professional_kyc").insertOne(new Document("_id", "u2").append("status", "under_review"));
        to("pay").getCollection("professional_kyc_documents").insertOne(new Document("_id", "u2|identity").append("id", "k1").append("reviewer_id", "u2").append("key", id).append("original_name", "Card.JPG"));
        // The editor stores a new file and keeps the record of the former one.
        GridFSBuckets.create(to("cert"), "certification_files").uploadFromStream("edit.pdf", new ByteArrayInputStream("edited".getBytes()),
                new GridFSUploadOptions().metadata(new Document("project_id", "p1").append("id", "f9")));
        to("cert").getCollection("certification_projects").updateOne(new Document("id", "p1"), new Document("$set", new Document("evidence.c1", List.of(new Document("id", "f9").append("filename", "edit.pdf")
                .append("edited", new Document("changes", List.of(new Document("file", new Document("id", "f1").append("filename", "f1.pdf")))))))));
        release().carryBack(again.getName());
        assertEquals("reviewer-documents/u2/k1.jpg", again.getCollection("uploads_fs.files").find(new Document("_id", id)).first().get("filename"));
        new Release(client, again.getName(), run + "b", () -> keys).bring(Set.of());
        var pay = client.getDatabase(Release.database("pay", run + "b"));
        assertEquals("under_review", pay.getCollection("professional_kyc").find().first().get("status"));
        var file = pay.getCollection("professional_files.files").find(new Document("_id", id).append("filename", "k1").append("metadata.owner", "u2")).first();
        assertEquals("kyc_identity", file.get("metadata", Document.class).get("type"));
        for (String version : List.of("f1", "f9")) assertNotNull(client.getDatabase(Release.database("cert", run + "b")).getCollection("certification_files.files")
                .find(new Document("metadata.project_id", "p1").append("metadata.id", version)).first(), version);
    }
}

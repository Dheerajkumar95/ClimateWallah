package com.climatewallah.platform.web;

import com.mongodb.client.MongoClients;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import static com.mongodb.client.model.Filters.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
class IndexesTest {
    @Test void migratedIndexIsKeptAndNewIndexServesLookups() {
        try (var client = MongoClients.create("mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT", "27017"))) {
            var db = client.getDatabase("fixture_i" + UUID.randomUUID().toString().substring(0, 8));
            try {
                var old = db.getCollection("old");
                old.createIndex(new Document("email", 1), new IndexOptions().unique(true));
                Indexes.unique(old, new Document("email", 1), gt("email", ""));
                assertEquals(2, old.listIndexes().into(new ArrayList<>()).size());

                var fresh = db.getCollection("fresh");
                for (int run = 0; run < 2; run++) Indexes.unique(fresh, new Document("email", 1), gt("email", ""));
                fresh.insertMany(List.of(new Document("n", 1), new Document("n", 2), new Document("email", null), new Document("email", "a@example.org")));
                assertThrows(com.mongodb.MongoWriteException.class, () -> fresh.insertOne(new Document("email", "a@example.org")));
                var plan = fresh.find(eq("email", "a@example.org")).explain().get("queryPlanner", Document.class).toJson();
                assertFalse(plan.contains("COLLSCAN"), plan);
            } finally {
                db.drop();
            }
        }
    }
}

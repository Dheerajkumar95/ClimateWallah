package com.climatewallah.certification;

import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.certification.ProjectDirectory.Scope.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
class ProjectDirectoryTest {
    @Test void scopedIndexAndPagination() {
        try (var client = MongoClients.create("mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT","27017"))) {
            var db = client.getDatabase("test_" + UUID.randomUUID());
            try {
                var projects = db.getCollection("certification_projects");
                for (String field : List.of("client_id", "reviewer_id")) {
                    projects.createIndex(new Document(field, 1).append("id", 1).append("_id", 1));
                }
                projects.insertMany(IntStream.range(0, 1000).mapToObj(i -> new Document("_id", i)
                        .append("id", "p" + i/2).append("name", "site" + i)
                        .append("client_id", i < 4 ? "c" : "other")
                        .append("reviewer_id", i == 2 ? "r" : "other")
                        .append("status", i == 3 ? "deleted" : "draft")
                        .append("private", "hidden")).toList());
                var repo = new ProjectDirectory(db);
                assertThrows(IllegalArgumentException.class, () -> repo.page(CLIENT, "", null, 10));
                assertThrows(IllegalArgumentException.class, () -> repo.page(CLIENT, "c", null, 101));
                var first = repo.page(CLIENT, "c", null, 1);
                var rest = repo.page(CLIENT, "c", first.next(), 2);
                assertEquals("site0", first.items().getFirst().name());
                assertEquals(List.of("site1","site2"), rest.items().stream().map(ProjectDirectory.Entry::name).toList());
                assertNull(rest.next());
                assertEquals(1, repo.page(REVIEWER, "r", null, 10).items().size());
                for (var scope : List.of(CLIENT, REVIEWER)) {
                    var query = repo.query(scope, scope == CLIENT ? "c" : "r", null, 10);
                    assertFalse(query.first().containsKey("private"));
                    var explanation = query.explain();
                    var stats = explanation.get("executionStats", Document.class);
                    assertTrue(stats.getInteger("totalDocsExamined") <= 4);
                    String plan = explanation.get("queryPlanner", Document.class).get("winningPlan", Document.class).toJson();
                    assertTrue(plan.contains("IXSCAN"));
                    assertFalse(plan.contains("\"SORT\""));
                }
            } finally {
                db.drop();
            }
        }
    }
}

package com.climatewallah.certification;

import com.mongodb.client.MongoClients;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class ClientProjectsTest {
    static Document fixture() {
        return Document.parse("""
            {"client_id":"one","id":"p1","name":"Site","project_type":"Office","private":"hidden",
             "template_snapshot":{"total_max":10,"categories":[{"id":"a","max_points":5,
               "criteria":[{"id":"b","mandatory":false,"max_points":3}]}]},
             "responses":{"b":{"claimed_points":4}}}
            """);
    }

    @Test void computesScoreAndRestrictsFields() {
        var row = ClientProjects.summary(fixture());
        assertEquals(3.0, row.getDouble("claimed_total"));
        assertEquals("draft",row.getString("status"));
        assertFalse(row.containsKey("private") || row.containsKey("responses") || row.containsKey("client_id"));
        assertEquals("Pending", ClientProjects.summary(new Document()).get("band"));
        for (String type : List.of("Commercial","Residential")) {
            for (String occupancy : List.of("tenant","owner")) {
                var legacy = ClientProjects.summary(new Document("project_type",type).append("occupancy_type",occupancy));
                assertEquals(100.0, legacy.getDouble("total_max"));
                assertEquals("Uncertified", legacy.getString("band"));
            }
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
    void scopesEveryReadToVerifiedClient() throws Exception {
        var auth = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        auth.createContext("/api/auth/me", ex -> {
            try (ex) {
                String token = ex.getRequestHeaders().getFirst("Authorization");
                String role = token.equals("Bearer valid") ? "client" : "reviewer";
                byte[] body = new Document("id","one").append("role",role).toJson().getBytes();
                ex.sendResponseHeaders(token.equals("Bearer revoked") ? 401 : 200,body.length);
                ex.getResponseBody().write(body);
            }
        });
        auth.start();
        try (var client = MongoClients.create("mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"))) {
            var db = client.getDatabase("cw_cert_preview_"+UUID.randomUUID().toString().substring(0,8));
            try {
                db.getCollection("certification_projects").insertMany(List.of(fixture(),
                        fixture().append("client_id","two"), fixture().append("status","deleted")));
                var catalog = new CertificationCatalog(db);
                db.getCollection("certification_types").insertMany(List.of(
                        new Document("code","WELL").append("active",true),
                        new Document("code","OLD").append("active",false)));
                for (String status : List.of("published","published","draft"))
                    db.getCollection("certification_checklists").insertOne(new Document("status",status)
                            .append("certification_code","WELL").append("project_type",status.equals("draft")?"Private":"Office"));
                assertEquals(1,catalog.list().size());
                assertEquals(true,catalog.type("well").get("coming_soon"));
                assertEquals(List.of("Office"),catalog.type("well").get("configured_project_types"));
                assertThrows(ResponseStatusException.class,()->catalog.type("OLD"));
                var api = new ClientProjects(db,auth.getAddress().getPort());
                var response = new MockHttpServletResponse();
                assertEquals(1,api.list("valid",response).size());
                assertEquals("private, no-store",response.getHeader("Cache-Control"));
                for (String token : List.of("revoked","reviewer","")) {
                    var failure = assertThrows(ResponseStatusException.class, () -> api.list(token,response));
                    assertEquals(token.equals("reviewer") ? 403 : 401, failure.getStatusCode().value());
                }
            } finally { db.drop(); }
        } finally { auth.stop(0); }
    }
}

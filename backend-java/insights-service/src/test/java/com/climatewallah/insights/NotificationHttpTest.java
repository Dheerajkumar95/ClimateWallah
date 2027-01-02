package com.climatewallah.insights;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("notification-preview")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class NotificationHttpTest {
    static final String NAME="cw_views_preview_t"+UUID.randomUUID().toString().substring(0,8);
    @DynamicPropertySource static void config(DynamicPropertyRegistry props) {
        props.add("cw.views.identity-port",()->identity.getAddress().getPort());
        props.add("cw.views.database",()->NAME);
        props.add("cw.views.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired com.mongodb.client.MongoCollection<Document> rows;
    final HttpClient http=HttpClient.newHttpClient();


    static final com.sun.net.httpserver.HttpServer identity = startIdentity();

    static com.sun.net.httpserver.HttpServer startIdentity() {
        try {
            var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/notifications/authorize", exchange -> {
                var headers = exchange.getRequestHeaders();
                boolean ok = "Bearer enabled".equals(headers.getFirst("Authorization"))
                        && ("write=false".equals(exchange.getRequestURI().getQuery())
                        || ("csrf_token=test".equals(headers.getFirst("Cookie"))
                        && "test".equals(headers.getFirst("X-CSRF-Token"))));
                byte[] bytes = new Document("id","one").append("role","client").append("delegated",false).toJson().getBytes();
                exchange.sendResponseHeaders(ok ? 200 : 403,bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            return server;
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    @AfterAll static void stop() { identity.stop(0); }
    HttpResponse<String> call(String method,String path,String body,String token,boolean csrf) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Content-Type","application/json").header("X-Role","admin")
                .method(method,HttpRequest.BodyPublishers.ofString(body));
        if (token!=null) req.header("Cookie","access_token="+token+"; csrf_token=test");
        if (csrf) req.header("X-CSRF-Token","test");
        return http.send(req.build(),HttpResponse.BodyHandlers.ofString());
    }


    @Test void inboxIsPrivate() throws Exception {
        assertEquals(NAME,rows.getNamespace().getDatabaseName());
        try {
            rows.insertMany(List.of(new Document("user_id","one").append("id","a").append("title","Mine"),
                    new Document("user_id","two").append("id","b").append("title","Other")));
            String path = "workspace/notifications";
            assertEquals(401,call("GET",path,"",null,false).statusCode());
            assertEquals(403,call("GET","reviewer/notifications","","enabled",false).statusCode());
            var result = call("GET",path+"?id=two&role=admin","","enabled",false);
            assertEquals(200,result.statusCode());
            assertTrue(result.body().contains("Mine"));
            assertFalse(result.body().contains("Other"));
            assertEquals(403,call("POST",path+"/read-all","","enabled",false).statusCode());
            assertEquals(404,call("POST",path+"/b/read","","enabled",true).statusCode());
            var update = call("POST",path+"/read-all","","enabled",true);
            assertEquals(200,update.statusCode());
            assertEquals(1,Document.parse(update.body()).getInteger("updated"));
            assertEquals(1L,rows.countDocuments(new Document("read",true).append("user_id","one")));
            assertEquals(0L,rows.countDocuments(new Document("read",true).append("user_id","two")));
            assertEquals(0,Document.parse(call("GET",path,"","enabled",false).body()).getInteger("unread_count"));
        } finally { rows.drop(); }
    }

    @Autowired com.mongodb.client.MongoClient mongo;

    @Test void financialYearDashboardSeparatesCustomersAndCountsDuplicateEvidenceOnce() throws Exception {
        var identityDb=mongo.getDatabase(NAME.replace("cw_views_","cw_identity_"));
        var energy=mongo.getDatabase(NAME.replace("cw_views_","cw_energy_"));
        var cert=mongo.getDatabase(NAME.replace("cw_views_","cw_cert_"));
        try {
            identityDb.getCollection("users").insertOne(new Document("role","client").append("id","one")
                    .append("dashboard_preferences",new Document("density","compact")));
            for (String id:List.of("a","b","foreign")) {
                String owner=id.equals("foreign")?"other":"one";
                energy.getCollection("energy_audits").insertOne(new Document("id",id).append("name",id).append("client_id",owner)
                        .append("building_id",owner).append("expected",List.of("2026-01","2026-02")));
                energy.getCollection("energy_bills").insertOne(new Document("audit_id",id).append("month","2026-01")
                        .append("confirmed",true).append("sha256","same").append("data",new Document("kwh",50)
                            .append("account","private-meter").append("month","2026-01").append("supply_voltage","11 kV")));
            }
            energy.getCollection("energy_buildings").insertOne(new Document("id","one").append("client_id","one"));
            cert.getCollection("certification_projects").insertOne(new Document("id","green building").append("client_id","one")
                    .append("status","certified").append("created_at","2026-03-20"));
            String path="workspace/dashboard?period=financial&year=2025";
            var response=call("GET",path,"","enabled",false);
            assertEquals(200,response.statusCode(),response.body());
            assertFalse(response.body().contains("foreign"));
            assertFalse(response.body().contains("private-meter"));
            assertTrue(response.body().contains("/portal/projects/green%20building"));
            var result=Document.parse(response.body());
            assertEquals("compact",result.get("preferences",Document.class).get("density"));
            var stats=result.get("stats",Document.class);
            assertEquals(2,stats.get("audits"));
            assertEquals(4,stats.get("expected_bills"));
            assertEquals(2,stats.get("confirmed_bills"));
            assertEquals(1,stats.get("completed_projects"));
            assertEquals(50d,((Number)stats.get("total_kwh")).doubleValue());
            assertNull(stats.get("total_payable"));
            assertEquals(1,result.get("quality",Document.class).get("duplicate_bills_excluded"));
            var point=result.getList("monthly",Document.class).get(9);
            assertEquals(11000d,((Number)point.get("voltage_max")).doubleValue());
            assertEquals(404,call("GET",path+"&building_id=another","","enabled",false).statusCode());
            assertEquals(422,call("GET","workspace/dashboard?year=0","","enabled",false).statusCode());
        } finally {
            for (var db:List.of(identityDb,energy,cert)) {
                assertTrue(db.getName().endsWith(NAME.substring("cw_views_".length())));
                for (var collection:db.listCollectionNames()) db.getCollection(collection).deleteMany(new Document());
            }
        }
    }

}

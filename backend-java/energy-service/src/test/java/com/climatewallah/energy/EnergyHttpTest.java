package com.climatewallah.energy;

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
@ActiveProfiles("energy-preview")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class EnergyHttpTest {
    static final String NAME="cw_energy_preview_t"+UUID.randomUUID().toString().substring(0,8);
    @DynamicPropertySource static void config(DynamicPropertyRegistry props) {
        props.add("cw.energy.identity-port",()->identity.getAddress().getPort());
        props.add("cw.energy.database",()->NAME);
        props.add("cw.energy.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    final HttpClient http=HttpClient.newHttpClient();


    static final com.sun.net.httpserver.HttpServer identity = startIdentity();

    static com.sun.net.httpserver.HttpServer startIdentity() {
        try {
            var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/energy/authorize", exchange -> {
                var headers = exchange.getRequestHeaders();
                String token = headers.getFirst("Authorization");
                boolean ok = Set.of("Bearer enabled","Bearer auditor","Bearer admin","Bearer other").contains(token)
                        && ("write=false".equals(exchange.getRequestURI().getQuery())
                        || ("csrf_token=test".equals(headers.getFirst("Cookie"))
                        && "test".equals(headers.getFirst("X-CSRF-Token"))));
                String role = token.equals("Bearer auditor") ? "auditor" : token.equals("Bearer admin") ? "admin" : "client";
                String uid = token.equals("Bearer enabled") ? "one" : token.substring(7);
                byte[] bytes = new Document("id",uid).append("role",role).toJson().getBytes();
                exchange.sendResponseHeaders(ok ? 200 : 403,bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            return server;
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    @AfterAll static void stop() { identity.stop(0); }
    HttpResponse<String> call(String method,String path,String body,String token,boolean csrf) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/energy/"+path))
                .header("Content-Type","application/json").header("X-Role","admin")
                .method(method,HttpRequest.BodyPublishers.ofString(body));
        if (token!=null) req.header("Cookie","access_token="+token+"; csrf_token=test");
        if (csrf) req.header("X-CSRF-Token","test");
        return http.send(req.build(),HttpResponse.BodyHandlers.ofString());
    }



    @AfterEach void cleanup() {
        assertEquals(NAME,db.getName());
        for (var name : db.listCollectionNames()) db.getCollection(name).deleteMany(new Document());
    }

    Document post(String path,Document data) throws Exception {
        var result=call("POST",path,data.toJson(),"enabled",true);
        assertEquals(200,result.statusCode(),result.body());
        var row=Document.parse(result.body());
        assertFalse(row.containsKey("_id"));
        return row;
    }

    @Test void buildingAuditAssetAndAction() throws Exception {
        var input=new Document("name","Annex").append("city","Delhi").append("client_id","fake");
        assertEquals(401,call("GET","buildings","",null,false).statusCode());
        assertEquals(403,call("POST","buildings",input.toJson(),"enabled",false).statusCode());
        var b=post("buildings",input);
        assertEquals("one",b.get("client_id"));
        assertEquals("[]",call("GET","buildings","","other",false).body());
        input.append("building_id",b.get("id")).append("start","2026-10").append("name","Fake");
        assertEquals(404,call("POST","audits",input.toJson(),"other",true).statusCode());
        var a=post("audits",input);
        assertEquals("Annex",a.get("name"));
        assertEquals("draft",a.get("status"));
        assertEquals("2027-09",a.getList("expected",String.class).getLast());
        String base="audits/"+a.get("id")+"/";
        var asset=new Document("tag"," AC-1 ").append("equipment","Cooling");
        assertEquals(403,call("POST",base+"assets",asset.toJson(),"admin",true).statusCode());
        assertEquals("AC-1",post(base+"assets",asset).get("tag"));
        assertEquals(409,call("POST",base+"assets",asset.toJson(),"enabled",true).statusCode());
        assertEquals(404,call("GET",base+"assets","","other",false).statusCode());
        assertEquals(404,call("GET",base+"assets","","auditor",false).statusCode());
        var audits=db.getCollection("energy_audits");
        var query=new Document("id",a.get("id"));
        audits.updateOne(query,new Document("$set",new Document("auditor_id","auditor")));
        assertTrue(call("GET",base+"assets","","auditor",false).body().contains("AC-1"));
        var action=post(base+"actions",new Document("title","Replace lights"));
        var path=base+"actions/"+action.get("id");
        var update=new Document("status","completed").toJson();
        assertEquals(404,call("PATCH",path,update,"other",true).statusCode());
        assertEquals(200,call("PATCH",path,update,"auditor",true).statusCode());
        assertTrue(call("GET",base+"actions","","enabled",false).body().contains("completed"));
        assertEquals(4,db.getCollection("energy_events").countDocuments());
        audits.updateOne(query,new Document("$set",new Document("status","deleted")));
        assertEquals(404,call("GET",base+"actions","","admin",false).statusCode());
    }

    @Test void scenarioHistoryIsScoped() throws Exception {
        var audit=post("audits",new Document("name","HQ").append("city","Delhi").append("start","2026-01"));
        String path="audits/"+audit.get("id")+"/scenarios";
        var data=new Document("kind","tod").append("title","Night load").append("inputs",
                new Document("source_units",100).append("shift_units",33).append("source_rate",8.755).append("target_rate",4.25));
        assertEquals(404,call("POST",path,data.toJson(),"other",true).statusCode());
        assertEquals("scenario_only",post(path,data).get("result",Document.class).get("status"));
        assertTrue(call("GET",path,"","enabled",false).body().contains("Night load"));
        assertEquals(404,call("GET",path,"","other",false).statusCode());
        assertEquals(403,call("GET","tariffs","","enabled",false).statusCode());
        assertEquals(200,call("GET","tariffs","","auditor",false).statusCode());
    }

    @Test void verificationExcludesPrivateFields() throws Exception {
        String id=UUID.randomUUID().toString();
        var reviews=db.getCollection("energy_reviews");
        reviews.insertOne(new Document("id",id).append("status","pending").append("signature_images",List.of("private"))
                .append("client_id","secret"));
        assertEquals(404,call("GET","verify/"+id,"",null,false).statusCode());
        reviews.updateOne(new Document("id",id),new Document("$set",new Document("status","issued")));
        var response=call("GET","verify/"+id,"",null,false);
        assertEquals(200,response.statusCode());
        assertFalse(response.body().contains("secret"));
        assertFalse(response.body().contains("signature_images"));
        assertTrue(Document.parse(response.body()).getBoolean("signature_attached"));
        reviews.updateOne(new Document("id",id),new Document("$set",new Document("revoked_at","2026-05-01")));
        assertTrue(call("GET","verify/"+id,"",null,false).body().contains("revoked"));
    }

}

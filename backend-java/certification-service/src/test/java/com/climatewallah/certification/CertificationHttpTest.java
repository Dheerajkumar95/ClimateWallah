package com.climatewallah.certification;

import com.mongodb.client.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.certification.Checklist.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("project-preview")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class CertificationHttpTest {
    static final String name="cw_cert_preview_t"+UUID.randomUUID().toString().substring(0,8);
    static final com.sun.net.httpserver.HttpServer identity=start();
    static com.sun.net.httpserver.HttpServer start() {
        try {
            var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/certification/authorize",x->{
                String id=x.getRequestHeaders().getFirst("Authorization").substring(7);
                String role=id.equals("other")?"client":id;
                byte[] bytes=new Document("id",id).append("role",role).append("name",id).toJson().getBytes();
                x.sendResponseHeaders(200,bytes.length);
                try(var out=x.getResponseBody()){out.write(bytes);}
            });
            server.start();
            return server;
        } catch(java.io.IOException e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void setup(DynamicPropertyRegistry props) {
        props.add("cw.projects.database",()->name);
        props.add("cw.projects.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
        props.add("cw.projects.identity-port",()->identity.getAddress().getPort());
    }
    @AfterAll static void stop(){identity.stop(0);}
    @LocalServerPort int port;
    @Autowired ProjectStore store;
    final HttpClient http=HttpClient.newHttpClient();
    @BeforeEach void seed() {
        store.db.getCollection("certification_types").insertOne(new Document("code","IGBC").append("active",true));
        store.pay.getCollection("marketplace_settings").insertOne(new Document("id","billing").append("paid_mode",false));
    }
    @AfterEach void clean() {
        assertEquals(name,store.db.getName());
        for(var db:List.of(store.db,store.pay,store.identity,store.views))
            for(String coll:db.listCollectionNames()) db.getCollection(coll).deleteMany(new Document());
    }
    HttpResponse<String> call(String verb,String path,String actor,String input,int status) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Cookie","access_token="+actor+"; csrf_token=test")
                .header("X-CSRF-Token","test").header("Content-Type","application/json")
                .method(verb,HttpRequest.BodyPublishers.ofString(input)).build();
        var result=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertEquals(status,result.statusCode(),path+" "+result.body());
        return result;
    }
    Document create() throws Exception {
        var data=new Document("name","HQ").append("project_type","Commercial").append("building_info",new Document("built_up_area",1000))
                .append("settings",new Document("stage","Certification"));
        return Document.parse(call("POST","client/projects","client",data.toJson(),200).body());
    }
    @Test void ownerLocksSnapshotAndClaims() throws Exception {
        var project=create();
        var base="client/projects/"+project.getString("id");
        call("GET",base,"other","",404);
        call("GET",base,"reviewer","",403);
        var info=Document.parse(call("GET",base+"/assessment","client","",200).body());
        assertEquals("Certification",info.get("evidence_stage"));
        var sections=rows(info,"sections");
        assertEquals(6,sections.size());
        String path=base+"/assessment/"+sections.getFirst().getString("slug");
        call("GET",base+"/assessment/"+sections.get(1).get("slug"),"client","",403);
        var data=new Document("completed_categories",List.of("ssp"));
        call("PUT",path,"client",data.toJson(),400);
        var response=new Document("gnb4-ssp-credit-1",new Document("claimed_points",3));
        data.append("responses",response);
        call("PUT",path,"client",data.toJson(),422);
        response.put("gnb4-ssp-credit-1",new Document("claimed_points",2));
        for(int i=1;i<=3;i++) response.append("gnb4-ssp-mr-"+i,new Document("met",true));
        var result=Document.parse(call("PUT",path,"client",data.toJson(),200).body());
        assertEquals(2d,((Number)doc(result,"score").get("claimed_total")).doubleValue());
        call("GET",base+"/assessment/"+sections.get(1).get("slug"),"client","",200);
        call("DELETE",base,"client","{}",422);
        call("DELETE",base,"client",new Document("confirmation","DELETE").toJson(),200);
        call("GET",base,"client","",404);
    }
}

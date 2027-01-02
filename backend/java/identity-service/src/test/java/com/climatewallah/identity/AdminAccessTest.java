package com.climatewallah.identity;

import com.mongodb.client.MongoDatabase;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.*;
import static com.mongodb.client.model.Updates.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class AdminAccessTest {
    static final String NAME="cw_identity_preview_a"+UUID.randomUUID().toString().substring(0,8);
    static final String SECRET=Tokens.random(),PASSWORD="Testing987654",HASH=new BCryptPasswordEncoder(4).encode(PASSWORD);

    @DynamicPropertySource static void config(DynamicPropertyRegistry properties) {
        properties.add("cw.identity.database",()->NAME);
        properties.add("cw.identity.secret",()->SECRET);
        properties.add("cw.identity.root",()->"root-id");
        properties.add("cw.identity.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    final HttpClient http=HttpClient.newHttpClient();

    @BeforeEach void seed() {
        admin("root-id","root@example.org",false);
    }

    @AfterEach void clean() {
        assertEquals(NAME,db.getName());
        for (String name:db.listCollectionNames()) db.getCollection(name).deleteMany(new Document());
    }

    void admin(String id,String email,boolean delegated) {
        db.getCollection("admins").insertOne(new Document("id",id).append("name",id).append("email",email).append("login_id",email)
                .append("password_hash",HASH).append("active",true).append("delegated",delegated).append("permissions",new Document()));
    }

    HttpResponse<String> call(String method,String path,Object body,Map<String,String> session,String... headers) throws Exception {
        var text=body==null?"":body instanceof Document d?d.toJson():body.toString();
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json")
                .method(method,HttpRequest.BodyPublishers.ofString(text));
        if (!session.isEmpty()) request.header("Cookie","access_token="+session.get("access_token")+"; csrf_token="+session.get("csrf_token"))
                .header("X-CSRF-Token",session.get("csrf_token"));
        for (int i=0;i<headers.length;i+=2) request.setHeader(headers[i],headers[i+1]);
        return http.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    Map<String,String> login(String email) throws Exception {
        var response=call("POST","/api/auth/login",new Document("identifier",email).append("password",PASSWORD),Map.of());
        assertEquals(200,response.statusCode(),response.body());
        var cookies=new HashMap<String,String>();
        for (String line:response.headers().allValues("Set-Cookie")) {
            var pair=line.split(";",2)[0].split("=",2);
            cookies.put(pair[0],pair[1]);
        }
        return cookies;
    }

    static Document input(String email) {
        return new Document("name","  Asha  ").append("email",email).append("password",PASSWORD)
                .append("permissions",new Document("energy","view"));
    }

    static final String BASE="/api/access/admins";

    @Test void rootCreatesUpdatesAndReviewsDelegatedAccounts() throws Exception {
        var root=login("root@example.org");
        var created=call("POST",BASE,input("Asha@Example.org").append("blocked_actions",List.of("assign_audits")),root);
        assertEquals(200,created.statusCode(),created.body());
        String id=Document.parse(created.body()).getString("id");
        var stored=db.getCollection("admins").find(new Document("id",id)).first();
        assertEquals("Asha",stored.get("name"));
        assertEquals("asha@example.org",stored.get("email"));
        assertEquals("asha@example.org",stored.get("login_id"));
        assertEquals("root-id",stored.get("created_by"));
        assertTrue(new BCryptPasswordEncoder().matches(PASSWORD,stored.getString("password_hash")));
        assertEquals(1,stored.getList("grant_history",Document.class).size());

        var listing=call("GET",BASE,null,root);
        assertEquals(200,listing.statusCode());
        assertEquals("private, no-store",listing.headers().firstValue("Cache-Control").orElseThrow());
        assertFalse(listing.body().contains("hash") || listing.body().contains("grant_history") || listing.body().contains("root@example.org"));
        var list=Document.parse(listing.body());
        assertEquals(AdminGrants.MODULES,list.getList("modules",String.class));
        assertEquals("energy",list.get("actions",Document.class).get("assign_audits"));
        assertEquals(Set.of("name","id","email","active","permissions","blocked_actions"),
                list.getList("accounts",Document.class).getFirst().keySet());

        var change=new Document("permissions",new Document("billing","manage"));
        assertEquals("{\"saved\":true}",call("PUT",BASE+"/"+id,change,root).body());
        stored=db.getCollection("admins").find(new Document("id",id)).first();
        assertEquals(new Document("billing","manage"),stored.get("permissions"));
        assertEquals(List.of(),stored.get("blocked_actions"));
        assertEquals(true,stored.get("active"));
        var history=Document.parse("{rows:"+call("GET",BASE+"/"+id+"/history",null,root).body()+"}").getList("rows",Document.class);
        assertEquals(List.of(new Document("billing","manage"),new Document("energy","view")),
                history.stream().map(row->row.get("permissions")).toList());
        assertEquals(Set.of("at","by","permissions","blocked_actions","active"),history.getFirst().keySet());
    }

    @Test void onlyRootWithCsrfCanManageAccounts() throws Exception {
        admin("helper","helper@example.org",true);
        admin("full","full@example.org",false);
        db.getCollection("admins").updateOne(new Document("id","helper"),set("permissions",new Document("people","manage")));
        db.getCollection("users").insertOne(new Document("id","customer").append("role","client").append("email","customer@example.org")
                .append("password_hash",HASH));
        assertEquals(401,call("GET",BASE,null,Map.of()).statusCode());
        for (String email:List.of("helper@example.org","full@example.org","customer@example.org")) {
            var session=login(email);
            assertEquals(403,call("GET",BASE,null,session).statusCode());
            assertEquals(403,call("GET",BASE+"/helper/history",null,session).statusCode());
            assertEquals(403,call("POST",BASE,input("x@example.org"),session).statusCode());
            assertEquals(403,call("PUT",BASE+"/helper",new Document("permissions",new Document()),session).statusCode());
        }
        var root=login("root@example.org");
        assertEquals(403,call("POST",BASE,input("x@example.org"),root,"X-CSRF-Token","wrong").statusCode());
        assertEquals(403,call("PUT",BASE+"/helper",new Document("permissions",new Document()),root,"X-CSRF-Token","wrong").statusCode());
        assertEquals(3,db.getCollection("admins").countDocuments());
    }

    @Test void invalidInputIsRejectedWithoutChanges() throws Exception {
        var root=login("root@example.org");
        var cases=new LinkedHashMap<String,Object>();
        cases.put("name","a");
        cases.put("email","not-an-address");
        cases.put("password","short");
        cases.put("permissions",new Document("payroll","view"));
        cases.put("blocked_actions",List.of("everything"));
        cases.put("active",null);
        for (var invalid:cases.entrySet())
            assertEquals(422,call("POST",BASE,input("new@example.org").append(invalid.getKey(),invalid.getValue()),root).statusCode(),invalid.getKey());
        for (var body:List.of(input("new@example.org").append("name","   "),input("new@example.org").append("name","x".repeat(101)),
                input("new@example.org").append("password","é".repeat(40)),input("new@example.org").append("password","x".repeat(65)),
                input("new@example.org").append("permissions",new Document("energy","admin")),
                input("new@example.org").append("blocked_actions",Collections.nCopies(33,"assign"))))
            assertEquals(422,call("POST",BASE,body,root).statusCode(),body.toJson());
        var missing=input("new@example.org");
        missing.remove("permissions");
        assertEquals(422,call("POST",BASE,missing,root).statusCode());
        var malformed=call("POST",BASE,"{",root);
        assertEquals(422,malformed.statusCode());
        assertNotNull(Document.parse(malformed.body()).get("detail"));
        assertEquals(1,db.getCollection("admins").countDocuments());
        for (String key:List.of("missing","root-id")) {
            assertEquals(404,call("PUT",BASE+"/"+key,new Document("permissions",new Document()),root).statusCode());
            assertEquals(404,call("GET",BASE+"/"+key+"/history",null,root).statusCode());
        }
    }

    @Test void emailBelongsToOneAccountEvenUnderConcurrentRequests() throws Exception {
        var root=login("root@example.org");
        db.getCollection("users").insertOne(new Document("id","u").append("role","client").append("email","taken@example.org"));
        db.getCollection("admins").insertOne(new Document("id","operator").append("login_id","operator@example.org").append("email","ops@example.org"));
        for (String email:List.of("taken@example.org","OPS@example.org","operator@example.org")) {
            var response=call("POST",BASE,input(email),root);
            assertEquals(409,response.statusCode());
            assertEquals("Email is already registered.",Document.parse(response.body()).get("detail"));
        }
        try (var pool=Executors.newFixedThreadPool(8)) {
            var calls=new ArrayList<Future<Integer>>();
            for (int i=0;i<8;i++) calls.add(pool.submit(()->call("POST",BASE,input("race@example.org"),root).statusCode()));
            var codes=new ArrayList<Integer>();
            for (var pending:calls) codes.add(pending.get());
            assertEquals(1,Collections.frequency(codes,200),codes.toString());
            assertEquals(7,Collections.frequency(codes,409),codes.toString());
        }
        assertEquals(1,db.getCollection("admins").countDocuments(new Document("email","race@example.org")));
    }

    @Test void historyReturnsFiftyNewestEntries() throws Exception {
        admin("helper","helper@example.org",true);
        var root=login("root@example.org");
        var rows=new ArrayList<Document>();
        for (int i=0;i<51;i++) rows.add(new Document("at",Integer.toString(i)));
        db.getCollection("admins").updateOne(new Document("id","helper"),set("grant_history",rows));
        var history=Document.parse("{rows:"+call("GET",BASE+"/helper/history",null,root).body()+"}").getList("rows",Document.class);
        assertEquals(50,history.size());
        assertEquals("50",history.getFirst().get("at"));
        assertEquals("1",history.getLast().get("at"));
    }

    @Test void reducedAndRevokedGrantsApplyToTheNextRequestInEveryService() throws Exception {
        admin("helper","helper@example.org",true);
        var root=login("root@example.org");
        var helper=login("helper@example.org");
        var routes=Map.of("energy",new String[]{"/internal/energy/authorize","/api/energy/audits/{id}/assign"},
                "certification",new String[]{"/internal/certification/authorize","/api/admin/portal/projects/{project_id}/finalize"},
                "billing",new String[]{"/internal/payments/authorize","/api/admin/portal/payouts"},
                "people",new String[]{"/internal/payments/authorize","/api/admin/portal/reviewer-applications/{reviewer_id}/decision"});
        for (var route:routes.entrySet()) {
            String internal=route.getValue()[0]+"?write=true",path=route.getValue()[1],module=route.getKey();
            for (var step:List.of(new Document("grant",new Document()).append("status",403),
                    new Document("grant",new Document(module,"manage")).append("status",200),
                    new Document("grant",new Document(module,"view")).append("status",403))) {
                assertEquals(200,call("PUT",BASE+"/helper",new Document("permissions",step.get("grant")),root).statusCode());
                assertEquals(step.get("status"),call("POST",internal,null,helper,"X-CW-Method","POST","X-CW-Route",path).statusCode(),module+step);
            }
            assertEquals(200,call("POST",route.getValue()[0]+"?write=false",null,helper,"X-CW-Method","GET","X-CW-Route",path).statusCode());
            assertEquals(403,call("POST",route.getValue()[0]+"?write=false",null,helper,"X-CW-Method","POST","X-CW-Route",path).statusCode());
            assertEquals(403,call("POST",route.getValue()[0]+"?write=false",null,helper).statusCode());
        }
        assertEquals(200,call("PUT",BASE+"/helper",new Document("permissions",new Document("energy","manage"))
                .append("blocked_actions",List.of("assign_audits")),root).statusCode());
        var restricted=call("POST","/internal/energy/authorize?write=true",null,helper,"X-CW-Method","POST",
                "X-CW-Route","/api/energy/audits/{id}/assign");
        assertEquals("This operation is restricted by the Super Admin.",Document.parse(restricted.body()).get("detail"));
        var granted=Document.parse(call("POST","/internal/energy/authorize?write=true",null,helper,"X-CW-Method","POST",
                "X-CW-Route","/api/energy/tariffs").body());
        assertEquals(true,granted.get("delegated"));
        assertEquals(403,call("PUT","/api/workspace/dashboard/preferences",new Document("density","compact"),helper).statusCode());
        assertEquals(200,call("GET","/api/workspace/profile",null,helper).statusCode());

        assertEquals(200,call("PUT",BASE+"/helper",new Document("permissions",new Document("energy","manage")).append("active",false),root).statusCode());
        assertEquals(0,db.getCollection("auth_sessions").countDocuments(new Document("uid","helper")));
        assertEquals(401,call("GET","/api/auth/me",null,helper).statusCode());
        assertEquals(401,call("POST","/api/auth/login",new Document("identifier","helper@example.org").append("password",PASSWORD),Map.of()).statusCode());
    }

    @Test void overviewCardsArePersonalAndLimitedToGrants() throws Exception {
        admin("helper","helper@example.org",true);
        db.getCollection("admins").updateOne(new Document("id","helper"),set("permissions",new Document("people","view")));
        var root=login("root@example.org");
        var helper=login("helper@example.org");
        String path="/api/admin/overview/cards";
        var saved=call("PUT",path,"{\"cards\":[\"revenue\",\"total\"]}",root);
        assertEquals(200,saved.statusCode(),saved.body());
        assertEquals("{\"cards\":[\"revenue\",\"total\"]}",saved.body());
        assertEquals(200,call("PUT",path,"{\"cards\":[\"auditor\"]}",helper).statusCode());
        for (String body:List.of("{\"cards\":[]}","{\"cards\":[\"client\",\"client\"]}","{\"cards\":[\"total\"]}","{\"cards\":[\"revenue\"]}",
                "{\"cards\":[\"client\"],\"extra\":1}","{\"cards\":\"client\"}","{\"cards\":[null]}","{}"))
            assertEquals(422,call("PUT",path,body,helper).statusCode(),body);
        assertEquals(422,call("PUT",path,"{\"cards\":[\"total\",\"active\",\"pending\",\"completed\",\"client\"]}",root).statusCode());
        assertEquals(403,call("PUT",path,"{\"cards\":[\"client\"]}",helper,"X-CSRF-Token","wrong").statusCode());
        assertEquals(List.of("revenue","total"),db.getCollection("admins").find(new Document("id","root-id")).first().get("overview_cards"));
        assertEquals(List.of("auditor"),db.getCollection("admins").find(new Document("id","helper")).first().get("overview_cards"));
        var scope=Document.parse(call("POST","/internal/overview/authorize?write=false",null,helper,
                "X-CW-Method","GET","X-CW-Route","/api/admin/overview").body());
        assertEquals(List.of("people"),scope.get("modules"));
        assertEquals(List.of("auditor"),scope.get("cards"));
        db.getCollection("users").insertOne(new Document("id","customer").append("role","client").append("email","customer@example.org")
                .append("password_hash",HASH));
        assertEquals(401,call("PUT",path,"{\"cards\":[\"client\"]}",login("customer@example.org")).statusCode());
    }
}

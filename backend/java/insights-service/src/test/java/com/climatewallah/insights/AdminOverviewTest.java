package com.climatewallah.insights;

import com.climatewallah.insights.AdminOverview.Admin;
import com.mongodb.client.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("notification-preview")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class AdminOverviewTest {
    static final String SUFFIX="o"+UUID.randomUUID().toString().substring(0,8);
    static final Set<String> ALL=Set.of("energy","certification","checklists","billing","people","audit");
    static volatile Document principal;
    static volatile int status=200;
    static final HttpServer identity=start();

    static HttpServer start() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/overview/authorize",exchange->{
                assertEquals("/api/admin/overview",exchange.getRequestHeaders().getFirst("X-CW-Route"));
                byte[] bytes=principal.toJson().getBytes();
                exchange.sendResponseHeaders(status,bytes.length);
                try (var out=exchange.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            return server;
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    @DynamicPropertySource static void config(DynamicPropertyRegistry props) {
        props.add("cw.views.identity-port",()->identity.getAddress().getPort());
        props.add("cw.views.database",()->"cw_views_preview_"+SUFFIX);
        props.add("cw.views.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @AfterAll static void stop() { identity.stop(0); }
    @LocalServerPort int port;
    @Autowired MongoClient mongo;
    @Autowired AdminOverview service;

    MongoCollection<Document> rows(String owner,String name) {
        return mongo.getDatabase("cw_"+owner+"_preview_"+SUFFIX).getCollection(name);
    }

    @AfterEach void clean() {
        for (String owner:List.of("cert","energy","pay","identity")) mongo.getDatabase("cw_"+owner+"_preview_"+SUFFIX).drop();
        status=200;
    }

    static Document project(String id,String state,String created,String updated) {
        return new Document("id",id).append("name",id).append("status",state).append("created_at",created).append("updated_at",updated)
                .append("client_id","private-owner");
    }

    static long[] series(Document result,String key) { return (long[])result.get("series",Map.class).get(key); }

    @Test void dailyWindowsFollowIndiaMidnightAndKeepZeroBuckets() {
        // 00:30 on 1 January in India is still 31 December in UTC.
        var now=Instant.parse("2025-12-31T19:00:00Z");
        rows("cert","certification_projects").insertMany(List.of(
                project("today","draft","2025-12-31T18:30:00+00:00","2025-12-31T18:30:00+00:00"),
                project("yesterday","forwarded","2025-12-31T18:29:59.999999+00:00","2025-12-31T18:29:59+00:00"),
                project("first","certified","2025-12-18T18:30:00Z","2025-12-19"),
                project("early","certified","2025-12-18T18:29:59+00:00","2025-12-18"),
                project("removed","deleted","2025-12-31T18:45:00+00:00","2025-12-31T18:45:00+00:00"),
                project("showcase","submitted","2025-12-31T18:45:00+00:00","2025-12-31T18:45:00+00:00").append("is_demo",true)));
        rows("energy","energy_audits").insertOne(project("audit","forwarded","2025-12-31T18:40:00+00:00","2025-12-31T18:40:00+00:00"));
        var result=service.overview(new Admin(ALL,List.of()),"7",now);
        var days=result.getList("days",String.class);
        assertEquals(14,days.size());
        assertEquals("2025-12-19",days.getFirst());
        assertEquals("2026-01-01",days.getLast());
        assertEquals("2025-12-31T19:00:00.000000+00:00",result.get("updated"));
        var total=series(result,"total");
        assertEquals(2,total[13]);
        assertEquals(1,total[12]);
        assertEquals(1,total[0]);
        assertEquals(4,Arrays.stream(total).sum());
        // Forwarded means pending for certification and active for energy.
        assertEquals(1,Arrays.stream(series(result,"pending")).sum());
        assertEquals(2,Arrays.stream(series(result,"active")).sum());
        assertEquals(1,Arrays.stream(series(result,"completed")).sum());
        assertEquals(List.of("total","active","pending","completed"),result.get("cards"));
        assertEquals(List.of("total","active","pending","completed","revenue","client","reviewer","auditor"),
                List.copyOf(result.get("series",Map.class).keySet()));
        assertEquals(List.of("yesterday"),result.getList("queue",Document.class).stream().map(r->r.get("id")).toList());
        assertEquals(List.of("audit","today","yesterday","first","early"),result.getList("recent",Document.class).stream().map(r->r.get("id")).toList());
        assertEquals(Set.of("id","name","status","created_at","updated_at","module"),result.getList("recent",Document.class).getFirst().keySet());
    }

    @Test void monthlyRevenueIsNetPaiseFromLiveSettledOrders() {
        var now=Instant.parse("2026-02-28T18:45:00Z");
        var paid=new Document("status","paid").append("currency","INR").append("amount_paise",2_000_000_000).append("paid_at","2026-02-28T18:30:00+00:00");
        rows("pay","payment_orders").insertMany(List.of(new Document(paid),new Document(paid).append("refunded_paise",1),
                new Document(paid).append("amount_paise",500).append("paid_at","2026-02-28T18:29:59+00:00"),
                new Document(paid).append("payment_mode","test"),new Document(paid).append("is_demo",true),
                new Document(paid).append("currency","USD"),new Document(paid).append("status","created"),
                new Document(paid).append("paid_at","2024-03-31T18:29:59+00:00")));
        var result=service.overview(new Admin(Set.of("billing"),List.of("revenue","total")),"12m",now);
        assertEquals(24,result.getList("days",String.class).size());
        assertEquals("2024-04-01",result.getList("days",String.class).getFirst());
        assertEquals("2026-03-01",result.getList("days",String.class).getLast());
        assertEquals(3_999_999_999L,series(result,"revenue")[23]);
        assertEquals(500,series(result,"revenue")[22]);
        assertEquals(4_000_000_499L,Arrays.stream(series(result,"revenue")).sum());
        assertEquals(List.of("revenue"),result.get("cards"));
        assertEquals(Set.of("revenue"),result.get("series",Map.class).keySet());
        assertEquals(List.of(),result.get("queue"));
    }

    @Test void listsAreLimitedAndScopedToGrantedModules() {
        for (int i=0;i<10;i++) {
            rows("cert","certification_projects").insertOne(project("c"+i,"submitted","2026-01-01","2026-01-0"+i));
            rows("energy","energy_audits").insertOne(project("e"+i,"submitted","2026-01-01","2026-01-0"+i));
        }
        rows("identity","users").insertMany(List.of(new Document("role","client").append("created_at","2026-01-10T00:00:00+00:00"),
                new Document("role","admin").append("created_at","2026-01-10T00:00:00+00:00")));
        var now=Instant.parse("2026-01-10T06:00:00Z");
        var both=service.overview(new Admin(ALL,List.of()),"30",now);
        assertEquals(8,both.getList("queue",Document.class).size());
        assertEquals(List.of("c9","e9","c8","e8"),both.getList("recent",Document.class).subList(0,4).stream().map(r->r.get("id")).toList());
        var energy=service.overview(new Admin(Set.of("energy"),List.of("client","pending")),"30",now);
        assertEquals(60,energy.getList("days",String.class).size());
        assertEquals(List.of("pending"),energy.get("cards"));
        assertTrue(energy.getList("queue",Document.class).stream().allMatch(r->"energy".equals(r.get("module"))));
        var people=service.overview(new Admin(Set.of("people"),List.of()),"7",now);
        assertEquals(1,series(people,"client")[13]);
        assertEquals(List.of("client","reviewer","auditor"),people.get("cards"));
        assertEquals(List.of(),service.overview(new Admin(Set.of("audit"),List.of("total")),"7",now).get("cards"));
    }

    @Test void httpContractIsPrivateAndValidatesPeriod() throws Exception {
        principal=new Document("id","root").append("modules",List.copyOf(ALL)).append("cards",List.of("revenue"));
        assertEquals(401,call("",null).statusCode());
        var response=call("","enabled");
        assertEquals(200,response.statusCode(),response.body());
        assertEquals("private, no-store",response.headers().firstValue("Cache-Control").orElseThrow());
        var body=Document.parse(response.body());
        assertEquals(Set.of("series","days","updated","cards","queue","recent"),body.keySet());
        assertEquals(60,body.getList("days",String.class).size());
        assertEquals(24,Document.parse(call("?period=12m","enabled").body()).getList("days",String.class).size());
        for (String invalid:List.of("90","12M","")) assertEquals(422,call("?period="+invalid,"enabled").statusCode(),invalid);
        status=401;
        assertEquals(401,call("","enabled").statusCode());
    }

    HttpResponse<String> call(String query,String token) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/admin/overview"+query));
        if (token!=null) request.header("Cookie","access_token="+token);
        return HttpClient.newHttpClient().send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    @Test void windowQueriesUseIndexes() {
        var rows=rows("cert","certification_projects");
        rows.createIndex(new Document("created_at",1));
        var bulk=new ArrayList<Document>();
        for (int i=0;i<500;i++) bulk.add(project("p"+i,"draft",LocalDate.of(2024,1,1).plusDays(i).toString(),"2026"));
        rows.insertMany(bulk);
        var plan=rows.find(new Document("created_at",new Document("$gte",AdminOverview.midnight(LocalDate.of(2025,5,1)))))
                .explain(com.mongodb.ExplainVerbosity.EXECUTION_STATS);
        assertTrue(plan.toJson().contains("IXSCAN"));
        assertTrue(plan.get("executionStats",Document.class).getInteger("totalDocsExamined")<50);
    }
}

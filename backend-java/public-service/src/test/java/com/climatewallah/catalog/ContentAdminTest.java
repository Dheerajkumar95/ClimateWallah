package com.climatewallah.catalog;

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
@ActiveProfiles({"rehearsal","content-preview"})
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class ContentAdminTest {
    static final String NAME="cw_public_preview_t"+UUID.randomUUID().toString().substring(0,8);
    @DynamicPropertySource static void config(DynamicPropertyRegistry props) {
        props.add("cw.catalog.identity-port",()->identity.getAddress().getPort());
        props.add("cw.catalog.database",()->NAME);
        // The mail server is stopped on purpose. Delivery is covered by the browser comparison.
        props.add("EMAIL_ENABLED",()->"true");
        props.add("SMTP_HOST",()->"127.0.0.1");
        props.add("SMTP_PORT",()->"1");
        props.add("SMTP_USERNAME",()->"desk@example.org");
        props.add("SMTP_PASSWORD",()->"synthetic");
        props.add("CW_MAIL_PREVIEW_RECIPIENT",()->"desk@example.org");
        props.add("FRONTEND_URL",()->"https://example.org");
        props.add("cw.reminders.first",()->"PT24H");
        props.add("cw.catalog.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    final HttpClient http=HttpClient.newHttpClient();


    static final com.sun.net.httpserver.HttpServer identity = startIdentity();

    static com.sun.net.httpserver.HttpServer startIdentity() {
        try {
            var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/content/authorize", exchange -> {
                var headers = exchange.getRequestHeaders();
                boolean ok = "Bearer enabled".equals(headers.getFirst("Authorization"))
                        && ("write=false".equals(exchange.getRequestURI().getQuery())
                        || ("csrf_token=test".equals(headers.getFirst("Cookie"))
                        && "test".equals(headers.getFirst("X-CSRF-Token"))));
                byte[] bytes = new Document("email","editor@example.test").toJson().getBytes();
                exchange.sendResponseHeaders(ok ? 200 : 403,bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            return server;
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    @AfterAll static void stop() { identity.stop(0); }
    @AfterEach void cleanup() {
        assertEquals(NAME,db.getName());
        for (var name : db.listCollectionNames()) db.getCollection(name).deleteMany(new Document());
    }

    HttpResponse<String> call(String method,String path,String body,String token,boolean csrf) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Content-Type","application/json").header("X-Role","admin")
                .method(method,HttpRequest.BodyPublishers.ofString(body));
        if (token!=null) req.header("Cookie","access_token="+token+"; csrf_token=test");
        if (csrf) req.header("X-CSRF-Token","test");
        return http.send(req.build(),HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> edit(String method,String path,String data) throws Exception {
        return call(method,"admin/"+path,data,"enabled",true);
    }

    @Test void contentRoundTrip() throws Exception {
        assertEquals(401,call("GET","admin/services","",null,false).statusCode());
        assertEquals(403,call("GET","admin/services","","client",false).statusCode());
        assertEquals(403,call("POST","admin/services","{}","enabled",false).statusCode());
        for (String name : ContentAdmin.COLLECTIONS) assertEquals(200,edit("GET",name,"").statusCode(),name);
        String data = new Document("title","Green Works").append("active",true).append("id","fake").toJson();
        var first = Document.parse(edit("POST","services",data).body());
        assertEquals("editor@example.test",first.get("created_by"));
        assertNotEquals("fake",first.get("id"));
        assertEquals("green-works-2",Document.parse(edit("POST","services",data).body()).get("slug"));
        var path = "services/"+first.get("id");
        assertEquals(200,edit("GET",path,"").statusCode());
        assertEquals(200,edit("PUT",path,new Document("title","Plan").toJson()).statusCode());
        assertTrue(edit("GET","services?search=Plan","").body().contains("Plan"));
        assertEquals(200,edit("PATCH","services/reorder/apply",new Document("ids",List.of(first.get("id"))).toJson()).statusCode());
        assertEquals(400,edit("PATCH","users/reorder/apply","{}").statusCode());
        assertEquals(200,edit("DELETE",path,"").statusCode());
        assertEquals(404,edit("GET",path,"").statusCode());
        assertEquals(200,edit("PUT","about",data).statusCode());
        assertTrue(edit("GET","about","").body().contains("Green Works"));
    }

    @Test void staffAreSeparateFromInvites() throws Exception {
        var staff = new Document("name","Member").append("active",true);
        assertEquals(200,edit("POST","team_members",staff.toJson()).statusCode());
        staff.append("email","private@example.test");
        assertEquals(400,edit("POST","team_members",staff.toJson()).statusCode());
        db.getCollection("team_members").insertOne(staff);
        assertEquals(1,db.getCollection("public_staff").countDocuments());
        for (var page : List.of("home","team")) {
            var result = call("GET","public/"+page,"",null,false);
            assertEquals(200,result.statusCode());
            assertTrue(result.body().contains("Member"));
            assertFalse(result.body().contains("@"));
        }
    }

    @Test void outreachFiltersAndWriteScopes() throws Exception {
        for (String name : List.of("leads","bookings","enquiries")) {
            var rows = db.getCollection(name);
            rows.insertMany(List.of(new Document("id","a").append("name","Ada").append("source","web").append("status","New"),
                    new Document("id","b").append("name","Bina").append("source","email").append("status","Read")));
            assertEquals(401,call("GET","admin/"+name,"",null,false).statusCode());
            assertEquals(422,edit("GET",name+"?page=0","").statusCode());
            var page = Document.parse(edit("GET",name+"?search=ada&status=New","").body());
            assertEquals(1,page.getInteger("total"));
            assertFalse(page.toJson().contains("Bina"));
            if ("leads".equals(name)) assertEquals(List.of("email","web"),page.get("sources"));
            String path = name+"/a";
            String change = new Document("status","Closed").toJson();
            assertEquals(403,call("PATCH","admin/"+path,change,"enabled",false).statusCode());
            assertEquals(400,edit("PATCH",path,new Document("id","b").toJson()).statusCode());
            assertEquals("Closed",Document.parse(edit("PATCH",path,change).body()).getString("status"));
            assertEquals(200,edit("DELETE",path,"").statusCode());
            assertEquals(404,edit("PATCH",path,change).statusCode());
            assertEquals(1L,rows.countDocuments());
        }
        for (String name : List.of("assessment-results","certification-results"))
            assertEquals(0,Document.parse(edit("GET",name,"").body()).getInteger("total"));
    }


    @Test void greenhouseCalculationsRetainSourceAndRestrictHistory() throws Exception {
        var base="tools/ghg/";
        var factors=Document.parse(call("GET",base+"factors","",null,false).body());
        assertEquals(3,factors.getList("scopes",Document.class).size());
        var input=new Document("email","User@Example.com").append("entries",new Document("diesel_l",1)
                .append("electricity_india_kwh","100").append("water_supply_m3",2).append("unknown",1000)
                .append("paper_t","NaN").append("waste_landfill_t",-10));
        var result=call("POST",base+"calculate",input.toJson(),null,false);
        assertEquals(200,result.statusCode(),result.body());
        var saved=Document.parse(result.body());
        assertEquals(73.866,saved.getDouble("total_kg"),1e-9);
        assertEquals(0.0739,saved.getDouble("total_t"),1e-9);
        assertEquals("user@example.com",saved.getString("email"));
        assertEquals(factors.get("source"),saved.get("source"));
        var history=base+"admin/calculations";
        assertEquals(401,call("GET",history,"",null,false).statusCode());
        assertEquals(422,call("GET",history+"?page=0","","enabled",false).statusCode());
        var list=Document.parse(call("GET",history,"","enabled",false).body());
        assertEquals(1,list.get("total"));
        var first=list.getList("items",Document.class).getFirst();
        assertEquals(saved.get("id"),first.get("id"));
        assertFalse(first.containsKey("_id"));
    }


    @Test void adminDashboardExportsAndLegalPagesAreGuarded() throws Exception {
        db.getCollection("enquiries").insertOne(new Document("id","q").append("status","New")
                .append("name","A, B").append("message","=SUM(1,2)").append("internal","do-not-export"));
        db.getCollection("resources").insertOne(new Document("title","Energy").append("download_count",5));
        db.getCollection("team_members").insertOne(new Document("id","invite"));
        db.getCollection("legal_pages").insertOne(new Document("slug","terms").append("title","Terms"));
        for (String route:List.of("dashboard","leads/export","enquiries/export","enquiries/q","legal","capability-profile"))
            assertEquals(401,call("GET","admin/"+route,"",null,false).statusCode());
        var dashboard=Document.parse(edit("GET","dashboard","").body());
        assertEquals(1,dashboard.get("new_enquiries"));
        assertEquals(0,dashboard.get("total_team"));
        assertEquals(5,dashboard.get("resource_downloads"));
        assertEquals("Read",Document.parse(edit("GET","enquiries/q","").body()).get("status"));
        assertEquals(404,edit("GET","enquiries/unknown","").statusCode());
        var export=edit("GET","enquiries/export","");
        assertEquals(200,export.statusCode());
        assertTrue(export.body().contains("'=SUM(1,2)"),export.body());
        assertTrue(export.body().contains("\"A, B\""));
        assertFalse(export.body().contains("do-not-export"));
        var update=new Document("title","New terms").append("slug","other").toJson();
        assertEquals(403,call("PUT","admin/legal/terms",update,"enabled",false).statusCode());
        assertEquals("terms",Document.parse(edit("PUT","legal/terms",update).body()).get("slug"));
        assertTrue(edit("GET","legal","").body().contains("New terms"));
        assertEquals(422,edit("PUT","legal/terms",new Document("title.value","hidden").toJson()).statusCode());
    }

    @Test void discoveryUsesOnlyPublishedSlugs() throws Exception {
        db.getCollection("blog_posts").insertMany(List.of(
                new Document("id","published-id").append("slug","public story").append("status","published"),
                new Document("id","draft-id").append("slug","secret").append("status","draft")));
        var sitemap=call("GET","sitemap.xml","",null,false);
        assertEquals(200,sitemap.statusCode());
        assertTrue(sitemap.body().contains("/blog/public%20story"));
        assertFalse(sitemap.body().contains("secret"));
        assertTrue(call("GET","robots.txt","",null,false).body().contains("Disallow: /admin"));
    }


    @Test void publicIntakeCreatesBoundedLeadsAndBlocksDuplicates() throws Exception {
        var contact=new Document("name","Client").append("email","Test@Example.com").append("message","Need an audit");
        String path="public/enquiries";
        assertEquals(422,call("POST",path,"{}",null,false).statusCode());
        assertEquals(200,call("POST",path,contact.toJson(),null,false).statusCode());
        assertEquals(400,call("POST",path,contact.toJson(),null,false).statusCode());
        for (int i=1;i<=3;i++) {
            contact.put("message","Audit request "+i);
            assertEquals(i==3?429:200,call("POST",path,contact.toJson(),null,false).statusCode());
        }
        assertEquals(200,call("POST","public/bookings",contact.toJson(),null,false).statusCode());
        var mail=db.getCollection("outgoing_mail").find(new Document("desk",true)).into(new java.util.ArrayList<>());
        assertEquals(4,mail.size());
        assertEquals(1,mail.stream().filter(row->"New RES enquiry: New Discovery Call Booking".equals(row.get("subject"))).count());
        assertEquals(3,mail.stream().filter(row->"New RES enquiry: Client".equals(row.get("subject"))).count());
        assertTrue(mail.stream().allMatch(row->row.getString("text").contains("Email: test@example.com")));
        assertEquals(4,db.getCollection("leads").countDocuments(new Document("email","test@example.com")));
        db.getCollection("resources").insertOne(new Document("id","file").append("require_lead",true)
                .append("status","published").append("file_url","/docs/guide.pdf"));
        assertEquals(404,call("POST","public/resources/other/download","{}",null,false).statusCode());
        var file=call("POST","public/resources/file/download",contact.toJson(),null,false);
        assertEquals("/docs/guide.pdf",Document.parse(file.body()).get("url"));
        assertEquals(5,db.getCollection("leads").countDocuments());
        assertEquals(1,db.getCollection("resources").find().first().get("download_count"));
    }

    @Test void finderRanksActiveRulesAndQuizUsesServerSideWeights() throws Exception {
        var contact=new Document("name","Client").append("email","a@example.com");
        db.getCollection("certification_rules").insertOne(new Document("id","rule").append("active",true)
                .append("framework","IGBC").append("building_types",List.of("Office")).append("priorities",List.of("Water")));
        var finder=new Document(contact).append("building_type","Office").append("desired_outcome","igbc")
                .append("priorities",List.of("Water","Water"));
        var result=call("POST","public/certification-finder",finder.toJson(),null,false);
        assertEquals(200,result.statusCode(),result.body());
        assertEquals(5,Document.parse(result.body()).getList("suggestions",Document.class).getFirst().get("score"));
        for (int i=1;i<=2;i++) db.getCollection("assessment_questions").insertOne(new Document("id","q"+i)
                .append("active",true).append("category","Energy Management").append("weight",i)
                .append("options",List.of(new Document("score",0),new Document("score",4))));
        contact.append("answers",new Document("q1",1).append("q2",0)).append("overall_score",100);
        var score=call("POST","public/assessment",contact.toJson(),null,false);
        assertEquals(200,score.statusCode(),score.body());
        assertEquals(33,Document.parse(score.body()).get("overall_score"));
        assertTrue(score.body().contains("Audit & Energy"));
        assertFalse(score.body().contains("a@example.com"));
        assertEquals(2,db.getCollection("leads").countDocuments());
    }


    private HttpResponse<String> media(String path,String filename,String type,byte[] bytes,boolean csrf) throws Exception {
        var body=new java.io.ByteArrayOutputStream();
        body.write(("--cw-media\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+filename+"\"\r\nContent-Type: "+type+"\r\n\r\n").getBytes());
        body.write(bytes);
        body.write("\r\n--cw-media--\r\n".getBytes());
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/admin/"+path))
                .header("Content-Type","multipart/form-data; boundary=cw-media")
                .header("Cookie","access_token=enabled; csrf_token=test")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        if (csrf) req.header("X-CSRF-Token","test");
        return http.send(req.build(),HttpResponse.BodyHandlers.ofString());
    }

    @Autowired com.mongodb.client.MongoClient storageClient;

    @Test void openToolsLimitTextAndRequestsPerVisitor() throws Exception {
        var form=new Document("name","Client").append("email","a@example.com").append("answers",new Document());
        java.util.function.BiFunction<Document,String,Integer> send=(body,visitor) -> {
            var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/public/assessment")).header("Content-Type","application/json")
                    .header("X-Forwarded-For","198.51.100."+(int)(Math.random()*250)+", "+visitor).POST(HttpRequest.BodyPublishers.ofString(body.toJson())).build();
            try { return http.send(req,HttpResponse.BodyHandlers.discarding()).statusCode(); }
            catch (Exception e) { throw new IllegalStateException(e); }
        };
        assertEquals(422,send.apply(new Document(form).append("company","x".repeat(1001)),"203.0.113.1"));
        assertEquals(413,send.apply(new Document(form).append("company","x".repeat(300_000)),"203.0.113.1"));
        for (int i=0;i<30;i++) assertEquals(200,send.apply(form,"203.0.113.2"));
        assertEquals(429,send.apply(form,"203.0.113.2"));
        assertEquals(200,send.apply(form,"203.0.113.3"));
        assertEquals(31,db.getCollection("assessment_results").countDocuments());
    }

    @Test void mediaRoundTripChecksHeadersAndRetiresOldCapability() throws Exception {
        var storage=storageClient.getDatabase(NAME.replace("cw_public_","cw_docs_"));
        try {
            var png=new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8,8,2),"png",png);
            assertEquals(403,media("uploads","photo.png","image/png",png.toByteArray(),false).statusCode());
            assertEquals(400,media("uploads","photo.png","image/png","invalid".getBytes(),true).statusCode());
            var upload=media("uploads","photo.png","image/png",png.toByteArray(),true);
            assertEquals(200,upload.statusCode(),upload.body());
            var image=Document.parse(upload.body());
            var path="uploads/images/"+image.getString("filename");
            var result=call("GET",path,"",null,false);
            assertEquals(200,result.statusCode());
            assertEquals("sandbox",result.headers().firstValue("Content-Security-Policy").orElse(""));
            assertEquals("nosniff",result.headers().firstValue("X-Content-Type-Options").orElse(""));
            assertEquals(401,call("GET","admin/uploads","",null,false).statusCode());
            assertTrue(edit("GET","uploads","").body().contains(image.getString("filename")));
            assertEquals(200,edit("DELETE","uploads/"+image.getString("id"),"").statusCode());
            assertEquals(404,call("GET",path,"",null,false).statusCode());
            var pdf="%PDF-1.7\nfixture\n%%EOF".getBytes();
            var old=Document.parse(media("capability-profile","one.pdf","application/pdf",pdf,true).body());
            var next=Document.parse(media("capability-profile","two.pdf","application/pdf",pdf,true).body());
            assertEquals(404,call("GET","uploads/documents/"+old.get("filename"),"",null,false).statusCode());
            assertEquals(200,call("GET","uploads/documents/"+next.get("filename"),"",null,false).statusCode());
            assertTrue(edit("GET","capability-profile","").body().contains("two.pdf"));
            assertEquals(200,media("uploads/document","extra.pdf","application/pdf",pdf,true).statusCode());
            assertEquals(404,call("GET","uploads/payment/"+next.get("filename"),"",null,false).statusCode());
        } finally {
            for (String collection:List.of("uploads_fs.files","uploads_fs.chunks")) storage.getCollection(collection).deleteMany(new Document());
        }
    }

}

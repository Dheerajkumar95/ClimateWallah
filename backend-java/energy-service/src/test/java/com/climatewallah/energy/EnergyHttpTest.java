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
        props.add("cw.energy.pay-database",()->NAME.replace("cw_energy_preview_","cw_pay_preview_"));
        props.add("cw.energy.database",()->NAME);
        // The mail server is stopped on purpose. Delivery is covered by the browser comparison.
        props.add("EMAIL_ENABLED",()->"true");
        props.add("SMTP_HOST",()->"127.0.0.1");
        props.add("SMTP_PORT",()->"1");
        props.add("SMTP_USERNAME",()->"desk@example.org");
        props.add("SMTP_PASSWORD",()->"synthetic");
        props.add("CW_MAIL_PREVIEW_RECIPIENT",()->"auditor@example.org,one@example.org");
        props.add("FRONTEND_URL",()->"https://example.org");
        props.add("cw.reminders.first",()->"PT24H");
        props.add("cw.energy.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    @Autowired EnergyActivity activity;
    @Autowired com.mongodb.client.MongoClient client;

    com.mongodb.client.MongoCollection<Document> notices() {
        return client.getDatabase(NAME.replace("cw_energy_preview_","cw_views_preview_")).getCollection("notifications");
    }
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
            server.createContext("/internal/credentials/authorize", exchange -> {
                String token=exchange.getRequestHeaders().getFirst("Authorization");
                boolean ok=Set.of("Bearer auditor","Bearer admin","Bearer other").contains(token);
                String who=token.substring(7);
                byte[] bytes=new Document("id",who).append("role",who.equals("admin")?"admin":"auditor")
                        .append("email_verified",true).append("auditor_status","pending").toJson().getBytes();
                exchange.sendResponseHeaders(ok?200:403,bytes.length);
                try (var out=exchange.getResponseBody()) { out.write(bytes); }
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
        notices().deleteMany(new Document());
        directory().deleteMany(new Document());
        billingConfig().deleteMany(new Document());
        members().deleteMany(new Document());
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


    private void assigned() {
        db.getCollection("energy_audits").insertOne(new Document("id","a").append("client_id","one")
                .append("auditor_id","auditor").append("status","assigned"));
    }

    private HttpResponse<String> send(String path,String who,Document body) throws Exception {
        return call("POST","audits/a/"+path,body.toJson(),who,true);
    }

    @Test void informationRequestLifecycle() throws Exception {
        assigned();
        var start="review/start";
        assertEquals(403,send(start,"enabled",new Document()).statusCode());
        assertEquals(200,send(start,"auditor",new Document()).statusCode());
        assertEquals(409,send(start,"auditor",new Document()).statusCode());
        var request=new Document("months",List.of("2025-12","2025-12")).append("reason","Provide readings");
        var result=send("requests","auditor",request);
        assertEquals(200,result.statusCode(),result.body());
        String path="requests/"+Document.parse(result.body()).getString("id");
        var response=new Document("message","Meter readings uploaded");
        assertEquals(404,send(path+"/respond","other",response).statusCode());
        assertEquals(200,send(path+"/respond","enabled",response).statusCode());
        assertEquals(403,send(path+"/resolve","enabled",response).statusCode());
        assertEquals(200,send(path+"/resolve","auditor",response).statusCode());
        assertEquals(409,send(path+"/respond","enabled",response).statusCode());
        assertEquals(409,send(path+"/resolve","auditor",response).statusCode());
        assertEquals(3,notices().countDocuments(new Document("user_id","one")));
        assertEquals(1,notices().countDocuments(new Document("user_id","auditor")));
        assertEquals(4,db.getCollection("energy_events").countDocuments());
    }

    @Test void visitLifecycle() throws Exception {
        assigned();
        var slots=new Document("purpose","Check equipment").append("slots",List.of("2024-01-01T01:00:00"));
        assertEquals(400,send("visits","auditor",slots).statusCode());
        slots.put("slots",List.of("2099-04-01T08:00:00+05:30","2099-04-01T02:30:00Z"));
        assertEquals(200,send("visits","auditor",slots).statusCode());
        var visits=db.getCollection("energy_visits");
        var item=visits.find().first();
        String path="visits/"+item.getString("id");
        assertEquals(List.of("2099-04-01T02:30:00+00:00"),item.get("slots"));
        var choice=new Document("slot","2099-04-01T02:30:00+00:00");
        assertEquals(200,send(path+"/accept","enabled",choice).statusCode());
        assertEquals(409,send(path+"/accept","enabled",choice).statusCode());
        var notes=new Document("reason","Meter checked");
        assertEquals(409,send(path+"/complete","auditor",notes).statusCode());
        visits.updateOne(new Document("id",item.get("id")),new Document("$set",new Document("selected","2020-01-01T12:00:00Z")));
        assertEquals(200,send(path+"/complete","auditor",notes).statusCode());
        assertEquals(409,send(path+"/cancel","enabled",notes).statusCode());
        assertEquals(409,send(path+"/complete","auditor",notes).statusCode());
        visits.insertOne(new Document("audit_id","a").append("id","cancel").append("status","proposed"));
        assertEquals(200,send("visits/cancel/cancel","enabled",notes).statusCode());
    }

    @Test void replayDoesNotDuplicateOrResetReadState() {
        var row=new Document("id","a").append("client_id","one");
        var actor=new EnergyWorkspace.Actor("two","auditor","Tester",null);
        var event=EnergyActivity.event(row,actor,"test",new Document(),"Test notice");
        var rows=db.getCollection("energy_audits");
        rows.insertOne(row.append("pendingActivity",List.of(event)));
        activity.replay();
        notices().updateOne(new Document("id",event.get("id")),new Document("$set",new Document("read",true)));
        rows.updateOne(new Document("id","a"),new Document("$push",new Document("pendingActivity",event)));
        activity.replay();
        assertEquals(1,notices().countDocuments());
        assertTrue(notices().find().first().getBoolean("read"));
        assertEquals(1,db.getCollection("energy_events").countDocuments());
        assertEquals(List.of(),rows.find().first().get("pendingActivity"));
    }

    @Test void consumptionExcludesUnconfirmedAndPrivateData() throws Exception {
        var row=post("drafts",new Document("start","2026-01"));
        String path="audits/"+row.getString("id");
        for (var month : List.of("2026-01","2026-02")) db.getCollection("energy_bills").insertOne(
                new Document("audit_id",row.get("id")).append("month",month).append("confirmed",month.endsWith("01"))
                        .append("data",new Document("kwh",month.endsWith("01") ? 234 : 987).append("account","Private")));
        var result=call("GET",path+"/v1/monthly-consumption","","enabled",false);
        assertEquals(200,result.statusCode());
        assertFalse(result.body().contains("Private"));
        var months=Document.parse(result.body()).getList("months",Document.class);
        assertEquals(12,months.size());
        assertEquals(234,months.getFirst().get("kwh"));
        assertNull(months.get(1).get("kwh"));
        assertTrue(call("GET",path+"/generation-status","","enabled",false).body().contains("idle"));
    }


    private com.mongodb.client.MongoCollection<Document> members() {
        return client.getDatabase(NAME.replace("cw_energy_preview_","cw_identity_preview_")).getCollection("team_members");
    }

    private HttpResponse<String> access(String who,int version,String action) throws Exception {
        var data=new Document("action",action).append("version",version);
        if (action.equals("assign") || action.equals("remove")) data.append("ids",List.of("other")).append("chat",true);
        return call("PUT","audits/a/access",data.toJson(),who,true);
    }

    private void seedTeam() {
        assigned();
        members().insertOne(new Document("uid","other").append("owner","one").append("id","member")
                .append("name","Teammate").append("status","active").append("private","internal-only"));
    }

    @Test void invitationLifecycle() throws Exception {
        seedTeam();
        var directory=call("GET","audits/a/access","","enabled",false);
        assertEquals(200,directory.statusCode(),directory.body());
        assertFalse(directory.body().contains("internal-only"));
        assertEquals(12,Document.parse(directory.body()).getList("sections",Document.class).size());
        assertEquals(404,call("GET","audits/a/access","","other",false).statusCode());
        var invited=access("enabled",0,"assign");
        assertEquals(200,invited.statusCode(),invited.body());
        assertEquals(409,access("enabled",0,"assign").statusCode());
        assertTrue(call("GET","shared","","other",false).body().contains("pending"));
        assertEquals(200,access("other",1,"accept").statusCode());
        assertEquals(409,access("other",2,"accept").statusCode());
        assertEquals(200,access("enabled",2,"assign").statusCode());
        assertTrue(call("GET","shared","","other",false).body().contains("\"pending\":false"));
        assertEquals(2,notices().countDocuments(new Document("user_id","other")));
        members().updateOne(new Document("uid","other"),new Document("$set",new Document("status","blocked")));
        assertEquals("[]",call("GET","shared","","other",false).body());
        assertEquals(200,access("enabled",3,"remove").statusCode());
        assertEquals(200,access("enabled",4,"auditor").statusCode());
    }

    @Test void expiredInvitationAndInvalidRights() throws Exception {
        seedTeam();
        var bad=new Document("version",0).append("action","assign").append("level","custom").append("ids",List.of("other"))
                .append("sections",new Document("remove_documents","edit"));
        assertEquals(422,call("PUT","audits/a/access",bad.toJson(),"enabled",true).statusCode());
        assertEquals(200,access("enabled",0,"assign").statusCode());
        db.getCollection("energy_audits").updateOne(new Document("id","a"),
                new Document("$set",new Document("audit_members.0.expires","2020-01-01T00:00:00Z")));
        assertEquals(409,access("other",1,"accept").statusCode());
        assertEquals("[]",call("GET","shared","","other",false).body());
        assertEquals(200,access("enabled",1,"assign").statusCode());
        assertEquals(200,access("other",2,"decline").statusCode());
    }

    @Test void templateAndSchema() throws Exception {
        var schema=call("GET","form-schema","","enabled",false);
        assertEquals(200,schema.statusCode());
        assertEquals(12,Document.parse(schema.body()).getList("sections",Document.class).size());
        var response=call("GET","template","","enabled",false);
        assertEquals(200,response.statusCode());
        assertTrue(response.body().startsWith("PK"));
        assertEquals(401,call("GET","template","",null,false).statusCode());
    }


    private HttpResponse<String> multipart(String path,String who,String filename,String content) throws Exception {
        return multipart("POST",path,who,filename,content);
    }

    private HttpResponse<String> multipart(String verb,String path,String who,String filename,String content) throws Exception {
        var body="--cw-test\r\nContent-Disposition: form-data; name=\"label\"\r\n\r\nFloor plan\r\n"
                +"--cw-test\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+filename+"\"\r\n"
                +"Content-Type: application/octet-stream\r\n\r\n"+content+"\r\n--cw-test--\r\n";
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/energy/"+path))
                .header("Content-Type","multipart/form-data; boundary=cw-test")
                .header("X-CSRF-Token","test").header("Cookie","access_token="+who+"; csrf_token=test")
                .method(verb,HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(req,HttpResponse.BodyHandlers.ofString());
    }

    @Test void gridFsIsolationAndRemoval() throws Exception {
        seedTeam();
        String path="audits/a/documents";
        String pdf="%PDF-1.7\nExample\n%%EOF";
        assertEquals(400,multipart(path,"enabled","invalid.pdf","not a PDF").statusCode());
        assertEquals(403,multipart(path,"auditor","plan.pdf",pdf).statusCode());
        var result=multipart(path,"enabled","plan.pdf",pdf);
        assertEquals(200,result.statusCode(),result.body());
        assertFalse(result.body().contains("file_id"));
        String file=path+"/"+Document.parse(result.body()).get("id");
        assertEquals(404,call("GET",file+"/file","","other",false).statusCode());
        assertEquals(pdf,call("GET",file+"/file","","auditor",false).body());
        assertEquals(200,access("enabled",0,"assign").statusCode());
        assertEquals(403,call("GET",file+"/file","","other",false).statusCode());
        assertEquals(200,access("other",1,"accept").statusCode());
        assertEquals(pdf,call("GET",file+"/file","","other",false).body());
        assertEquals(403,call("DELETE",file,"","other",true).statusCode());
        assertEquals(403,call("DELETE",file,"","enabled",false).statusCode());
        assertEquals(200,call("DELETE",file,"","enabled",true).statusCode());
        assertEquals(404,call("GET",file+"/file","","enabled",false).statusCode());
        assertEquals(0,db.getCollection("energy_files.files").countDocuments());
        assertEquals(0,db.getCollection("energy_files.chunks").countDocuments());
    }


    @Test void separateChannelsReceiptsAndMeetingLocks() throws Exception {
        seedTeam();
        String base="audits/a/room";
        var sent=send("messages","enabled",new Document("text","Hello"));
        assertEquals(200,sent.statusCode(),sent.body());
        String mid=Document.parse(sent.body()).getString("id");
        assertEquals(404,call("GET",base+"/feed","","other",false).statusCode());
        var feed=call("GET",base+"/feed","","auditor",false);
        assertEquals(200,feed.statusCode(),feed.body());
        var result=Document.parse(feed.body());
        assertEquals(List.of("Message"),result.get("unread"));
        var receipt=new Document("ids",List.of(mid)).append("seen",true).toJson();
        assertEquals(200,call("PUT",base+"/receipts",receipt,"auditor",true).statusCode());
        assertEquals(List.of(),Document.parse(call("GET",base+"/feed","","auditor",false).body()).get("unread"));
        assertEquals(200,access("enabled",0,"assign").statusCode());
        assertEquals(200,access("other",1,"accept").statusCode());
        assertTrue(call("GET",base,"","other",false).body().contains("\"locked\":true"));
        assertEquals(403,send("messages","other",new Document("text","Read only")).statusCode());
        for (String due : List.of("2099-01-01T09:00:00Z","2020-01-01T09:00:00Z")) {
            var meeting=call("POST",base+"/messages?kind=Meeting&body=Planning&due="+due,"","enabled",true);
            assertEquals(200,meeting.statusCode(),meeting.body());
            String task=base+"/tasks/"+Document.parse(meeting.body()).getString("id");
            boolean future=due.startsWith("2099");
            assertEquals(future?409:200,call("PUT",task+"?done=true","","auditor",true).statusCode());
            assertEquals(409,call("PUT",task+"?done=false","","auditor",true).statusCode());
        }
        var chat=Document.parse(call("GET",base+"/feed","","enabled",false).body());
        assertEquals(1,chat.getList("rows",Document.class).size());
        assertFalse(chat.toJson().contains("Planning"));
        assertTrue(call("GET",base+"/feed?kind=Meeting","","enabled",false).body().contains("Planning"));
        var history=Document.parse(call("GET",base+"/activity","","other",false).body());
        assertEquals(3,history.getList("items",Document.class).size());
        members().deleteMany(new Document());
        assertEquals(404,call("GET",base,"","other",false).statusCode());
    }

    @Test void chatAttachmentIsScoped() throws Exception {
        assigned();
        String base="audits/a/room/messages";
        var sent=multipart(base,"enabled","readings.csv","kwh,10");
        assertEquals(200,sent.statusCode(),sent.body());
        String path=base+"/"+Document.parse(sent.body()).getString("id");
        assertEquals("kwh,10",call("GET",path+"/file","","auditor",false).body());
        assertEquals(404,call("GET",path+"/file","","other",false).statusCode());
        assertEquals(422,call("GET",path+"/preview","","enabled",false).statusCode());
        assertEquals(422,multipart(base,"enabled","invalid.pdf","bad").statusCode());
        assertFalse(call("GET","audits/a/room/feed","","enabled",false).body().contains("file_id"));
    }


    @Test void billRevisionAndReplacement() throws Exception {
        var audit=post("drafts",new Document("start","2026-01"));
        String base="audits/"+audit.get("id")+"/bills";
        String path=base+"?month=2026-01";
        String pdf="%PDF-1.7\nfirst\n%%EOF";
        assertEquals(404,multipart(path,"other","meter.pdf",pdf).statusCode());
        var text=multipart(path,"enabled","meter.pdf","plain text");
        assertEquals(400,text.statusCode());
        assertEquals("Only PDF files supported",Document.parse(text.body()).get("detail"));
        assertEquals(400,multipart(base+"?month=2024-01","enabled","meter.pdf",pdf).statusCode());
        var response=multipart(path,"enabled","meter.pdf",pdf);
        assertEquals(200,response.statusCode(),response.body());
        var bill=Document.parse(response.body());
        assertFalse(bill.getBoolean("confirmed"));
        assertFalse(bill.containsKey("file_id"));
        assertEquals(409,multipart(path,"enabled","meter.pdf",pdf).statusCode());
        String item=base+"/"+bill.get("id");
        var data=new Document("month","2026-01").append("provider","Grid").append("kwh",0).append("payable",0);
        var change=new Document("data",data).append("revision",0).append("sha256",bill.get("sha256"));
        assertEquals(400,call("PUT",item,change.toJson(),"enabled",true).statusCode());
        data.put("account","one");
        assertEquals(200,call("PUT",item,change.toJson(),"enabled",true).statusCode());
        assertEquals(409,call("PUT",item,change.toJson(),"enabled",true).statusCode());
        assertEquals(pdf,call("GET",item+"/file","","enabled",false).body());
        assertEquals(409,multipart("PUT",item+"/file","enabled","meter.pdf",pdf).statusCode());
        var replacement=multipart("PUT",item+"/file","enabled","new.pdf",pdf.replace("first","second"));
        assertEquals(200,replacement.statusCode(),replacement.body());
        var latest=Document.parse(replacement.body());
        assertFalse(latest.getBoolean("confirmed"));
        assertEquals(2,latest.get("revision"));
        assertFalse(latest.containsKey("replacement_history"));
        change.put("revision",2);
        assertEquals(409,call("PUT",item,change.toJson(),"enabled",true).statusCode());
        assertEquals(2,db.getCollection("energy_files.files").countDocuments());
        var saved=db.getCollection("energy_audits").find(new Document("id",audit.get("id"))).first();
        assertTrue(saved.getBoolean("bill_period_locked"));
        assertEquals(3,saved.get("input_revision"));
    }


    @Test void portfolioDeletionRequiresCurrentUnpaidDraft() throws Exception {
        var orders=client.getDatabase(NAME.replace("cw_energy_preview_","cw_pay_preview_")).getCollection("payment_orders");
        var audit=post("drafts",new Document());
        var id=audit.getString("id");
        String path="audits/"+id;
        String confirm=new Document("confirmation","DELETE").toJson();
        assertEquals("[]",call("GET","audits","","other",false).body());
        assertTrue(call("GET","audits","","enabled",false).body().contains("\"can_delete\":true"));
        assertEquals(422,call("DELETE",path,"{}","enabled",true).statusCode());
        assertEquals(404,call("DELETE",path,confirm,"other",true).statusCode());
        orders.insertOne(new Document("project_id",id).append("status","paid"));
        assertEquals(409,call("DELETE",path,confirm,"enabled",true).statusCode());
        assertTrue(call("GET","audits","","enabled",false).body().contains("\"can_delete\":false"));
        orders.deleteMany(new Document("project_id",id));
        var audits=db.getCollection("energy_audits");
        audits.updateOne(new Document("id",id),new Document("$set",new Document("analysis_generation.state","generating")));
        assertEquals(409,call("DELETE",path,confirm,"enabled",true).statusCode());
        audits.updateOne(new Document("id",id),new Document("$unset",new Document("analysis_generation",1)));
        assertEquals(200,call("DELETE",path,confirm,"enabled",true).statusCode());
        assertEquals("[]",call("GET","audits","","enabled",false).body());
        assertEquals("deleted",audits.find(new Document("id",id)).first().get("status"));
    }

    @Test void adminDirectoryExcludesPrivateFields() throws Exception {
        var users=client.getDatabase(NAME.replace("cw_energy_preview_","cw_identity_preview_")).getCollection("users");
        assigned();
        users.insertOne(new Document("role","auditor").append("id","auditor").append("password_hash","private")
                .append("payout_profile",new Document("account","private")));
        try {
            assertEquals(403,call("GET","auditors","","enabled",false).statusCode());
            var result=call("GET","auditors","","admin",false);
            assertEquals(200,result.statusCode(),result.body());
            assertFalse(result.body().contains("private"));
            assertTrue(result.body().contains("\"active_assignments\":1"));
        } finally { users.deleteMany(new Document("id","auditor")); }
    }


    @Test void credentialDocumentsRemainPrivate() throws Exception {
        String path="auditor/credentials";
        String pdf="%PDF-1.7\nCredential\n%%EOF";
        assertEquals(403,call("GET",path,"","enabled",false).statusCode());
        var response=multipart(path+"?kind=qualification","auditor","credential.pdf",pdf);
        assertEquals(200,response.statusCode(),response.body());
        var id=Document.parse(response.body()).getString("id");
        assertFalse(call("GET",path,"","auditor",false).body().contains("file_id"));
        String list="auditors/auditor/credentials";
        assertEquals(403,call("GET",list,"","auditor",false).statusCode());
        assertTrue(call("GET",list,"","admin",false).body().contains(id));
        assertEquals(403,call("GET",list+"/"+id,"","other",false).statusCode());
        assertEquals(pdf,call("GET",list+"/"+id,"","admin",false).body());
        assertEquals(pdf,call("GET",list+"/"+id,"","auditor",false).body());
    }


    private int signReview(String who,boolean attest) throws Exception {
        var png=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3,3,1),"png",png);
        var body=new java.io.ByteArrayOutputStream();
        for (var field:java.util.List.of("signature","seal")) {
            body.write(("--cw-test\r\nContent-Disposition: form-data; name=\""+field+"\"; filename=\"test.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes());
            body.write(png.toByteArray());
            body.write("\r\n".getBytes());
        }
        body.write("--cw-test--\r\n".getBytes());
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/energy/audits/a/professional-reviews/r/sign?attested="+attest))
                .header("Content-Type","multipart/form-data; boundary=cw-test")
                .header("X-CSRF-Token","test").header("Cookie","access_token="+who+"; csrf_token=test")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return http.send(req,HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    @Test void professionalReviewIsScopedAndCannotBeSignedOrRevokedTwice() throws Exception {
        assigned();
        var records=db.getCollection("energy_reviews");
        records.insertOne(new Document("id","r").append("audit_id","a").append("status","issued")
                .append("auditor_id","auditor").append("analysis","sensitive"));
        records.insertOne(new Document("id","pending-id").append("audit_id","a").append("status","pending"));
        assertEquals(403,signReview("enabled",true));
        assertEquals(400,signReview("auditor",false));
        assertEquals(200,signReview("auditor",true));
        assertEquals(409,signReview("auditor",true));
        var list=call("GET","audits/a/professional-reviews","","enabled",false);
        assertEquals(200,list.statusCode());
        assertTrue(list.body().contains("signed_at"));
        assertFalse(list.body().matches("(?s).*(signature_images|sensitive|pending-id).*"));
        var reason=new Document("reason","Correction required");
        String path="professional-reviews/r/revoke";
        assertEquals(403,send(path,"auditor",reason).statusCode());
        checkPdf("audits/a/professional-reviews/r/pdf","Professional Review Record");
        assertEquals(200,send(path,"admin",reason).statusCode());
        assertEquals(410,call("GET","audits/a/professional-reviews/r/pdf","","enabled",false).statusCode());
        assertEquals(409,send(path,"admin",reason).statusCode());
    }


    @Test void tariffPeriodsAreInclusiveAndAdminOnly() throws Exception {
        var rule=new Document("provider","Utility").append("tariff","Office").append("unit","kW")
                .append("start","2025-01").append("end","2025-04").append("floor",0.9).append("rate",42).append("source","Published order");
        assertEquals(403,call("POST","tariffs",rule.toJson(),"auditor",true).statusCode());
        assertEquals(200,call("POST","tariffs",rule.toJson(),"admin",true).statusCode());
        rule.append("start","2025-04").append("provider","UTILITY").append("end","2025-06");
        assertEquals(409,call("POST","tariffs",rule.toJson(),"admin",true).statusCode());
        assertEquals(200,call("POST","tariffs",rule.append("start","2025-05").toJson(),"admin",true).statusCode());
        assertEquals(400,call("POST","tariffs",rule.append("start","2025-07").toJson(),"admin",true).statusCode());
        assertEquals(2,db.getCollection("energy_tariffs").countDocuments());
    }

    @Test void onlyOwnerMayChangeLegacyWorkbookInputsAndReopenReview() throws Exception {
        assigned();
        var audits=db.getCollection("energy_audits");
        var key=new Document("id","a");
        var cells=java.util.List.of(new Document("cell","A1").append("input",false),
                new Document("cell","A2").append("input",true).append("template_value",true));
        audits.updateOne(key,new Document("$set",new Document("status","completed")
                .append("workbook",new Document("Energy",java.util.List.of(cells)))));
        var patch=new Document("sheet","Energy").append("cell","A1").append("value",123);
        var path="audits/a/workbook";
        assertEquals(400,call("PATCH",path,patch.toJson(),"enabled",true).statusCode());
        patch.put("cell","A2");
        assertEquals(404,call("PATCH",path,patch.toJson(),"other",true).statusCode());
        assertEquals(403,call("PATCH",path,patch.toJson(),"auditor",true).statusCode());
        assertEquals(200,call("PATCH",path,patch.toJson(),"enabled",true).statusCode());
        var saved=audits.find(key).first();
        assertEquals("under_review",saved.get("status"));
        assertEquals(1,saved.get("input_revision"));
        assertEquals(true,saved.get("report_inputs_changed"));
        var row=(java.util.List<?>)saved.get("workbook",Document.class).getList("Energy",java.util.List.class).getFirst();
        assertEquals(123d,((Document)row.get(1)).get("value"));
        assertEquals(false,((Document)row.get(1)).get("template_value"));
        audits.updateOne(key,new Document("$set",new Document("workflow_version",2)));
        assertEquals(409,call("PATCH",path,patch.toJson(),"enabled",true).statusCode());
    }


    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_AI",matches="true")
    void reportUsesTwelveConfirmedBillsAndDetectsChanges() throws Exception {
        var audit=post("audits",new Document("name","HQ").append("city","Delhi").append("start","2026-01").append("area",240));
        var id=audit.getString("id");
        var path="audits/"+id+"/analysis";
        assertEquals("not_generated",Document.parse(call("GET",path,"","enabled",false).body()).get("status"));
        assertEquals(404,call("GET",path,"","other",false).statusCode());
        assertEquals(403,call("POST",path+"/generate","{}","admin",true).statusCode());
        assertEquals(422,call("POST",path+"/generate",new Document("headroom_fraction",0).toJson(),"enabled",true).statusCode());
        assertEquals(409,call("POST",path+"/generate","{}","enabled",true).statusCode());
        var bills=db.getCollection("energy_bills");
        for (String month:EnergyInput.months("2026-01")) {
            var data=new Document("month",month).append("account","123").append("provider","Example")
                    .append("kwh",120).append("payable",800).append("meter","A").append("pf",0.88);
            bills.insertOne(new Document("id",java.util.UUID.randomUUID().toString()).append("audit_id",id)
                    .append("month",month).append("confirmed",true).append("data",data));
        }
        checkPdf("audits/"+id+"/report","Preliminary Energy Assessment");
        var report=post(path+"/generate",new Document());
        checkPdf(path+"/pdf","Energy and cost summary");
        assertEquals("ready",report.get("status"));
        assertFalse(report.containsKey("input_fingerprint"));
        assertEquals(1440,((Number)report.get("summary",Document.class).get("total_kwh")).intValue());
        assertEquals("ready",Document.parse(call("GET",path,"","enabled",false).body()).get("status"));
        bills.updateOne(new Document("audit_id",id),new Document("$set",new Document("data.kwh",130)));
        assertEquals("stale",Document.parse(call("GET",path,"","enabled",false).body()).get("status"));
        assertEquals(409,call("GET",path+"/pdf","","enabled",false).statusCode());
        assertEquals(409,call("GET","audits/"+id+"/report","","enabled",false).statusCode());
        var lease=new Document("state","generating").append("started_at",java.time.Instant.now().toString());
        db.getCollection("energy_audits").updateOne(new Document("id",id),new Document("$set",new Document("analysis_generation",lease)));
        assertEquals(409,call("POST",path+"/generate","{}","enabled",true).statusCode());
        assertEquals(1,db.getCollection("energy_ai_reports").countDocuments(new Document("audit_id",id)));
    }


    @Test void workbookImportAndExportKeepTypedInputsAndDoNotExecuteText() throws Exception {
        assigned();
        byte[] template;
        try (var in=getClass().getResourceAsStream("/template.xlsx")) { template=in.readAllBytes(); }
        var body=new java.io.ByteArrayOutputStream();
        body.write("--cw-xlsx\r\nContent-Disposition: form-data; name=\"file\"; filename=\"template.xlsx\"\r\nContent-Type: application/octet-stream\r\n\r\n".getBytes());
        body.write(template);
        body.write("\r\n--cw-xlsx--\r\n".getBytes());
        var path="audits/a/workbook";
        var url="http://127.0.0.1:"+port+"/api/energy/"+path;
        var req=HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type","multipart/form-data; boundary=cw-xlsx")
                .header("X-CSRF-Token","test").header("Cookie","access_token=enabled; csrf_token=test")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        assertEquals(400,multipart(path,"enabled","bad.xlsx","broken").statusCode());
        var response=http.send(req,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode(),response.body());
        assertEquals(12,Document.parse(response.body()).get("sheets"));
        var patch=new Document("sheet","1_Project_Site").append("cell","D6").append("value","=1+2");
        assertEquals(200,call("PATCH",path,patch.toJson(),"enabled",true).statusCode());
        assertEquals(404,call("GET",path+"/export","","other",false).statusCode());
        var download=HttpRequest.newBuilder(URI.create(url+"/export")).header("Cookie","access_token=auditor").GET().build();
        var result=http.send(download,HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200,result.statusCode());
        try (var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(result.body()))) {
            var item=book.getSheet("1_Project_Site").getRow(5).getCell(3);
            assertEquals(org.apache.poi.ss.usermodel.CellType.STRING,item.getCellType());
            assertEquals("=1+2",item.getStringCellValue());
        }
        db.getCollection("energy_audits").updateOne(new Document("id","a"),new Document("$set",new Document("workflow_version",2)));
        assertEquals(409,http.send(req,HttpResponse.BodyHandlers.ofString()).statusCode());
    }


    private void checkPdf(String path,String title) throws Exception {
        assertEquals(404,call("GET",path,"","other",false).statusCode());
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/energy/"+path))
                .header("Cookie","access_token=enabled").GET().build();
        var result=http.send(request,HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200,result.statusCode());
        assertEquals("no-store",result.headers().firstValue("Cache-Control").orElse(""));
        try (var pdf=org.apache.pdfbox.Loader.loadPDF(result.body())) {
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf).contains(title));
        }
    }

    @Test void mixedAccountsCannotProduceAggregates() {
        var a=new Document("month","2025-01").append("account","a").append("kwh",12).append("payable",200);
        var b=new Document("month","2025-02").append("account","b").append("kwh",10).append("payable",210);
        var summary=EnergyAnalysis.summary(List.of(a,b),List.of("2025-01","2025-02"),11);
        assertEquals(false,summary.get("complete"));
        for (var field:List.of("total_kwh","total_payable","epi_screening")) assertNull(summary.get(field));
        b.put("account","a");
        assertEquals(2d,EnergyAnalysis.summary(List.of(a,b),List.of("2025-01","2025-02"),11).get("epi_screening"));
    }


    @Test void typedFormsAreVersionedAndBillValuesStayAuthoritative() throws Exception {
        var audit=post("drafts",new Document("start","2026-01"));
        var path="audits/"+audit.getString("id")+"/form";
        var project=path+"/1_Project_Site";
        var raw=new Document("D6","New HQ").append("D39",250).append("D40",50).append("D42",200);
        var payload=new Document("revision",0).append("cells",raw);
        assertEquals(404,call("GET",path,"","other",false).statusCode());
        var saved=call("PUT",project,payload.toJson(),"enabled",true);
        assertEquals(200,saved.statusCode(),saved.body());
        var form=Document.parse(saved.body());
        assertEquals(1,form.get("revision"));
        var computed=form.get("calculated",Document.class).get("1_Project_Site",Document.class);
        assertEquals(300d,((Number)computed.get("D41")).doubleValue());
        assertEquals(0.8,((Number)computed.get("D44")).doubleValue());
        assertEquals(409,call("PUT",project,payload.toJson(),"enabled",true).statusCode());
        payload.put("revision",1);
        raw.put("D42",300);
        assertEquals(400,call("PUT",project,payload.toJson(),"enabled",true).statusCode());
        payload.put("cells",new Document("C5",999));
        assertEquals(400,call("PUT",path+"/11_Energy_Bills",payload.toJson(),"enabled",true).statusCode());
        payload.put("cells",new Document());
        payload.put("complete",true);
        assertEquals(409,call("PUT",path+"/11_Energy_Bills",payload.toJson(),"enabled",true).statusCode());
        assertEquals(400,call("PUT",project,payload.toJson(),"enabled",true).statusCode());
        payload.put("complete",false);
        payload.put("start","2025-05");
        db.getCollection("energy_audits").updateOne(new Document("id",audit.get("id")),new Document("$set",new Document("bill_period_locked",true)));
        assertEquals(409,call("PUT",project,payload.toJson(),"enabled",true).statusCode());
        assertEquals(1,Document.parse(call("GET",path,"","enabled",false).body()).get("revision"));
    }

    @Test void mixedSectionPermissionsFilterFormAndCalculatedValues() throws Exception {
        seedTeam();
        var member=new Document("uid","other").append("team_id","member").append("accepted",true)
                .append("sections",new Document("8_Lighting","edit").append("7_HVAC","view"));
        db.getCollection("energy_audits").updateOne(new Document("id","a"),new Document("$set",
                new Document("status","draft").append("audit_members",List.of(member)).append("name","Private site")));
        var path="audits/a/form";
        var response=call("GET",path,"","other",false);
        assertEquals(200,response.statusCode(),response.body());
        assertFalse(response.body().contains("Private site"));
        var detail=Document.parse(call("GET","audits/a","","other",false).body());
        assertTrue(detail.containsKey("shared_access"));
        for (var hidden:List.of("bills","documents","audit_members","timeline","report","form","workbook"))
            assertFalse(detail.containsKey(hidden));
        assertEquals(Set.of("8_Lighting","7_HVAC"),Document.parse(response.body()).get("calculated",Document.class).keySet());
        var data=new Document("revision",0).append("notes","Lighting survey");
        assertEquals(403,call("PUT",path+"/7_HVAC",data.toJson(),"other",true).statusCode());
        assertEquals(403,call("PUT",path+"/1_Project_Site",data.toJson(),"other",true).statusCode());
        assertEquals(200,call("PUT",path+"/8_Lighting",data.toJson(),"other",true).statusCode());
    }


    @Test void detailSeparatesMeetingsAndVerifiesDemandAgainstOneRuleOnly() throws Exception {
        assigned();
        db.getCollection("energy_audits").updateOne(new Document("id","a"),new Document("$set",
                new Document("expected",List.of("2025-01")).append("assignment_history",List.of("admin-only"))));
        var messages=db.getCollection("energy_messages");
        messages.insertOne(new Document("id","msg").append("kind","Message").append("text","hello").append("audit_id","a"));
        messages.insertOne(new Document("id","visit").append("kind","Meeting").append("text","meeting-only").append("audit_id","a"));
        var rule=new Document("id","rule").append("provider","Utility").append("tariff","Office").append("unit","kVA")
                .append("approved",true).append("floor",0.9).append("rate",100).append("start","2024-01").append("end","2025-01");
        db.getCollection("energy_tariffs").insertOne(new Document(rule));
        var data=new Document("month","2025-01").append("provider","UTILITY").append("tariff","Office")
                .append("demand_unit","kVA").append("contract_demand",100).append("recorded_demand",50)
                .append("demand_charge",9000).append("kwh",300);
        db.getCollection("energy_bills").insertOne(new Document("id","bill-id").append("month","2025-01").append("audit_id","a")
                .append("data",data).append("confirmed",true).append("file_id","private-file"));
        var response=call("GET","audits/a","","enabled",false);
        assertEquals(200,response.statusCode(),response.body());
        assertTrue(response.body().contains("hello"));
        for (var hidden:List.of("meeting-only","private-file","admin-only","pendingActivity")) assertFalse(response.body().contains(hidden));
        var detail=Document.parse(response.body());
        var check=detail.getList("bills",Document.class).getFirst().get("demand_verification",Document.class);
        assertEquals("matched",check.get("status"));
        assertEquals(9000d,((Number)check.get("expected")).doubleValue());
        assertEquals("unverified",Savings.verification(data,List.of(rule,rule)).get("status"));
        assertFalse(Document.parse(call("GET","audits/a?include_messages=false","","auditor",false).body()).containsKey("messages"));
        assertEquals(404,call("GET","audits/a","","other",false).statusCode());
    }

    private com.mongodb.client.MongoCollection<Document> directory() {
        return client.getDatabase(NAME.replace("cw_energy_preview_","cw_identity_preview_")).getCollection("users");
    }

    private com.mongodb.client.MongoCollection<Document> billingConfig() {
        return client.getDatabase(NAME.replace("cw_energy_preview_","cw_pay_preview_")).getCollection("marketplace_settings");
    }

    private void previewTeam() {
        billingConfig().insertOne(new Document("id","billing").append("paid_mode",false));
        for (String id:List.of("auditor","second")) directory().insertOne(new Document("id",id).append("role","auditor")
                .append("name",id).append("active",true).append("credential","Verified").append("auditor_status","approved"));
    }

    @Test void auditorAdministrationRequiresAdminAndCredential() throws Exception {
        var body=new Document("name","Test Auditor").append("email","tester@example.org")
                .append("qualification","Energy").append("credential","Verified").toJson();
        assertEquals(403,call("POST","auditors",body,"enabled",true).statusCode());
        var response=call("POST","auditors",body,"admin",true);
        assertEquals(200,response.statusCode(),response.body());
        assertFalse(response.body().contains("password_hash"));
        assertEquals(409,call("POST","auditors",body,"admin",true).statusCode());
        String base="auditors/"+Document.parse(response.body()).getString("id");
        assertEquals(200,call("POST",base+"/approve","{}","admin",true).statusCode());
        var decision=new Document("status","suspended").append("reason","Credentials expired");
        assertEquals(200,call("POST",base+"/decision",decision.toJson(),"admin",true).statusCode());
        assertEquals("suspended",directory().find(new Document("email","tester@example.org")).first().get("auditor_status"));
    }

    @Test void expertHandoffResetsGrantAndRevokesFormerAccess() throws Exception {
        previewTeam();
        var path="audits/"+post("audits",new Document("name","HQ").append("city","Delhi").append("start","2026-01")).getString("id");
        var request=new Document("action","request_expert").append("confirmed",true);
        assertEquals(200,call("PUT",path+"/draft-work",request.toJson(),"enabled",true).statusCode());
        assertEquals(409,call("POST",path+"/submit","{}","enabled",true).statusCode());
        var assign=new Document("auditor_id","auditor");
        assertEquals(200,call("POST",path+"/assign",assign.toJson(),"admin",true).statusCode());
        assertEquals(0,db.getCollection("outgoing_mail").countDocuments(new Document("subject","ClimateWallah: New audit assigned")),"a draft is announced in the application only");
        assertEquals(403,call("POST",path+"/submit","{}","auditor",true).statusCode());
        var grant=new Document("action","allow_submit").append("assignment_version",1);
        assertEquals(200,call("PUT",path+"/draft-work",grant.toJson(),"enabled",true).statusCode());
        assign.append("previous_id","auditor").append("assignment_version",1).append("auditor_id","second")
                .append("confirmed",true).append("reason","Scheduling conflict");
        assertEquals(200,call("POST",path+"/assign",assign.toJson(),"admin",true).statusCode());
        assertEquals(404,call("POST",path+"/submit","{}","auditor",true).statusCode());
        assertEquals(409,call("PUT",path+"/draft-work",grant.toJson(),"enabled",true).statusCode());
        assertEquals(false,db.getCollection("energy_audits").find().first().get("draft_submit"));
        assertEquals(200,call("POST",path+"/submit","{}","enabled",true).statusCode());
        assertEquals(409,call("POST",path+"/submit","{}","enabled",true).statusCode());
    }

    @Test void formalAssignmentIsAlsoMailed() throws Exception {
        previewTeam();
        directory().updateMany(new Document(),new Document("$set",new Document("email","auditor@example.org")));
        directory().insertOne(new Document("id","one").append("email","one@example.org"));
        var path="audits/"+post("audits",new Document("name","HQ").append("city","Delhi").append("start","2026-01")).getString("id");
        assertEquals(200,call("POST",path+"/submit","{}","enabled",true).statusCode());
        assertEquals(200,call("POST",path+"/assign",new Document("auditor_id","auditor").toJson(),"admin",true).statusCode());
        var mail=db.getCollection("outgoing_mail");
        assertEquals("New audit assigned — sign in to view the audit.",mail.find(new Document("user_id","auditor")).first().get("text"));
        assertEquals("ClimateWallah: Energy auditor assigned",mail.find(new Document("user_id","one")).first().get("subject"));
        assertEquals(2,mail.countDocuments());
    }

    @Test void aiConfigurationAndImageRestrictions() throws Exception {
        assigned();
        assertEquals(403,call("GET","admin/ai-settings","","enabled",false).statusCode());
        assertEquals(403,call("POST","admin/ai-settings/test","{}","auditor",true).statusCode());
        assertEquals(400,call("PUT","admin/ai-settings","{}","admin",true).statusCode());
        String scan="audits/a/assets/scan";
        assertEquals(400,multipart(scan,"enabled","image.png","fake").statusCode());
        assertEquals(400,multipart(scan+"?consent=true","enabled","image.png","fake").statusCode());
        assertEquals(403,multipart(scan+"?consent=true","admin","image.png","fake").statusCode());
    }

    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_AI",matches="true")
    void reviewRequiresAttestationReconciledBillsAndClosedRequests() throws Exception {
        previewTeam();
        var id=post("audits",new Document("name","HQ").append("city","Delhi").append("start","2026-01")).getString("id");
        var path="audits/"+id+"/professional-review";
        db.getCollection("energy_audits").updateOne(new Document("id",id),new Document("$set",
                new Document("auditor_id","auditor").append("status","assigned")));
        var body=new Document("scope","Commercial facility").append("limitations","Site data only")
                .append("observations","Twelve months of verified readings.");
        assertEquals(400,call("POST",path,body.toJson(),"auditor",true).statusCode());
        body.append("attested",true);
        assertEquals(409,call("POST",path,body.toJson(),"auditor",true).statusCode());
        for (String month:EnergyInput.months("2026-01")) {
            var data=new Document("month",month).append("account","123").append("provider","Example")
                    .append("kwh",120).append("payable",800).append("meter","A");
            db.getCollection("energy_bills").insertOne(new Document("id",UUID.randomUUID().toString()).append("audit_id",id)
                    .append("month",month).append("confirmed",true).append("data",data));
        }
        var requests=db.getCollection("energy_requests");
        requests.insertOne(new Document("id","request").append("audit_id",id).append("status","open"));
        assertEquals(409,call("POST",path,body.toJson(),"auditor",true).statusCode());
        requests.updateOne(new Document("id","request"),new Document("$set",new Document("status","resolved")));
        var response=call("POST",path,body.toJson(),"auditor",true);
        assertEquals(200,response.statusCode(),response.body());
        assertEquals("issued",db.getCollection("energy_reviews").find().first().get("status"));
        assertEquals(409,call("POST",path,body.toJson(),"auditor",true).statusCode());
    }

    @Test void separateExpertAndStandardPricesAreEnforced() throws Exception {
        billingConfig().insertOne(new Document("id","billing").append("paid_mode",true)
                .append("energy_standard_paise",0).append("energy_expert_paise",5000));
        var path="audits/"+post("audits",new Document("name","HQ").append("city","Delhi").append("start","2026-01")).getString("id");
        var request=new Document("action","request_expert").append("confirmed",true);
        var refused=call("PUT",path+"/draft-work",request.toJson(),"enabled",true);
        assertEquals(402,refused.statusCode());
        var price=Document.parse(refused.body()).get("detail",Document.class);
        assertEquals("energy",price.get("product"));
        assertEquals("Energy audit - Expert assistance",price.get("label"));
        assertEquals(5900,((Number)price.get("total_paise")).intValue());
        assertEquals(200,call("POST",path+"/submit","{}","enabled",true).statusCode());
        assertEquals("submitted",db.getCollection("energy_audits").find().first().get("status"));
    }

    @Test void editedDocumentKeepsItsVersions() throws Exception {
        seedTeam();
        byte[] pdf;
        try (var doc=new org.apache.pdfbox.pdmodel.PDDocument();var out=new java.io.ByteArrayOutputStream()) {
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            doc.save(out,org.apache.pdfbox.pdfwriter.compress.CompressParameters.NO_COMPRESSION);
            pdf=out.toByteArray();
        }
        // The helper sends text, so the file must hold only plain letters.
        String text=new String(pdf,java.nio.charset.StandardCharsets.ISO_8859_1).replaceAll("[^\\x00-\\x7F]","x");
        var sent=multipart("audits/a/documents","enabled","plan.pdf",text);
        assertEquals(200,sent.statusCode(),sent.body());
        String path="audits/a/documents/"+Document.parse(sent.body()).get("id"),edit=path+"/edit";
        var steps=new Document("steps",List.of(new Document("action","delete").append("pages",List.of(1)))).toJson();
        assertEquals(403,call("POST",edit,steps,"auditor",true).statusCode());
        assertEquals(404,call("POST",edit,steps,"other",true).statusCode());
        assertEquals(403,call("POST",edit+"/plan","{\"instruction\":\"Remove page 1\"}","enabled",true).statusCode());
        assertEquals(503,call("POST",edit+"/plan","{\"instruction\":\"Remove page 1\",\"consent\":true}","enabled",true).statusCode());
        assertEquals(422,call("POST",edit,"{\"steps\":[]}","enabled",true).statusCode());
        var preview=call("POST",edit+"/preview",steps,"enabled",true);
        assertEquals(200,preview.statusCode(),preview.body());
        assertEquals(1,Document.parse(preview.body()).get("pages"));
        var saved=call("POST",edit,steps,"enabled",true);
        assertEquals(200,saved.statusCode(),saved.body());
        assertFalse(saved.body().contains("file_id"));
        var row=Document.parse(saved.body());
        assertEquals("plan (edited).pdf",row.get("filename"));
        assertEquals(List.of("Page 1: removed"),row.get("edited",Document.class).getList("changes",Document.class).getFirst().get("steps"));
        assertFalse(call("GET","audits/a","","auditor",false).body().contains("file_id"));
        assertEquals(text,call("GET",path+"/file?version=0","","auditor",false).body(),"the auditor can open the original");
        assertEquals(404,call("GET",path+"/file?version=1","","auditor",false).statusCode());
        assertEquals(404,call("GET",path+"/file?version=0","","other",false).statusCode());
        assertEquals(1,db.getCollection("energy_events").countDocuments(new Document("event","Supporting document edited")));
        assertEquals(200,call("POST",edit+"/restore","{}","enabled",true).statusCode());
        assertEquals(text,call("GET",path+"/file","","enabled",false).body());
        assertEquals(1,db.getCollection("energy_files.files").countDocuments());
        assertEquals(409,call("POST",edit+"/restore","{}","enabled",true).statusCode());
        assertEquals(200,call("POST",edit,steps,"enabled",true).statusCode());
        assertEquals(200,call("DELETE",path,"","enabled",true).statusCode());
        assertEquals(0,db.getCollection("energy_files.files").countDocuments());
    }
}

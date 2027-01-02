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
        // The mail server is stopped on purpose. Delivery is covered by the browser comparison.
        props.add("EMAIL_ENABLED",()->"true");
        props.add("SMTP_HOST",()->"127.0.0.1");
        props.add("SMTP_PORT",()->"1");
        props.add("SMTP_USERNAME",()->"desk@example.org");
        props.add("SMTP_PASSWORD",()->"synthetic");
        props.add("CW_MAIL_PREVIEW_RECIPIENT",()->"reviewer@example.org,client@example.org,other@example.org");
        props.add("FRONTEND_URL",()->"https://example.org");
        props.add("cw.reminders.first",()->"PT24H");
    }
    @AfterAll static void stop(){identity.stop(0);}
    @LocalServerPort int port;
    @Autowired ProjectStore store;
    @Autowired Invitations invitations;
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

    String simple() throws Exception {
        var credit=new Document("id","c").append("code","C").append("name","Credit").append("max_owner",100);
        var category=new Document("id","s").append("name","Section").append("criteria",List.of(credit))
                .append("max_points",new Document("owner",100));
        var tpl=new Document("categories",List.of(category)).append("total_max",new Document("owner",100));
        store.db.getCollection("certification_checklists").insertOne(new Document("certification_code","IGBC")
                .append("project_type","Commercial").append("status","published").append("published_template",tpl));
        var id=create().getString("id");
        var input=new Document("responses",new Document("c",new Document("claimed_points",70)));
        call("PUT","client/projects/"+id+"/responses","client",input.toJson(),200);
        store.users.insertOne(new Document("id","reviewer").append("name","Reviewer").append("role","reviewer").append("active",true).append("email","reviewer@example.org"));
        call("POST","client/projects/"+id+"/submit","client","{}",200);
        call("POST","client/projects/"+id+"/submit","client","{}",409);
        var assignment=new Document("reviewer_id","reviewer").append("project_id",id);
        call("POST","admin/portal/assign","admin",assignment.toJson(),200);
        call("POST","admin/portal/assign","admin",assignment.toJson(),409);
        assertEquals("You have been assigned to review HQ. Due date: not specified. Please sign in to begin the assessment.",
                letter("reviewer","New ClimateWallah review assignment").get("text"));
        assertNotNull(letter("client","Reviewer assigned to your ClimateWallah project"));
        assertEquals(2,store.db.getCollection("outgoing_mail").countDocuments());
        return id;
    }
    Document letter(String user,String subject) {
        return store.db.getCollection("outgoing_mail").find(new Document("user_id",user).append("subject",subject)).first();
    }
    String version(String id) {
        return store.projects.find(new Document("id",id)).first().getString("updated_at");
    }
    @Test void correctionAndFinalization() throws Exception {
        store.users.insertOne(new Document("id","client").append("email","client@example.org"));
        var id=simple();
        var review="reviewer/projects/"+id;
        var finalPath="admin/portal/projects/"+id+"/finalize";
        call("POST",review+"/forward","reviewer","{}",409);
        call("POST",finalPath,"admin","{}",409);
        var request=new Document("version",version(id)).append("action","request").append("feedback","Recheck");
        String path="collaboration/"+id+"/decision/c";
        call("POST",path,"reviewer",request.toJson(),200);
        call("POST",path,"reviewer",request.toJson(),409);
        var reply=new Document("response",new Document("claimed_points",65)).append("reply","Updated").append("version",version(id));
        call("POST","collaboration/"+id+"/correction/c","client",reply.toJson(),200);
        call("POST",review+"/forward","reviewer","{}",409);
        var partial=new Document("action","partial").append("points",60).append("feedback","Adjusted").append("version",version(id));
        call("POST",path,"reviewer",partial.toJson(),200);
        call("POST",review+"/forward","reviewer","{}",200);
        var decision=new Document("decision","certified").append("certificate",new Document("number","CW-TEST"));
        call("POST",finalPath,"admin",decision.toJson(),422);
        decision.put("final",new Document("c",new Document("final_points",60)));
        assertNull(letter("client","ClimateWallah project decision completed"),"a refused decision tells nobody");
        call("POST",finalPath,"admin",decision.toJson(),200);
        assertTrue(letter("client","ClimateWallah project decision completed").getString("text").startsWith("Your project HQ was approved in our internal assessment."));
        assertEquals("The project HQ you reviewed has been finalized as approved internally.",letter("reviewer","ClimateWallah review finalized").get("text"));
        call("POST",finalPath,"admin",decision.toJson(),409);
        var result=Document.parse(call("GET","client/projects/"+id,"client","",200).body());
        assertEquals("certified",result.get("status"));
        assertFalse(result.containsKey("reviewer_recommendations"));
        var pdf=download("uploads/certificates/"+id+"-certificate.pdf","client");
        assertEquals(200,pdf.statusCode());
        assertEquals("%PDF",new String(pdf.body(),0,4));
        assertEquals(404,download("uploads/certificates/"+id+"-certificate.pdf","other").statusCode());
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("name","किर्लोस्कर भवन").append("reviewer_comment","समीक्षा पूर्ण")));
        for(String kind:List.of("certificate","docket","review-report"))try(var file=org.apache.pdfbox.Loader.loadPDF(download("uploads/certificates/"+id+"-"+kind+".pdf","client").body())){
            var words=new StringBuilder();
            for(var page:file.getPages()){
                var spans=(org.apache.pdfbox.cos.COSDictionary)page.getResources().getCOSObject().getDictionaryObject(org.apache.pdfbox.cos.COSName.PROPERTIES);
                if(spans!=null)for(var key:spans.keySet())words.append(((org.apache.pdfbox.cos.COSDictionary)spans.getDictionaryObject(key)).getString(org.apache.pdfbox.cos.COSName.ACTUAL_TEXT)).append(' ');
            }
            assertTrue(words.toString().contains("किर्लोस्कर भवन"),kind+" "+words);
            assertEquals(kind.equals("review-report"),words.toString().contains("समीक्षा पूर्ण"),kind);
        }
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("name","HQ")).append("$unset",new Document("reviewer_comment","")));
        try(var report=org.apache.pdfbox.Loader.loadPDF(download("uploads/certificates/"+id+"-review-report.pdf","client").body())) {
            String text=new org.apache.pdfbox.text.PDFTextStripper().getText(report).replaceAll("\\s+"," ");
            for(String fact:List.of("Reviewer Reviewer","Client 65 / Reviewer 60 of 100 / Evidence None","Recommended score 60",
                    "No reviewer comments were recorded.","does not represent an external authority award."))
                assertTrue(text.contains(fact),fact+" is missing in "+text);
        }
        var zip=download("client/projects/"+id+"/handoff","client");
        assertEquals(200,zip.statusCode());
        assertEquals("PK",new String(zip.body(),0,2));
    }
    @Test void reviewerDirectoryAndAssignmentRevocation() throws Exception {
        var id=simple();
        call("GET","admin/portal/dashboard","client","",403);
        for (String path:List.of("dashboard","analytics","reviewers","reviewers/reviewer","certification-projects",
                "certification-projects/assignment/options","certification-projects/"+id))
            call("GET","admin/portal/"+path,"admin","",200);
        call("DELETE","admin/portal/reviewers/reviewer","admin","",409);
        call("POST","admin/portal/projects/"+id+"/unassign?assignment_version=1","admin","{}",200);
        call("GET","reviewer/projects/"+id,"reviewer","",404);
        call("DELETE","admin/portal/reviewers/reviewer","admin","",200);
    }
    /** More projects than one read holds. The order, the people and the points must stay the same as for a single project. */
    @Test void projectListReadsInParts() throws Exception {
        var id=simple();
        var projects=store.projects;
        var one=projects.find(new Document("id",id)).first();
        var more=new ArrayList<Document>();
        for (int n=0;n<ClientProjects.BATCH*2+5;n++) {
            var copy=new Document(one).append("id","copy"+n).append("name","Copy "+n).append("created_at","2020-01-01T00:%02d:%02d+00:00".formatted(n/60,n%60));
            copy.remove("_id");
            more.add(copy);
        }
        projects.insertMany(more);
        for (var view:Map.of("admin/portal/certification-projects","admin","reviewer/assignments","reviewer").entrySet()) {
            var rows=Document.parse("{rows:"+call("GET",view.getKey(),view.getValue(),"",200).body()+"}").getList("rows",Document.class);
            assertEquals(more.size()+1,rows.size());
            var single=rows.stream().filter(r -> id.equals(r.get("id"))).findFirst().orElseThrow();
            for (var row:rows) for (String same:List.of("client","claimed_total","total_max","band","expert_requested","draft_authorized"))
                assertEquals(single.get(same),row.get(same),same);
            assertFalse(rows.getFirst().containsKey("responses") || rows.getFirst().containsKey("template_snapshot"));
        }
        var names=Document.parse("{rows:"+call("GET","admin/portal/certification-projects","admin","",200).body()+"}").getList("rows",Document.class);
        assertEquals(List.of(id,"copy"+(more.size()-1),"copy"+(more.size()-2)),names.stream().limit(3).map(r -> r.get("id")).toList());
    }
    HttpResponse<byte[]> download(String path,String who) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Cookie","access_token="+who).GET().build();
        return http.send(req,HttpResponse.BodyHandlers.ofByteArray());
    }
    HttpResponse<String> upload(String id,String query) throws Exception {
        return photo("client/projects/"+id+"/files?criterion_id=gnb4-ssp-mr-1&"+query,"client");
    }
    HttpResponse<String> photo(String path,String who) throws Exception {
        var image=new java.awt.image.BufferedImage(8,6,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var out=new java.io.ByteArrayOutputStream();
        out.write("--cw\r\nContent-Disposition: form-data; name=\"file\"; filename=\"photo.png\"\r\nContent-Type: image/png\r\n\r\n".getBytes());
        javax.imageio.ImageIO.write(image,"png",out);
        out.write("\r\n--cw--\r\n".getBytes());
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Cookie","access_token="+who+"; csrf_token=test").header("X-CSRF-Token","test")
                .header("Content-Type","multipart/form-data; boundary=cw").POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        return http.send(req,HttpResponse.BodyHandlers.ofString());
    }
    @Test void stageIsolationMultipleFilesAndReplacement() throws Exception {
        var id=create().getString("id");
        assertEquals(422,upload(id,"stage=Precertification").statusCode());
        var sent=upload(id,"stage=Certification");
        assertEquals(200,sent.statusCode(),sent.body());
        var file=Document.parse(sent.body());
        var url=file.getString("url").substring(5);
        assertEquals(404,download(url,"other").statusCode());
        assertEquals(200,download(url,"client").statusCode());
        var preview="uploads/evidence/preview/"+id+"/evidence/"+file.get("id");
        assertEquals(200,download(preview,"client").statusCode());
        assertEquals(422,download(preview+"?page=2","client").statusCode());
        var extra=Document.parse(upload(id,"stage=Certification").body());
        var replacement=Document.parse(upload(id,"replace_id="+file.get("id")).body());
        assertEquals("Certification",replacement.get("stage"));
        assertEquals(404,download(url,"client").statusCode());
        assertEquals(200,download(extra.getString("url").substring(5),"client").statusCode());
        call("DELETE","client/projects/"+id+"/files/"+extra.get("id")+"?criterion_id=gnb4-ssp-mr-1","client","",200);
        assertEquals(404,download(extra.getString("url").substring(5),"client").statusCode());
        assertEquals(409,download("client/projects/"+id+"/handoff","client").statusCode());
    }

    @Test void bothStagesAskForTheirOwnDocuments() throws Exception {
        var data=new Document("name","HQ").append("project_type","Commercial").append("building_info",new Document("built_up_area",1000));
        for(var wrong:List.of(List.of(),List.of("Certification","Certification"),List.of("Other")))
            call("POST","client/projects","client",data.append("settings",new Document("stages",wrong)).toJson(),422);
        var both=List.of("Precertification","Certification");
        data.append("settings",new Document("stages",both).append("stage","Precertification"));
        String id=Document.parse(call("POST","client/projects","client",data.toJson(),200).body()).getString("id"),key="gnb4-ssp-mr-1";
        String base="client/projects/"+id+"/assessment",path="collaboration/"+id+"/",room=path+"contribute/file?key="+key;
        var info=Document.parse(call("GET",base,"client","",200).body());
        assertEquals(both,info.get("evidence_stages"));
        var section=Document.parse(call("GET",base+"/"+rows(info,"sections").getFirst().get("slug"),"client","",200).body());
        assertEquals(both,section.get("evidence_stages"));

        // A file for one stage leaves the same requirement open for the other stage.
        var early=Document.parse(upload(id,"stage=Precertification").body());
        call("PUT",base+"/"+rows(info,"sections").getFirst().get("slug"),"client",new Document("completed_categories",List.of())
                .append("responses",new Document(key,new Document("met",true))).toJson(),200);
        var p=store.projects.find(new Document("id",id)).first();
        String code=criteria(p).get(key).getString("code");
        assertEquals(both,stages(p));
        var open=missing(p,doc(p,"responses"),"claimed_points").stream().filter(x->x.startsWith(code+" ")||x.startsWith(code+":")).toList();
        assertFalse(open.isEmpty());
        assertTrue(open.stream().anyMatch(x->x.contains(" · Certification")),open.toString());
        var report=Document.parse(call("GET",path+"readiness","client","",200).body());
        assertEquals(both,report.get("evidence_stages"));

        // The project room takes the chosen stage, and refuses one that the project does not have.
        assertEquals(200,photo(room+"&stage=Certification","client").statusCode());
        assertEquals(200,photo(room,"client").statusCode());
        assertEquals(422,photo(room+"&stage=Other","client").statusCode());
        var late=rows(doc(store.projects.find(new Document("id",id)).first(),"evidence"),key).get(1);
        assertEquals("Certification",late.get("stage"));
        assertEquals(200,photo(room+"&replace_id="+late.get("id"),"client").statusCode());
        assertEquals(List.of("Precertification","Certification","Precertification"),
                rows(doc(store.projects.find(new Document("id",id)).first(),"evidence"),key).stream().map(f->f.get("stage")).toList());

        // Evidence of either stage can be reused here. A project with one stage is offered only its own.
        String single=create().getString("id");
        assertEquals(1,Document.parse("{rows:"+call("GET","collaboration/"+single+"/library","client","",200).body()+"}").getList("rows",Document.class).size());
        assertEquals(422,photo("collaboration/"+single+"/contribute/file?key="+key+"&stage=Precertification","client").statusCode());
        call("POST","collaboration/"+single+"/reuse/"+id+"/"+early.get("id"),"client","",404);
    }

    @Test void guidelinesOfAllUsualKindsAreStoredUnchanged() throws Exception {
        String path="admin/portal/checklist-guides";
        for(byte[] data:List.of(sheet(null,false),sheet(null,true),sheet("",false),sheet("secret",false))){
            var sent=pdfUpload(path,"मार्गदर्शिका v4.PDF",data);
            assertEquals(200,sent.statusCode(),sent.body());
            var read=download("checklist-guides/"+Document.parse(sent.body()).get("guide_id"),"admin");
            assertArrayEquals(data,read.body());
            assertEquals("application/pdf",read.headers().firstValue("Content-Type").orElseThrow());
        }
        assertEquals(422,pdfUpload(path,"guide.pdf","%PDF-1.7 broken".getBytes()).statusCode());
        assertEquals(422,pdfUpload(path,"guide.docx",sheet(null,false)).statusCode());
    }
    @Test void aTeamMemberKeepsTheGuidelineOfAnOlderChecklist() throws Exception {
        String id=create().getString("id"),guide=Document.parse(pdfUpload("admin/portal/checklist-guides").body()).getString("guide_id"),path="checklist-guides/"+guide;
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("template_snapshot.categories.0.criteria.0.guide_id",guide)));
        assertEquals(200,download(path,"client").statusCode());
        assertEquals(404,download(path,"other").statusCode());
        String team=teamInvite();
        call("POST",team+"accept","other","",200);
        call("PUT","collaboration/"+id+"/access","client",new Document("version",version(id)).append("assignments",List.of(new Document("uid","other").append("level","viewer"))).toJson(),200);
        assertEquals(404,download(path,"other").statusCode(),"not before the person accepts");
        call("POST","collaboration/"+id+"/accept","other","",200);
        assertEquals(200,download(path,"other").statusCode());
        call("POST",team+"block","client","",200);
        assertEquals(404,download(path,"other").statusCode());
    }
    @Test void publishedGuideReachesExistingProjectWithoutChangingScores() throws Exception {
        var project=create();
        String path="client/projects/"+project.getString("id")+"/template";
        var response=pdfUpload("admin/portal/checklist-guides");
        assertEquals(200,response.statusCode(),response.body());
        String guide=Document.parse(response.body()).getString("guide_id");
        String checklist="admin/portal/checklists/IGBC/Commercial";
        var payload=Document.parse(call("GET",checklist,"admin","",200).body());
        var tpl=doc(payload,"template");
        rows(rows(tpl,"categories").getFirst(),"criteria").getFirst().put("guide_id",guide);
        doc(tpl,"total_max").put("owner",90);
        call("PUT",checklist,"admin",payload.toJson(),200);
        assertEquals(404,download("checklist-guides/"+guide,"client").statusCode());
        assertFalse(call("GET",path,"client","",200).body().contains(guide));
        call("POST",checklist+"/publish","admin","{}",200);
        assertEquals(200,download("checklist-guides/"+guide,"client").statusCode());
        var old=Document.parse(call("GET",path,"client","",200).body());
        assertEquals(guide,rows(rows(old,"categories").getFirst(),"criteria").getFirst().get("guide_id"));
        assertEquals(100,((Number)old.get("total_max")).intValue());
        assertEquals(90,((Number)create().get("total_max")).intValue());
    }
    String teamInvite() throws Exception {
        for(String id:List.of("client","other"))store.users.insertOne(new Document("id",id).append("role","client")
                .append("email",id+"@example.org").append("email_verified",true).append("active",true));
        var data=new Document("name","Pat").append("email","other@example.org").append("designation","Lead").append("level","editor");
        call("POST","team","client",data.toJson(),200);
        call("POST","team","client",data.toJson(),409);
        var team=Document.parse(call("GET","team","other","",200).body());
        return "team/"+rows(team,"incoming").getFirst().getString("id")+"/";
    }
    @Test void separateTeamAndProjectConsent() throws Exception {
        String id=create().getString("id"),path="collaboration/"+id+"/",team=teamInvite();
        call("POST",team+"accept","client","",404);
        call("POST",team+"accept","other","",200);
        var data=new Document("version",version(id)).append("assignments",List.of(new Document("uid","other").append("level","manager").append("manage_team",true)));
        call("PUT",path+"access","client",data.toJson(),200);
        call("PUT",path+"access","client",data.toJson(),409);
        call("GET",path+"access","other","",404);
        call("POST",path+"accept","other","",200);
        call("GET",path+"access","other","",200);
        call("POST",team+"block","client","",200);
        call("GET",path+"access","other","",404);
        call("POST",team+"unblock","client","",200);
        call("GET",path+"access","other","",200);
        call("POST",team+"remove","client","",200);
        call("GET",path+"access","other","",404);
    }
    @Test void expiredAndRotatedInvitations() throws Exception {
        String team=teamInvite();
        store.identity.getCollection("team_members").updateOne(new Document("owner","client"),new Document("$set",new Document("expires","2020-01-01T00:00:00Z")));
        call("POST",team+"accept","other","",409);
        call("POST",team+"resend","client","",200);
        call("POST",team+"accept","other","",404);
    }
    @Test void separateFeedsAndTaskState() throws Exception {
        String path="collaboration/"+create().getString("id")+"/";
        call("POST",path+"messages?body=hello","client","",200);
        var meeting=Document.parse(call("POST",path+"messages?kind=Meeting&body=review&due=2099-01-01T10:00:00Z","client","",200).body());
        call("PUT",path+"tasks/"+meeting.get("id")+"?done=true","client","",409);
        var feed=Document.parse(call("GET",path+"feed?kind=Message","admin","",200).body());
        assertEquals(1,rows(feed,"rows").size());
        assertEquals(2,feed.getList("unread",String.class).size());
        call("PUT",path+"receipts","admin",new Document("ids",List.of(meeting.get("id"))).append("seen",true).toJson(),200);
        var poll=Document.parse(call("GET",path+"feed?kind=Message&revision="+feed.get("revision"),"admin","",200).body());
        assertTrue(yes(poll,"unchanged"));
        assertEquals(List.of("Message"),poll.get("unread"));
        call("GET",path+"feed?kind=Message&revision="+feed.get("revision"),"other","",404);
        var item=Document.parse(call("POST",path+"messages?kind=Action&body=review","client","",200).body());
        String action=path+"tasks/"+item.get("id")+"?done=";
        call("PUT",action+"true","admin","",200);
        call("PUT",action+"true","admin","",409);
        assertEquals(1,rows(Document.parse(call("GET",path+"agenda?closed=true","client","",200).body()),"items").size());
        call("PUT",action+"false","admin","",200);
    }
    @Test void chatFileScope() throws Exception {
        String path="collaboration/"+create().getString("id")+"/";
        var result=photo(path+"messages","client");
        assertEquals(200,result.statusCode(),result.body());
        String file=path+"messages/"+Document.parse(result.body()).get("id")+"/file";
        assertEquals(200,download(file,"client").statusCode());
        assertEquals(404,download(file,"other").statusCode());
        assertFalse(call("GET",path+"messages","client","",200).body().contains("key"));
        String preview="uploads/evidence/preview/"+path.split("/")[1]+"/chat/"+Document.parse(result.body()).get("id");
        assertEquals(1,Document.parse(call("GET",preview,"client","",200).body()).get("pages"));
        call("GET",preview+"?page=2","client","",422);
        call("GET",preview,"other","",404);
        String text=Document.parse(call("POST",path+"messages?body=hello","client","",200).body()).getString("id");
        call("GET",preview.substring(0,preview.lastIndexOf('/')+1)+text,"client","",404);
    }
    @Test void remindersAreSentTwiceAndOnlyWhilePending() throws Exception {
        teamInvite();
        var team=store.identity.getCollection("team_members");
        var end=java.time.Instant.parse(team.find().first().getString("expires"));
        var marks=new ArrayList<Object>();
        for(int hour:List.of(24,73,80,145,150,169)){
            invitations.remind(end.minus(java.time.Duration.ofDays(7)).plus(java.time.Duration.ofHours(hour)));
            marks.add(team.find().first().getList("reminders",Integer.class,List.of()).size());
        }
        assertEquals(List.of(0,1,1,2,2,2),marks);
        team.updateMany(new Document(),new Document("$set",new Document("status","accepted")).append("$unset",new Document("reminders","")));
        invitations.remind(end.minus(java.time.Duration.ofDays(1)));
        assertNull(team.find().first().get("reminders"));
    }
    @Test void invitationWordsAreEscapedAndUseLocalTime() {
        var body=Invitations.words(new Document("name","Asha <b>").append("organization","R&D"),new Invitations.Guest("pat@example.org","2030-01-08T18:45:00Z"),null,"Team invitation","https://example.org/portal/join");
        assertEquals("Asha <b> invited you to R&D. Sign in with pat@example.org by 09 Jan 2030, 12:15 AM IST. https://example.org/portal/join",body.text());
        assertTrue(body.html().contains("Asha &lt;b&gt; invited you to collaborate.")&&body.html().contains(">R&amp;D</h1>"));
    }
    @Test void scopedContributionsAndDownloads() throws Exception {
        String id=create().getString("id"),path="collaboration/"+id+"/",team=teamInvite();
        call("POST",team+"accept","other","",200);
        var file=Document.parse(upload(id,"stage=Certification").body());
        var grant=new Document("uid","other").append("level","custom").append("permissions",List.of("claim"));
        var data=new Document("version",version(id)).append("assignments",List.of(grant));
        call("PUT",path+"access","client",data.toJson(),422);
        grant.append("permissions",List.of("assessment","edit","documents","upload","replace"));
        call("PUT",path+"access","client",data.toJson(),200);
        call("POST",path+"accept","other","",200);
        var detail=Document.parse(call("GET","collaboration/"+id+"?view=checklist","other","",200).body());
        assertEquals(1,rows(detail,"sections").size());
        call("GET",path+"feed","other","",403);
        var activity=call("GET",path+"activity","other","",200).body();
        assertFalse(activity.contains("Project access updated"));
        call("GET",path+"readiness","other","",403);
        call("GET",path+"v1/passport","other","",403);
        call("GET",path+"project-files","other","",403);
        assertEquals(403,download(file.getString("url").substring(5),"other").statusCode());
        String upload=path+"contribute/file?key=gnb4-ssp-mr-1";
        assertEquals(403,photo(upload+"&replace_id="+file.get("id"),"other").statusCode());
        assertEquals(200,photo(upload,"other").statusCode());
        var stored=store.projects.find(new Document("id",id)).first();
        var shared=rows(stored,"room_history").stream().filter(e->"Project access updated".equals(e.get("kind"))).findFirst().orElseThrow();
        assertEquals("Unassigned",doc(shared,"before").values().iterator().next());
        assertEquals("custom",((Document)doc(shared,"after").values().iterator().next()).get("level"));
        var added=rows(stored,"score_history").getLast();
        assertEquals("client",added.get("role"));
        assertFalse(added.containsKey("before"));
        var own=rows(doc(stored,"evidence"),"gnb4-ssp-mr-1").getLast();
        var opened=download(own.getString("url").substring(5),"client");
        assertEquals("inline; filename=\""+own.get("original_name")+"\"; filename*=UTF-8''"+own.get("original_name"),
                opened.headers().firstValue("Content-Disposition").orElseThrow());
        var change=new Document("key","gnb4-ssp-credit-1").append("response",new Document("claimed_points",1));
        call("PUT",path+"contribute","other",change.toJson(),403);
        change.append("key","gnb4-ssp-mr-1").append("response",new Document("met",true));
        call("PUT",path+"contribute","other",change.toJson(),200);
        call("POST","client/projects/"+id+"/submit","other","",403);
        call("GET",path+"readiness","client","",200);
        call("GET",path+"v1/passport","client","",200);
        call("GET",path+"project-files","client","",200);
        assertEquals(1,rows(Document.parse(call("GET","collaboration/v1/portfolio","client","",200).body()),"items").size());
        assertTrue(rows(Document.parse(call("GET","collaboration/v1/portfolio","other","",200).body()),"items").isEmpty());
    }
    @Test void draftAndReviewerConsent() throws Exception {
        String id=create().getString("id"),path="collaboration/"+id+"/";
        var request=new Document("action","request_expert");
        call("PUT",path+"draft-work","client",request.toJson(),422);
        call("PUT",path+"draft-work","client",request.append("confirmed",true).toJson(),200);
        call("PUT",path+"assistance?enabled=false","client","",409);
        store.users.insertOne(new Document("id","reviewer").append("name","Reviewer").append("role","reviewer").append("active",true));
        var assignment=new Document("reviewer_id","reviewer").append("project_id",id);
        call("POST","admin/portal/assign","admin",assignment.toJson(),200);
        call("PUT",path+"draft-work","client",new Document("action","allow_submit").append("assignment_version",1).toJson(),200);
        var ask=new Document("action","awaiting_information").append("note","Please confirm");
        call("PUT",path+"draft-work","reviewer",ask.toJson(),200);
        call("PUT",path+"draft-work","client",ask.append("action","reply").toJson(),200);
        var v=version(id);
        String endpoint=path+"reviewer-claim?key=gnb4-ssp-mr-1&response=%7B%22met%22%3Atrue%7D&reason=Verified&version="+v+"&confirmed=";
        call("POST",endpoint+"false","reviewer","",422);
        call("POST",endpoint+"true","reviewer","",200);
        call("POST",endpoint+"true","reviewer","",409);
        var alert=store.views.getCollection("notifications").find(new Document("user_id","client")
                .append("href","/portal/projects/"+id+"?chat=Message")).first();
        assertNotNull(alert);
        call("GET",path+"draft-work","reviewer","",200);
        call("PUT",path+"draft-work","client",new Document("action","allow_submit").append("assignment_version",2).toJson(),409);
    }
    @Test void activityPaginatesAndRedacts() throws Exception {
        String id=create().getString("id"),path="collaboration/"+id+"/";
        var data=new Document("name","New").append("city","Pune");
        for(int i=0;i<11;i++)call("PUT",path+"info","client",data.append("version",version(id)).toJson(),200);
        var page=Document.parse(call("GET",path+"activity","client","",200).body());
        assertEquals(10,rows(page,"items").size());
        assertTrue(yes(page,"more"));
        assertFalse(yes(Document.parse(call("GET",path+"activity?offset=10","client","",200).body()),"more"));
    }
    static byte[] sheet(String password,boolean old) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();
        try(var pdf=new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            if(password!=null)pdf.protect(new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner",password,new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            if(old)pdf.save(bytes,org.apache.pdfbox.pdfwriter.compress.CompressParameters.NO_COMPRESSION);
            else pdf.save(bytes);
        }
        return bytes.toByteArray();
    }
    HttpResponse<String> pdfUpload(String path) throws Exception { return pdfUpload(path,"guide.pdf",sheet(null,false)); }
    HttpResponse<String> pdfUpload(String path,String name,byte[] data) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();
        bytes.write(("--cw\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+name+"\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        bytes.write(data);
        bytes.write("\r\n--cw--\r\n".getBytes());
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Cookie","access_token=admin; csrf_token=test").header("X-CSRF-Token","test")
                .header("Content-Type","multipart/form-data; boundary=cw").POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build();
        return http.send(request,HttpResponse.BodyHandlers.ofString());
    }
    @Test void authorityPublicationRequiresConfirmation() throws Exception {
        var id=create().getString("id");
        String award="collaboration/"+id+"/award/";
        call("POST",award+"filing","client","{}",403);
        call("POST",award+"filing","admin","{}",403);
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("status","certified")));
        store.users.insertOne(new Document("id","client").append("active",true).append("email_verified",true));
        var filing=new Document("expected_revision",0).append("status","Filed").append("reference","CW").append("occurred","2021-04-12");
        call("POST",award+"filing","admin",filing.toJson(),200);
        call("POST",award+"filing","admin",filing.toJson(),409);
        var result=pdfUpload(award+"upload?level=Gold&number=CW1");
        assertEquals(200,result.statusCode(),result.body());
        String publish=award+Document.parse(result.body()).getString("id")+"/publish";
        assertEquals(404,download(award+"pdf","client").statusCode());
        assertTrue(doc(Document.parse(call("GET",award+"status","client","",200).body()),"award").isEmpty());
        var confirm=new Document("number","CW1");
        call("POST",publish,"admin",confirm.toJson(),422);
        // The mail server refuses the message. The certificate is published, and the delivery can be repeated.
        for(int i=0;i<2;i++)assertEquals("failed",Document.parse(call("POST",publish,"admin",confirm.append("verified_against_authority",true).toJson(),200).body()).get("delivery"));
        assertEquals(1,store.views.getCollection("notifications").countDocuments(new Document("title","Official certificate available")));
        for(String state:List.of("sent","sending")){
            store.projects.updateOne(new Document("id",id),new Document("$set",new Document("authority_award.delivery",state)));
            call("POST",publish,"admin",confirm.toJson(),409);
        }
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("authority_award.verified_at","2021-04-12T00:00:00Z")));
        call("POST",publish,"admin",confirm.toJson(),200);
        assertEquals(200,download(award+"pdf","client").statusCode());
        assertEquals(404,download(award+"pdf","other").statusCode());
    }
    @Test void reuseMatchingEvidenceAndRequireConsent() throws Exception {
        String src=create().getString("id"),target=create().getString("id");
        var file=Document.parse(upload(src,"stage=Certification").body());
        String path="collaboration/"+target+"/",reuse=path+"reuse/"+src+"/"+file.get("id");
        assertTrue(call("GET",path+"library","client","",200).body().contains(file.getString("id")));
        call("POST",reuse,"other","",404);
        call("POST",reuse,"client","",200);
        call("POST",reuse,"client","",409);
        var consent=new Document("consent",false).append("question","What next?");
        String screen="collaboration/"+src+"/v1/evidence/"+file.get("id")+"/screen";
        call("POST",screen,"client",consent.toJson(),403);
        call("POST",path+"copilot","client",consent.toJson(),403);
        consent.put("consent",true);
        call("POST",path+"copilot","client",consent.toJson(),503);
        call("POST",screen,"client",consent.toJson(),503);
    }
    @Test void sectionRestrictionsAndRevocationApplyOnNextPoll() throws Exception {
        String id=create().getString("id"),path="collaboration/"+id+"/",team=teamInvite();
        call("POST",team+"accept","other","",200);
        var file=Document.parse(upload(id,"stage=Certification").body());
        var access=Document.parse(call("GET",path+"access","client","",200).body());
        var sections=new Document();
        for(var section:rows(access,"sections"))sections.append(section.getString("slug"),"none");
        var grant=new Document("uid","other").append("level","editor").append("sections",sections);
        var update=new Document("version",version(id)).append("assignments",List.of(grant));
        call("PUT",path+"access","client",update.toJson(),200);
        call("POST",path+"accept","other","",200);
        String url=file.getString("url").substring(5);
        assertEquals(404,download(url,"other").statusCode());
        assertFalse(call("GET",path+"activity","other","",200).body().contains(file.getString("id")));
        var feed=Document.parse(call("GET",path+"feed?kind=Message","other","",200).body());
        sections.put(rows(access,"sections").getFirst().getString("slug"),"view");
        call("PUT",path+"access","client",update.append("version",version(id)).toJson(),200);
        assertEquals(200,download(url,"other").statusCode());
        assertEquals(403,photo(path+"contribute/file?key=gnb4-ssp-mr-1","other").statusCode());
        call("DELETE",path+"members/other","client","",200);
        call("GET",path+"feed?kind=Message&revision="+feed.get("revision"),"other","",404);
        assertEquals(404,download(url,"other").statusCode());
    }
    @Test void unpaidWorkReportsItsPriceToTheOwner()throws Exception{
        String id=create().getString("id");
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("building_info",new Document("built_up_area","100")
                .append("built_up_unit","sq.m"))));
        store.pay.getCollection("marketplace_settings").updateOne(new Document("id","billing"),new Document("$set",
                new Document("paid_mode",true).append("gst_rate",18).append("area_tiers",List.of(new Document("id","small").append("label","Small")
                        .append("max_sqft",2000).append("base_paise",10000).append("expert_paise",20000)))));
        String path="collaboration/"+id+"/draft-work",body=new Document("action","request_expert").append("confirmed",true).toJson();
        var price=Document.parse(call("PUT",path,"client",body,402).body()).get("detail",Document.class);
        assertEquals("certification",price.get("product"));
        assertEquals("expert",price.get("service"));
        assertEquals(23600,((Number)price.get("total_paise")).intValue());
        assertEquals("Small",price.get("tier_label"));
        assertNull(store.projects.find(new Document("id",id)).first().get("expert_request"));
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("building_info",new Document("built_up_area","900000"))));
        price=Document.parse(call("PUT",path,"client",body,402).body()).get("detail",Document.class);
        assertEquals(true,price.get("custom_quote"));
        assertFalse(price.containsKey("total_paise"));
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("review_payment",
                new Document("status","paid").append("quote",new Document("service","expert")))));
        call("PUT",path,"client",body,200);
    }
    @Test void finalReviewerEarningSurvivesReplay()throws Exception{
        String id=simple();
        store.pay.getCollection("marketplace_settings").updateOne(new Document("id","billing"),new Document("$set",
                new Document("paid_mode",true).append("reviewer_project_earning_paise",40000)));
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("status","forwarded")
                .append("forwarded_by","reviewer").append("complimentary_submission",false)));
        var decision=new Document("decision","rejected").append("final",new Document());
        call("POST","admin/portal/projects/"+id+"/finalize","admin",decision.toJson(),200);
        var ledger=store.pay.getCollection("reviewer_earnings");
        var earning=ledger.find(new Document("project_id",id)).first();
        assertNotNull(earning);
        assertEquals("reviewer",earning.get("reviewer_id"));
        assertEquals(40000L,earning.getLong("base_paise"));
        earning.remove("_id");
        ledger.updateOne(new Document("project_id",id),new Document("$set",new Document("status","approved")));
        ReviewEarnings.deliver(store,new Document("id",id).append("pending_review_earning",earning));
        assertEquals(1,ledger.countDocuments());
        assertEquals("approved",ledger.find().first().get("status"));
    }

    private static Document steps(Document... steps){return new Document("steps",List.of(steps));}
    private static final Document HIDE=new Document("action","hide").append("boxes",List.of(List.of(0,0,.5,1)));
    private Document evidence(String id){return rows(doc(store.projects.find(new Document("id",id)).first(),"evidence"),"gnb4-ssp-mr-1").getFirst();}
    private long stored(String id){return store.db.getCollection("certification_files.files").countDocuments(new Document("metadata.project_id",id));}

    @Test void editedEvidenceKeepsTheOriginalAndNamesTheChange() throws Exception {
        String id=create().getString("id");
        var file=Document.parse(upload(id,"stage=Certification").body());
        var original=download(file.getString("url").substring(5),"client").body();
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("evidence.gnb4-ssp-mr-1.0.status","approved")));
        String edit="collaboration/"+id+"/files/"+file.get("id")+"/edit";
        var preview=Document.parse(call("POST",edit+"/preview","client",steps(HIDE).toJson(),200).body());
        assertEquals(List.of("1 area hidden"),preview.get("changes"));
        assertEquals(1,stored(id),"a preview stores nothing");
        call("POST",edit,"client",steps().toJson(),422);
        call("POST",edit,"client",new Document("steps",List.of("x")).toJson(),422);
        call("POST",edit,"client",steps(new Document("action","hide").append("boxes",List.of(List.of(0,0,9,9)))).toJson(),422);
        for(var who:Map.of("other",404,"reviewer",404,"admin",403).entrySet())for(var part:List.of("","/preview","/plan","/restore"))
            call("POST",edit+part,who.getKey(),steps(HIDE).toJson(),who.getValue());

        var saved=Document.parse(call("POST",edit,"client",steps(HIDE).toJson(),200).body());
        assertEquals("photo (edited).png",saved.get("original_name"));
        assertEquals("pending",saved.get("status"),"an edited file needs a new review");
        assertEquals(file.get("stage"),saved.get("stage"));
        var change=rows(doc(saved,"edited"),"changes").getFirst();
        assertEquals("client",change.get("by"));
        assertNotNull(change.get("at"));
        assertEquals(List.of("1 area hidden"),change.get("steps"));
        assertEquals(file.get("url"),doc(change,"file").get("url"));
        call("POST",edit,"client",steps(HIDE).toJson(),404);

        String next="collaboration/"+id+"/files/"+saved.get("id")+"/edit";
        var second=Document.parse(call("POST",next,"client",steps(new Document("action","rotate").append("angle",90)).toJson(),200).body());
        assertEquals("photo (edited).png",second.get("original_name"));
        assertEquals(3,stored(id));
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("reviewer_id","reviewer").append("status","under_review")));
        assertArrayEquals(original,download(file.getString("url").substring(5),"reviewer").body(),"the reviewer can open the original");
        assertEquals(200,download("uploads/evidence/preview/"+id+"/evidence/"+file.get("id"),"reviewer").statusCode());
        assertEquals(404,download(file.getString("url").substring(5),"other").statusCode());
        call("POST","collaboration/"+id+"/files/"+second.get("id")+"/edit","client",steps(HIDE).toJson(),403);
        call("POST","collaboration/"+id+"/files/"+second.get("id")+"/edit","reviewer",steps(HIDE).toJson(),403);
        var history=call("GET","collaboration/"+id+"/activity","client","",200).body();
        assertTrue(history.contains("Evidence edited") && history.contains("Turned by 90"));
        assertTrue(call("GET","collaboration/"+id+"/readiness","client","",200).body().contains("Edited in ClimateWallah"));

        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("status","draft")));
        var restored=Document.parse(call("POST","collaboration/"+id+"/files/"+second.get("id")+"/edit/restore","client","{}",200).body());
        assertEquals("photo.png",restored.get("original_name"));
        assertNull(restored.get("edited"));
        assertArrayEquals(original,download(restored.getString("url").substring(5),"client").body());
        assertEquals(1,stored(id));
        call("POST","collaboration/"+id+"/files/"+restored.get("id")+"/edit/restore","client","{}",409);
    }

    @Test void editedMediaCanBeRemovedWithAllVersions() throws Exception {
        String id=create().getString("id");
        var file=Document.parse(photo("client/projects/"+id+"/files?scope=media","client").body());
        var saved=Document.parse(call("POST","collaboration/"+id+"/files/"+file.get("id")+"/edit","client",steps(HIDE).toJson(),200).body());
        assertEquals(2,stored(id));
        assertEquals("media",saved.get("scope"));
        call("DELETE","client/projects/"+id+"/files/"+saved.get("id"),"client","",200);
        assertEquals(0,stored(id));
    }

    @Test void reusedEditedEvidenceStaysMarked() throws Exception {
        String src=create().getString("id"),target=create().getString("id");
        var file=Document.parse(upload(src,"stage=Certification").body());
        var original=download(file.getString("url").substring(5),"client").body();
        var saved=Document.parse(call("POST","collaboration/"+src+"/files/"+file.get("id")+"/edit","client",steps(HIDE).toJson(),200).body());
        call("POST","collaboration/"+target+"/reuse/"+src+"/"+saved.get("id"),"client","",200);
        var copy=evidence(target);
        var from=doc(rows(doc(copy,"edited"),"changes").getFirst(),"file");
        assertNotEquals(file.get("id"),from.get("id"));
        assertArrayEquals(original,download(from.getString("url").substring(5),"client").body());
        assertEquals(2,stored(target));
    }

    @Test void teamMembersEditOnlyWhatTheyMayReplace() throws Exception {
        String id=create().getString("id"),path="collaboration/"+id+"/",team=teamInvite();
        call("POST",team+"accept","other","",200);
        var owners=Document.parse(upload(id,"stage=Certification").body());
        var grant=new Document("uid","other").append("level","contributor");
        call("PUT",path+"access","client",new Document("version",version(id)).append("assignments",List.of(grant)).toJson(),200);
        call("POST",path+"accept","other","",200);
        call("POST",path+"files/"+owners.get("id")+"/edit","other",steps(HIDE).toJson(),403);
        assertEquals(200,photo(path+"contribute/file?key=gnb4-ssp-mr-1","other").statusCode());
        var own=rows(doc(store.projects.find(new Document("id",id)).first(),"evidence"),"gnb4-ssp-mr-1").getLast();
        call("POST",path+"files/"+own.get("id")+"/edit","other",steps(HIDE).toJson(),200);
        assertTrue(call("GET",path+"activity","other","",200).body().contains("Evidence edited"));
    }

    @Test void aiHelpNeedsConsentAndIsOnlyAProposal() throws Exception {
        String id=create().getString("id");
        var file=Document.parse(upload(id,"stage=Certification").body());
        String plan="collaboration/"+id+"/files/"+file.get("id")+"/edit/plan";
        var ask=new Document("instruction","Hide the phone number");
        call("POST",plan,"client",ask.toJson(),403);
        call("POST",plan,"client",ask.append("consent",true).toJson(),503);
        store.projects.updateOne(new Document("id",id),new Document("$set",new Document("is_demo",true)));
        call("POST",plan,"client",ask.toJson(),403);
        assertEquals(1,stored(id));
    }
}

package com.climatewallah.payments;

import java.io.ByteArrayOutputStream;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.payments.Billing.*;

/** All names, numbers and files are invented. The SMS provider is a stand-in on the loopback address. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("payments-preview")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class KycHttpTest {
    static final String db="cw_pay_preview_k"+uid().substring(0,8),FULL="2345 6789 0124";
    static final List<String> sms=Collections.synchronizedList(new ArrayList<>());
    static final com.sun.net.httpserver.HttpServer fixture=start();

    static com.sun.net.httpserver.HttpServer start() {
        try {
            var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",x -> {
                var result=new Document();
                if (x.getRequestURI().getPath().equals("/internal/payments/authorize")) {
                    String id=x.getRequestHeaders().getFirst("Authorization").substring(7),role=id.replaceFirst("-.*","");
                    result.append("id",id).append("role",role);
                    if (id.equals("admin-helper")) result.append("delegated",true).append("permissions",new Document("people","manage"));
                } else {
                    sms.add(x.getRequestURI().getPath()+"?"+x.getRequestURI().getQuery());
                    boolean verify=x.getRequestURI().getPath().endsWith("/verify");
                    result.append("type",!verify || x.getRequestURI().getQuery().contains("otp=123456")?"success":"error");
                }
                byte[] raw=Gateway.bytes(result.toJson());
                x.sendResponseHeaders(200,raw.length);
                try (var out=x.getResponseBody()) { out.write(raw); }
            });
            server.start();
            return server;
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    @DynamicPropertySource static void props(DynamicPropertyRegistry p) {
        p.add("cw.pay.database",() -> db);
        p.add("cw.reminders.first",() -> "PT24H");
        p.add("cw.pay.uri",() -> "mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
        p.add("cw.pay.identity-port",() -> fixture.getAddress().getPort());
        p.add("cw.pay.fixture-port",() -> fixture.getAddress().getPort());
        p.add("CW_PAY_PREVIEW_KEY",() -> Base64.getEncoder().encodeToString(new byte[32]));
    }

    @AfterAll static void stop() { fixture.stop(0); }
    @Autowired Billing b;
    @LocalServerPort int port;
    final HttpClient http=HttpClient.newHttpClient();
    final List<String> changed=List.of("professional_kyc","professional_kyc_documents","sms_limits","audit_logs","professional_files.files","professional_files.chunks","reviewer_documents","professional_role_changes");

    @BeforeEach void seed() {
        sms.clear();
        b.settings.deleteMany(new Document("id","sms"));
        b.db.getCollection("kyc_fields").deleteMany(new Document("system",false));
        b.identity.getCollection("admins").insertMany(List.of(new Document("id","admin").append("name","Asha Admin").append("active",true),
                new Document("id","admin-helper").append("name","Hari Helper").append("active",true).append("delegated",true).append("permissions",new Document("people","manage"))));
        for (String id:List.of("reviewer","auditor","reviewer-two")) {
            String role=id.replaceFirst("-.*","");
            b.users.insertOne(new Document("id",id).append("name","Ravi Sample").append("email",id+"@example.org").append("role",role).append("active",true)
                    .append("public_id",id.toUpperCase(Locale.ROOT)).append("phone","98765 43210").append(role+"_status",role.equals("reviewer")?"pending_documents":"pending"));
        }
    }

    @AfterEach void clear() {
        for (String name:changed) b.db.getCollection(name).deleteMany(new Document());
        for (String name:List.of("users","admins","auth_sessions","counters")) b.identity.getCollection(name).deleteMany(new Document());
        b.views.getCollection("notifications").deleteMany(new Document());
        for (String name:List.of("certification_projects","certification_types")) b.cert.getCollection(name).deleteMany(new Document());
    }

    HttpRequest.Builder req(String path,String who) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path)).header("Cookie","access_token="+who+"; csrf_token=test").header("X-CSRF-Token","test");
    }
    String send(HttpRequest request,int code) throws Exception {
        var res=http.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.ISO_8859_1));
        assertEquals(code,res.statusCode(),res.body());
        return res.body();
    }
    Document call(String method,String path,String who,Document data,int code) throws Exception {
        String body=send(req(path,who).header("Content-Type","application/json").method(method,data==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(data.toJson())).build(),code);
        return Document.parse(body.startsWith("[")?"{\"rows\":"+body+"}":body);
    }

    static byte[] pdf(String words,String password) throws Exception {
        try (var file=new PDDocument()) {
            var page=new PDPage();
            file.addPage(page);
            try (var ink=new PDPageContentStream(file,page)) {
                ink.beginText();
                ink.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
                ink.newLineAtOffset(50,700);
                ink.showText(words);
                ink.endText();
            }
            if (password!=null) file.protect(new StandardProtectionPolicy("owner",password,new AccessPermission()));
            var out=new ByteArrayOutputStream();
            file.save(out);
            return out.toByteArray();
        }
    }

    Document upload(String who,String field,String name,byte[] file,Map<String,String> extra,int code) throws Exception {
        var out=new ByteArrayOutputStream();
        var values=new LinkedHashMap<>(extra);
        values.put("field",field);
        for (var value:values.entrySet()) out.writeBytes(("--cw\r\nContent-Disposition: form-data; name=\""+value.getKey()+"\"\r\n\r\n"+value.getValue()+"\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(("--cw\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+name+"\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(file);
        out.writeBytes("\r\n--cw--\r\n".getBytes(StandardCharsets.UTF_8));
        return Document.parse(send(req("professional/kyc/documents",who).header("Content-Type","multipart/form-data; boundary=cw").POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build(),code));
    }

    static final Map<String,String> AADHAAR=Map.of("identity_type","aadhaar","number","0124","masked","true");
    static final Document AGREED=new Document("accurate",true).append("independent",true).append("data_use",true);

    static Document person(String phone) {
        return new Document("details",new Document("legal_name","Ravi Sample").append("date_of_birth","1990-02-03").append("gender","male").append("citizenship","Indian")
                .append("phone",phone).append("address_line1","1 Sample Road").append("city","Pune").append("state","Maharashtra").append("country","India").append("postal_code","411001"));
    }
    static Document bank(String account,String pan) {
        return new Document("account_holder_name","Ravi Sample").append("account_number",account).append("confirm_account_number",account).append("ifsc","ABCD0123456").append("pan",pan);
    }

    void fill(String who,String phone,String account,String pan) throws Exception {
        call("PUT","professional/kyc",who,person(phone),200);
        call("PUT","reviewer/payout-profile",who,bank(account,pan),200);
        upload(who,"identity","id.pdf",pdf("XXXX XXXX 0124 "+who,null),AADHAAR,200);
        for (String field:List.of("pan","class_10","class_12","graduation")) upload(who,field,field+".pdf",pdf(field+who,null),Map.of(),200);
    }
    void markAll(String who) throws Exception {
        String path="admin/portal/professional-kyc/"+who;
        for (var paper:call("GET",path,"admin",null,200).getList("documents",Document.class)) call("PUT",path+"/documents/"+paper.get("id")+"/mark","admin",new Document("mark","ok"),200);
    }
    Document decision(String who,String action,String comment) {
        return new Document("decision",action).append("comment",comment).append("submitted_at",b.db.getCollection("professional_kyc").find(new Document("_id",who)).first().get("submitted_at"));
    }

    @Test void applicantFillsSendsAndIsApproved() throws Exception {
        for (String who:List.of("reviewer","auditor")) {
            String digit=who.equals("reviewer")?"1":"2",path="admin/portal/professional-kyc/"+who,state=who+"_status";
            assertEquals("draft",call("GET","professional/kyc",who,null,200).get("status"));
            assertEquals(0,b.db.getCollection("professional_kyc").countDocuments(new Document("_id",who)),"reading stores nothing");
            assertTrue(call("POST","professional/kyc/submit",who,AGREED,400).toJson().contains("Date of birth"));
            fill(who,"987654321"+digit,"12345678"+digit,"ABCDE123"+digit+"F");
            call("GET",path,"admin",null,404);
            assertEquals(List.of(),call("GET","professional/kyc",who,null,200).getList("missing",String.class));
            call("POST","professional/kyc/submit",who,new Document(AGREED).append("data_use",false),400);
            call("POST","professional/kyc/submit",who,AGREED,200);
            assertEquals(who.equals("reviewer")?"pending_review":"pending",b.users.find(new Document("id",who)).first().get(state));
            call("PUT","professional/kyc",who,person("9876543213"),409);
            call("PUT","reviewer/payout-profile",who,bank("99999999","ABCDE1234F"),409);
            upload(who,"pan","new.pdf",pdf("new",null),Map.of(),409);
            var seen=call("GET",path,"admin-helper",null,200);
            assertFalse(seen.toJson().contains("12345678"+digit));
            var full=call("POST",path+"/bank","admin-helper",null,200);
            assertEquals("12345678"+digit,full.get("account_number"));
            assertEquals(1,b.db.getCollection("audit_logs").countDocuments(new Document("action","kyc_bank_viewed").append("entity_id",who)));
            String paper=seen.getList("documents",Document.class).getFirst().getString("id");
            send(req(path+"/documents/"+paper,"admin").build(),200);
            send(req("professional/kyc/documents/"+paper,who).build(),200);
            send(req("professional/kyc/documents/"+paper,"reviewer-two").build(),404);
            call("POST",path+"/decision","admin",decision(who,"changes_requested",""),400);
            call("POST",path+"/decision",who,decision(who,"approved",""),403);
            call("POST",path+"/decision","admin",decision(who,"approved","").append("submitted_at","2020"),409);
            assertTrue(call("POST",path+"/decision","admin-helper",decision(who,"approved",""),409).toJson().contains("every document"));
            markAll(who);
            call("POST",path+"/decision","admin-helper",decision(who,"approved",""),200);
            var user=b.users.find(new Document("id",who)).first();
            assertEquals("approved",user.get(state));
            assertEquals("+91987654321"+digit,user.get("phone"));
            assertTrue(yes(doc(user,"payout_profile"),"verified"));
            var mine=call("GET","professional/kyc",who,null,200);
            assertEquals("approved",mine.get("status"));
            assertFalse(mine.toJson().contains("Helper"),"the applicant does not see who decided");
        }
        assertEquals(4,b.views.getCollection("notifications").countDocuments(new Document("title","Verification waiting for a check")));
    }

    @Test void correctionErasesAFileAndOldApprovalCannotSkipTheForm() throws Exception {
        fill("reviewer","9876543211","123456781","ABCDE1231F");
        call("POST","professional/kyc/submit","reviewer",AGREED,200);
        String path="admin/portal/professional-kyc/reviewer/decision";
        b.users.updateOne(new Document("id","reviewer"),new Document("$set",new Document("requires_subscription",false)));
        call("POST","admin/portal/reviewer-applications/reviewer/decision","admin",new Document("decision","approved"),409);
        var identity=b.db.getCollection("professional_kyc_documents").find(new Document("document_type","identity")).first();
        call("POST",path,"admin",decision("reviewer","rejected","No").append("comment","Not clear").append("erase",List.of(identity.get("id"))),400);
        call("POST",path,"admin",decision("reviewer","changes_requested","The number is visible").append("erase",List.of(identity.get("id"))),200);
        assertEquals(0,b.db.getCollection("professional_files.files").countDocuments(new Document("_id",identity.get("key"))));
        var mine=call("GET","professional/kyc","reviewer",null,200);
        assertEquals(List.of("Proof of identity"),mine.getList("missing",String.class));
        assertEquals("The number is visible",mine.get("comment"));
        assertEquals("changes_requested",b.users.find(new Document("id","reviewer")).first().get("reviewer_status"));
        upload("reviewer","identity","id.pdf",pdf("again",null),AADHAAR,200);
        call("POST","professional/kyc/submit","reviewer",AGREED,200);
        call("POST",path,"admin",decision("reviewer","rejected","Documents do not match"),200);
        call("POST","professional/kyc/submit","reviewer",AGREED,409);
        call("POST",path,"admin",decision("reviewer","approved",""),409);
        call("POST",path,"admin",decision("reviewer","changes_requested","Please try again"),200);
        assertEquals(5,call("GET","professional/kyc","reviewer",null,200).getList("history",Document.class).size());
    }

    @Test void oneWrongDocumentDoesNotReturnTheOthers() throws Exception {
        fill("reviewer","9876543211","123456781","ABCPE1231F");
        call("POST","professional/kyc/submit","reviewer",AGREED,200);
        String path="admin/portal/professional-kyc/reviewer";
        var papers=new HashMap<String,String>();
        for (var p:call("GET",path,"admin",null,200).getList("documents",Document.class)) papers.put(p.getString("document_type"),p.getString("id"));
        assertTrue(call("GET",path+"/documents/"+papers.get("pan")+"/picture","admin",null,200).getString("image").length()>100);
        call("GET",path+"/documents/"+papers.get("pan")+"/picture","reviewer",null,403);
        for (String field:List.of("identity","class_10")) call("PUT",path+"/documents/"+papers.get(field)+"/mark","admin",new Document("mark","ok"),200);
        call("PUT",path+"/documents/"+papers.get("pan")+"/mark","admin",new Document("mark","redo"),400);
        call("PUT",path+"/documents/"+papers.get("pan")+"/mark","admin",new Document("mark","redo").append("note","Too dark"),200);
        call("POST",path+"/decision","admin",decision("reviewer","approved",""),409);
        call("POST",path+"/decision","admin",decision("reviewer","changes_requested",""),200);
        var mine=call("GET","professional/kyc","reviewer",null,200);
        assertEquals("PAN card: Too dark",mine.get("comment"));
        assertEquals(List.of("New copy: PAN card"),mine.getList("missing",String.class));
        upload("reviewer","identity","id.pdf",pdf("other",null),AADHAAR,409);
        call("DELETE","professional/kyc/documents/identity","reviewer",null,409);
        call("POST","professional/kyc/submit","reviewer",AGREED,400);
        upload("reviewer","pan","pan.pdf",pdf("clear",null),Map.of(),200);
        call("POST","professional/kyc/submit","reviewer",AGREED,200);
        markAll("reviewer");
        call("POST",path+"/decision","admin",decision("reviewer","approved",""),200);
    }

    @Test void fullAadhaarLockedAndWrongFilesAreRefused() throws Exception {
        assertTrue(Kyc.aadhaar("UID "+FULL+" end"));
        assertFalse(Kyc.aadhaar("2345 6789 0123"));
        assertFalse(Kyc.aadhaar("91 2345 6789 0124 5555"),"part of a longer number");
        upload("reviewer","identity","id.pdf",pdf("Number "+FULL,null),AADHAAR,400);
        upload("reviewer","identity","id.pdf",pdf("ok",null),Map.of("identity_type","aadhaar","number","0124"),400);
        upload("reviewer","identity","id.pdf",pdf("ok",null),Map.of("identity_type","aadhaar","number",FULL,"masked","true"),400);
        upload("reviewer","identity",FULL+".pdf",pdf("ok",null),AADHAAR,400);
        upload("reviewer","pan","pan.pdf",pdf("ok","secret"),Map.of(),400);
        upload("reviewer","pan","pan.pdf","not a pdf".getBytes(),Map.of(),400);
        upload("reviewer","pan","pan.exe",pdf("ok",null),Map.of(),400);
        upload("reviewer","photo","photo.pdf",pdf("ok",null),Map.of(),400);
        upload("reviewer","unknown","pan.pdf",pdf("ok",null),Map.of(),404);
        assertEquals(0,b.db.getCollection("professional_kyc_documents").countDocuments());
        assertEquals(0,b.db.getCollection("professional_files.files").countDocuments());
        var jpeg=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(40,40,java.awt.image.BufferedImage.TYPE_INT_RGB),"jpeg",jpeg);
        upload("reviewer","photo","photo.jpg",jpeg.toByteArray(),Map.of(),200);
        upload("reviewer","photo","photo.webp",java.util.Base64.getDecoder().decode("UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoEAAQABABoJaQAA3AA/vDeAAA="),Map.of(),200);
        for (var wrong:List.of(new Document("date_of_birth","2020-01-01"),new Document("phone","12345"),new Document("gender","x"),new Document("address_line1",FULL),
                new Document("alternate_phone","9876543211"),new Document("postal_code","12")))
            call("PUT","professional/kyc","reviewer",new Document("details",new Document(person("9876543211").get("details",Document.class)).append(wrong.keySet().iterator().next(),wrong.values().iterator().next())),400);
        var foreign=person("+4479460018001");
        foreign.get("details",Document.class).append("citizenship","British");
        assertFalse(call("PUT","professional/kyc","reviewer",foreign,200).getList("missing",String.class).contains("PAN card"));
    }

    @Test void detailsOfAnotherAccountAreRefusedOrShown() throws Exception {
        // An unfinished form of somebody else blocks nobody.
        call("PUT","professional/kyc","auditor",person("9876543211"),200);
        fill("reviewer","9876543211","123456781","ABCDE1231F");
        call("POST","professional/kyc/submit","reviewer",AGREED,200);
        assertTrue(call("PUT","professional/kyc","auditor",person("098765-43211"),409).toJson().contains("mobile number"));
        assertTrue(call("PUT","reviewer/payout-profile","auditor",bank("99999999","ABCDE1231F"),409).toJson().contains("PAN"));
        assertTrue(call("PUT","reviewer/payout-profile","auditor",bank("123456781","ABCDE1232F"),409).toJson().contains("bank account"));
        fill("auditor","9876543212","123456782","ABCDE1232F");
        upload("auditor","class_10","copy.pdf",b.db.getCollection("professional_kyc_documents").find(new Document("_id","reviewer|class_10")).map(d -> {
            var out=new ByteArrayOutputStream();
            com.mongodb.client.gridfs.GridFSBuckets.create(b.db,"professional_files").downloadToStream(d.getObjectId("key"),out);
            return out.toByteArray();
        }).first(),Map.of(),200);
        b.users.insertOne(new Document("id","client").append("role","client").append("name","Client").append("email","c@example.org").append("phone","+91 98765 43212"));
        call("POST","professional/kyc/submit","auditor",AGREED,200);
        var similar=call("GET","admin/portal/professional-kyc/auditor","admin",null,200).getList("similar",Document.class).stream().map(d -> d.getString("text")).toList();
        assertEquals(Set.of("Same name and date of birth","Same last 4 characters of the ID: Proof of identity","Same mobile number as a client",
                "Same file: Class 10 marksheet or certificate"),new HashSet<>(similar));
        // A clash that appears after the form was sent still stops the approval.
        b.users.updateOne(new Document("id","reviewer-two"),new Document("$set",new Document("phone","9876543212").append("reviewer_status","approved")));
        markAll("auditor");
        assertTrue(call("POST","admin/portal/professional-kyc/auditor/decision","admin",decision("auditor","approved",""),409).toJson().contains("already used"));
    }

    @Test void superAdminDecidesTheFields() throws Exception {
        String path="admin/portal/professional-kyc-fields";
        var field=new Document("label","LEED AP").append("kind","document").append("roles",List.of("reviewer")).append("required",true).append("active",true).append("details",true);
        for (String who:List.of("admin-helper","reviewer")) call("POST",path,who,field,403);
        String id=call("POST",path,"admin",field,200).getList("rows",Document.class).stream().filter(f -> f.get("label").equals("LEED AP")).findFirst().get().getString("id");
        call("POST",path,"admin",field,409);
        assertTrue(call("GET","professional/kyc","reviewer",null,200).getList("missing",String.class).contains("LEED AP"));
        assertFalse(call("GET","professional/kyc","auditor",null,200).toJson().contains("LEED AP"));
        upload("reviewer",id,"leed.pdf",pdf("leed",null),Map.of(),400);
        upload("reviewer",id,"leed.pdf",pdf("leed",null),Map.of("number","L-1","expires_on","2020-01-01"),400);
        upload("reviewer",id,"leed.pdf",pdf("leed",null),Map.of("number","L-1","expires_on","2090-01-01"),200);
        call("PUT",path+"/"+id,"admin",new Document(field).append("required",false),200);
        call("PUT",path+"/identity","admin",new Document(field).append("label","ID").append("roles",List.of("reviewer","auditor")).append("required",false),409);
        var text=call("POST",path,"admin",new Document(field).append("label","BEE number").append("kind","text").append("roles",List.of("auditor")),200);
        String question=text.getList("rows",Document.class).stream().filter(f -> f.get("label").equals("BEE number")).findFirst().get().getString("id");
        assertFalse(call("PUT","professional/kyc","auditor",new Document("answers",new Document(question,"EA-100")),200).getList("missing",String.class).contains("BEE number"));
    }

    @Test void mobileIsCheckedOnlyWhenSwitchedOn() throws Exception {
        var number=new Document("phone","9876543211");
        call("POST","professional/kyc/phone/code","reviewer",number,409);
        String path="admin/portal/professional-sms";
        var settings=new Document("enabled",true).append("provider","msg91").append("values",new Document("auth_key","abcdef1234567890").append("template_id","65f0a1b2c3"));
        call("PUT",path,"admin-helper",settings,403);
        call("PUT",path,"admin",new Document("enabled",true).append("provider","msg91"),400);
        call("PUT",path,"admin",new Document(settings).append("provider","unknown"),400);
        assertFalse(call("PUT",path,"admin",settings,200).toJson().contains("abcdef"));
        assertFalse(b.settings.find(new Document("id","sms")).first().toJson().contains("abcdef"));
        assertTrue(call("GET","professional/kyc","reviewer",null,200).getList("missing",String.class).contains("Mobile number verification"));
        call("POST","professional/kyc/phone/code","reviewer",number,200);
        assertTrue(sms.getFirst().startsWith("/api/v5/otp?") && sms.getFirst().contains("mobile=919876543211"),sms.toString());
        call("POST","professional/kyc/phone/code","reviewer",number,429);
        call("POST","professional/kyc/phone/confirm","reviewer",new Document("phone","9876543219").append("code","123456"),400);
        call("POST","professional/kyc/phone/confirm","reviewer",new Document(number).append("code","000000"),400);
        assertTrue(yes(call("POST","professional/kyc/phone/confirm","reviewer",new Document(number).append("code","123456"),200),"phone_verified"));
        assertFalse(yes(call("PUT","professional/kyc","reviewer",person("9876543215"),200),"phone_verified"),"a new number has to be checked again");
        for (int i=0;i<3;i++) b.db.getCollection("sms_limits").deleteMany(new Document());
        call("POST","professional/kyc/phone/code","reviewer",number,200);
        for (int i=0;i<5;i++) call("POST","professional/kyc/phone/confirm","reviewer",new Document(number).append("code","000000"),400);
        call("POST","professional/kyc/phone/confirm","reviewer",new Document(number).append("code","123456"),429);
    }

    Document evidence(String who,String name,byte[] file,int code) throws Exception {
        var out=new ByteArrayOutputStream();
        out.writeBytes(("--cw\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+name+"\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(file);
        out.writeBytes("\r\n--cw--\r\n".getBytes(StandardCharsets.UTF_8));
        return Document.parse(send(req("professional/role-change/files",who).header("Content-Type","multipart/form-data; boundary=cw").POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build(),code));
    }
    static final Document TO_AUDITOR=new Document("reason","I chose the wrong role by mistake.").append("details",new Document("qualification","B.Tech").append("credential","EA-12345").append("specialization","HVAC"));

    @Test void wrongRoleIsCorrectedOnlyAfterEveryStep() throws Exception {
        String mine="professional/role-change",admin="admin/portal/professional-role-changes";
        fill("reviewer","9876543211","123456781","ABCPE1231F");
        call("POST","professional/kyc/submit","reviewer",AGREED,200);
        markAll("reviewer");
        call("POST","admin/portal/professional-kyc/reviewer/decision","admin",decision("reviewer","approved",""),200);
        call("PUT",mine,"reviewer",new Document(TO_AUDITOR).append("reason","short"),422);
        call("PUT",mine,"reviewer",new Document(TO_AUDITOR).append("details",new Document()),422);
        b.cert.getCollection("certification_projects").insertOne(new Document("id","p").append("reviewer_id","reviewer").append("status","under_review"));
        assertTrue(call("PUT",mine,"reviewer",TO_AUDITOR,409).toJson().contains("still open"));
        b.cert.getCollection("certification_projects").deleteMany(new Document());
        call("PUT",mine,"reviewer",TO_AUDITOR,200);
        assertEquals(List.of(),call("GET",admin,"admin",null,200).getList("rows",Document.class),"a draft is private");
        evidence("reviewer","letter.pdf",pdf("UID "+FULL,null),400);
        String paper=evidence("reviewer","letter.pdf",pdf("letter",null),200).get("request",Document.class).getList("files",Document.class).getFirst().getString("id");
        call("POST",mine+"/agree","reviewer",new Document("agree",true),409);
        call("POST",mine+"/submit","reviewer",null,200);
        call("POST",mine+"/submit","reviewer",null,409);
        send(req(mine+"/files/"+paper,"reviewer-two").build(),404);

        String id=call("GET",admin,"admin-helper",null,200).getList("rows",Document.class).getFirst().getString("id"),path=admin+"/"+id;
        assertTrue(call("GET",path+"/files/"+paper+"/picture","admin-helper",null,200).getString("image").length()>100);
        var row=call("GET",path,"admin-helper",null,200);
        assertEquals(false,row.get("can_decide"));
        var look=new Document("recommend",true).append("comment","Energy auditor certificate seen {}").append("version",row.get("version"));
        call("GET",path,"reviewer",null,403);
        call("POST",path+"/decision","admin-helper",new Document("decision","approved").append("version",row.get("version")),403);
        call("POST",path+"/check","admin-helper",new Document(look).append("version",1),409);
        row=call("POST",path+"/check","admin-helper",look,200);
        assertFalse(call("GET",mine,"reviewer",null,200).toJson().contains("certificate seen"),"the advice stays inside the team");
        call("POST",path+"/decision","admin",new Document("decision","changes_requested").append("version",row.get("version")),400);
        call("POST",path+"/decision","admin",new Document("decision","changes_requested").append("comment","Add your certificate {}").append("version",row.get("version")),200);
        call("POST",mine+"/submit","reviewer",null,200);
        row=call("GET",path,"admin",null,200);
        assertEquals("approved",call("POST",path+"/decision","admin",new Document("decision","approved").append("version",row.get("version")),200).get("status"));
        assertEquals("reviewer",b.users.find(new Document("id","reviewer")).first().get("role"),"nothing changes before the person agrees");
        call("POST",mine+"/agree","reviewer",new Document("agree",false),400);
        b.identity.getCollection("auth_sessions").insertOne(new Document("_id","s").append("uid","reviewer"));
        var done=call("POST",mine+"/agree","reviewer",new Document("agree",true),200);
        assertTrue(done.getString("public_id").matches("AUD-[0-9A-F]{10}"));

        var user=b.users.find(new Document("id","reviewer")).first();
        assertEquals(List.of("auditor","pending","EA-12345","reviewer@example.org"),List.of(user.get("role"),user.get("auditor_status"),user.get("credential"),user.get("email")));
        assertFalse(user.containsKey("reviewer_status") || user.containsKey("kyc_verified_at"));
        assertEquals("REVIEWER",user.getList("role_history",Document.class).getFirst().get("old_id"));
        assertEquals(0,b.identity.getCollection("auth_sessions").countDocuments());
        var form=b.db.getCollection("professional_kyc").find(new Document("_id","reviewer")).first();
        assertEquals(List.of("auditor","changes_requested"),List.of(form.get("role"),form.get("status")));
        var end=call("GET",path,"admin",null,200);
        assertEquals("completed",end.get("status"));
        assertTrue(end.get("agreement",Document.class).getString("text").contains("Reviewer to Auditor"));
        assertEquals(List.of("requested","checked","changes_requested","requested","approved","agreed"),end.getList("history",Document.class).stream().map(h -> h.get("action")).toList());
        assertEquals("Hari Helper",end.getList("history",Document.class).get(1).get("by"));
        assertEquals(5,b.db.getCollection("professional_kyc_documents").countDocuments(new Document("reviewer_id","reviewer")),"the documents stay");
    }

    @Test void roleChangeCanBeRefusedOrWithdrawnAndTheIdCounts() throws Exception {
        String mine="professional/role-change",admin="admin/portal/professional-role-changes/";
        b.cert.getCollection("certification_types").insertOne(new Document("code","IGBC").append("active",true));
        var details=new Document("experience_years",4).append("specialisation","").append("rating_systems",List.of("IGBC")).append("project_types",List.of("Commercial"));
        var ask=new Document("reason","I want to review buildings.").append("details",details);
        call("PUT",mine,"auditor",new Document(ask).append("details",new Document(details).append("rating_systems",List.of("OLD"))),400);
        call("PUT",mine,"auditor",ask,200);
        call("POST",mine+"/withdraw","auditor",null,200);
        call("PUT",mine,"auditor",ask,200);
        call("POST",mine+"/submit","auditor",null,200);
        String id=b.db.getCollection("professional_role_changes").find(new Document("open",true)).first().getString("id");
        call("POST",admin+id+"/decision","admin",new Document("decision","rejected").append("comment","Not qualified").append("version",2),200);
        var after=call("GET",mine,"auditor",null,200);
        assertNull(after.get("request"));
        assertEquals(List.of("rejected","withdrawn"),after.getList("past",Document.class).stream().map(p -> p.get("status")).toList());
        call("PUT",mine,"auditor",ask,200);
        call("POST",mine+"/submit","auditor",null,200);
        id=b.db.getCollection("professional_role_changes").find(new Document("open",true)).first().getString("id");
        call("POST",admin+id+"/decision","admin",new Document("decision","approved").append("version",2),200);
        b.users.updateOne(new Document("id","auditor"),new Document("$set",new Document("auditor_status","suspended")));
        call("POST",mine+"/agree","auditor",new Document("agree",true),409);
        b.users.updateOne(new Document("id","auditor"),new Document("$set",new Document("auditor_status","approved")));
        b.users.updateOne(new Document("id","reviewer"),new Document("$set",new Document("public_id","REV-000041")));
        assertEquals("REV-000042",call("POST",mine+"/agree","auditor",new Document("agree",true),200).get("public_id"));
        var user=b.users.find(new Document("id","auditor")).first();
        assertEquals(List.of("reviewer","pending_documents",5,List.of("IGBC")),List.of(user.get("role"),user.get("reviewer_status"),user.get("max_workload"),user.get("rating_systems")));
    }
}

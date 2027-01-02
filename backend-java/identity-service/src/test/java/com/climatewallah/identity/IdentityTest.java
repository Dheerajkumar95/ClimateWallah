package com.climatewallah.identity;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import static com.mongodb.client.model.Updates.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class IdentityTest {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class MailTestConfig {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        TestDelivery testDelivery() { return new TestDelivery(); }
    }

    static final class TestDelivery implements OtpDelivery {
        final Map<String,String> codes=new java.util.concurrent.ConcurrentHashMap<>();
        public void send(String email,String code,String purpose) {
            if ("failed@example.org".equals(email))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
            codes.put(email,code);
        }
    }

    @Autowired TestDelivery mail;
    @Autowired com.mongodb.client.MongoClient mongo;

    static final String NAME = "cw_identity_preview_t" + UUID.randomUUID().toString().substring(0,8);
    static final String SECRET = Tokens.random();
    @DynamicPropertySource
    static void config(DynamicPropertyRegistry properties) {
        properties.add("cw.identity.database", () -> NAME);
        properties.add("cw.identity.secret", () -> SECRET);
        properties.add("cw.identity.address-failures", () -> 12);
        properties.add("cw.identity.uri", () -> "mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    final HttpClient http = HttpClient.newHttpClient();
    final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(4);
    static final String LOGIN = """
        {"identifier":"CLI-01","password":"Testing987"}
        """;

    @BeforeEach void seed() {
        db.getCollection("users").insertOne(new Document("id","abc").append("role","client")
                .append("public_id","CLI-01").append("password_hash",bcrypt.encode("Testing987")));
    }

    @AfterEach void cleanup() {
        assertEquals(NAME,db.getName());
        for (String name : db.listCollectionNames()) db.getCollection(name).deleteMany(new Document());
    }

    HttpResponse<String> call(String path, String body, Map<String,String> cookies, boolean csrf) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + (path.startsWith("/") ? path : "/api/auth/" + path)));
        if (body != null) req.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        var header = new StringJoiner("; ");
        cookies.forEach((k,v) -> header.add(k + "=" + v));
        if (!cookies.isEmpty()) req.header("Cookie",header.toString());
        if (csrf) req.header("X-CSRF-Token",cookies.get("csrf_token"));
        return http.send(req.build(),HttpResponse.BodyHandlers.ofString());
    }

    Map<String,String> extract(HttpResponse<String> response) {
        Map<String,String> cookies = new HashMap<>();
        for (String line : response.headers().allValues("Set-Cookie")) {
            var pair = line.split(";",2)[0].split("=",2);
            assertTrue(line.contains("Secure") && line.contains("SameSite=Lax"));
            assertEquals(!pair[0].equals("csrf_token"),line.contains("HttpOnly"));
            cookies.put(pair[0],pair[1]);
        }
        return cookies;
    }

    Map<String,String> login() throws Exception {
        var response = call("login",LOGIN,Map.of(),false);
        assertEquals(200,response.statusCode());
        assertFalse(response.body().contains("password_hash"));
        assertEquals(3,extract(response).size());
        return extract(response);
    }

    /** The FastAPI forms show the same sentence. */
    private static final String WEAK="Password must be at least 8 characters with upper, lower and numeric characters.";

    @Test void loginRefreshAndRevocation() throws Exception {
        var original = login();
        var profile = call("me",null,original,false);
        assertEquals(200, profile.statusCode());
        long access = profile.headers().firstValueAsLong("X-Access-Until").orElseThrow();
        assertTrue(access > Instant.now().getEpochSecond());
        assertTrue(profile.headers().firstValueAsLong("X-Idle-Until").orElseThrow() > access);
        assertEquals(403,call("refresh","",original,false).statusCode());
        var sessions = db.getCollection("auth_sessions");
        Date deadline = Date.from(Instant.now().plusSeconds(3600));
        sessions.updateOne(new Document(),set("expires",deadline));
        var renewed = call("refresh","",original,true);
        assertEquals(200,renewed.statusCode());
        assertEquals(deadline,sessions.find().first().getDate("expires"));
        var first = extract(renewed);
        assertNotEquals(original.get("cw_refresh"),first.get("cw_refresh"));
        var second = call("refresh","",original,true);
        assertEquals(200,second.statusCode());
        assertFalse(extract(second).containsKey("cw_refresh"));
        sessions.updateOne(new Document(),set("grace",new Date(0)));
        assertEquals(401,call("refresh","",original,true).statusCode());
        var active = call("refresh?active=true","",first,true);
        assertEquals(200,active.statusCode());
        assertTrue(sessions.find().first().getDate("expires").after(deadline));
        var latest = extract(active);
        assertEquals(403,call("logout","",latest,false).statusCode());
        assertEquals(200,call("logout","",latest,true).statusCode());
        assertEquals(401,call("me",null,original,false).statusCode());
        assertEquals(401,call("refresh","",latest,true).statusCode());
    }

    @Test void guessingOverManyAccountsStopsOnlyThatAddress() throws Exception {
        java.util.function.BiFunction<String,String,Integer> login=(body,address) -> {
            var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/auth/login")).header("Content-Type","application/json")
                    .header("X-Forwarded-For",address).POST(HttpRequest.BodyPublishers.ofString(body)).build();
            try { return http.send(req,HttpResponse.BodyHandlers.discarding()).statusCode(); }
            catch (Exception e) { throw new IllegalStateException(e); }
        };
        for (int i=0;i<12;i++) assertEquals(401,login.apply("{\"identifier\":\"person"+i+"\",\"password\":\"Wrong987654\"}","203.0.113.5"));
        assertEquals(429,login.apply(LOGIN,"203.0.113.5"));
        assertEquals(200,login.apply(LOGIN,"203.0.113.6"));
        // The right password does not wipe the failures of the address.
        db.getCollection("login_attempts").updateMany(new Document(),set("expires",Date.from(Instant.now().minusSeconds(1))));
        assertEquals(200,login.apply(LOGIN,"203.0.113.5"));
    }

    @Test void expirationAndAccountState() throws Exception {
        var cookies = login();
        assertEquals(401,call("me",null,Map.of("access_token","bad"),false).statusCode());
        assertEquals(200,call("refresh-csrf",null,Map.of("cw_refresh",cookies.get("cw_refresh")),false).statusCode());
        db.getCollection("auth_sessions").updateOne(new Document(),set("expires",new Date(0)));
        assertEquals(401,call("me",null,cookies,false).statusCode());
        assertEquals(401,call("refresh","",cookies,true).statusCode());
        cookies = login();
        db.getCollection("users").updateOne(new Document(),set("active",false));
        assertEquals(401,call("me",null,cookies,false).statusCode());
    }

    @Test void resetConsumesOtpOnce() throws Exception {
        var cookies = login();
        var challenges = db.getCollection("pending_password_resets");
        challenges.insertOne(new Document("user_id","abc").append("attempts",0)
                .append("expires_at",Instant.now().plusSeconds(300).toString()).append("otp_hash",bcrypt.encode("123456")));
        String reset = """
            {"identifier":"CLI-01","otp":"123456","new_password":"Changed123","confirm_password":"Changed123"}
            """;
        assertEquals(400,call("password/reset",reset.replace("123456","111111"),Map.of(),false).statusCode());
        assertEquals(200,call("password/reset",reset,Map.of(),false).statusCode());
        assertEquals(400,call("password/reset",reset,Map.of(),false).statusCode());
        assertEquals(401,call("me",null,cookies,false).statusCode());
        assertEquals(401,call("login",LOGIN,Map.of(),false).statusCode());
        assertEquals(200,call("login",LOGIN.replace("Testing987","Changed123"),Map.of(),false).statusCode());
    }

    @Test void dedicatedAdminRoutesRespectAccountType() throws Exception {
        var prefix = "/api/admin/auth/";
        assertEquals(401, call(prefix+"login", LOGIN, Map.of(), false).statusCode());
        assertEquals(0, db.getCollection("auth_sessions").countDocuments());
        var client = login();
        assertEquals(401, call(prefix+"me", null, client, false).statusCode());
        assertEquals(403, call(prefix+"logout", "", client, true).statusCode());
        assertEquals(200, call("me", null, client, false).statusCode());
        db.getCollection("admins").insertOne(new Document("id","admin-1").append("login_id","operator")
                .append("delegated",true).append("password_hash",bcrypt.encode("Testing987")));
        var response = call(prefix+"login", LOGIN.replace("CLI-01","operator"), Map.of(), false);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("operator"));
        assertFalse(response.body().contains("password_hash"));
        var cookies = extract(response);
        assertEquals(200, call(prefix+"me", null, cookies, false).statusCode());
        assertEquals(403, call(prefix+"logout", "", cookies, false).statusCode());
        assertEquals(200, call(prefix+"logout", "", cookies, true).statusCode());
        assertEquals(401, call(prefix+"me", null, cookies, false).statusCode());
    }


    @Test void contentAuthorizationRechecksAccountAndCsrf() throws Exception {
        String path = "/internal/content/authorize?write=";
        var client = login();
        var inbox = "/internal/notifications/authorize?write=true";
        assertEquals(403,call(inbox,"",client,false).statusCode());
        assertEquals(200,call(inbox,"",client,true).statusCode());
        assertEquals(401,call(path+"false","",client,false).statusCode());
        var admins = db.getCollection("admins");
        admins.insertOne(new Document("id","cms").append("login_id","writer")
                .append("email","writer@example.org").append("password_hash",bcrypt.encode("Testing987")));
        var cookies = extract(call("/api/admin/auth/login",LOGIN.replace("CLI-01","writer"),Map.of(),false));
        assertEquals(200,call(path+"false","",cookies,false).statusCode());
        assertEquals(403,call(path+"true","",cookies,false).statusCode());
        assertEquals(200,call(path+"true","",cookies,true).statusCode());
        admins.updateOne(new Document("id","cms"),new Document("$set",new Document("delegated",true)));
        assertEquals(403,call(path+"true","",cookies,true).statusCode());
    }


    @Test void profileIsScopedAndRejectsPrivilegeChanges() throws Exception {
        var client = login();
        var path = "/api/workspace/profile";
        assertEquals(401,call(path,null,Map.of(),false).statusCode());
        String cookie = "access_token="+client.get("access_token")+"; csrf_token="+client.get("csrf_token");
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Cookie",cookie).header("Content-Type","application/json");
        var edit = HttpRequest.BodyPublishers.ofString(new Document("name","  Anita  ").toJson());
        assertEquals(403,http.send(req.PUT(edit).build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        req.header("X-CSRF-Token",client.get("csrf_token"));
        for (String key : List.of("role","email","public_id","password_hash","phone")) {
            var payload = new Document(key,"admin").toJson();
            assertEquals(422,http.send(req.PUT(HttpRequest.BodyPublishers.ofString(payload)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
        }
        var result = http.send(req.PUT(edit).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,result.statusCode());
        assertEquals("Anita",Document.parse(result.body()).getString("name"));
        var saved = call(path,null,client,false);
        assertFalse(saved.body().contains("password_hash"));
        assertEquals("Anita",Document.parse(saved.body()).getString("name"));
        db.getCollection("profile_avatars").insertOne(new Document("user_id","abc").append("role","reviewer")
                .append("data",new org.bson.types.Binary(new byte[]{1})));
        assertEquals(404,call(path+"/avatar",null,client,false).statusCode());
    }

    @Test void passwordRotationRevokesAdminSession() throws Exception {
        String prefix = "/api/admin/auth/";
        db.getCollection("admins").insertOne(new Document("id","ops").append("login_id","operator")
                .append("password_hash",bcrypt.encode("Testing987")));
        String loginBody = LOGIN.replace("CLI-01","operator");
        var cookies = extract(call(prefix+"login",loginBody,Map.of(),false));
        var change = new Document("current_password","Testing987").append("new_password","NewSecret456")
                .append("confirm_password","NewSecret456");
        String path = prefix+"change-password";
        assertEquals(401,call(path,change.toJson(),login(),true).statusCode());
        assertEquals(403,call(path,change.toJson(),cookies,false).statusCode());
        assertEquals(400,call(path,change.toJson().replace("Testing987","incorrect"),cookies,true).statusCode());
        var weak = call(path,change.toJson().replace("NewSecret456","short"),cookies,true);
        assertEquals(422,weak.statusCode());
        assertEquals(WEAK,Document.parse(weak.body()).get("detail"));
        assertEquals(200,call(path,change.toJson(),cookies,true).statusCode());
        assertEquals(401,call(prefix+"me",null,cookies,false).statusCode());
        assertEquals(401,call(prefix+"login",loginBody,Map.of(),false).statusCode());
        assertEquals(200,call(prefix+"login",loginBody.replace("Testing987","NewSecret456"),Map.of(),false).statusCode());
    }


    @Test void energyIdentityRequiresApprovalAndRevokesImmediately() throws Exception {
        String path="/internal/energy/authorize?write=true";
        var users=db.getCollection("users");
        users.updateOne(new Document("id","abc"),set("role","auditor"));
        var cookies=login();
        assertEquals(403,call(path,"",cookies,true).statusCode());
        assertEquals(200,call("/internal/credentials/authorize?write=true","",cookies,true).statusCode());
        users.updateOne(new Document("id","abc"),set("auditor_status","approved"));
        assertEquals(403,call(path,"",cookies,false).statusCode());
        var granted=call(path,"",cookies,true);
        assertEquals(200,granted.statusCode());
        assertFalse(granted.body().contains("password_hash"));
        users.updateOne(new Document("id","abc"),set("auditor_status","suspended"));
        assertEquals(403,call(path,"",cookies,true).statusCode());
    }


    @Test void profileImagesAreScopedAndReencoded() throws Exception {
        var client=login();
        var path="/api/workspace/profile/avatar";
        var url=URI.create("http://127.0.0.1:"+port+path);
        var cookie="access_token="+client.get("access_token")+"; csrf_token="+client.get("csrf_token");
        var bytes=new java.io.ByteArrayOutputStream();
        bytes.write("--avatar\r\nContent-Disposition: form-data; name=\"file\"; filename=\"avatar.png\"\r\nContent-Type: image/png\r\n\r\n".getBytes());
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(512,128,2),"png",bytes);
        bytes.write("\r\n--avatar--\r\n".getBytes());
        var upload=HttpRequest.newBuilder(url).header("Cookie",cookie).header("Content-Type","multipart/form-data; boundary=avatar")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray()));
        assertEquals(403,http.send(upload.build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        var response=http.send(upload.header("X-CSRF-Token",client.get("csrf_token")).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode(),response.body());
        assertTrue(Document.parse(response.body()).getString("avatar_url").startsWith(path+"?version="));
        var get=HttpRequest.newBuilder(url).header("Cookie",cookie);
        var image=http.send(get.GET().build(),HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200,image.statusCode());
        var png=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(image.body()));
        assertEquals(256,png.getWidth());
        assertEquals(64,png.getHeight());
        assertEquals(403,http.send(get.DELETE().build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        var removed=http.send(get.header("X-CSRF-Token",client.get("csrf_token")).DELETE().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,removed.statusCode());
        assertNull(Document.parse(removed.body()).get("avatar_url"));
        assertEquals(404,call(path,null,client,false).statusCode());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->AvatarImage.clean(new byte[]{1,2,3}));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->AvatarImage.clean(new byte[AvatarImage.LIMIT+1]));
    }

    @Test void dashboardPreferencesAreRoleBound() throws Exception {
        var client=login();
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/workspace/dashboard/preferences"))
                .header("Cookie","access_token="+client.get("access_token")+"; csrf_token="+client.get("csrf_token"))
                .header("Content-Type","application/json");
        var payload=new Document("density","compact").append("order",List.of("bills","energy"));
        req.PUT(HttpRequest.BodyPublishers.ofString(payload.toJson()));
        assertEquals(403,http.send(req.build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        req.header("X-CSRF-Token",client.get("csrf_token"));
        assertEquals(200,http.send(req.build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        for (var invalid:List.of(List.of("leads"),List.of("energy","energy"),List.of("assigned"))) {
            req.PUT(HttpRequest.BodyPublishers.ofString(new Document("order",invalid).toJson()));
            assertEquals(422,http.send(req.build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        }
        var saved=db.getCollection("users").find(new Document("id","abc")).first().get("dashboard_preferences",Document.class);
        assertEquals("compact",saved.get("density"));
        assertEquals(List.of("bills","energy"),saved.get("order"));
        assertEquals(List.of(),saved.get("hidden"));
    }


    private HttpResponse<String> submit(String path,Document body) throws Exception {
        return call(path,body.toJson(),Map.of(),false);
    }

    private Document contact(String email) {
        return new Document("email",email).append("password","TestStrong2026").append("name","New Client")
                .append("organization","Example").append("phone","1234567890");
    }

    @Test void registrationOtpIsPrivateSingleUseAndRecoveryRotatesCredentials() throws Exception {
        String email="newclient@example.org";
        var form=contact(email).append("role","admin");
        var registered=submit("client/register",form);
        assertEquals(202,registered.statusCode(),registered.body());
        String code=mail.codes.get(email);
        assertNotNull(code);
        assertFalse(registered.body().contains(code));
        var pending=db.getCollection("pending_registrations").find(new Document("email",email)).first();
        assertFalse(pending.containsKey("password"));
        assertTrue(bcrypt.matches(code,pending.getString("otp_hash")));
        var proof=new Document("email",email);
        assertEquals(429,submit("client/resend-otp",proof).statusCode());
        assertEquals(400,submit("client/verify-otp",proof.append("otp",code.equals("123456")?"654321":"123456")).statusCode());
        var verified=submit("client/verify-otp",proof.append("otp",code));
        assertEquals(200,verified.statusCode(),verified.body());
        var profile=Document.parse(verified.body());
        assertEquals("client",profile.get("role"));
        assertTrue(profile.getString("public_id").startsWith("CLI-"));
        assertFalse(verified.body().contains("password_hash"));
        assertEquals(404,submit("client/verify-otp",proof).statusCode());
        assertEquals(409,submit("client/register",form).statusCode());
        var cookies=extract(verified);
        assertEquals(200,call("me",null,cookies,false).statusCode());
        var recovery=new Document("identifier",email);
        var result=submit("password/forgot",recovery);
        assertEquals(200,result.statusCode(),result.body());
        assertEquals(result.body(),submit("password/forgot",new Document("identifier","unknown@example.org")).body());
        var reset=recovery.append("otp",mail.codes.get(email)).append("new_password","ChangedSecret999").append("confirm_password","ChangedSecret999");
        var weak=submit("password/reset",new Document(reset).append("new_password","nodigits").append("confirm_password","nodigits"));
        assertEquals(422,weak.statusCode());
        assertEquals(WEAK,Document.parse(weak.body()).get("detail"));
        weak=submit("client/register",contact("weak@example.org").append("password","short"));
        assertEquals(422,weak.statusCode());
        assertEquals(WEAK,Document.parse(weak.body()).get("detail"));
        assertEquals(200,submit("password/reset",reset).statusCode());
        assertEquals(401,call("me",null,cookies,false).statusCode());
        assertEquals(400,submit("password/reset",reset).statusCode());
    }

    @Test void expiryAndDeliveryFailureDoNotActivateAccount() throws Exception {
        var table=db.getCollection("pending_registrations");
        assertEquals(503,submit("client/register",contact("failed@example.org")).statusCode());
        assertEquals(0,table.countDocuments());
        String email="expired@example.org";
        assertEquals(202,submit("client/register",contact(email)).statusCode());
        table.updateOne(new Document("email",email),set("expires_at",Instant.EPOCH.toString()));
        assertEquals(410,submit("client/verify-otp",new Document("email",email).append("otp",mail.codes.get(email))).statusCode());
        assertEquals(0,db.getCollection("users").countDocuments(new Document("email",email)));
    }

    @Test void professionalVerificationDoesNotGrantApproval() throws Exception {
        var catalog=mongo.getDatabase(NAME.replace("cw_identity_","cw_cert_")).getCollection("certification_types");
        var reviewer=contact("reviewer@example.org").append("project_types",List.of("Office")).append("city","Delhi")
                .append("rating_systems",List.of("IGBC"));
        var entry=new Document("code","IGBC").append("active",true);
        try {
            assertEquals(400,submit("reviewer/register",reviewer).statusCode());
            catalog.insertOne(entry);
            assertEquals(422,submit("reviewer/register",reviewer).statusCode());
            reviewer.put("project_types",List.of("Commercial"));
            assertEquals(202,submit("reviewer/register",reviewer).statusCode());
            var code=mail.codes.get("reviewer@example.org");
            var verified=submit("reviewer/verify-otp",new Document("email","reviewer@example.org").append("otp",code));
            assertEquals(200,verified.statusCode(),verified.body());
            assertEquals("pending_documents",Document.parse(verified.body()).get("reviewer_status"));
        } finally { catalog.deleteOne(new Document("code","IGBC")); }
        var applicant=contact("auditor@example.org").append("credential","Professional").append("qualification","Engineer")
                .append("specialization","Power").append("city","Delhi");
        assertEquals(202,submit("/api/energy/auditor/apply",applicant).statusCode());
        var account=submit("/api/energy/auditor/verify",applicant.append("otp",mail.codes.get("auditor@example.org")));
        assertEquals(200,account.statusCode(),account.body());
        assertEquals("pending",Document.parse(account.body()).get("auditor_status"));
    }

}

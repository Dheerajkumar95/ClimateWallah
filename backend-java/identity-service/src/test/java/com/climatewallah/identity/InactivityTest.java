package com.climatewallah.identity;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Seven days of inactivity end a session. The clock is controlled, so nothing waits. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class InactivityTest {
    static final class Hands extends Clock {
        volatile Instant now=Instant.now();
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        void pass(Duration time) { now=now.plus(time); }
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class Time {
        @Bean @Primary Hands hands() { return new Hands(); }
    }
    static final String NAME="cw_identity_preview_i"+UUID.randomUUID().toString().substring(0,8);
    @DynamicPropertySource static void config(DynamicPropertyRegistry properties) {
        properties.add("cw.identity.database",()->NAME);
        properties.add("cw.identity.secret",Tokens::random);
        properties.add("cw.identity.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }
    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    @Autowired Hands clock;
    final HttpClient http=HttpClient.newHttpClient();
    final Map<String,String> jar=new HashMap<>();

    @AfterEach void drop() {
        assertEquals(NAME,db.getName());
        for (String name:db.listCollectionNames()) db.getCollection(name).deleteMany(new Document());
    }
    int call(String verb,String path,String body) throws Exception {
        var cookies=new StringJoiner("; ");
        jar.forEach((k,v)->cookies.add(k+"="+v));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/auth/"+path)).header("Content-Type","application/json")
                .method(verb,HttpRequest.BodyPublishers.ofString(body));
        if (!jar.isEmpty()) request.header("Cookie",cookies.toString()).header("X-CSRF-Token",jar.get("csrf_token"));
        var reply=http.send(request.build(),HttpResponse.BodyHandlers.ofString());
        if (reply.statusCode()==200) for (String line:reply.headers().allValues("Set-Cookie")) {
            var pair=line.split(";",2)[0].split("=",2);
            jar.put(pair[0],pair[1]);
        }
        return reply.statusCode();
    }
    void login() throws Exception {
        db.getCollection("users").insertOne(new Document("id","u1").append("role","client").append("public_id","CLI-01")
                .append("password_hash",new BCryptPasswordEncoder(4).encode("Testing987")));
        assertEquals(200,call("POST","login","{\"identifier\":\"CLI-01\",\"password\":\"Testing987\"}"));
    }

    @Test void activityExtendsTheSessionAndSevenIdleDaysEndIt() throws Exception {
        login();
        for (int visit=0;visit<3;visit++) {
            clock.pass(Duration.ofDays(6));
            assertEquals(401,call("GET","me",""),"the short access token must not outlive fifteen minutes");
            assertEquals(200,call("POST","refresh?active=true",""));
            assertEquals(200,call("GET","me",""));
        }
        clock.pass(Duration.ofDays(7).plusSeconds(1));
        assertEquals(401,call("GET","me",""));
        assertEquals(401,call("POST","refresh?active=true",""));
    }

    @Test void backgroundRenewalDoesNotCountAsActivity() throws Exception {
        login();
        for (int day=0;day<6;day++) {
            clock.pass(Duration.ofDays(1));
            assertEquals(200,call("POST","refresh",""));
        }
        clock.pass(Duration.ofDays(1).minusSeconds(60));
        assertEquals(200,call("POST","refresh",""));
        assertEquals(200,call("GET","me",""));
        clock.pass(Duration.ofSeconds(61));
        assertEquals(401,call("GET","me",""));
        assertEquals(401,call("POST","refresh",""));
    }
}

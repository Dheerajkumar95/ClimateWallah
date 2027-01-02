package com.climatewallah.platform.web;

import com.mongodb.client.*;
import com.mongodb.client.gridfs.GridFSBuckets;
import java.io.ByteArrayInputStream;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.env.MockEnvironment;
import static com.mongodb.client.model.Filters.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
class LettersTest {
    static final MongoClient client=MongoClients.create("mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    final MongoDatabase db=client.getDatabase("fixture_m"+UUID.randomUUID().toString().substring(0,8));
    final MongoCollection<Document> users=db.getCollection("users"),queue=db.getCollection("outgoing_mail");
    final MockEnvironment env=new MockEnvironment().withProperty("EMAIL_ENABLED","true").withProperty("SMTP_HOST","127.0.0.1").withProperty("SMTP_USERNAME","desk@example.org")
            .withProperty("SMTP_PASSWORD","synthetic").withProperty("CW_MAIL_PREVIEW_RECIPIENT","asha@example.org,new@example.org,desk@example.org,client1@gmail.com");
    final List<Mailer.Letter> sent=Collections.synchronizedList(new ArrayList<>());
    volatile boolean down;
    Instant now=Instant.parse("2030-01-01T00:00:00Z");
    final Clock clock=new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    };
    final Mailer mailer=new Mailer(env) {
        @Override public void send(Letter letter) throws Exception {
            if (down) throw new java.io.IOException("closed");
            sent.add(letter);
        }
    };
    final Letters letters=new Letters(mailer,db,users,clock,false);

    @BeforeEach void person() { users.insertOne(new Document("id","u1").append("email","asha@example.org").append("name","Asha <b>")); }
    @AfterEach void drop() { db.drop(); }
    @AfterAll static void close() { client.close(); }

    private String state(String key) { return queue.find(eq("_id",key)).first().getString("state"); }

    @Test void aNoticeIsDeliveredOnceWithEscapedNames() {
        for (int i=0;i<2;i++) letters.post("a","u1","Subject",Letters.message("Review {} now.","R&D <script>"),true);
        assertTrue(letters.work());
        assertFalse(letters.work());
        letters.post("a","u1","Subject",Letters.message("Again"),true);
        assertFalse(letters.work());
        var letter=sent.getFirst();
        assertEquals(1,sent.size());
        assertEquals("asha@example.org",letter.to());
        assertEquals("Hello Asha <b>,\n\nReview R&D <script> now.\n\nRegards,\nClimateWallah",letter.text());
        assertTrue(letter.html().contains("Hello Asha &lt;b&gt;,"));
        assertTrue(letter.html().contains("Review <b>R&amp;D &lt;script&gt;</b> now."));
        assertEquals("SENT",state("a"));
        assertNull(queue.find().first().get("text"),"finished records do not keep the words");
    }

    @Test void aStoppedServerDelaysTheNotice() {
        down=true;
        letters.post("a","u1","Subject",Letters.message("Text"),false);
        for (int minutes:List.of(1,5,30,120)) {
            assertTrue(letters.work());
            assertEquals("READY",state("a"));
            assertFalse(letters.work(),"not before the waiting time");
            now=now.plus(Duration.ofMinutes(minutes));
        }
        down=false;
        assertTrue(letters.work());
        assertEquals("SENT",state("a"));
        assertEquals(1,sent.size());
    }

    @Test void aNoticeThatNeverArrivesIsMarkedAndKept() {
        down=true;
        letters.post("a","u1","Subject",Letters.message("Text"),false);
        for (int i=0;i<5;i++) {
            assertTrue(letters.work());
            now=now.plus(Duration.ofHours(3));
        }
        assertFalse(letters.work());
        assertEquals("FAILED",state("a"));
        assertEquals("Text",queue.find().first().get("text"));
    }

    @Test void anotherInstanceContinuesAfterACrash() {
        letters.post("a","u1","Subject",Letters.message("Text"),false);
        queue.updateOne(eq("_id","a"),new Document("$set",new Document("state","RUNNING").append("attempts",1).append("due",Date.from(now.plusSeconds(300)))));
        assertFalse(letters.work());
        now=now.plusSeconds(301);
        assertTrue(letters.work());
        assertEquals("a",sent.getFirst().id(),"the same id gives the same Message-ID");
        assertEquals("SENT",state("a"));
    }

    @Test void theRecipientIsReadAtTheDelivery() {
        letters.post("a","u1","Subject",Letters.message("Text"),false);
        users.updateOne(eq("id","u1"),new Document("$set",new Document("email","new@example.org")));
        letters.work();
        assertEquals("new@example.org",sent.getFirst().to());
    }

    @Test void demonstrationAndUnlistedPeopleReceiveNothing() {
        users.insertMany(List.of(new Document("id","demo").append("email","new@example.org").append("is_demo",true),
                new Document("id","off").append("email","new@example.org").append("outbound_email_disabled",true),
                new Document("id","sales").append("email","client1@gmail.com"),new Document("id","other").append("email","other@example.org"),new Document("id","none")));
        for (String id:List.of("demo","off","sales","other","none","missing")) {
            letters.post(id,id,"Subject",Letters.message("Text"),false);
            assertTrue(letters.work());
            assertEquals("SKIPPED",state(id));
        }
        assertFalse(letters.now("new@example.org","Subject",Letters.message("Text"),List.of()));
        assertFalse(letters.now("client1@gmail.com","Subject",Letters.message("Text"),List.of()));
        assertFalse(letters.now("other@example.org","Subject",Letters.message("Text"),List.of()));
        assertTrue(sent.isEmpty());
    }

    @Test void theDeskAndFilesAreSupported() {
        letters.desk("desk","New enquiry",Letters.message("Text"));
        var id=GridFSBuckets.create(db,"files").uploadFromStream("x",new ByteArrayInputStream("content".getBytes()));
        letters.post("file","u1","Welcome",Letters.message("Text"),false,new Document("bucket","files").append("id",id).append("name","स्वागत.pdf").append("type","application/pdf"));
        while (letters.work()) { }
        assertEquals(Set.of("desk@example.org","asha@example.org"),Set.of(sent.get(0).to(),sent.get(1).to()));
        var file=sent.stream().filter(letter -> !letter.files().isEmpty()).findFirst().orElseThrow().files().getFirst();
        assertEquals("स्वागत.pdf",file.name());
        assertArrayEquals("content".getBytes(),file.content());
    }

    @Test void nothingIsStoredWhileMailIsOff() {
        env.setProperty("EMAIL_ENABLED","false");
        letters.post("a","u1","Subject",Letters.message("Text"),false);
        assertEquals(0,queue.countDocuments());
        assertFalse(letters.now("asha@example.org","Subject",Letters.message("Text"),List.of()));
    }

    @Test void theAnswerTellsWhetherTheServerAccepted() {
        assertTrue(letters.now("Asha@example.org","Subject",Letters.message("Text"),List.of()));
        down=true;
        assertFalse(letters.now("asha@example.org","Subject",Letters.message("Text"),List.of()));
    }

    @Test void onlySafeAddressesAreLinked() {
        for (var row:Map.of("https://example.org/","https://example.org","http://localhost:3000","http://localhost:3000","http://example.org","","javascript:alert(1)","","https://a.org/'><b>","").entrySet()) {
            env.setProperty("FRONTEND_URL",row.getKey());
            assertEquals(row.getValue(),mailer.site());
        }
    }
}

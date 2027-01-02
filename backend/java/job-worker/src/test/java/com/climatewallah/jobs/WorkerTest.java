package com.climatewallah.jobs;

import com.mongodb.client.*;
import com.rabbitmq.client.ConnectionFactory;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_JOBS",matches="true")
class WorkerTest {
    static class Time extends Clock {
        Instant now=Instant.parse("2026-12-01T00:00:00Z");
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now,zone); }
        void advance(int seconds) { now=now.plusSeconds(seconds); }
    }
    private final Time clock=new Time();
    private final String name="cw_jobs_preview_"+UUID.randomUUID().toString().replace("-","").substring(0,16);
    private final String uri=System.getenv("CW_TEST_AMQP");
    private MongoClient client;
    private MongoDatabase db;
    private Inbox inbox;
    private QueueBus bus;

    @BeforeEach void start() throws Exception {
        client=MongoClients.create("mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
        db=client.getDatabase(name);
        inbox=new Inbox(db,clock);
        bus=new QueueBus(uri,name);
    }

    @Test void statusNamesDeadAndLateJobsAndSilence() throws Exception {
        db.getCollection("inbox").insertMany(List.of(new Document("state","DEAD"),new Document("state","READY").append("due",Date.from(clock.now.minusSeconds(1000))),
                new Document("state","READY").append("due",Date.from(clock.now))));
        var status=new Status(db,clock);
        clock.advance(30);
        var server=status.listen(0);
        try {
            var url=java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/metrics");
            var text=java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(url).build(),java.net.http.HttpResponse.BodyHandlers.ofString()).body();
            assertTrue(text.contains("cw_jobs{state=\"dead\"} 1\n") && text.contains("cw_jobs{state=\"overdue\"} 1\n") && text.contains("cw_worker_silence_seconds 30\n"),text);
            status.alive();
            assertTrue(status.text().contains("cw_worker_silence_seconds 0\n"));
        } finally { server.stop(0); }
    }

    @AfterEach void stop() throws Exception {
        try {
            if (bus!=null) {
                bus.close();
                var factory=new ConnectionFactory();
                factory.setUri(uri);
                try (var conn=factory.newConnection(); var ch=conn.createChannel()) {
                    for (var kind:Job.Kind.values()) {
                        ch.queueDelete(bus.queue(kind));
                        ch.queueDelete(bus.queue(kind)+".failed");
                    }
                }
            }
        } finally {
            if (db!=null) db.drop();
            if (client!=null) client.close();
        }
    }

    private Job job(Job.Kind kind) {
        return new Job(UUID.randomUUID(),kind,UUID.randomUUID(),1,clock.instant().plusSeconds(300));
    }

    @Test void allChannelsAndRedelivery() throws Exception {
        var requests=db.getCollection("requests");
        for (var kind:Job.Kind.values()) {
            var j=job(kind);
            requests.insertOne(new Document("_id",j.reference().toString()).append("revision",0));
            var guard=and(eq("_id",j.reference().toString()),eq("revision",0));
            assertTrue(Outbox.commit(requests,guard,inc("revision",1),j));
            assertFalse(Outbox.commit(requests,guard,inc("revision",1),j));
            bus.publish(j);
        }
        assertThrows(java.io.IOException.class,()->Outbox.relay(requests,j->{throw new java.io.IOException();}));
        assertEquals(4,requests.countDocuments(exists("pendingJobs.0")));
        for (int i=0;i<10;i++) Worker.tick(db,bus,inbox);
        assertEquals(0,requests.countDocuments(exists("pendingJobs.0")));
        assertEquals(4,db.getCollection("inbox").countDocuments(eq("state","DONE")));
        assertEquals(2,db.getCollection("mail_preview").countDocuments());
        assertEquals(1,db.getCollection("notifications").countDocuments());
        assertEquals(1,db.getCollection("analysis_requests").countDocuments());
    }

    @Test void backoffDeadLetterAndReplay() throws Exception {
        Job j=job(Job.Kind.EMAIL);
        assertTrue(inbox.accept(j));
        assertFalse(inbox.accept(new Job(j.eventId(),j.kind(),UUID.randomUUID(),1,j.expires())));
        AtomicInteger executions=new AtomicInteger();
        Inbox.Handler unavailable=ignored->{executions.incrementAndGet();throw new java.io.IOException();};
        for (int delay : List.of(5,10,20)) {
            assertTrue(inbox.work(unavailable));
            assertFalse(inbox.work(unavailable));
            clock.advance(delay);
        }
        assertTrue(inbox.work(unavailable));
        assertTrue(inbox.quarantine(bus));
        assertFalse(inbox.quarantine(bus));
        assertEquals(4,executions.get());
        var factory=new ConnectionFactory();
        factory.setUri(uri);
        try (var conn=factory.newConnection(); var channel=conn.createChannel()) {
            var failed=channel.basicGet(bus.queue(j.kind())+".failed",true);
            assertNotNull(failed);
            assertEquals(j.eventId().toString(),failed.getProps().getMessageId());
        }
        assertTrue(inbox.replay(j.kind(),j.eventId()));
        assertFalse(inbox.replay(j.kind(),j.eventId()));
        assertTrue(inbox.work(job->Worker.preview(db,job)));
        assertEquals(1,db.getCollection("mail_preview").countDocuments());
    }

    @Test void expiredOtpNeverRuns() throws Exception {
        Job j=job(Job.Kind.OTP);
        inbox.accept(j);
        clock.advance(300);
        assertTrue(inbox.work(ignored->fail("expired OTP")));
        assertTrue(inbox.quarantine(bus));
        assertFalse(inbox.replay(j.kind(),j.eventId()));
    }

    @Test void staleLeaseAndRepeatedEffect() throws Exception {
        Job j=job(Job.Kind.NOTIFICATION);
        inbox.accept(j);
        assertTrue(inbox.work(first->{
            Worker.preview(db,first);
            assertFalse(inbox.work(ignored->fail("active lease")));
            clock.advance(61);
            assertTrue(new Inbox(db,clock).work(second->Worker.preview(db,second)));
            throw new java.io.IOException("stale worker");
        }));
        assertEquals(1,db.getCollection("notifications").countDocuments());
        assertEquals(1,db.getCollection("inbox").countDocuments(eq("state","DONE")));
    }
    private UUID insertAudit(boolean consent) {
        var id=UUID.randomUUID();
        var expected=new ArrayList<String>();
        var bills=new ArrayList<Document>();
        for (int i=0;i<12;i++) {
            String month=java.time.YearMonth.of(2025,4).plusMonths(i).toString();
            expected.add(month);
            var data=new Document("account","synthetic").append("provider","test").append("month",month)
                    .append("meter","A").append("kwh",120).append("payable",800).append("pf",0.88);
            bills.add(new Document("audit_id",id.toString()).append("month",month).append("id","bill"+i)
                    .append("confirmed",true).append("data",data));
        }
        var audit=new Document("id",id.toString()).append("client_id","c").append("input_revision",1)
                .append("expected",expected).append("start",expected.getFirst()).append("area",240);
        var input=new Document("audit",audit).append("actor",new Document("id","c").append("role","client"))
                .append("bills",bills).append("rules",List.of()).append("consent",consent);
        db.getCollection("requests").insertOne(new Document("_id",id.toString()).append("revision",1).append("input",input));
        return id;
    }

    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_AI",matches="true")
    void pythonReportRoundTripAndDuplicate() throws Exception {
        var source=db.getCollection("requests");
        var bridge=new AnalysisBridge(source,Integer.parseInt(System.getenv("CW_AI_BRIDGE_PORT")),System.getenv("CW_AI_BRIDGE_TOKEN"));
        for (boolean consent:List.of(false,true)) {
            var id=insertAudit(consent);
            Job job=bridge.submit(id,1);
            assertThrows(IllegalStateException.class,()->bridge.submit(id,1));
            Worker.tick(db,bus,inbox,bridge);
            var record=source.find(eq("_id",id.toString())).first();
            assertEquals("READY",record.getString("analysisState"));
            var report=record.get("report",Document.class);
            assertEquals(job.eventId().toString(),report.getString("id"));
            assertEquals(1440.0,report.get("summary",Document.class).getDouble("total_kwh"));
            assertEquals(consent?"not_configured":"not_requested",report.get("ai",Document.class).getString("status"));
            bus.publish(job);
            Worker.tick(db,bus,inbox,bridge);
            assertEquals(report,source.find(eq("_id",id.toString())).first().get("report"));
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_AI",matches="true")
    void staleRequestInvalidInputAndRecovery() throws Exception {
        var source=db.getCollection("requests");
        int port=Integer.parseInt(System.getenv("CW_AI_BRIDGE_PORT"));
        var bridge=new AnalysisBridge(source,port,System.getenv("CW_AI_BRIDGE_TOKEN"));
        var id=insertAudit(false);
        bridge.submit(id,1);
        source.updateOne(eq("_id",id.toString()),inc("revision",1));
        Worker.tick(db,bus,inbox,bridge);
        assertFalse(source.find(eq("_id",id.toString())).first().containsKey("report"));

        var bad=insertAudit(false);
        source.updateOne(eq("_id",bad.toString()),set("input.bills.0.confirmed",false));
        bridge.submit(bad,1);
        Worker.tick(db,bus,inbox,bridge);
        assertEquals("INPUT_REJECTED",source.find(eq("_id",bad.toString())).first().getString("analysisState"));

        var retry=insertAudit(false);
        Job job=bridge.submit(retry,1);
        Worker.tick(db,bus,inbox,new AnalysisBridge(source,port,"x".repeat(48)));
        assertEquals("READY",db.getCollection("inbox").find(eq("_id",job.key())).first().getString("state"));
        clock.advance(5);
        Worker.tick(db,bus,inbox,bridge);
        assertEquals("READY",source.find(eq("_id",retry.toString())).first().getString("analysisState"));
    }

    @Test void revokedOrStaleInputsAreRejectedBeforeHttp() throws Exception {
        var source = db.getCollection("requests");
        var bridge = new AnalysisBridge(source, 1, "a".repeat(48));
        for (var patch : List.of(set("input.actor.active",false),set("input.audit.client_id","another"),
                set("input.audit.input_revision",2),unset("input.consent"))) {
            var id = insertAudit(false);
            var job = bridge.submit(id,1);
            source.updateOne(eq("_id",id.toString()),patch);
            bridge.run(job);
            var record = source.find(eq("_id",id.toString())).first();
            assertEquals("INPUT_REJECTED", record.getString("analysisState"));
            assertFalse(record.containsKey("report"));
        }
    }

}

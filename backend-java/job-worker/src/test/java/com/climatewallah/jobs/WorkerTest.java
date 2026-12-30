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
}

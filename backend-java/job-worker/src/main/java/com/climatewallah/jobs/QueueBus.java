package com.climatewallah.jobs;

import com.rabbitmq.client.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bson.Document;

/** One channel per single-threaded relay/consumer loop. */
final class QueueBus implements AutoCloseable, Outbox.Publisher {
    private final Connection connection;
    private final Channel channel;
    private final String prefix;
    private final AtomicBoolean returned = new AtomicBoolean();

    QueueBus(String uri,String namespace) throws Exception {
        if (!namespace.matches("cw_jobs_preview_[a-z0-9_]{1,25}")) throw new IllegalArgumentException("Preview only");
        prefix=namespace+".v1.";
        var factory=new ConnectionFactory();
        factory.setUri(uri);
        factory.setAutomaticRecoveryEnabled(false);
        factory.setConnectionTimeout(4000);
        connection=factory.newConnection("cw-jobs");
        try {
            channel=connection.createChannel();
            channel.confirmSelect();
            channel.addReturnListener(message -> returned.set(true));
            for (Job.Kind kind : Job.Kind.values()) {
                channel.queueDeclare(queue(kind),true,false,false,null);
                channel.queueDeclare(queue(kind)+".failed",true,false,false,null);
            }
        } catch (Exception e) {
            connection.abort();
            throw e;
        }
    }

    String queue(Job.Kind kind) { return prefix+kind.name().toLowerCase(Locale.ROOT); }

    @Override public void publish(Job job) throws Exception {
        send(queue(job.kind()),job.eventId().toString(),job.encode());
    }

    void failed(Job job, String code) throws Exception {
        send(queue(job.kind())+".failed",job.eventId().toString(),
                new Document("eventId",job.eventId().toString()).append("reason",code));
    }

    private void send(String queue,String id,Document body) throws Exception {
        var properties=new AMQP.BasicProperties.Builder().messageId(id).deliveryMode(2)
                .contentType("application/json").build();
        returned.set(false);
        channel.basicPublish("",queue,true,properties,body.toJson().getBytes(StandardCharsets.UTF_8));
        channel.waitForConfirmsOrDie(5000);
        if (returned.get()) throw new IllegalStateException("Unroutable job");
    }

    boolean receive(Job.Kind kind,Inbox inbox) throws Exception {
        var message=channel.basicGet(queue(kind),false);
        if (message==null) return false;
        long tag=message.getEnvelope().getDeliveryTag();
        Job job;
        try {
            byte[] bytes=message.getBody();
            if (bytes.length>2048) throw new IllegalArgumentException();
            job=Job.decode(Document.parse(new String(bytes,StandardCharsets.UTF_8)));
            if (job.kind()!=kind || !job.eventId().toString().equals(message.getProps().getMessageId()))
                throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            // Do not forward malformed content or arbitrary headers into diagnostics.
            String id=UUID.randomUUID().toString();
            send(queue(kind)+".failed",id,new Document("reason","INVALID_ENVELOPE").append("id",id));
            channel.basicAck(tag,false);
            return true;
        }
        if (!inbox.accept(job)) failed(job,"EVENT_ID_CONFLICT");
        channel.basicAck(tag,false);
        return true;
    }

    @Override public void close() { connection.abort(); }
}

package com.climatewallah.platform.web;

import com.mongodb.client.*;
import com.mongodb.client.gridfs.GridFSBuckets;
import com.mongodb.client.model.*;
import java.io.ByteArrayOutputStream;
import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.slf4j.*;
import org.springframework.web.util.HtmlUtils;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/**
 * Notices by mail. The owning service stores each notice in its own database and delivers it in the background, so a slow or
 * stopped mail server never delays or loses a decision. The recipient is read again right before the delivery.
 */
public final class Letters implements AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(Letters.class);
    private static final Duration LEASE=Duration.ofMinutes(5);
    /** A due notice normally leaves within seconds. */
    private static final Duration LATE=Duration.ofMinutes(15);
    private static final List<Duration> WAITS=List.of(Duration.ofMinutes(1),Duration.ofMinutes(5),Duration.ofMinutes(30),Duration.ofHours(2));
    /** Addresses of the sales demonstration. They belong to nobody in the project and never receive mail. */
    private static final java.util.regex.Pattern DEMO=java.util.regex.Pattern.compile("(client|auditor|reviewer)[1-3]@gmail[.]com");

    /** The same words for a plain and for a formatted reader. */
    public record Body(String text,String html) {}

    private final Mailer mailer;
    private final MongoDatabase db;
    private final MongoCollection<Document> queue,users;
    private final Clock clock;
    private final Semaphore wake=new Semaphore(0);
    private final Thread worker;
    private volatile boolean open=true;

    public Letters(Mailer mailer,MongoDatabase db,MongoCollection<Document> users) { this(mailer,db,users,Clock.systemUTC(),true); }

    Letters(Mailer mailer,MongoDatabase db,MongoCollection<Document> users,Clock clock,boolean background) {
        this.mailer=mailer;
        this.db=db;
        this.users=users;
        this.clock=clock;
        queue=db.getCollection("outgoing_mail");
        if (mailer.enabled()) queue.createIndex(new Document("state",1).append("due",1));
        if (background && mailer.enabled()) {
            OpenWork.gauge("cw.mail","state","overdue",queue,() -> and(in("state","READY","RUNNING"),lt("due",Date.from(clock.instant().minus(LATE)))));
            OpenWork.gauge("cw.mail","state","failed",queue,() -> eq("state","FAILED"));
        }
        worker=background && mailer.enabled() ? Thread.ofVirtual().name("letters").start(this::loop) : null;
    }

    public Mailer mailer() { return mailer; }

    /** Replaces each {} by a value, which is escaped and set in bold for a formatted reader. */
    public static Body message(String words,Object... values) {
        var text=new StringBuilder();
        var html=new StringBuilder();
        var parts=words.split("\\{\\}",-1);
        for (int i=0;i<parts.length;i++) {
            text.append(parts[i]);
            html.append(HtmlUtils.htmlEscape(parts[i],"UTF-8"));
            if (i==parts.length-1) continue;
            String value=Objects.toString(values[i],"");
            text.append(value);
            html.append("<b>").append(HtmlUtils.htmlEscape(value,"UTF-8")).append("</b>");
        }
        return new Body(text.toString(),"<p>"+html+"</p>");
    }

    /** Stores a notice for an account. The same key is stored once. Nothing is kept while mail is switched off. */
    public void post(String key,String user,String subject,Body body,boolean greeting) { post(key,user,subject,body,greeting,null); }

    /** A file names a GridFS bucket of the same database, the file in it, and its name and type for the reader. */
    public void post(String key,String user,String subject,Body body,boolean greeting,Document file) {
        if (user==null) return;
        store(key,new Document("user_id",user).append("greeting",greeting),subject,body,file);
    }

    public void desk(String key,String subject,Body body) { store(key,new Document("desk",true),subject,body,null); }

    private void store(String key,Document row,String subject,Body body,Document file) {
        if (!mailer.enabled()) return;
        row.append("subject",subject).append("text",body.text()).append("html",body.html()).append("state","READY").append("attempts",0)
                .append("due",Date.from(clock.instant())).append("created",Date.from(clock.instant()));
        if (file!=null) row.append("file",file);
        try {
            queue.updateOne(eq("_id",key),new Document("$setOnInsert",row),new UpdateOptions().upsert(true));
            wake.release();
        } catch (com.mongodb.MongoException failure) {
            // The decision is already stored, and the application shows it. A missing mail must not undo it.
            log.error("Notice could not be stored for delivery ({})",failure.getClass().getSimpleName());
        }
    }

    /** Sends at once and tells whether the mail server accepted the message. It never throws. */
    public boolean now(String address,String subject,Body body,List<Mailer.Attachment> files) {
        try {
            if (!mailer.enabled() || !reachable(address,users.find(eq("email",address.toLowerCase(Locale.ROOT))).first())) return false;
            mailer.send(new Mailer.Letter(null,address,subject,body.text(),frame(body.html()),files));
            return true;
        } catch (Exception failure) {
            log.warn("Mail was not accepted ({})",failure.getClass().getSimpleName());
            return false;
        }
    }

    private boolean reachable(String address,Document user) {
        return address!=null && !address.isBlank() && !DEMO.matcher(address.strip().toLowerCase(Locale.ROOT)).matches()
                && (user==null || !Boolean.TRUE.equals(user.get("is_demo")) && !Boolean.TRUE.equals(user.get("outbound_email_disabled")))
                && mailer.permitted(address);
    }

    private void loop() {
        while (open) {
            try {
                while (open && work()) { }
                if (wake.tryAcquire(15,TimeUnit.SECONDS)) wake.drainPermits();
            } catch (InterruptedException stop) {
                return;
            } catch (RuntimeException unavailable) {
                if (!open) return;
                log.warn("Mail queue unavailable ({})",unavailable.getClass().getSimpleName());
                try { Thread.sleep(5000); } catch (InterruptedException stop) { return; }
            }
        }
    }

    /** Delivers one due notice. The lease lets another instance continue after a crash. */
    boolean work() {
        var now=clock.instant();
        String token=UUID.randomUUID().toString();
        var row=queue.findOneAndUpdate(and(in("state","READY","RUNNING"),lte("due",Date.from(now))),
                combine(set("state","RUNNING"),set("lease",token),set("due",Date.from(now.plus(LEASE))),inc("attempts",1)),
                new FindOneAndUpdateOptions().sort(new Document("due",1).append("_id",1)).returnDocument(ReturnDocument.AFTER));
        if (row==null) return false;
        int attempts=row.getInteger("attempts");
        String state;
        try {
            state=attempts>WAITS.size()+1 ? "FAILED" : deliver(row);
        } catch (Exception failure) {
            log.warn("Notice was not accepted, attempt {} ({})",attempts,failure.getClass().getSimpleName());
            state=attempts>WAITS.size() ? "FAILED" : "READY";
        }
        var change=combine(set("state",state),set("due",Date.from(clock.instant().plus(state.equals("READY") ? WAITS.get(attempts-1) : Duration.ZERO))),unset("lease"));
        // A finished record proves the delivery. It does not need the words any more.
        if (Set.of("SENT","SKIPPED").contains(state)) change=combine(change,unset("text"),unset("html"),unset("file"));
        queue.updateOne(and(eq("_id",row.get("_id")),eq("lease",token)),change);
        return true;
    }

    private String deliver(Document row) throws Exception {
        boolean desk=Boolean.TRUE.equals(row.get("desk"));
        var user=desk ? null : users.find(eq("id",row.get("user_id"))).first();
        if (!desk && user==null) return "SKIPPED";
        String to=desk ? mailer.desk() : Objects.toString(user.get("email"),"");
        if (!reachable(to,user)) return "SKIPPED";
        String text=row.getString("text"),html=row.getString("html");
        if (Boolean.TRUE.equals(row.get("greeting"))) {
            String name=Objects.toString(user.get("name"),"").isBlank() ? "there" : user.getString("name");
            text="Hello "+name+",\n\n"+text+"\n\nRegards,\nClimateWallah";
            html="<p>Hello "+HtmlUtils.htmlEscape(name,"UTF-8")+",</p>"+html+"<p>Regards,<br/>ClimateWallah</p>";
        }
        var files=new ArrayList<Mailer.Attachment>();
        if (row.get("file") instanceof Document file) {
            var content=new ByteArrayOutputStream();
            GridFSBuckets.create(db,file.getString("bucket")).downloadToStream(file.getObjectId("id"),content);
            files.add(new Mailer.Attachment(file.getString("name"),file.getString("type"),content.toByteArray()));
        }
        mailer.send(new Mailer.Letter(row.getString("_id"),to,row.getString("subject"),text,frame(html),files));
        return "SENT";
    }

    /** The frame of the existing service mails. */
    static String frame(String body) {
        return """
                <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="margin:0;padding:0;background:#eff5f2;font-family:Arial,Helvetica,sans-serif;color:#243447">
                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background:#eff5f2"><tr><td align="center" style="padding:24px 12px">
                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:600px;background:white;border:1px solid #dce3e9;border-radius:12px;overflow:hidden">
                <tr><td style="background:#103e34;border-bottom:4px solid #10a878;padding:22px 28px;color:white"><div style="font-size:24px;font-weight:bold;letter-spacing:-.5px">ClimateWallah</div><div style="font-size:11px;color:#bcdfd1;margin-top:5px;letter-spacing:1px">BUILDINGS &nbsp; / &nbsp; ENERGY &nbsp; / &nbsp; IMPACT</div></td></tr>
                <tr><td style="padding:28px;line-height:1.65;font-size:15px;overflow-wrap:anywhere">"""+body+"""
                </td></tr>
                <tr><td style="padding:20px 28px;background:#f8fafb;border-top:1px solid #dce3e9;color:#64748b;font-size:12px;line-height:1.6"><strong style="color:#243447">ClimateWallah</strong><br>Automated service notification from your ClimateWallah workspace.<br>For help, use the contact details provided by your account administrator.</td></tr>
                </table></td></tr></table></body></html>""";
    }

    @Override public void close() {
        open=false;
        if (worker==null) return;
        wake.release();
        try {
            // A delivery that has started may finish. Everything else stays stored.
            if (!worker.join(Duration.ofSeconds(20))) worker.interrupt();
        } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
    }
}

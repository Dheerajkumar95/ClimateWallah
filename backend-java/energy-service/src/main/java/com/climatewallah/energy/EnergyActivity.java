package com.climatewallah.energy;

import com.climatewallah.platform.web.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.CONFLICT;

@Component
@Profile("energy-preview")
final class EnergyActivity implements AutoCloseable {
    private final MongoDatabase db;
    private final MongoCollection<Document> inbox,earnings;
    private final Letters letters;
    private static final Set<String> SOURCES=Set.of("energy_audits","energy_visits","energy_requests",
            "energy_assets","energy_actions","energy_scenarios","energy_documents","energy_messages","energy_bills","energy_reviews");

    EnergyActivity(MongoClient client,MongoDatabase db,@Value("${cw.energy.inbox:}") String views,
                   @Value("${cw.energy.pay-database:}") String pay,
                   @Value("${cw.energy.identity-database:}") String ids,org.springframework.core.env.Environment env) {
        if (pay.isBlank()) pay=db.getName().replaceFirst("^cw_energy_preview_","cw_pay_preview_");
        if (!pay.matches("cw_pay_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Disposable payments required");
        earnings=client.getDatabase(pay).getCollection("reviewer_earnings");
        this.db=db;
        if (ids.isBlank()) ids=db.getName().replaceFirst("^cw_energy_preview_","cw_identity_preview_");
        if (!ids.matches("cw_identity_preview_[a-z0-9_]{1,30}")) throw new IllegalArgumentException("Preview databases required");
        letters=new Letters(new Mailer(env),db,client.getDatabase(ids).getCollection("users"));
        if (views.isBlank()) views=db.getName().replaceFirst("^cw_energy_preview_","cw_views_preview_");
        if (!views.matches("cw_views_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Disposable inbox required");
        inbox=client.getDatabase(views).getCollection("notifications");
        for (var name : SOURCES)
            db.getCollection(name).createIndex(new Document("pendingActivity.id",1),new IndexOptions().sparse(true));
        replay();
    }

    static Document event(Document audit,EnergyWorkspace.Actor actor,String event,Document details,String title) {
        String id=UUID.randomUUID().toString();
        String at=Instant.now().toString();
        var record=new Document("id",id).append("audit_id",audit.get("id")).append("actor_id",actor.id())
                .append("actor_role",actor.role()).append("actor_name",actor.name()).append("event",event)
                .append("details",details).append("created_at",at);
        var pending=new Document("id",id).append("record",record);
        String target=audit.getString("client".equals(actor.role()) ? "auditor_id" : "client_id");
        if (title!=null && target!=null && !target.isBlank()) {
            pending.append("notice",new Document("id",id).append("key",id).append("title",title)
                    .append("message",title).append("user_id",target).append("created_at",at).append("read",false));
        }
        if (Boolean.TRUE.equals(audit.get("is_demo"))) {
            for (String key : List.of("record","notice")) if (pending.get(key) instanceof Document item)
                item.append("is_demo",true).append("demo_batch_id",audit.get("demo_batch_id"));
        }
        return pending;
    }

    void insert(String source,Document item,Document event) {
        var rows=db.getCollection(source);
        rows.insertOne(new Document(item).append("pendingActivity",List.of(event)));
        flush(rows,event);
    }

    void change(String source,Bson filter,Bson mutation,Document event) {
        var rows=db.getCollection(source);
        var result=rows.updateOne(and(filter,exists("pendingActivity.99",false)),
                combine(mutation,push("pendingActivity",event)));
        if (result.getMatchedCount()==0) throw new ResponseStatusException(CONFLICT);
        flush(rows,event);
    }

    private void flush(MongoCollection<Document> rows,Document event) {
        // Stable IDs allow replay even if the process stopped between either write and the acknowledgement.
        String id=event.getString("id");
        var options=new UpdateOptions().upsert(true);
        if (event.get("issueReview") instanceof String rid) {
            db.getCollection("energy_reviews").updateOne(and(eq("id",rid),eq("status","pending")),set("status","issued"));
            if (event.get("earning") instanceof Document claim)
                earnings.updateOne(eq("_id","energy-"+claim.get("project_id")),new Document("$setOnInsert",claim),options);
        }
        if (event.containsKey("record")) db.getCollection("energy_events").updateOne(eq("_id",id),new Document("$setOnInsert",event.get("record")),options);
        if (Boolean.TRUE.equals(event.get("invalidate"))) {
            var record=event.get("record",Document.class);
            var auditId=record.get("audit_id");
            var audits=db.getCollection("energy_audits");
            var condition=and(eq("id",auditId),ne("status","deleted"),ne("appliedBillEvents",id));
            var stamp=Instant.now().toString();
            var updates=combine(inc("input_revision",1),set("report_inputs_changed",true),
                    set("updated_at",stamp),addToSet("appliedBillEvents",id));
            long reopened=audits.updateOne(and(condition,eq("status","completed"),ne("auditor_id",null)),
                    combine(updates,set("status","under_review"),set("review_reopened_at",stamp))).getModifiedCount();
            if (reopened==0) audits.updateOne(condition,updates);
        }
        if (event.get("notice") instanceof Document notice)
            { inbox.updateOne(eq("_id",id),new Document("$setOnInsert",notice),options); mail(notice); }
        for (var alert : event.getList("alerts",Document.class,List.of())) {
            var row=new Document(alert);
            boolean both=Boolean.TRUE.equals(row.remove("mail"));
            inbox.updateOne(eq("_id",alert.get("id")),new Document("$setOnInsert",row),options);
            if (both) mail(alert);
        }
        rows.updateOne(eq("pendingActivity.id",id),pull("pendingActivity",new Document("id",id)));
    }

    /** The person sees every step of an audit in the application. The same title also goes out by mail, unless that is switched off. */
    private void mail(Document notice) {
        if (!letters.mailer().setting("ENERGY_EMAIL_NOTIFICATIONS",true)) return;
        String title=notice.getString("title");
        letters.post("energy-"+notice.get("id"),notice.getString("user_id"),"ClimateWallah: "+title,new Letters.Body(
                title+" — sign in to view the audit.",Letters.message(title).html()+"<p>Sign in to view the audit.</p>"),false);
    }

    @Override public void close() { letters.close(); }

    /** Sends at once, for answers that tell the administrator whether the mail went out. */
    boolean send(String address,String subject,Letters.Body body) { return letters.now(address,subject,body,List.of()); }

    void replay() {
        for (String source : SOURCES) {
            var rows=db.getCollection(source);
            try (var cursor=rows.find(exists("pendingActivity.id")).projection(new Document("pendingActivity",1)).iterator()) {
                while (cursor.hasNext()) for (var event : cursor.next().getList("pendingActivity",Document.class)) flush(rows,event);
            }
        }
    }
}

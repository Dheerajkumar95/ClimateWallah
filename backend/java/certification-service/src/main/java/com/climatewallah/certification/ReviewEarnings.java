package com.climatewallah.certification;

import java.math.*;
import java.util.*;
import org.bson.Document;
import static com.climatewallah.certification.Checklist.*;
import static com.climatewallah.certification.ProjectStore.*;
import static com.mongodb.client.model.Filters.*;

/** Store the pending ledger entry with the final decision. Replay by project id after an interrupted delivery. */
final class ReviewEarnings {
    static void stage(ProjectStore store,Document p,Document changes){
        String reviewer=p.getString("reviewer_id");
        if(reviewer==null||!reviewer.equals(p.get("forwarded_by"))||free(p)||yes(p,"is_demo"))return;
        var settings=store.policy();
        if(!yes(settings,"paid_mode"))return;
        long base=((Number)settings.getOrDefault("reviewer_project_earning_paise",29900)).longValue();
        if(base<=0)return;
        var user=store.users.find(and(eq("id",reviewer),eq("role","reviewer"),ne("is_demo",true),eq("demo_batch_id",null))).first();
        if(user==null)return;
        var rate=yes(doc(user,"payout_profile"),"gst_registered")?settings.getOrDefault("gst_rate",18):0;
        long tax=BigDecimal.valueOf(base).multiply(new BigDecimal(rate.toString())).movePointLeft(2).setScale(0,RoundingMode.HALF_UP).longValueExact();
        changes.append("pending_review_earning",new Document("id",uid()).append("project_id",p.get("id")).append("project_name",p.get("name"))
                .append("reviewer_id",reviewer).append("kind","project_review").append("professional_role","reviewer")
                .append("assignment_version",p.getOrDefault("assignment_version",0)).append("payment_mode","live")
                .append("base_paise",base).append("gst_rate",rate).append("gst_paise",tax).append("gross_paise",Math.addExact(base,tax))
                .append("currency","INR").append("created_at",now()).append("status","pending"));
    }
    static void deliver(ProjectStore store,Document p){
        var claim=doc(p,"pending_review_earning");
        if(claim.isEmpty())return;
        String id=p.getString("id");
        try{
            store.pay.getCollection("reviewer_earnings").updateOne(eq("_id","cert-"+id),new Document("$setOnInsert",claim),
                    new com.mongodb.client.model.UpdateOptions().upsert(true));
            store.projects.updateOne(and(eq("id",id),eq("pending_review_earning.id",claim.get("id"))),
                    new Document("$unset",new Document("pending_review_earning","")));
        }catch(com.mongodb.MongoException ex){
            org.slf4j.LoggerFactory.getLogger(ReviewEarnings.class).warn("Earning delivery pending for project {}",id);
        }
    }
}

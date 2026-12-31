package com.climatewallah.payments;

import com.climatewallah.platform.web.Periodic;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.payments.Billing.*;

/** Tells professionals and administrators in the application that a paid plan ends soon or has ended. The free mode has no plans. */
@Component
@Profile("payments-preview")
final class PlanReminders implements AutoCloseable {
    private final Billing b;
    private final Periodic timer;

    PlanReminders(Billing b,@Value("${cw.reminders.first:PT1M}") Duration first) {
        this.b=b;
        timer=new Periodic("Plan reminders",first,Duration.ofHours(6),this::run);
    }

    void run() {
        var policy=b.settings.find(eq("id","billing")).first();
        if (policy==null || !yes(policy,"paid_mode")) return;
        var professionals=b.users.find(and(eq("active",true),ne("is_demo",true),exists("subscription.ends_at"),
                or(and(eq("role","reviewer"),eq("reviewer_status","approved"),eq("requires_subscription",true)),
                        and(eq("role","auditor"),eq("auditor_status","approved")))));
        for (var user:professionals) {
            if (yes(Prices.plan(policy,user),"complimentary")) continue;
            var plan=Prices.subscription(user,false);
            if (plan.get("ends_at")==null) continue;
            boolean active=yes(plan,"active");
            long days=number(plan,"days_remaining",0);
            if (active && days!=7 && days!=3 && days!=1) continue;
            String id=user.getString("id"),level=active?"warning":"error",
                    key=active?"plan-expiry-"+plan.get("ends_at")+"-"+days:"plan-expired-"+plan.get("ends_at"),
                    title=active?"Professional plan expiring soon":"Professional plan expired",
                    message=active?"Your professional plan expires in "+days+" day(s). Renew it to keep receiving assignments."
                            :"Renew your professional plan to receive new assignments. Your existing earnings remain available.";
            if (!b.notify(id,key+"-"+id,title,message,level)) continue;
            String name=Objects.toString(user.get("name"),"");
            if (name.isBlank()) name="auditor".equals(user.get("role"))?"Auditor":"Reviewer";
            for (var admin:b.identity.getCollection("admins").find().projection(new Document("id",1)).limit(100))
                if (admin.get("id") instanceof String to) b.notify(to,"admin-"+key+"-"+id+"-"+to,title,name+" · "+message,level);
        }
    }

    @Override public void close() { timer.close(); }
}

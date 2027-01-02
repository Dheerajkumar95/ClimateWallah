package com.climatewallah.certification;

import com.climatewallah.platform.web.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.certification.Checklist.*;

/** Invitation mail for teams and projects. The invitation itself always works in the application, also without mail. */
@Component
@Profile("project-preview")
final class Invitations implements AutoCloseable {
    private static final DateTimeFormatter UNTIL=DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a 'IST'",Locale.US).withZone(ZoneId.of("Asia/Kolkata"));
    private final ProjectStore store;
    private final Periodic reminders;
    record Guest(String email,String expires) {}

    Invitations(ProjectStore store,@Value("${cw.reminders.first:PT1M}") Duration first) {
        this.store=store;
        reminders=new Periodic("Invitation reminders",first,Duration.ofHours(6),() -> remind(Instant.now()));
    }

    /** Returns sent, unavailable or demo. The page explains the last two to the owner. */
    String send(Document owner,Guest guest,String project,boolean reminder) {
        if (yes(owner,"is_demo")) return "demo";
        var mailer=store.letters.mailer();
        if (mailer.site().isEmpty()) return "unavailable";
        String label=(project==null?"Team":"Project")+" invitation";
        return store.letters.now(guest.email(),(reminder?"Reminder · ":"")+label+" · ClimateWallah",
                words(owner,guest,project,label,mailer.site()+(project==null?"/portal/join":"/portal/projects")),List.of())?"sent":"unavailable";
    }

    static Letters.Body words(Document owner,Guest guest,String project,String label,String link) {
        String who=ProjectStore.named(owner,"Your project owner");
        String organization=Objects.toString(owner.get("organization"),"");
        String target=project!=null && !project.isBlank()?project:organization.isBlank()?"a ClimateWallah workspace":organization;
        String until=UNTIL.format(Instant.parse(guest.expires()));
        return new Letters.Body(who+" invited you to "+target+". Sign in with "+guest.email()+" by "+until+". "+link,
                """
                <div style="color:#087555;font-weight:600">%s</div>
                <h1 style="font-size:24px;line-height:1.3">%s</h1>
                <p>%s invited you to collaborate. Sign in with <b>%s</b> to review this invitation.</p>
                <p style="margin:26px 0"><a style="background:#086447;color:white;border-radius:10px;padding:13px 22px;text-decoration:none" href="%s">Review invitation &#8594;</a></p>
                <p>Expires %s</p><p style="color:#536a65">If you were not expecting this invitation, ignore this email. No access is granted until you accept.</p>"""
                .formatted(label,HtmlUtils.htmlEscape(target,"UTF-8"),HtmlUtils.htmlEscape(who,"UTF-8"),HtmlUtils.htmlEscape(guest.email(),"UTF-8"),link,until));
    }

    /** Sends several invitations, four at a time, and returns how many were not delivered. */
    int send(Document owner,List<Guest> guests,String project) {
        if (guests.isEmpty()) return 0;
        try (var pool=Executors.newFixedThreadPool(Math.min(4,guests.size()),Thread.ofVirtual().factory())) {
            var results=guests.stream().map(guest -> pool.submit(() -> send(owner,guest,project,false))).toList();
            int missing=0;
            for (var result:results) if ("unavailable".equals(result.get())) missing++;
            return missing;
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            return guests.size();
        } catch (ExecutionException impossible) { throw new IllegalStateException(impossible); }
    }

    /** One reminder on the third day and one on the sixth. The mark on the invitation keeps a second instance from repeating it. */
    void remind(Instant now) {
        if (!store.letters.mailer().enabled()) return;
        var team=store.identity.getCollection("team_members");
        for (int day:List.of(3,6)) {
            var due=and(eq("status","pending"),gt("expires",now.plus(Duration.ofDays(day==3?1:0)).toString()),
                    lte("expires",now.plus(Duration.ofDays(7-day)).toString()),ne("reminders",day));
            for (var row:team.find(due).limit(200).into(new ArrayList<>())) {
                if (team.updateOne(and(due,eq("_id",row.get("_id"))),new Document("$addToSet",new Document("reminders",day))).getModifiedCount()==0) continue;
                var owner=store.users.find(and(eq("id",row.get("owner")),eq("active",true))).first();
                if (owner!=null) send(owner,new Guest(row.getString("email"),row.getString("expires")),null,true);
            }
        }
    }

    @Override public void close() { reminders.close(); }
}

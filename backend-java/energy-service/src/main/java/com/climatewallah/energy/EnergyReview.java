package com.climatewallah.energy;

import com.mongodb.client.MongoDatabase;
import jakarta.servlet.http.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.climatewallah.energy.EnergyActivity.event;
import com.climatewallah.energy.EnergyWorkspace.Actor;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyReview {
    private final EnergyWorkspace workspace;
    private final EnergyActivity activity;
    private final MongoDatabase db;

    EnergyReview(EnergyWorkspace workspace,EnergyActivity activity,MongoDatabase db) {
        this.workspace=workspace;
        this.activity=activity;
        this.db=db;
    }

    @ModelAttribute
    void authorize(HttpServletRequest req,HttpServletResponse resp) { workspace.authorize(req,resp); }

    private static String text(Map<String,Object> data,String key,int min,int max) {
        if (!(data.get(key) instanceof String value) || value.length()>max || value.length()<min)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        if (value.strip().length()<min) throw new ResponseStatusException(BAD_REQUEST);
        return value.strip();
    }

    private static String message(Map<String,Object> data) {
        if (data.size()!=1) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return text(data,"message",3,4000);
    }

    private static Document child(Document audit,String status) {
        var row=new Document("id",UUID.randomUUID().toString()).append("audit_id",audit.get("id"))
                .append("status",status).append("created_at",Instant.now().toString());
        if (Boolean.TRUE.equals(audit.get("is_demo"))) row.append("is_demo",true).append("demo_batch_id",audit.get("demo_batch_id"));
        return row;
    }

    @PostMapping("/audits/{id}/review/start")
    Document start(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        actor.require("auditor");
        var audit=workspace.audit(id,actor);
        String now=Instant.now().toString();
        activity.change("energy_audits",and(eq("id",id),eq("auditor_id",actor.id()),in("status","assigned","submitted","changes_requested")),
                combine(set("status","under_review"),set("review_started_at",now),set("updated_at",now)),
                event(audit,actor,"Auditor review started",new Document(),"Your energy audit is under review"));
        return new Document("ok",true).append("status","under_review");
    }

    @PostMapping("/audits/{id}/requests")
    Document request(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("auditor");
        var audit=workspace.audit(id,actor);
        if (!(body.get("months") instanceof List<?> input) || input.size()>24) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var months=new TreeSet<String>();
        for (Object item : input) {
            if (!(item instanceof String month) || !month.matches("[0-9]{4}-(0[1-9]|1[0-2])"))
                throw new ResponseStatusException(BAD_REQUEST);
            months.add(month);
        }
        String reason=text(body,"reason",1,2000);
        var row=child(audit,"open").append("months",List.copyOf(months)).append("reason",reason)
                .append("responses",List.of()).append("requested_by",actor.id()).append("requested_by_name",actor.name());
        var details=new Document("request_id",row.get("id")).append("months",row.get("months")).append("message",reason);
        activity.insert("energy_requests",row,event(audit,actor,"Additional information requested",details,"Additional audit information requested"));
        return new Document("ok",true).append("id",row.get("id"));
    }

    @PostMapping("/audits/{id}/requests/{rid}/respond")
    Document respond(@PathVariable String id,@PathVariable String rid,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("client");
        var audit=workspace.audit(id,actor);
        String value=message(body);
        var response=new Document("id",UUID.randomUUID().toString()).append("created_at",Instant.now().toString())
                .append("message",value).append("actor_id",actor.id()).append("actor_name",actor.name()).append("actor_role","client");
        var details=new Document("request_id",rid).append("response_id",response.get("id")).append("message",value);
        activity.change("energy_requests",and(eq("id",rid),eq("audit_id",id),ne("status","resolved")),
                combine(push("responses",response),set("status","responded"),set("updated_at",response.get("created_at"))),
                event(audit,actor,"Client supplied requested information",details,"Client responded to an audit request"));
        return new Document("ok",true).append("status","responded");
    }

    @PostMapping("/audits/{id}/requests/{rid}/resolve")
    Document resolve(@PathVariable String id,@PathVariable String rid,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("auditor");
        var audit=workspace.audit(id,actor);
        String value=message(body);
        activity.change("energy_requests",and(eq("id",rid),eq("audit_id",id),ne("status","resolved")),
                combine(set("status","resolved"),set("resolution",value),set("resolved_by",actor.id()),set("resolved_at",Instant.now().toString())),
                event(audit,actor,"Information request resolved",new Document("request_id",rid).append("message",value),"Audit information request resolved"));
        return new Document("ok",true).append("status","resolved");
    }

    static Instant parseSlot(Object raw) {
        if (!(raw instanceof String s)) throw new ResponseStatusException(BAD_REQUEST);
        try { return OffsetDateTime.parse(s).toInstant().truncatedTo(ChronoUnit.MICROS); }
        catch (DateTimeException error) { throw new ResponseStatusException(BAD_REQUEST); }
    }

    static String normalized(Instant instant) {
        return DateTimeFormatter.ofPattern(instant.getNano()==0 ? "uuuu-MM-dd'T'HH:mm:ssxxx" : "uuuu-MM-dd'T'HH:mm:ss.SSSSSSxxx",Locale.ROOT)
                .withZone(ZoneOffset.UTC).format(instant);
    }

    @PostMapping("/audits/{id}/visits")
    Document visit(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("auditor");
        var audit=workspace.audit(id,actor);
        if (!(body.get("slots") instanceof List<?> slots) || slots.isEmpty() || slots.size()>10)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var dates=new TreeSet<Instant>();
        for (Object value : slots) {
            var slot=parseSlot(value);
            if (!slot.isAfter(Instant.now())) throw new ResponseStatusException(BAD_REQUEST);
            dates.add(slot);
        }
        String purpose=text(body,"purpose",1,1000);
        var row=child(audit,"proposed").append("purpose",purpose).append("slots",dates.stream().map(EnergyReview::normalized).toList());
        activity.insert("energy_visits",row,event(audit,actor,"Site visit proposed",
                new Document("visit_id",row.get("id")).append("purpose",purpose),"Site visit requested"));
        return new Document("ok",true);
    }

    @PostMapping("/audits/{id}/visits/{vid}/accept")
    Document accept(@PathVariable String id,@PathVariable String vid,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("client");
        var audit=workspace.audit(id,actor);
        String slot=text(body,"slot",1,80);
        if (!parseSlot(slot).isAfter(Instant.now())) throw new ResponseStatusException(CONFLICT);
        activity.change("energy_visits",and(eq("id",vid),eq("audit_id",id),eq("slots",slot),eq("status","proposed")),
                combine(set("status","confirmed"),set("selected",slot)),
                event(audit,actor,"Site visit confirmed",new Document("visit_id",vid).append("selected",slot),"Site visit confirmed"));
        return new Document("ok",true);
    }

    @PostMapping("/audits/{id}/visits/{vid}/cancel")
    Document cancel(@PathVariable String id,@PathVariable String vid,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        var audit=workspace.audit(id,actor);
        activity.change("energy_visits",and(eq("id",vid),eq("audit_id",id),in("status","proposed","confirmed")),
                combine(set("status","cancelled"),set("cancelled_by",actor.id()),set("cancel_reason",text(body,"reason",3,500)),
                        set("cancelled_at",Instant.now().toString())),
                event(audit,actor,"visit cancelled",new Document("visit_id",vid),"Site visit cancelled"));
        return new Document("ok",true);
    }

    @PostMapping("/audits/{id}/visits/{vid}/complete")
    Document complete(@PathVariable String id,@PathVariable String vid,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("auditor");
        var audit=workspace.audit(id,actor);
        var query=and(eq("id",vid),eq("audit_id",id),eq("status","confirmed"));
        var visit=db.getCollection("energy_visits").find(query).projection(new Document("selected",1)).first();
        if (visit==null || visit.get("selected")==null || parseSlot(visit.get("selected")).isAfter(Instant.now()))
            throw new ResponseStatusException(CONFLICT);
        activity.change("energy_visits",and(query,eq("selected",visit.get("selected"))),
                combine(set("status","completed"),set("observations",text(body,"reason",3,500)),set("completed_at",Instant.now().toString())),
                event(audit,actor,"visit completed",new Document("visit_id",vid),"Site visit completed"));
        return new Document("ok",true);
    }
}

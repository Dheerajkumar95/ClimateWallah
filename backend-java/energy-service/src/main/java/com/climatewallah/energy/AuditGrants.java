package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class AuditGrants {
    private final EnergyWorkspace workspace;
    private final EnergyActivity activity;
    private final EnergySchema schema;
    private final MongoCollection<Document> audits;
    private final MongoCollection<Document> teams;
    private final MongoCollection<Document> admins;
    private static final String DOCS="12_Document_Checklist";
    private static final String REMOVE="remove_documents";

    AuditGrants(EnergyWorkspace workspace,EnergyActivity activity,EnergySchema schema,MongoDatabase db,MongoClient client,
                @Value("${cw.energy.identity-database:}") String name) {
        if (name.isBlank()) name=db.getName().replaceFirst("cw_energy_preview_","cw_identity_preview_");
        if (!name.matches("cw_identity_preview_[a-z0-9_]{1,30}")) throw new IllegalArgumentException("Preview identity required");
        this.workspace=workspace;
        this.activity=activity;
        this.schema=schema;
        audits=db.getCollection("energy_audits");
        audits.createIndex(new Document("audit_members.uid",1).append("status",1));
        admins=client.getDatabase(name).getCollection("admins");
        teams=client.getDatabase(name).getCollection("team_members");
    }

    @ModelAttribute
    void authorize(HttpServletRequest req,HttpServletResponse resp) {
        workspace.authorize(req,resp);
        ((Actor)req.getAttribute("actor")).require("client");
    }

    private Document preset(String level) {
        var rights=new Document();
        for (var section : schema.sections())
            rights.put(section.getString("id"),Set.of("manager","editor").contains(level) ? "edit" : "view");
        if (level.equals("manager")) rights.put(REMOVE,"edit");
        if (level.equals("contributor")) rights.put(DOCS,"edit");
        return rights;
    }

    private static boolean compatible(Document source,Actor actor) {
        return actor.batch()==null ? !Boolean.TRUE.equals(source.get("is_demo"))
                : Boolean.TRUE.equals(source.get("is_demo")) && actor.batch().equals(source.get("demo_batch_id"));
    }

    private static final Document SUMMARY=new Document("_id",0).append("id",1).append("name",1).append("city",1)
            .append("status",1).append("start",1).append("expected",1).append("is_demo",1).append("workflow_version",1);

    private Document audit(String id,Actor actor,boolean responding) {
        var a=audits.find(and(eq("id",id),ne("status","deleted"),eq(responding ? "audit_members.uid" : "client_id",actor.id())))
                .projection(new Document(SUMMARY).append("audit_members",1).append("access_version",1).append("auditor_id",1)
                        .append("auditor_edit",1).append("client_id",1).append("demo_batch_id",1).append("expert_request.at",1)
                        .append("access_history",new Document("$slice",-100))).first();
        if (a==null || !compatible(a,actor)) throw new ResponseStatusException(NOT_FOUND);
        return a;
    }

    static Document member(Document audit,String uid) {
        return audit.getList("audit_members",Document.class,List.of()).stream().filter(m -> uid.equals(m.get("uid"))).findFirst().orElse(null);
    }

    boolean active(Document audit,Actor actor,Document member) {
        if (member==null || !compatible(audit,actor)) return false;
        var record=teams.find(and(eq("owner",audit.get("client_id")),eq("uid",actor.id()),eq("status","active"),
                eq("id",member.get("team_id")))).projection(new Document("is_demo",1).append("demo_batch_id",1)).first();
        return record!=null && compatible(record,actor);
    }

    private static boolean live(Document m) {
        try { return Instant.parse(m.getString("expires")).isAfter(Instant.now()); }
        catch (RuntimeException invalid) { return false; }
    }

    @GetMapping("/shared")
    List<Document> shared(@RequestAttribute("actor") Actor actor) {
        var owners=new HashMap<String,Object>();
        teams.find(and(eq("uid",actor.id()),eq("status","active")))
                .projection(new Document("owner",1).append("id",1).append("is_demo",1).append("demo_batch_id",1))
                .maxTime(3,TimeUnit.SECONDS).forEach(t -> { if (compatible(t,actor)) owners.put(t.getString("id"),t.get("owner")); });
        var result=new ArrayList<Document>();
        if (owners.isEmpty()) return result;
        audits.find(and(eq("audit_members.uid",actor.id()),ne("status","deleted"),in("client_id",owners.values())))
                .projection(new Document(SUMMARY).append("access_version",1).append("client_id",1).append("demo_batch_id",1)
                        .append("audit_members",new Document("$elemMatch",new Document("uid",actor.id()))))
                .maxTime(3,TimeUnit.SECONDS).forEach(a -> {
                    var m=member(a,actor.id());
                    if (m==null || !compatible(a,actor) || !Objects.equals(owners.get(m.get("team_id")),a.get("client_id"))) return;
                    boolean accepted=Boolean.TRUE.equals(m.get("accepted"));
                    if (!accepted && !live(m)) return;
                    var row=new Document();
                    for (String key : SUMMARY.keySet()) if (a.containsKey(key) && !key.equals("_id")) row.put(key,a.get(key));
                    result.add(row.append("shared",true).append("pending",!accepted).append("level",m.get("level"))
                            .append("expires",m.get("expires")).append("version",a.get("access_version")));
                });
        return result;
    }

    @GetMapping("/audits/{id}/access")
    Document directory(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        var a=audit(id,actor,false);
        var team=new ArrayList<Document>();
        teams.find(and(eq("owner",actor.id()),eq("status","active"))).limit(1000)
                .projection(new Document("_id",0).append("uid",1).append("id",1).append("name",1).append("designation",1)
                        .append("email",1).append("is_demo",1).append("demo_batch_id",1)).forEach(person -> {
                    if (compatible(person,actor)) {
                        person.remove("demo_batch_id");
                        person.remove("is_demo");
                        team.add(person);
                    }
                });
        var choices=new Document();
        for (var level : List.of("viewer","contributor","editor","manager")) choices.put(level,preset(level));
        return new Document("team",team).append("members",a.getOrDefault("audit_members",List.of()))
                .append("history",a.getList("access_history",Document.class,List.of()).reversed())
                .append("version",a.getOrDefault("access_version",0)).append("auditor",a.get("auditor_id"))
                .append("enabled",Boolean.TRUE.equals(a.get("auditor_edit"))).append("sections",schema.sections()).append("presets",choices);
    }

    private static void valid(boolean ok) { if (!ok) throw new ResponseStatusException(UNPROCESSABLE_ENTITY); }

    private Document permissions(String level,Object custom) {
        valid(Set.of("viewer","contributor","editor","manager","custom").contains(level));
        if (!"custom".equals(level)) return preset(level);
        if (!(custom instanceof Map<?,?> map) || map.isEmpty()) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var allowed=preset("manager");
        var rights=new Document();
        for (var e : map.entrySet()) {
            valid(allowed.containsKey(e.getKey()) && ("view".equals(e.getValue()) || "edit".equals(e.getValue())));
            rights.put((String)e.getKey(),e.getValue());
        }
        valid(!rights.containsKey(REMOVE) || ("edit".equals(rights.get(DOCS)) && "edit".equals(rights.get(REMOVE))));
        return rights;
    }

    @PutMapping("/audits/{id}/access")
    Document change(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        valid(Set.of("action","ids","level","sections","enabled","chat","version").containsAll(body.keySet()));
        valid(body.get("version") instanceof Integer && (int)body.get("version")>=0);
        valid(body.getOrDefault("enabled",false) instanceof Boolean && body.getOrDefault("chat",false) instanceof Boolean);
        int version=(int)body.get("version");
        String action=Objects.toString(body.get("action"),"");
        boolean responding=Set.of("accept","decline").contains(action);
        var a=audit(id,actor,responding);
        if (((Number)a.getOrDefault("access_version",0)).longValue()!=version) throw new ResponseStatusException(CONFLICT);
        var members=new LinkedHashMap<String,Document>();
        for (var m : a.getList("audit_members",Document.class,List.of())) members.put(m.getString("uid"),m);
        var history=new Document("actor",actor.name()).append("action",action).append("at",Instant.now().toString());
        var patch=new Document();
        var alerts=new ArrayList<Document>();
        if (!(body.getOrDefault("ids",List.of()) instanceof List<?> ids) || ids.size()>100
                || ids.stream().anyMatch(v -> !(v instanceof String))) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        if (responding) {
            var m=members.get(actor.id());
            if (!active(a,actor,m)) throw new ResponseStatusException(NOT_FOUND);
            if (Boolean.TRUE.equals(m.get("accepted")) || !live(m)) throw new ResponseStatusException(CONFLICT);
            if ("accept".equals(action)) m.put("accepted",true);
            else members.remove(actor.id());
        } else if (action.equals("auditor")) {
            if (a.get("auditor_id")==null || ("draft".equals(a.get("status")) && a.get("expert_request")!=null))
                throw new ResponseStatusException(CONFLICT);
            boolean enabled=Boolean.TRUE.equals(body.get("enabled"));
            patch.put("auditor_edit",enabled);
            if (!enabled) patch.put("draft_submit",false);
            history.append("enabled",enabled).append("auditor",a.get("auditor_id"));
        } else if (action.equals("remove")) {
            valid(ids.size()==1 && members.containsKey(ids.getFirst()));
            var old=members.remove(ids.getFirst());
            history.append("names",List.of(old.get("name"))).append("before",old.get("sections"));
        } else {
            valid(action.equals("assign") && !ids.isEmpty() && new HashSet<>(ids).size()==ids.size() && !ids.contains(actor.id()));
            String level=Objects.toString(body.getOrDefault("level","viewer"));
            boolean chat=Boolean.TRUE.equals(body.get("chat"));
            var rights=permissions(level,body.get("sections"));
            var people=teams.find(and(eq("owner",actor.id()),in("uid",ids),eq("status","active")))
                    .projection(new Document("uid",1).append("name",1).append("id",1).append("demo_batch_id",1).append("is_demo",1))
                    .limit(101).into(new ArrayList<>());
            valid(people.size()==ids.size() && people.stream().map(p -> p.get("uid")).distinct().count()==ids.size());
            var expiry=Instant.now().plus(Duration.ofDays(7)).toString();
            for (var p : people) {
                valid(compatible(p,actor));
                String uid=p.getString("uid");
                var old=members.get(uid);
                boolean accepted=old!=null && p.get("id").equals(old.get("team_id")) && Boolean.TRUE.equals(old.get("accepted"));
                members.put(uid,new Document("uid",uid).append("team_id",p.get("id")).append("name",p.get("name"))
                        .append("level",level).append("chat",chat).append("accepted",accepted).append("sections",rights).append("expires",expiry));
                String key=UUID.randomUUID().toString();
                var notice=new Document("id",key).append("key",key).append("user_id",uid).append("created_at",Instant.now().toString())
                        .append("title",accepted?"Audit access updated":"Audit invitation").append("message",a.get("name")+" · Open AI Energy Audit")
                        .append("href","/portal/energy").append("level","info").append("read",false);
                if (actor.batch()!=null) notice.append("is_demo",true).append("demo_batch_id",actor.batch());
                alerts.add(notice);
            }
            history.append("names",people.stream().map(p -> p.get("name")).toList()).append("level",level).append("sections",rights).append("chat",chat);
        }
        patch.put("audit_members",List.copyOf(members.values()));
        var guard=and(eq("id",id),eq("status",a.get("status")),eq("client_id",a.get("client_id")),
                eq("auditor_id",a.get("auditor_id")),eq("access_version",a.get("access_version")));
        var event=EnergyActivity.event(a,actor,"Audit access "+action,new Document(),null).append("alerts",alerts);
        activity.change("energy_audits",guard,combine(new Document("$set",patch),inc("access_version",1),push("access_history",history)),event);
        return new Document("version",version+1);
    }

    Document scoped(String id,Actor actor,String section,boolean edit) {
        if (!actor.role().equals("client")) {
            var a=workspace.audit(id,actor);
            if (edit && (!"auditor".equals(actor.role()) || !Boolean.TRUE.equals(a.get("auditor_edit"))
                    || !(Set.of("assigned","under_review","changes_requested").contains(a.get("status"))
                    || "draft".equals(a.get("status")) && Boolean.TRUE.equals(a.get("draft_authorized")))))
                throw new ResponseStatusException(FORBIDDEN,"The owner must allow editing for this assigned audit.");
            return a;
        }
        var a=audits.find(and(eq("id",id),ne("status","deleted"),or(eq("client_id",actor.id()),eq("audit_members.uid",actor.id()))))
                .projection(new Document("client_id",1).append("id",1).append("status",1).append("audit_members",1).append("workflow_version",1).append("expected",1).append("start",1)
                        .append("auditor_id",1).append("name",1).append("is_demo",1).append("demo_batch_id",1)).first();
        if (a==null || !compatible(a,actor)) throw new ResponseStatusException(NOT_FOUND);
        if (actor.id().equals(a.get("client_id"))) return a;
        var m=member(a,actor.id());
        if (!active(a,actor,m)) throw new ResponseStatusException(NOT_FOUND);
        if (!Boolean.TRUE.equals(m.get("accepted"))) throw new ResponseStatusException(FORBIDDEN,"Accept your audit invitation first.");
        var levels=m.get("sections",Document.class);
        if (section!=null && (levels==null || !levels.containsKey(section) || edit &&
                (!"edit".equals(levels.get(section)) || !Set.of("draft","changes_requested").contains(a.get("status")))))
            throw new ResponseStatusException(FORBIDDEN,"Permission required for this audit section.");
        return a.append("shared",true);
    }


    Map<String,String> recipients(Document audit,Actor actor) {
        var result=new HashMap<String,String>();
        result.put(audit.getString("client_id"),"portal");
        result.put(audit.getString("auditor_id"),"auditor");
        var grants=new HashMap<String,String>();
        for (var m : audit.getList("audit_members",Document.class,List.of()))
            if (Boolean.TRUE.equals(m.get("accepted")) && Boolean.TRUE.equals(m.get("chat"))) grants.put(m.getString("team_id"),m.getString("uid"));
        if (!grants.isEmpty()) teams.find(and(eq("owner",audit.get("client_id")),eq("status","active"),in("id",grants.keySet())))
                .projection(new Document("id",1).append("uid",1).append("is_demo",1).append("demo_batch_id",1))
                .forEach(t -> {
                    if (Objects.equals(grants.get(t.get("id")),t.get("uid"))
                            && Objects.equals(audit.get("demo_batch_id"),t.get("demo_batch_id"))
                            && Boolean.TRUE.equals(audit.get("is_demo"))==Boolean.TRUE.equals(t.get("is_demo")))
                        result.put(t.getString("uid"),"portal");
                });
        if (!Boolean.TRUE.equals(audit.get("is_demo")))
            admins.find(and(eq("active",true),ne("is_demo",true),or(ne("delegated",true),
                    in("permissions.energy","view","manage"))))
                    .projection(new Document("id",1)).forEach(admin -> result.put(admin.getString("id"),"admin"));
        result.remove(null);
        result.remove(actor.id());
        return result;
    }

}

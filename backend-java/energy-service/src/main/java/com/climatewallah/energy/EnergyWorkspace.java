package com.climatewallah.energy;

import com.climatewallah.platform.web.SessionClient;
import com.mongodb.MongoWriteException;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyWorkspace {
    private final MongoDatabase db;
    private final SessionClient sessions;

    EnergyWorkspace(MongoDatabase db,@Value("${cw.energy.identity-port:18081}") int port) {
        this.db=db;
        sessions=new SessionClient(port,SessionClient.Target.ENERGY);
    }

    record Actor(String id,String role,String name,String batch) {
        void require(String... allowed) {
            if (!List.of(allowed).contains(role)) throw new ResponseStatusException(FORBIDDEN);
        }
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) {
        var data=sessions.authorize(request,response);
        if (!data.path("id").isString() || data.path("id").asString().isBlank() || !data.path("role").isString())
            throw new ResponseStatusException(FORBIDDEN);
        String role=data.path("role").asString();
        String name=data.path("name").isString() ? data.path("name").asString() : "";
        var actor=new Actor(data.path("id").asString(),role,name.isBlank() ? role : name,
                data.path("demo_batch_id").isString() ? data.path("demo_batch_id").asString() : null);
        actor.require("admin","client","auditor");
        request.setAttribute("actor",actor);
    }

    private Document audit(String id,Actor actor) {
        var query=new Document("id",id).append("status",new Document("$ne","deleted"));
        if (!actor.role().equals("admin")) query.put(actor.role().equals("client") ? "client_id" : "auditor_id",actor.id());
        var audit=db.getCollection("energy_audits").find(query)
                .projection(new Document("id",1).append("is_demo",1).append("demo_batch_id",1).append("expected",1))
                .maxTime(3,TimeUnit.SECONDS).first();
        if (audit==null) throw new ResponseStatusException(NOT_FOUND);
        return audit;
    }

    private Document insert(String collection,Document row,String batch) {
        if (batch!=null) row.append("is_demo",true).append("demo_batch_id",batch);
        row.append("id",UUID.randomUUID().toString()).append("created_at",Instant.now().toString());
        try { db.getCollection(collection).insertOne(new Document(row)); }
        catch (MongoWriteException e) {
            if (e.getCode()==11000) throw new ResponseStatusException(CONFLICT);
            throw e;
        }
        return row;
    }

    private String batch(Document audit) {
        return Boolean.TRUE.equals(audit.get("is_demo"))
                ? Objects.toString(audit.get("demo_batch_id"),"climatewallah-showcase-v04") : null;
    }

    private void log(Document audit,Actor actor,String event) {
        insert("energy_events",new Document("audit_id",audit.get("id")).append("actor_id",actor.id())
                .append("actor_name",actor.name()).append("actor_role",actor.role())
                .append("event",event).append("details",new Document()),batch(audit));
    }

    @GetMapping("/buildings")
    List<Document> buildings(@RequestAttribute("actor") Actor actor) {
        actor.require("client","admin");
        var query=actor.role().equals("admin") ? new Document() : new Document("client_id",actor.id());
        return db.getCollection("energy_buildings").find(query).projection(new Document("_id",0))
                .sort(new Document("name",1)).limit(200).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
    }

    @PostMapping("/buildings")
    Document building(@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        actor.require("client");
        return insert("energy_buildings",EnergyInput.building(data,false).append("client_id",actor.id()),actor.batch());
    }

    @PostMapping("/audits")
    Document create(@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        actor.require("client");
        var row=EnergyInput.building(data,true).append("client_id",actor.id());
        String id=row.getString("building_id");
        if (id!=null && !id.isEmpty()) {
            var building=db.getCollection("energy_buildings").find(and(eq("id",id),eq("client_id",actor.id()))).first();
            if (building==null) throw new ResponseStatusException(NOT_FOUND);
            for (String field : List.of("name","city","address","area")) row.put(field,building.get(field));
        }
        insert("energy_audits",row,actor.batch());
        log(row,actor,"Audit created");
        return row;
    }

    private List<Document> items(String id,Actor actor,String collection,int limit) {
        audit(id,actor);
        var order=collection.equals("energy_assets") ? new Document("tag",1) : new Document("created_at",-1);
        return db.getCollection(collection).find(eq("audit_id",id)).projection(new Document("_id",0))
                .sort(order).limit(limit).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
    }

    @GetMapping("/audits/{id}/assets")
    List<Document> assets(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        return items(id,actor,"energy_assets",500);
    }

    @PostMapping("/audits/{id}/assets")
    Document asset(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        actor.require("client","auditor");
        var audit=audit(id,actor);
        var row=EnergyInput.asset(data).append("audit_id",id).append("confirmed_by",actor.id());
        insert("energy_assets",row,batch(audit));
        log(audit,actor,"asset added");
        return row;
    }

    @GetMapping("/audits/{id}/scenarios")
    List<Document> scenarios(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        return items(id,actor,"energy_scenarios",200);
    }

    @GetMapping("/audits/{id}/actions")
    List<Document> actions(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        return items(id,actor,"energy_actions",300);
    }

    @PostMapping("/audits/{id}/actions")
    Document action(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        var audit=audit(id,actor);
        var row=EnergyInput.action(data).append("audit_id",id).append("created_by",actor.id());
        insert("energy_actions",row,batch(audit));
        log(audit,actor,"action added");
        return row;
    }

    @PatchMapping("/audits/{id}/actions/{aid}")
    Map<String,Boolean> change(@PathVariable String id,@PathVariable String aid,@RequestAttribute("actor") Actor actor,
                               @RequestBody Map<String,Object> data) {
        var audit=audit(id,actor);
        var update=new Document("status",EnergyInput.status(data,null))
                .append("updated_at",Instant.now().toString()).append("updated_by",actor.id());
        var result=db.getCollection("energy_actions").updateOne(and(eq("id",aid),eq("audit_id",id)),new Document("$set",update));
        if (result.getMatchedCount()!=1) throw new ResponseStatusException(NOT_FOUND);
        log(audit,actor,"action status updated");
        return Map.of("ok",true);
    }

    @GetMapping("/tariffs")
    List<Document> tariffs(@RequestAttribute("actor") Actor actor) {
        actor.require("admin","auditor");
        return db.getCollection("energy_tariffs").find().projection(new Document("_id",0))
                .sort(new Document("created_at",-1)).limit(300).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
    }

    @PostMapping("/audits/{id}/scenarios")
    Document saveScenario(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        var audit=audit(id,actor);
        if (!(body.get("title") instanceof String title) || title.length()<2 || title.length()>150
                || !(body.get("kind") instanceof String kind) || !Set.of("tod","open_access","equipment","demand").contains(kind)
                || !(body.get("inputs") instanceof Map<?,?> raw) || raw.size()>8)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var inputs=new Document();
        for (var field : raw.entrySet()) {
            Object value=field.getValue();
            if (!(field.getKey() instanceof String key) || !key.matches("[a-z_]{1,100}")
                    || !(value instanceof Number n && Double.isFinite(n.doubleValue()) || value instanceof String s && s.length()<=100))
                throw new ResponseStatusException(BAD_REQUEST);
            inputs.put(key,value);
        }
        Document result;
        if ("demand".equals(kind)) {
            var expected=audit.getList("expected",String.class);
            if (!(inputs.get("month") instanceof String month) || expected==null || !expected.contains(month))
                throw new ResponseStatusException(BAD_REQUEST);
            var bills=db.getCollection("energy_bills").find(and(eq("audit_id",id),eq("confirmed",true),in("month",expected)))
                    .projection(new Document("month",1).append("confirmed",1).append("data",1))
                    .limit(13).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
            var rules=db.getCollection("energy_tariffs").find(and(eq("approved",true),lte("start",month),gte("end",month)))
                    .limit(1001).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
            if (rules.size()>1000) throw new ResponseStatusException(BAD_REQUEST);
            result=Savings.demand(inputs,expected,bills,rules);
        } else result=Savings.calculate(kind,inputs);
        var row=new Document("kind",kind).append("inputs",inputs).append("title",title).append("result",result)
                .append("audit_id",id).append("actor_id",actor.id());
        insert("energy_scenarios",row,batch(audit));
        log(audit,actor,"scenario saved");
        return row;
    }

}

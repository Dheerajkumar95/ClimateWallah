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

    private final EnergyActivity activity;

    private final EnergySchema schema;

    EnergyWorkspace(EnergySchema schema,MongoDatabase db,EnergyActivity activity,@Value("${cw.energy.identity-port:18081}") int port) {
        this.schema=schema;
        this.db=db;
        this.activity=activity;
        sessions=new SessionClient(port,SessionClient.Target.ENERGY);
    }

    record Actor(String id,String role,String name,String batch,boolean viewer,boolean approved) {
        Actor(String id,String role,String name,String batch) { this(id,role,name,batch,false,true); }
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
                data.path("demo_batch_id").isString() ? data.path("demo_batch_id").asString() : null,
                data.path("delegated").asBoolean(false) && !"manage".equals(data.path("permissions").path("energy").asString("")),
                !data.path("awaiting_approval").asBoolean(false));
        actor.require("admin","client","auditor");
        if (!actor.approved() && !("GET".equals(request.getMethod()) && "/api/energy/audits".equals(request.getRequestURI())))
            throw new ResponseStatusException(FORBIDDEN,"Forbidden");
        request.setAttribute("actor",actor);
    }

    Document audit(String id,Actor actor) {
        var query=new Document("id",id).append("status",new Document("$ne","deleted"));
        if (!actor.role().equals("admin")) query.put(actor.role().equals("client") ? "client_id" : "auditor_id",actor.id());
        var audit=db.getCollection("energy_audits").find(query)
                .projection(new Document("id",1).append("is_demo",1).append("demo_batch_id",1).append("expected",1)
                        .append("client_id",1).append("auditor_id",1).append("status",1)
                        .append("name",1).append("audit_members",1).append("updated_at",1).append("workflow_version",1).append("start",1).append("draft_authorized",1).append("auditor_edit",1).append("analysis_generation.state",1)
                        .append("analysis_generation.started_at",1))
                .maxTime(3,TimeUnit.SECONDS).first();
        if (audit==null) throw new ResponseStatusException(NOT_FOUND);
        return audit;
    }

    private Document insert(String collection,Document row,String batch,Document audit,Actor actor,String action) {
        if (batch!=null) row.append("is_demo",true).append("demo_batch_id",batch);
        row.append("id",UUID.randomUUID().toString()).append("created_at",Instant.now().toString());
        try {
            if (action==null) db.getCollection(collection).insertOne(new Document(row));
            else activity.insert(collection,row,EnergyActivity.event(audit,actor,action,new Document(),null));
        }
        catch (MongoWriteException e) {
            if (e.getCode()==11000) throw new ResponseStatusException(CONFLICT);
            throw e;
        }
        return row;
    }

    String batch(Document audit) {
        return Boolean.TRUE.equals(audit.get("is_demo"))
                ? Objects.toString(audit.get("demo_batch_id"),"climatewallah-showcase-v04") : null;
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
        return insert("energy_buildings",EnergyInput.building(data,false).append("client_id",actor.id()),actor.batch(),null,actor,null);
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
        insert("energy_audits",row,actor.batch(),row,actor,"Audit created");
        return row;
    }

    private List<Document> items(String id,Actor actor,String collection,int limit) {
        audit(id,actor);
        var order=collection.equals("energy_assets") ? new Document("tag",1) : new Document("created_at",-1);
        return db.getCollection(collection).find(eq("audit_id",id)).projection(new Document("_id",0).append("pendingActivity",0))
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
        insert("energy_assets",row,batch(audit),audit,actor,"asset added");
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
        insert("energy_actions",row,batch(audit),audit,actor,"action added");
        return row;
    }

    @PatchMapping("/audits/{id}/actions/{aid}")
    Map<String,Boolean> change(@PathVariable String id,@PathVariable String aid,@RequestAttribute("actor") Actor actor,
                               @RequestBody Map<String,Object> data) {
        var audit=audit(id,actor);
        var update=new Document("status",EnergyInput.status(data,null))
                .append("updated_at",Instant.now().toString()).append("updated_by",actor.id());
        if (db.getCollection("energy_actions").countDocuments(and(eq("id",aid),eq("audit_id",id)))==0)
            throw new ResponseStatusException(NOT_FOUND);
        activity.change("energy_actions",and(eq("id",aid),eq("audit_id",id)),new Document("$set",update),
                EnergyActivity.event(audit,actor,"action status updated",new Document("action_id",aid),null));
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
        insert("energy_scenarios",row,batch(audit),audit,actor,"scenario saved");
        return row;
    }


    @PostMapping("/drafts")
    Document draft(@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        actor.require("client");
        if (!Set.of("start").containsAll(data.keySet())) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var start=data.get("start");
        if (start!=null && !(start instanceof String)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var expected=start==null || start.equals("") ? List.of() : EnergyInput.months((String)start);
        var form=new Document("schema_version",1).append("revision",0).append("current_section","1_Project_Site")
                .append("sections",new Document());
        var row=new Document("client_id",actor.id()).append("auditor_id",null).append("name","Untitled audit")
                .append("city","").append("address","").append("area",null).append("start",start).append("expected",expected)
                .append("status","draft").append("workflow_version",2).append("updated_at",Instant.now().toString()).append("form",form);
        insert("energy_audits",row,actor.batch(),row,actor,"Audit draft created");
        return row;
    }

    @GetMapping("/audits/{id}/generation-status")
    Document generation(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        var job=audit(id,actor).get("analysis_generation",Document.class);
        if (job!=null && "generating".equals(job.get("state")) && job.get("started_at") instanceof String start) {
            try {
                if (Instant.parse(start).isAfter(Instant.now().minusSeconds(300)))
                    return new Document("status","generating").append("started_at",start);
            } catch (java.time.DateTimeException invalid) {
                // A malformed lease cannot keep an audit marked as generating.
            }
        }
        return new Document("status","idle");
    }

    @GetMapping("/audits/{id}/v1/monthly-consumption")
    Document consumption(@PathVariable String id,@RequestAttribute("actor") Actor actor,HttpServletResponse response) {
        var expected=audit(id,actor).getList("expected",String.class);
        if (expected==null || expected.isEmpty()) throw new ResponseStatusException(CONFLICT);
        var values=new HashMap<String,Number>();
        db.getCollection("energy_bills").find(and(eq("audit_id",id),eq("confirmed",true),in("month",expected)))
                .projection(new Document("_id",0).append("month",1).append("data.kwh",1))
                .limit(expected.size()).maxTime(3,TimeUnit.SECONDS).forEach(row -> {
                    if (row.get("data") instanceof Document data && data.get("kwh") instanceof Number n)
                        values.put(row.getString("month"),n);
                });
        response.setHeader("Content-Disposition","attachment; filename=\"monthly-consumption.json\"");
        return new Document("schema","climatewallah.consumption.v1").append("unit","kWh").append("audit",id)
                .append("months",expected.stream().map(m -> new Document("month",m).append("kwh",values.get(m))).toList());
    }


    @GetMapping("/form-schema")
    org.springframework.http.ResponseEntity<String> formSchema() { return schema.schema(); }

    @GetMapping("/template")
    org.springframework.http.ResponseEntity<org.springframework.core.io.ClassPathResource> template() {
        return schema.workbook();
    }


    @GetMapping("/audits/{id}/draft-work")
    Document version(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        var a=audit(id,actor);
        return new Document("version",a.get("updated_at")).append("status",a.get("status"));
    }

}

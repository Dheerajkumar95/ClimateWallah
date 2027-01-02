package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.MongoDatabase;
import jakarta.servlet.http.*;
import java.util.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyDetail {
    private final MongoDatabase db;
    private final EnergyWorkspace workspace;
    private final EnergyPortfolio portfolio;
    private final EnergyForms forms;
    private final EnergyAnalysis analysis;
    private final AuditGrants grants;

    EnergyDetail(MongoDatabase db,EnergyWorkspace workspace,EnergyPortfolio portfolio,EnergyForms forms,
                 EnergyAnalysis analysis,AuditGrants grants) {
        this.db=db;
        this.workspace=workspace;
        this.portfolio=portfolio;
        this.forms=forms;
        this.analysis=analysis;
        this.grants=grants;
    }

    @ModelAttribute void authorize(HttpServletRequest request,HttpServletResponse response) {
        workspace.authorize(request,response);
        response.setHeader("Cache-Control","no-store");
    }

    private List<Document> children(String name,String id,int limit) {
        var filter=new Document("audit_id",id);
        var projection=new Document("_id",0).append("pendingActivity",0).append("file_id",0);
        switch (name) {
            case "messages" -> filter.append("kind",new Document("$in",Arrays.asList(null,"Message")));
            case "documents" -> {
                filter.append("removing",new Document("$ne",true));
                projection.append("edited.changes.file.file_id",0);
            }
            case "events" -> projection.append("details.before",0).append("details.after",0);
            case "bills" -> projection.append("replacement_history",0);
        }
        return db.getCollection("energy_"+name).find(filter).projection(projection)
                .sort(new Document("created_at",1)).limit(limit).into(new ArrayList<>());
    }

    private Document shared(String id,Actor actor,Document scope) {
        var member=AuditGrants.member(scope,actor.id());
        var rights=member.get("sections",new Document());
        var fields=new Document("_id",0);
        for (String k:List.of("id","name","city","status","start","expected","is_demo","workflow_version","expert_request","draft_stage"))
            fields.put(k,1);
        var result=db.getCollection("energy_audits").find(and(eq("_id",scope.get("_id")),ne("status","deleted"),
                eq("audit_members",scope.get("audit_members")),eq("client_id",scope.get("client_id")))).projection(fields).first();
        if (result==null) throw new ResponseStatusException(CONFLICT);
        if (result.remove("expert_request")!=null && "draft".equals(result.get("status"))) result.put("expert_stage",result.get("draft_stage"));
        result.remove("draft_stage");
        result.append("shared_access",rights).append("chat_access",Boolean.TRUE.equals(member.get("chat")));
        if (rights.containsKey(FormRules.BILLS)) {
            var bills=children("bills",id,300);
            var count=bills.stream().filter(b->Boolean.TRUE.equals(b.get("confirmed"))).count();
            result.append("bills",bills).append("analysis",new Document("confirmed_bills",count));
        }
        if (rights.containsKey("12_Document_Checklist")) result.append("documents",children("documents",id,100));
        result.append("form_progress",forms.get(id,actor).get("progress"));
        var current=grants.scoped(id,actor,null,false);
        if (!member.equals(AuditGrants.member(current,actor.id()))) throw new ResponseStatusException(CONFLICT);
        return result;
    }

    @GetMapping("/audits/{id}")
    Document detail(@PathVariable String id,@RequestAttribute("actor") Actor actor,
                    @RequestParam(name="include_messages",defaultValue="true") boolean messages) {
        var scope=grants.scoped(id,actor,null,false);
        if (Boolean.TRUE.equals(scope.get("shared"))) return shared(id,actor,scope);
        var excluded=new Document();
        for (String key:List.of("_id","audit_members","access_history","pendingActivity","appliedBillEvents","pendingJobs","analysis_generation"))
            excluded.put(key,0);
        if (!"admin".equals(actor.role())) excluded.put("assignment_history",0);
        var result=db.getCollection("energy_audits").find(and(eq("_id",scope.get("_id")),ne("status","deleted"),
                eq("client_id",scope.get("client_id")),eq("auditor_id",scope.get("auditor_id")))).projection(excluded).first();
        if (result==null) throw new ResponseStatusException(NOT_FOUND);
        var bills=children("bills",id,300);
        var rules=db.getCollection("energy_tariffs").find(eq("approved",true)).projection(new Document("_id",0))
                .limit(1000).into(new ArrayList<>());
        var expected=result.getList("expected",String.class,List.of());
        var rows=new ArrayList<Document>();
        for (var bill:bills) {
            bill.putIfAbsent("revision",0);
            if (Boolean.TRUE.equals(bill.get("confirmed")) && bill.get("data") instanceof Document data) {
                bill.put("demand_verification",Savings.verification(data,rules));
                if (expected.contains(data.get("month"))) rows.add(data);
            }
        }
        var summary=EnergyAnalysis.summary(rows,expected,result.get("area"));
        var requests=children("requests",id,300);
        for (var request:requests) {
            request.putIfAbsent("status","open");
            request.putIfAbsent("responses",List.of());
        }
        var timeline=children("events",id,1000);
        var actors=portfolio.people(timeline.stream().filter(e->e.get("actor_name")==null && e.get("actor_id") instanceof String)
                .map(e->e.getString("actor_id")).collect(java.util.stream.Collectors.toSet()));
        for (var event:timeline) {
            var person=actors.get(event.get("actor_id"));
            event.putIfAbsent("actor_name",person!=null && person.get("name") instanceof String name && !name.isBlank()?name:"Project team");
            event.putIfAbsent("actor_role",person==null?"":person.getOrDefault("role","admin"));
            event.putIfAbsent("details",new Document());
        }
        if (messages) result.put("messages",children("messages",id,300));
        return result.append("bills",bills).append("requests",requests).append("visits",children("visits",id,300))
                .append("analysis",summary).append("form_progress",forms.get(id,actor).get("progress"))
                .append("timeline",timeline).append("documents",children("documents",id,100))
                .append("assignee",portfolio.assignee(result.getString("auditor_id"))).append("report",analysis.state(id,actor));
    }
}

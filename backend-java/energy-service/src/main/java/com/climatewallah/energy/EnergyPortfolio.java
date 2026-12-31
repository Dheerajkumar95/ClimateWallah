package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.conversions.Bson;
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
final class EnergyPortfolio {
    private final EnergyWorkspace workspace;
    private final MongoCollection<Document> orders;
    private final MongoCollection<Document> audits;
    private final MongoCollection<Document> users;
    private final MongoCollection<Document> admins;
    private final boolean paymentsConfigured;
    private static final List<String> LOCKS=List.of("auditor_id","submitted_at","latest_review_id","review_completed_at",
            "finalized_at","paid_at","payment_id");
    private static final List<String> FREE=Arrays.asList(null,"unpaid","free","failed","cancelled","expired","not_required");
    private static final List<String> BILLING=List.of("payment_status","payment.status","review_payment.status");

    EnergyPortfolio(EnergyWorkspace workspace,MongoDatabase db,MongoClient client,
                    @Value("${cw.energy.pay-database:}") String pay,@Value("${cw.energy.identity-database:}") String identity) {
        this.workspace=workspace;
        if (identity.isBlank()) identity=db.getName().replaceFirst("cw_energy_preview_","cw_identity_preview_");
        if (!identity.matches("cw_identity_preview_[a-z0-9_]{1,30}")) throw new IllegalArgumentException("Preview identity required");
        users=client.getDatabase(identity).getCollection("users");
        admins=client.getDatabase(identity).getCollection("admins");
        paymentsConfigured=!pay.isBlank();
        if (!paymentsConfigured) pay=db.getName().replaceFirst("cw_energy_preview_","cw_pay_preview_");
        if (!pay.matches("cw_pay_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Preview orders required");
        orders=client.getDatabase(pay).getCollection("payment_orders");
        audits=db.getCollection("energy_audits");
        for (String field : List.of("client_id","auditor_id"))
            audits.createIndex(new Document(field,1).append("created_at",-1));
        for (String field : List.of("created_at","updated_at")) audits.createIndex(new Document(field,1));
        audits.createIndex(new Document("status",1).append("updated_at",-1));
    }

    /** Older events only stored the actor. Resolve the current display names in one query for each collection. */
    Map<String,Document> people(Collection<String> ids) {
        var result=new HashMap<String,Document>();
        if (ids.isEmpty()) return result;
        for (var source:List.of(users,admins))
            source.find(in("id",ids)).projection(new Document("_id",0).append("id",1).append("name",1).append("role",1)).limit(200)
                    .forEach(person -> result.put(person.getString("id"),person));
        return result;
    }

    Document assignee(String id) {
        return id==null?null:users.find(and(eq("role","auditor"),eq("id",id)))
                .projection(new Document("_id",0).append("id",1).append("name",1)).first();
    }

    @ModelAttribute
    void authorize(HttpServletRequest req,HttpServletResponse resp) { workspace.authorize(req,resp); }

    private Set<String> protectedIds(List<String> ids) {
        if (ids.isEmpty()) return Set.of();
        if (!paymentsConfigured) return new HashSet<>(ids);
        var result=new HashSet<String>();
        orders.find(and(in("project_id",ids),nin("status","failed","cancelled","expired")))
                .projection(new Document("project_id",1)).maxTime(3,TimeUnit.SECONDS)
                .forEach(o -> result.add(o.getString("project_id")));
        return result;
    }

    private static boolean candidate(Document row) {
        if (!"draft".equals(row.get("status")) || LOCKS.stream().anyMatch(key -> row.get(key)!=null)) return false;
        if (row.get("analysis_generation") instanceof Document job && "generating".equals(job.get("state"))) return false;
        for (String key : List.of("payment","review_payment")) {
            if (row.get(key)!=null && (!(row.get(key) instanceof Document state) || !FREE.contains(state.get("status")))) return false;
        }
        return FREE.contains(row.get("payment_status"));
    }

    @GetMapping("/audits")
    List<Document> list(@RequestAttribute("actor") Actor actor) {
        // An auditor who is not approved yet still opens this page. It must be empty, not an error.
        if (actor.role().equals("auditor") && !actor.approved()) return List.of();
        var q=new Document("status",new Document("$ne","deleted"));
        if (!actor.role().equals("admin")) q.put(actor.role().equals("client")?"client_id":"auditor_id",actor.id());
        var projection=new Document();
        for (var field : List.of("_id","workbook","form","audit_members","access_history","assignment_history",
                "pendingActivity","appliedBillEvents","pendingJobs")) projection.put(field,0);
        var items=audits.find(q).projection(projection).sort(new Document("created_at",-1)).limit(200)
                .maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
        if (actor.role().equals("client")) {
            var locked=protectedIds(items.stream().filter(EnergyPortfolio::candidate).map(row -> row.getString("id")).toList());
            for (var row : items) row.put("can_delete",candidate(row) && !locked.contains(row.get("id")));
        }
        items.forEach(row -> row.remove("analysis_generation"));
        return items;
    }

    @DeleteMapping("/audits/{id}")
    Document delete(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("client");
        if (!"DELETE".equals(body.get("confirmation"))) throw new ResponseStatusException(UNPROCESSABLE_ENTITY,"Type DELETE to confirm.");
        workspace.audit(id,actor);
        if (protectedIds(List.of(id)).contains(id)) throw new ResponseStatusException(CONFLICT,"This audit has a payment record and cannot be deleted.");
        var guards=new ArrayList<Bson>(List.of(eq("id",id),eq("client_id",actor.id()),eq("status","draft"),
                ne("analysis_generation.state","generating")));
        for (var field : LOCKS) guards.add(eq(field,null));
        for (var field : BILLING) guards.add(in(field,FREE));
        String now=Instant.now().toString();
        var update=combine(set("status","deleted"),set("deleted_at",now),set("deleted_by",actor.id()),set("updated_at",now));
        if (audits.updateOne(and(guards),update).getModifiedCount()==0) throw new ResponseStatusException(CONFLICT,
                "Only unassigned, unpaid drafts without a running analysis can be deleted. Refresh your portfolio.");
        return new Document("id",id).append("status","deleted");
    }

    @GetMapping("/auditors")
    List<Document> auditors(@RequestAttribute("actor") Actor actor) {
        actor.require("admin");
        var fields=new Document("_id",0);
        for (var field : List.of("id","public_id","role","name","email","phone","qualification","credential","active","city",
                "auditor_status","email_verified","registration_source","created_at","updated_at","approved_at","decision_reason","is_demo",
                "organization","designation","address","bio","specialization","experience"))
            fields.put(field,1);
        var rows=users.find(eq("role","auditor")).projection(fields).limit(200).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
        var counts=new HashMap<String,Number>();
        var match=and(in("status","draft","assigned","under_review","changes_requested"),
                in("auditor_id",rows.stream().map(row -> row.getString("id")).toList()));
        audits.aggregate(List.of(new Document("$match",match),new Document("$group",new Document("_id","$auditor_id")
                .append("count",new Document("$sum",1))))).maxTime(3,TimeUnit.SECONDS)
                .forEach(row -> counts.put(row.getString("_id"),(Number)row.get("count")));
        rows.forEach(row -> row.put("active_assignments",counts.getOrDefault(row.getString("id"),0)));
        return rows;
    }
}

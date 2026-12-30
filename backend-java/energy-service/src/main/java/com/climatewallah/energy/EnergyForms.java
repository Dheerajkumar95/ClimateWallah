package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.MongoDatabase;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.climatewallah.energy.FormRules.*;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyForms {
    private final EnergyWorkspace workspace;
    private final AuditGrants grants;
    private final EnergySchema schema;
    private final EnergyActivity activity;
    private final MongoDatabase db;

    EnergyForms(EnergyWorkspace workspace,AuditGrants grants,EnergySchema schema,EnergyActivity activity,MongoDatabase db) {
        this.workspace=workspace;
        this.grants=grants;
        this.schema=schema;
        this.activity=activity;
        this.db=db;
    }

    @ModelAttribute void authorize(HttpServletRequest request,HttpServletResponse response) {
        workspace.authorize(request,response);
        response.setHeader("Cache-Control","no-store");
    }

    private Document readAudit(String id,Actor actor,String sid,boolean edit) {
        var scope=grants.scoped(id,actor,sid,edit);
        var audit=db.getCollection("energy_audits").find(and(eq("_id",scope.get("_id")),eq("status",scope.get("status")),
                eq("client_id",scope.get("client_id")),eq("auditor_id",scope.get("auditor_id")),
                eq("audit_members",scope.get("audit_members"))))
                .projection(new Document("id",1).append("client_id",1).append("auditor_id",1).append("status",1)
                        .append("name",1).append("city",1).append("area",1).append("address",1).append("expected",1)
                        .append("start",1).append("bill_period_locked",1).append("workflow_version",1).append("workbook",1)
                        .append("form",1).append("input_revision",1).append("access_version",1).append("auditor_edit",1).append("draft_authorized",1)
                        .append("is_demo",1).append("demo_batch_id",1)).first();
        if (audit==null) throw new ResponseStatusException(CONFLICT);
        if (Boolean.TRUE.equals(scope.get("shared")))
            audit.append("rights",AuditGrants.member(scope,actor.id()).get("sections",new Document()));
        if (edit && actor.role().equals("auditor") && (!Boolean.TRUE.equals(audit.get("auditor_edit")) ||
                "draft".equals(audit.get("status")) && !Boolean.TRUE.equals(audit.get("draft_authorized"))))
            throw new ResponseStatusException(FORBIDDEN);
        return audit;
    }

    private Document form(Document audit) {
        if (audit.get("form") instanceof Document form) return form;
        var sections=new Document();
        var notes=new ArrayList<Document>();
        var result=new Document("schema_version",1).append("revision",0).append("sections",sections).append("current_section",PROJECT);
        var book=audit.get("workbook",new Document());
        for (var name:book.keySet()) {
            var def=schema.definition(name);
            if (def==null || !(book.get(name) instanceof List<?> rows)) continue;
            var normalized=new Document();
            var skipped=new ArrayList<String>();
            for (var row:rows) if (row instanceof List<?> cols) for (var col:cols) {
                if (!(col instanceof Document c) || !Boolean.TRUE.equals(c.get("input")) ||
                        Boolean.TRUE.equals(c.get("template_value")) || c.get("value")==null) continue;
                var key=c.getString("cell");
                try { normalized.put(key,normalize(def,key,c.get("value"))); }
                catch (ResponseStatusException e) { skipped.add(key); }
            }
            if (!skipped.isEmpty()) notes.add(new Document("section_id",name).append("cells",skipped)
                    .append("message","Some older workbook values need re-entry. The original workbook has been preserved."));
            if (!normalized.isEmpty()) sections.put(name,entry(normalized,false,false,"").append("source","legacy_workbook"));
        }
        sections.putIfAbsent(PROJECT,entry(new Document(),false,false,""));
        var cells=cells(sections,PROJECT);
        Map.of("D6","name","D8","address","D15","city").forEach((coord,key)->{
            if (audit.get(key)!=null) cells.putIfAbsent(coord,audit.get(key));
        });
        if (audit.get("area")!=null && cells.get("D39")==null && cells.get("D42")==null)
            notes.add(new Document("section_id",PROJECT).append("cells",List.of("D39","D42"))
                    .append("message","Confirm the gross and conditioned areas. The original area has been preserved."));
        if (!notes.isEmpty()) result.put("migration_notes",notes);
        return result;
    }

    private static Document cells(Document sections,String id) {
        return sections.get(id,new Document()).get("cells",new Document());
    }
    private static Document entry(Document cells,boolean complete,boolean na,String notes) {
        return new Document("cells",cells).append("complete",complete).append("not_applicable",na).append("notes",notes);
    }
    private List<Document> bills(Document audit) {
        return db.getCollection("energy_bills").find(eq("audit_id",audit.get("id")))
                .projection(new Document("_id",0).append("month",1).append("data",1).append("confirmed",1))
                .limit(300).into(new ArrayList<>());
    }

    private static Document monthly(List<String> expected,List<Document> bills,boolean strict) {
        var confirmed=new HashMap<String,Document>();
        var meters=new HashSet<String>();
        var accounts=new HashSet<String>();
        for (var bill:bills) {
            var month=bill.getString("month");
            if (!Boolean.TRUE.equals(bill.get("confirmed")) || !expected.contains(month)) continue;
            var data=bill.get("data",new Document());
            var existing=confirmed.put(month,data);
            if (strict) {
                if (existing!=null || !month.equals(data.get("month")) || !(data.get("provider") instanceof String provider)
                        || provider.isBlank() || !(data.get("account") instanceof String account) || account.isBlank()
                        || !(data.get("kwh") instanceof Number) || !(data.get("payable") instanceof Number))
                    throw new ResponseStatusException(CONFLICT);
                accounts.add(account);
                if (data.get("meter") instanceof String meter && !meter.isBlank()) meters.add(meter.strip().toLowerCase(Locale.ROOT));
            }
        }
        if (strict && (expected.size()!=12 || confirmed.size()!=12 || accounts.size()!=1 || meters.size()>1))
            throw new ResponseStatusException(CONFLICT);
        var derived=new Document();
        for (int i=0;i<expected.size();i++) {
            var row=confirmed.getOrDefault(expected.get(i),new Document());
            int r=i+5;
            derived.put("C"+r,row.get("kwh"));
            derived.put("D"+r,"kVA".equals(row.get("demand_unit"))?row.get("recorded_demand"):null);
            derived.put("E"+r,row.get("pf"));
            derived.put("F"+r,row.get("payable"));
        }
        return derived;
    }

    @GetMapping("/audits/{id}/form")
    Document get(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        var audit=readAudit(id,actor,null,false);
        var form=form(audit);
        var sections=form.get("sections",Document.class);
        var rights=audit.get("rights",Document.class);
        var visible=schema.sections().stream().map(s->s.getString("id")).filter(s->rights==null || rights.containsKey(s)).toList();
        if (rights!=null) {
            sections.keySet().retainAll(visible);
            form.remove("migration_notes");
            form.put("current_section",visible.isEmpty()?null:visible.getFirst());
        }
        var expected=audit.getList("expected",String.class,List.of());
        var bills=visible.contains(BILLS)?bills(audit):List.<Document>of();
        var calculated=new Document();
        int completed=0;
        for (var sid:visible) {
            var inputs=new Document(cells(sections,sid));
            var derived=new Document();
            if (BILLS.equals(sid)) {
                derived=monthly(expected,bills,false);
                inputs.putAll(derived);
                var coverage=new HashSet<String>();
                for (var bill:bills) if (Boolean.TRUE.equals(bill.get("confirmed"))) coverage.add(bill.getString("month"));
                if ((expected.size()!=12 || !coverage.containsAll(expected)) && sections.get(sid) instanceof Document section)
                    section.put("complete",false);
            }
            if (Boolean.TRUE.equals(sections.get(sid,new Document()).get("complete"))) completed++;
            var values=new FormCalculations(schema.definition(sid),inputs,cells(sections,PROJECT)).calculate();
            values.putAll(derived);
            calculated.put(sid,values);
        }
        return form.append("start",audit.get("start")).append("expected",expected).append("calculated",calculated)
                .append("bill_period_locked",Boolean.TRUE.equals(audit.get("bill_period_locked")) || !bills.isEmpty())
                .append("progress",new Document("total",visible.size()).append("completed",completed));
    }

    private static Document snapshot(Document entry) {
        return new Document(entry.get("cells",new Document())).append("complete",entry.getBoolean("complete",false))
                .append("not_applicable",entry.getBoolean("not_applicable",false)).append("notes",entry.getOrDefault("notes",""));
    }

    @PutMapping("/audits/{id}/form/{section_id}")
    Document save(@PathVariable String id,@PathVariable("section_id") String sid,@RequestAttribute("actor") Actor actor,
                  @RequestBody Map<String,Object> data) {
        var audit=readAudit(id,actor,sid,true);
        if (!Set.of("revision","cells","complete","not_applicable","notes","start","current_section").containsAll(data.keySet())
                || !(data.get("revision") instanceof Integer rev) || rev<0
                || !(data.getOrDefault("cells",Map.of()) instanceof Map<?,?> raw)
                || !(data.getOrDefault("complete",false) instanceof Boolean complete)
                || !(data.getOrDefault("not_applicable",false) instanceof Boolean na)
                || !(data.getOrDefault("notes","") instanceof String notes)
                || data.get("start")!=null && !(data.get("start") instanceof String)
                || data.get("current_section")!=null && !(data.get("current_section") instanceof String))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var definition=schema.definition(sid);
        var next=Objects.toString(data.get("current_section"),sid);
        if (definition==null || schema.definition(next)==null) throw new ResponseStatusException(NOT_FOUND);
        var form=form(audit);
        if (!rev.equals(form.get("revision"))) throw new ResponseStatusException(CONFLICT);
        var cells=validate(definition,raw,complete,na,notes);
        var sections=form.get("sections",Document.class);
        var stamp=Instant.now().toString();
        var updated=entry(cells,complete,na,notes.strip()).append("updated_at",stamp);
        var before=snapshot(sections.get(sid,new Document()));
        var after=snapshot(updated);
        var patch=new Document("updated_at",stamp).append("report_inputs_changed",true);
        var constraints=new ArrayList<Bson>();
        constraints.add(eq("_id",audit.get("_id")));
        for (var key:List.of("client_id","status","access_version","auditor_id","input_revision"))
            constraints.add(eq(key,audit.get(key)));
        constraints.add(audit.containsKey("form")?eq("form.revision",rev):exists("form",false));
        if (actor.role().equals("auditor")) {
            constraints.add(eq("auditor_edit",true));
            if ("draft".equals(audit.get("status"))) constraints.add(eq("draft_authorized",true));
        }
        if (data.containsKey("start")) {
            if (!PROJECT.equals(sid)) throw new ResponseStatusException(BAD_REQUEST);
            var start=(String)data.get("start");
            var months=start==null || start.isEmpty()?List.<String>of():EnergyInput.months(start);
            if (!Objects.equals(start,audit.get("start"))) {
                if (Boolean.TRUE.equals(audit.get("bill_period_locked")) || !bills(audit).isEmpty()) throw new ResponseStatusException(CONFLICT);
                constraints.add(ne("bill_period_locked",true));
                before.put("start",audit.get("start"));
                after.put("start",start);
            }
            patch.append("start",start).append("expected",months);
        }
        if (PROJECT.equals(sid)) {
            if (complete && Objects.toString(patch.getOrDefault("start",audit.get("start")),"").isBlank())
                throw new ResponseStatusException(BAD_REQUEST);
            patch.append("name",Objects.toString(cells.get("D6"),"Untitled audit")).append("city",Objects.toString(cells.get("D15"),""))
                    .append("address",Objects.toString(cells.get("D8"),""));
            var area=cells.get("D42") instanceof Number a && a.doubleValue()>0?a:cells.get("D39");
            if (area instanceof Number n && n.doubleValue()>0) patch.put("area",area);
            else if (audit.getInteger("workflow_version",1)>=2) patch.put("area",null);
        }
        if (BILLS.equals(sid) && complete) monthly(audit.getList("expected",String.class,List.of()),bills(audit),true);
        sections.put(sid,updated);
        form.append("revision",rev+1).append("current_section",next);
        patch.put("form",form);
        var keys=new TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (var k:keys) {
            var old=before.get(k);
            var value=after.get(k);
            if (Objects.equals(old,value) || old instanceof Number a && value instanceof Number b && a.doubleValue()==b.doubleValue()) {
                before.remove(k);
                after.remove(k);
            } else {
                before.put(k,old);
                after.put(k,value);
            }
        }
        if (!before.isEmpty() && "completed".equals(audit.get("status")) && audit.get("auditor_id")!=null)
            patch.append("status","under_review").append("review_reopened_at",stamp);
        var details=new Document("section_id",sid).append("section_title",definition.get("title")).append("before",before).append("after",after);
        activity.change("energy_audits",and(constraints),combine(new Document("$set",patch),inc("input_revision",1)),
                EnergyActivity.event(audit,actor,complete?"Building section completed":"Building section saved",details,null));
        return get(id,actor);
    }
}

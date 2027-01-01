package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import com.climatewallah.platform.web.*;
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
final class AuditLifecycle {
    private final EnergyWorkspace workspace;
    private final EnergyActivity activity;
    private final EnergyAnalysis analysis;
    private final MongoDatabase db,identity,pay;
    private final MongoCollection<Document> audits,users;

    AuditLifecycle(EnergyWorkspace workspace,EnergyActivity activity,EnergyAnalysis analysis,MongoDatabase db,MongoClient client,
                   @Value("${cw.energy.identity-database:}") String ids,@Value("${cw.energy.pay-database:}") String billing) {
        this.workspace=workspace;
        this.activity=activity;
        this.analysis=analysis;
        this.db=db;
        if (ids.isBlank()) ids=db.getName().replaceFirst("cw_energy_preview_","cw_identity_preview_");
        if (billing.isBlank()) billing=db.getName().replaceFirst("cw_energy_preview_","cw_pay_preview_");
        if (!ids.matches("cw_identity_preview_[a-z0-9_]{1,30}") || !billing.matches("cw_pay_preview_[a-z0-9_]{1,24}"))
            throw new IllegalArgumentException("Preview databases required");
        identity=client.getDatabase(ids);
        pay=client.getDatabase(billing);
        users=identity.getCollection("users");
        audits=db.getCollection("energy_audits");
    }

    @ModelAttribute void authorize(HttpServletRequest request,HttpServletResponse response) {
        workspace.authorize(request,response);
        response.setHeader("Cache-Control","no-store");
    }

    private static void check(boolean valid,org.springframework.http.HttpStatus error,String reason) {
        if (!valid) throw new ResponseStatusException(error,reason);
    }
    private static void check(boolean valid,org.springframework.http.HttpStatus error) {
        if (!valid) throw new ResponseStatusException(error);
    }
    private static String text(Document body,String key,int min,int max) {
        Object value=body.getOrDefault(key,"");
        if (!(value instanceof String s) || s.strip().length()<min || s.length()>max)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return s.strip();
    }
    private static boolean yes(Document row,String key) { return Boolean.TRUE.equals(row.get(key)); }
    private static String now() { return Instant.now().toString(); }
    private static String uid() { return UUID.randomUUID().toString(); }
    private static Document nested(Document row,String key) { return row.get(key) instanceof Document d?d:new Document(); }

    @PostMapping("/auditors")
    Document register(@RequestAttribute("actor") Actor actor,@RequestBody Document body) {
        actor.require("admin");
        String email=text(body,"email",5,254).toLowerCase(Locale.ROOT);
        check(email.matches("[^\\s@]+@[^\\s@]+[.][^\\s@]+"),UNPROCESSABLE_ENTITY);
        check(identity.getCollection("admins").find(eq("email",email)).first()==null &&
                users.find(eq("email",email)).first()==null,CONFLICT);
        var row=new Document("id",uid()).append("public_id","AUD-"+uid().replace("-","").substring(0,10).toUpperCase(Locale.ROOT))
                .append("email",email).append("name",text(body,"name",2,150))
                .append("qualification",text(body,"qualification",2,500)).append("credential",text(body,"credential",0,150))
                .append("active",true).append("role","auditor").append("email_verified",false)
                .append("auditor_status","pending").append("created_at",now())
                .append("password_hash",new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode(uid()));
        try { users.insertOne(row); }
        catch (com.mongodb.MongoWriteException ex) {
            if (ex.getCode()==11000) throw new ResponseStatusException(CONFLICT);
            throw ex;
        }
        return new Document("id",row.get("id")).append("public_id",row.get("public_id"))
                .append("note","Verify credentials before approval. Use existing password recovery to set password.");
    }

    private Document professional(String id) {
        var row=users.find(and(eq("id",id),eq("role","auditor"))).first();
        check(row!=null,NOT_FOUND);
        return row;
    }
    private Document decision(Document user,Document fields,Actor actor,String subject,Letters.Body body) {
        var notice=new Document("id",uid()).append("actor_id",actor.id()).append("created_at",now())
                .append("status",fields.get("auditor_status")).append("reason",fields.get("decision_reason"));
        var changed=users.updateOne(and(eq("_id",user.get("_id")),eq("role","auditor"),
                eq("credential",user.get("credential")),eq("email_verified",user.get("email_verified")),
                eq("auditor_status",user.get("auditor_status"))),
                new Document("$set",fields).append("$push",new Document("auditor_decisions",notice)));
        check(changed.getMatchedCount()==1,CONFLICT);
        return new Document("email_sent",activity.send(user.getString("email"),subject,body));
    }

    @PostMapping("/auditors/{id}/approve")
    Document approve(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        actor.require("admin");
        var user=professional(id);
        check(!Objects.toString(user.get("credential"),"").isBlank(),BAD_REQUEST);
        var form=pay.getCollection("professional_kyc").find(eq("_id",id)).projection(new Document("status",1)).first();
        check(form==null || "approved".equals(form.get("status")),CONFLICT,"Check the verification form of this person first.");
        if ("self".equals(user.get("registration_source")))
            check(yes(user,"email_verified") && db.getCollection("energy_credentials").find(and(eq("auditor_id",id),
                    in("kind","qualification","accreditation"))).first()!=null,BAD_REQUEST);
        return decision(user,new Document("auditor_status","approved").append("requires_subscription",true)
                .append("approved_at",now()).append("approved_by",actor.id()),actor,"ClimateWallah auditor account approved",new Letters.Body(
                        "Use the portal Forgot password option to set your password. Auditor ID: "+user.get("public_id"),
                        "<p>Use the portal Forgot password option to set your password.</p>"));
    }

    @PostMapping("/auditors/{id}/decision")
    Document decide(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Document body) {
        actor.require("admin");
        String status=text(body,"status",1,25);
        check(Set.of("suspended","rejected","changes_requested").contains(status),UNPROCESSABLE_ENTITY);
        String reason=text(body,"reason",3,500);
        return decision(professional(id),new Document("auditor_status",status).append("decision_by",actor.id())
                .append("decision_at",now()).append("decision_reason",reason),actor,
                "ClimateWallah auditor application update",Letters.message(status+": "+reason));
    }

    private static final String STALE="The assignment changed. Refresh and select the professional again.";
    private Document load(String id,Actor actor) {
        var scope=workspace.audit(id,actor);
        var a=audits.find(and(eq("_id",scope.get("_id")),eq("client_id",scope.get("client_id")),
                eq("auditor_id",scope.get("auditor_id")),ne("status","deleted"))).first();
        check(a!=null,CONFLICT);
        return a;
    }
    private static Bson guard(Document a) {
        var where=new Document();
        for (String k:"_id status updated_at client_id auditor_id assignment_version access_version input_revision draft_authorized draft_submit auditor_edit expert_request review_payment".split(" "))
            where.put(k,a.get(k));
        return where;
    }
    private static void version(Document a,Document body,String reason) {
        Object v=body.getOrDefault("assignment_version",0);
        check(v instanceof Integer || v instanceof Long,UNPROCESSABLE_ENTITY);
        check(((Number)v).longValue()==((Number)a.getOrDefault("assignment_version",0)).longValue(),CONFLICT,reason);
    }
    private Document policy() {
        var settings=pay.getCollection("marketplace_settings").find(eq("id","billing")).first();
        check(settings!=null && settings.get("paid_mode") instanceof Boolean,SERVICE_UNAVAILABLE);
        return settings;
    }
    private boolean fee(Document a,Actor actor,boolean expert) {
        var payment=nested(a,"review_payment");
        if ("paid".equals(payment.get("status"))) {
            check(!expert || "expert".equals(nested(payment,"quote").getOrDefault("service","expert")),CONFLICT,
                    "Standard review already paid. Contact support before changing service.");
            return false;
        }
        if (!expert && (yes(a,"complimentary_submission") || yes(nested(a,"expert_request"),"complimentary"))) return true;
        if (actor.role().equals("client") && "climatewallah-showcase-v04".equals(actor.batch())
                && actor.batch().equals(a.get("demo_batch_id")) && yes(a,"is_demo")
                && "demo_waived".equals(payment.get("status")) && "demonstration".equals(payment.get("provider"))
                && payment.get("amount_paise") instanceof Number amount && amount.doubleValue()==0) return true;
        var settings=policy();
        if (!yes(settings,"paid_mode")) return true;
        ServiceFee.require(ServiceFee.quote(settings,null,a,true,expert),actor.id().equals(a.get("client_id")));
        return expert;
    }

    private static final String DENIED="You cannot perform this draft action.";
    @PutMapping("/audits/{id}/draft-work")
    Document draft(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Document body) {
        actor.require("client","auditor");
        var a=load(id,actor);
        check("draft".equals(a.get("status")),CONFLICT,"This draft is closed.");
        boolean owner=actor.role().equals("client"), assigned=a.get("auditor_id")!=null, expert=a.get("expert_request")!=null;
        String action=text(body,"action",1,32),note=text(body,"note",0,500),title;
        var patch=new Document();
        switch(action) {
            case "request_expert" -> {
                check(owner,FORBIDDEN,"Only the client owner may request expert assistance.");
                check(yes(body,"confirmed"),UNPROCESSABLE_ENTITY,"Confirm collaborative editing before requesting assistance.");
                check(!assigned && !expert && !yes(a,"under_configuration") && !yes(nested(a,"template_snapshot"),"under_configuration"),CONFLICT,"This draft is already assigned, requested or unavailable.");
                patch.append("draft_authorized",true).append("draft_submit",false).append("draft_stage","Awaiting assignment")
                        .append("expert_request",new Document("complimentary",fee(a,actor,true)).append("by",actor.id())
                                .append("at",now()).append("role","auditor").append("note",note));
                title="Expert assistance requested";
            }
            case "authorize","cancel" -> {
                check(owner && !assigned,FORBIDDEN,DENIED);
                check(!expert,CONFLICT,"Expert assistance is already requested.");
                boolean enable=action.equals("authorize");
                patch.append("draft_authorized",enable).append("draft_submit",false).append("draft_stage",enable?"Awaiting assignment":"");
                title=enable?"Draft assignment authorized":"Draft authorization cancelled";
            }
            case "allow_submit","deny_submit" -> {
                check(owner && assigned,FORBIDDEN,DENIED);
                version(a,body,"Professional changed. Refresh before granting submission access.");
                boolean grant=action.equals("allow_submit");
                if (grant) { check(yes(a,"auditor_edit"),CONFLICT,"Enable editing in Team & access first."); fee(a,actor,false); }
                patch.append("draft_submit",grant);
                title=grant?"Submission allowed":"Submission disabled";
            }
            case "in_progress","awaiting_information" -> {
                check(!owner && assigned && yes(a,"draft_authorized"),FORBIDDEN,DENIED);
                boolean waiting=action.equals("awaiting_information");
                check(!waiting || !note.isEmpty(),UNPROCESSABLE_ENTITY,"Describe the information needed.");
                title=waiting?"Awaiting information":"In progress";
                patch.append("draft_stage",title).append("draft_note",waiting?note:"");
                if (expert) patch.append("draft_reply","");
            }
            case "reply" -> {
                check(owner && expert && assigned,FORBIDDEN,DENIED);
                check("Awaiting information".equals(a.get("draft_stage")) && !note.isEmpty(),UNPROCESSABLE_ENTITY,"Reply to an open information request.");
                patch.append("draft_stage","In progress").append("draft_reply",note);
                title="Client supplied information";
            }
            default -> throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        }
        var history=new Document("event",title).append("actor_id",actor.id()).append("actor",actor.name()).append("at",now()).append("note",note);
        String entry=switch(action) {
            case "request_expert","reply" -> title;
            default -> "Draft "+action.replace('_',' ');
        };
        String recipient=owner?a.getString("auditor_id"):a.getString("client_id");
        var event=EnergyActivity.event(a,actor,entry,new Document(),null);
        if (recipient!=null && !Set.of("request_expert","authorize","cancel").contains(action)) event.append("alerts",List.of(alert(recipient,title,a)));
        if ("request_expert".equals(action)) {
            var admins=identity.getCollection("admins").find(and(ne("active",false),or(ne("delegated",true),
                    and(eq("permissions.energy","manage"),ne("blocked_actions","assign_audits"))))).projection(new Document("id",1));
            var alerts=new ArrayList<Document>();
            for (var admin:admins) if (admin.get("id") instanceof String target)
                alerts.add(alert(target,title,a).append("href","/admin/energy?audit="+id).append("level","info"));
            event.append("alerts",alerts);
        }
        activity.change("energy_audits",guard(a),new Document("$set",new Document(patch).append("updated_at",now()))
                .append("$push",new Document("draft_history",history)),event);
        return patch;
    }

    private static Document alert(String target,String title,Document a) {
        String key=uid();
        return new Document("id",key).append("key",key).append("user_id",target).append("read",false)
                .append("title",title).append("message",a.get("name")).append("created_at",now());
    }

    @PostMapping("/audits/{id}/assign")
    synchronized Document assign(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Document body) {
        actor.require("admin");
        var a=load(id,actor);
        version(a,body,STALE);
        String previous=a.getString("auditor_id"),target=text(body,"auditor_id",1,150),reason=text(body,"reason",0,500);
        check(Objects.equals(previous,body.get("previous_id")),CONFLICT,STALE);
        boolean draft="draft".equals(a.get("status")),replace=previous!=null;
        if (replace) check(yes(body,"confirmed") && !reason.isEmpty(),UNPROCESSABLE_ENTITY,"Enter a reason and confirm the transfer of access.");
        check(!draft || yes(a,"draft_authorized"),CONFLICT,"Client authorization is required for draft assignments.");
        check(Set.of("draft","submitted","assigned","under_review","changes_requested").contains(a.getString("status")),CONFLICT,
                "Locked or completed work cannot be reassigned.");
        var person=users.find(and(eq("id",target),eq("role","auditor"))).first();
        check(person!=null && yes(person,"active") && "approved".equals(person.get("auditor_status")),BAD_REQUEST,"Approved auditor required");
        check(!target.equals(previous),CONFLICT,"This auditor is already assigned");
        check(Objects.equals(workspace.batch(a),workspace.batch(person)),FORBIDDEN);
        var settings=policy();
        var price=(Number)settings.getOrDefault("auditor_monthly_plan_paise",settings.getOrDefault("reviewer_monthly_plan_paise",29900));
        if (yes(settings,"paid_mode") && !yes(person,"is_demo") && price.longValue()>0) {
            var sub=nested(person,"subscription");
            try {
                check("active".equals(sub.get("status")) && Instant.parse(Objects.toString(sub.get("ends_at"),"")).isAfter(Instant.now()),CONFLICT,"Auditor subscription inactive");
            } catch (java.time.DateTimeException ex) { throw new ResponseStatusException(CONFLICT,"Auditor subscription inactive"); }
        }
        long count=audits.countDocuments(and(eq("auditor_id",target),in("status","draft","assigned","under_review","changes_requested")));
        check(!Boolean.FALSE.equals(person.get("available")) && count<((Number)person.getOrDefault("max_workload",5)).intValue(),CONFLICT,
                "Auditor is unavailable or at capacity.");
        String at=now();
        var assignment=new Document("instructions",text(body,"instructions",0,1000)).append("assigned_at",at);
        var changes=new Document("auditor_id",target).append("auditor_edit",draft && (!replace || a.get("expert_request")!=null))
                .append("draft_submit",false).append("assignment",assignment).append("assigned_at",at).append("updated_at",at);
        if (!replace) changes.append("status",draft?"draft":"assigned").append("draft_stage",draft?"In progress":"");
        var history=new Document("id",uid()).append("at",at).append("admin_id",actor.id()).append("by",actor.name())
                .append("action",replace?"reassigned":"assigned").append("previous_auditor_id",previous).append("auditor_id",target)
                .append("before",a.get("assignment")).append("after",assignment).append("reason",reason).append("new_name",person.get("name"))
                .append("version",((Number)a.getOrDefault("assignment_version",0)).longValue()+1);
        var old=replace?users.find(eq("id",previous)).projection(new Document("name",1)).first():null;
        String oldName=old==null?previous:Objects.toString(old.get("name"),previous);
        if (replace) history.append("previous_name",oldName).append("status",a.get("status"));
        var details=new Document("auditor_id",target).append("auditor_name",person.get("name")).append("previous_auditor_id",previous);
        if (replace) details.append("before",new Document("auditor",oldName)).append("after",new Document("auditor",person.get("name")));
        var event=EnergyActivity.event(a,actor,replace?"Auditor reassigned":"Auditor assigned",details,replace || draft?null:"Energy auditor assigned");
        String name=Objects.toString(a.get("name"),"Project");
        if (replace) event.append("alerts",List.of(
                alert(previous,"Assignment ended",a).append("message",name+" · Your project access has ended.").append("level","info"),
                alert(target,"Project reassigned to you",a).append("message",name+" · Review the existing work and handover.").append("level","info")
                        .append("href","/auditor/energy?audit="+id),
                alert(a.getString("client_id"),"Auditor changed",a).append("message",name+" · "+oldName+" → "+person.get("name")).append("level","info")
                        .append("href","/portal/energy?audit="+id)));
        else if (draft) event.append("alerts",List.of(alert(target,"New audit draft assigned",a),alert(a.getString("client_id"),"Auditor assigned to draft",a)));
        else event.append("alerts",List.of(alert(target,"New audit assigned",a).append("message","New audit assigned").append("mail",true)));
        var mutation=new Document("$set",changes).append("$inc",new Document("assignment_version",1).append("access_version",1));
        // The first assignment is on the timeline. This list holds the transfers, as the portal shows them.
        if (replace) mutation.append("$push",new Document("assignment_history",history));
        int limit=((Number)settings.getOrDefault("auditor_monthly_limit",0)).intValue();
        if (limit<=0 || !yes(settings,"paid_mode") || yes(person,"is_demo")) {
            activity.change("energy_audits",guard(a),mutation,event);
        } else {
            var usage=pay.getCollection("plan_usage");
            String key=target+"-"+java.time.YearMonth.now(java.time.ZoneOffset.UTC);
            usage.updateOne(eq("_id",key),setOnInsert("projects",List.of()),new com.mongodb.client.model.UpdateOptions().upsert(true));
            var reserved=usage.updateOne(and(eq("_id",key),or(eq("projects",id),exists("projects."+(limit-1),false))),addToSet("projects",id));
            check(reserved.getMatchedCount()==1,CONFLICT);
            try { activity.change("energy_audits",guard(a),mutation,event); }
            catch (ResponseStatusException ex) {
                if (reserved.getModifiedCount()==1 && audits.find(and(eq("id",id),eq("auditor_id",target))).first()==null)
                    usage.updateOne(eq("_id",key),pull("projects",id));
                throw ex;
            }
        }
        return replace?new Document("ok",true).append("assigned",true).append("reassigned",true).append("notifications_sent",true)
                .append("assignment_version",history.get("version")):new Document("ok",true);
    }

    private Document ready(Document a,Actor actor) {
        var input=analysis.inputs(a.getString("id"),actor);
        check(Objects.equals(input.get("input_revision"),a.get("input_revision")),CONFLICT);
        var payload=analysis.snapshot(input);
        analysis.assertReady(input,payload.getList("bills",Document.class));
        payload.append("actor",new Document("id",actor.id()).append("role",actor.role()))
                .append("eventId",uid()).append("consent",false);
        var result=analysis.bridge("review",payload);
        var evidence=new ArrayList<Document>();
        for (var bill:payload.getList("bills",Document.class)) if (yes(bill,"confirmed"))
            evidence.add(new Document("month",bill.get("month")).append("sha256",bill.get("sha256")).append("data",bill.get("data")));
        return result.append("bills",evidence);
    }

    @PostMapping("/audits/{id}/submit")
    Document submit(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        actor.require("client","auditor");
        var a=load(id,actor);
        check("draft".equals(a.get("status")),CONFLICT,"Audit already submitted");
        boolean assigned=a.get("auditor_id")!=null;
        check(assigned || a.get("expert_request")==null,CONFLICT,"Your expert request is awaiting assignment. You can keep editing the draft.");
        if (actor.role().equals("auditor")) check(yes(a,"draft_authorized") && yes(a,"auditor_edit") && yes(a,"draft_submit"),FORBIDDEN,
                "The owner must grant editing and submission permission.");
        if (((Number)a.getOrDefault("workflow_version",1)).intValue()>=2) ready(a,actor);
        String at=now();
        var fields=new Document("status",assigned?"assigned":"submitted").append("auditor_edit",false)
                .append("draft_authorized",false).append("draft_submit",false).append("draft_stage","")
                .append("submitted_by",actor.id()).append("submitted_at",at).append("updated_at",at)
                .append("complimentary_submission",fee(a,actor,false));
        var event=EnergyActivity.event(a,actor,"Audit submitted",new Document(),null);
        if (assigned) event.append("alerts",List.of(alert(a.getString(actor.role().equals("auditor")?"client_id":"auditor_id"),"Audit submitted for review",a)));
        activity.change("energy_audits",guard(a),new Document("$set",fields),event);
        return new Document("ok",true);
    }

    @PostMapping("/audits/{id}/professional-review")
    Document issue(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Document body) {
        actor.require("auditor");
        var a=load(id,actor);
        var user=professional(actor.id());
        check(yes(user,"active") && "approved".equals(user.get("auditor_status")),FORBIDDEN);
        check(yes(body,"attested") && !Objects.toString(user.get("credential"),"").isBlank(),BAD_REQUEST,
                "Explicit attestation and verified credential required");
        check(Set.of("assigned","under_review","changes_requested").contains(a.getString("status")),CONFLICT,
                "Start or resume the assigned audit review before issuing a professional review");
        var review=new Document("id",uid()).append("audit_id",id).append("building",a.get("name"))
                .append("auditor_id",actor.id()).append("auditor_name",user.get("name")).append("credential",user.get("credential"))
                .append("scope",text(body,"scope",10,2000)).append("limitations",text(body,"limitations",5,2000))
                .append("observations",text(body,"observations",20,12000)).append("status","pending")
                .append("building_form",a.get("form")).append("input_revision",a.get("input_revision"))
                .append("assignment_version",a.get("assignment_version")).append("created_at",now());
        if (yes(a,"is_demo")) review.append("is_demo",true).append("demo_batch_id",a.get("demo_batch_id"));
        review.putAll(ready(a,actor));
        check(db.getCollection("energy_requests").find(and(eq("audit_id",id),ne("status","resolved"))).first()==null,CONFLICT,
                "Resolve the outstanding information requests before completing the review");
        var settings=policy();
        var reviews=db.getCollection("energy_reviews");
        reviews.insertOne(review);
        String rid=review.getString("id");
        var event=EnergyActivity.event(a,actor,"Professional review completed",new Document("review_id",rid),"Professional review report available");
        event.append("issueReview",rid);
        long amount=((Number)settings.getOrDefault("auditor_project_earning_paise",0)).longValue();
        if (yes(settings,"paid_mode") && amount>0 && !yes(a,"complimentary_submission") && !yes(a,"is_demo") && !yes(user,"is_demo")) {
            var rate=yes(nested(user,"payout_profile"),"gst_registered")?(Number)settings.getOrDefault("gst_rate",18):0;
            long tax=new java.math.BigDecimal(rate.toString()).multiply(java.math.BigDecimal.valueOf(amount))
                    .movePointLeft(2).setScale(0,java.math.RoundingMode.HALF_UP).longValueExact();
            event.append("earning",new Document("id",uid()).append("project_id",id).append("kind","energy_audit")
                    .append("professional_role","auditor").append("reviewer_id",actor.id()).append("assignment_version",a.getOrDefault("assignment_version",0))
                    .append("project_name",a.get("name")).append("status","pending").append("currency","INR").append("payment_mode","live")
                    .append("created_at",now()).append("base_paise",amount).append("gst_rate",rate).append("gst_paise",tax).append("gross_paise",amount+tax));
        }
        try {
            activity.change("energy_audits",guard(a),combine(set("status","completed"),set("review_completed_at",now()),
                    set("latest_review_id",rid),set("updated_at",now())),event);
        } catch (ResponseStatusException ex) {
            reviews.deleteOne(and(eq("id",rid),eq("status","pending")));
            throw ex;
        }
        return new Document("id",rid);
    }
}

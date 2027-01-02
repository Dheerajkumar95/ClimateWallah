package com.climatewallah.certification;

import java.util.*;
import com.climatewallah.platform.web.Letters;
import jakarta.servlet.http.*;
import com.climatewallah.platform.web.ServiceFee;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.certification.Checklist.*;
import static com.climatewallah.certification.ProjectStore.*;
import com.climatewallah.certification.ProjectStore.Actor;

@RestController
@Profile("project-preview")
@RequestMapping("/api")
final class ProjectReview {
    private final ProjectStore store;
    ProjectReview(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private static final Set<String> REVIEW=Set.of("submitted","assigned","under_review");
    private static final Set<String> FINAL=Set.of("Approved","Partial approval","Rejected");

    private static final String CLOSED="This project is no longer open for review.";
    private Document active(String id,Actor a,String closed) {
        var p=store.load(id,a,"reviewer");
        require(REVIEW.contains(p.get("status")),CONFLICT,closed);
        return p;
    }

    boolean complimentary(Document p,Actor a,boolean expert) {
        var payment=doc(p,"review_payment");
        boolean paid="paid".equals(payment.get("status"));
        if(paid&&expert)require("expert".equals(doc(payment,"quote").get("service","expert")),CONFLICT,
                "Standard review already paid. Contact support before changing service.");
        if (!yes(store.policy(),"paid_mode") || (!paid && !expert && free(p))) return true;
        if (paid) return false;
        if ("client".equals(a.role()) && "climatewallah-showcase-v04".equals(a.batch()) && a.batch().equals(p.get("demo_batch_id"))
                && yes(p,"is_demo") && "demo_waived".equals(payment.get("status")) && "demonstration".equals(payment.get("provider"))
                && payment.get("amount_paise") instanceof Number n && n.doubleValue()==0) return true;
        var type=store.db.getCollection("certification_types").find(eq("code",p.get("certification_type","IGBC"))).first();
        ServiceFee.require(ServiceFee.quote(store.policy(),type,p,false,expert),a.id().equals(p.get("client_id")));
        return false;
    }

    @PostMapping("/client/projects/{project_id}/submit")
    Document submit(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        a.only("client");
        var r=Room.open(store,project_id,a);
        require(r.owner()||r.rights().contains("submit"),FORBIDDEN);
        return submitChecked(r.p(),a);
    }

    @PostMapping("/reviewer/projects/{project_id}/submit-draft")
    Document prepared(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        var p=store.load(project_id,a,"reviewer");
        require("draft".equals(p.get("status")) && yes(p,"draft_authorized") && yes(p,"assisted") && yes(p,"draft_submit"),FORBIDDEN,
                "The owner must grant editing and submission permission.");
        return submitChecked(p,a);
    }

    private Document submitChecked(Document p,Actor a) {
        boolean assigned=p.get("reviewer_id")!=null,authorized=yes(p,"draft_authorized");
        require(!"draft".equals(p.get("status")) || assigned || p.get("expert_request")==null,CONFLICT,
                "Your expert request is awaiting assignment. You can keep editing the draft.");
        editable(p,"Project is already under review.");
        var score=score(p);
        require(yes(score,"mandatory_ok"),BAD_REQUEST,"All mandatory criteria must be marked as met before submitting.");
        var gaps=missing(p,doc(p,"responses"),"claimed_points");
        require(gaps.isEmpty(),UNPROCESSABLE_ENTITY,"Missing "+String.join(" and ",stages(p))+" evidence: "+String.join(", ",gaps));
        int version=((Number)p.getOrDefault("version",0)).intValue()+1;
        String status=assigned?"under_review":"submitted",at=now();
        var snapshot=pick(p,"responses evidence media").append("version",version).append("score",score).append("submitted_at",at);
        var set=new Document("submitted_at",at).append("submitted_by",a.id()).append("version",version).append("status",status)
                .append("draft_submit",false).append("draft_stage","").append("complimentary_submission",complimentary(p,a,false));
        if (authorized) set.append("assisted",false).append("draft_authorized",false);
        store.save(p,set,new Document("snapshots",snapshot).append("timeline",event(p,a,"Submitted",status)));
        if (assigned && authorized) store.notifyUser(p.getString(a.role().equals("client")?"reviewer_id":"client_id"),"Project submitted for review",p);
        return new Document("submitted",true).append("version",version).append("score",score).append("status",status);
    }

    private Map<String,Document> people(Set<String> ids) {
        var people=new HashMap<String,Document>();
        store.users.find(in("id",ids)).projection(new Document("_id",0).append("id",1).append("name",1)
                .append("email",1).append("organization",1)).forEach(user->people.put(user.getString("id"),user));
        return people;
    }
    private List<Document> list(Actor a,boolean admin) {
        a.only(admin?"admin":"reviewer");
        var filter=new Document("status",new Document("$ne","deleted"));
        if (!admin) filter.append("reviewer_id",a.id());
        var fields=new Document("_id",0);
        for(String k:"id name project_type certification_type occupancy_type location.city reporting_year building_info status reviewer_id client_id created_at updated_at submitted_at review_payment expert_request draft_authorized draft_stage responses template_snapshot.under_configuration template_snapshot.total_max template_snapshot.thresholds template_snapshot.categories.id template_snapshot.categories.max_points template_snapshot.categories.criteria.id template_snapshot.categories.criteria.max_points template_snapshot.categories.criteria.mandatory".split(" ")) fields.put(k,1);
        // A row carries a whole template and all answers. Each one is reduced to its summary before the next batch is read.
        var rows=store.projects.find(filter).projection(fields).sort(new Document(admin?"created_at":"submitted_at",-1))
                .limit(admin?1000:500).batchSize(ClientProjects.BATCH).map(p->ClientProjects.summary(p)
                        .append("expert_requested",p.get("expert_request")!=null).append("draft_authorized",p.get("draft_authorized"))
                        .append("draft_stage",p.get("draft_stage")).append("client",p.get("client_id"))).into(new ArrayList<>());
        var ids=new HashSet<String>();
        for (var row:rows) {
            ids.add(row.getString("client"));
            if (admin && row.get("reviewer_id")!=null) ids.add(row.getString("reviewer_id"));
        }
        var directory=people(ids);
        for (var row:rows) {
            row.put("client",directory.getOrDefault(row.getString("client"),new Document()));
            if (admin && row.get("reviewer_id")!=null) row.put("reviewer",pick(directory.getOrDefault(row.getString("reviewer_id"),new Document()),"name email"));
        }
        return rows;
    }

    @GetMapping("/reviewer/assignments")
    List<Document> assignments(@RequestAttribute("actor") Actor a) { return list(a,false); }
    @GetMapping("/admin/portal/certification-projects")
    List<Document> projects(@RequestAttribute("actor") Actor a) { return list(a,true); }

    private Document details(Document p,boolean admin) {
        p.remove("_id");
        var ids=new HashSet<String>();
        ids.add(p.getString("client_id"));
        if (admin && p.get("reviewer_id")!=null) ids.add(p.getString("reviewer_id"));
        var people=people(ids);
        p.remove("pending_review_earning");
        if (!admin) for (String k:List.of("assignment_history","authority_award","superseded_awards","filing_events","room_history","members"))
            p.remove(k);
        if (admin && p.get("reviewer_id")!=null) p.put("reviewer",people.get(p.get("reviewer_id")));
        if (admin && p.get("final_responses")!=null) p.put("final_score",score(p,doc(p,"final_responses"),"final_points"));
        return p.append(admin?"claimed_score":"score",score(p)).append("template",template(p))
                .append("client",people.getOrDefault(p.get("client_id"),new Document()))
                .append("recommended_score",score(p,doc(p,"reviewer_recommendations"),"recommended_points"));
    }
    @GetMapping("/reviewer/projects/{project_id}")
    Document review(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        return details(store.load(project_id,a,"reviewer"),false);
    }
    @GetMapping("/admin/portal/certification-projects/{project_id}")
    Document detail(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        return details(store.load(project_id,a,"admin"),true);
    }

    private static Document checked(Document p,Document scores,String field) {
        var result=new Document();
        var all=criteria(p);
        scores.forEach((key,value)->{
            require(value instanceof Document,UNPROCESSABLE_ENTITY);
            result.put(key,validate(all.get(key),(Document)value,field,p.getString("occupancy_type")));
        });
        return result;
    }
    private static String first(List<String> codes) { return String.join(", ",codes.subList(0,Math.min(6,codes.size()))); }
    private static Document confirmed(Document p,boolean strict) {
        var result=new Document();
        var pending=new ArrayList<String>();
        criteria(p).forEach((key,row)->{
            var decision=doc(doc(p,"decisions"),key);
            String state=Objects.toString(decision.get("status"),"");
            if (FINAL.contains(state)) result.put(key,pick(decision,"recommended_points met feedback"));
            else if (strict && (yes(row,"mandatory") || claimed(doc(doc(p,"responses"),key),"claimed_points")
                    || Set.of("Changes requested","Resubmitted").contains(state))) pending.add(row.getString("code"));
        });
        require(pending.isEmpty(),CONFLICT,"Confirm outstanding decisions for "+first(pending));
        return result;
    }

    @PutMapping("/reviewer/projects/{project_id}/recommendations")
    Document recommend(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var p=active(project_id,a,CLOSED);
        var b=body(data);
        var merged=new Document(doc(p,"reviewer_recommendations"));
        merged.putAll(doc(b,"recommendations"));
        merged.putAll(confirmed(p,false));
        var recommendations=checked(p,merged,"recommended_points");
        var set=new Document("status","under_review").append("reviewer_recommendations",recommendations);
        if (b.get("reviewer_comment")!=null) set.append("reviewer_comment",text(b,"reviewer_comment",0,10000));
        store.save(p,set,new Document());
        return new Document("saved",true).append("recommended_score",score(p,recommendations,"recommended_points"));
    }

    @PostMapping("/collaboration/{pid}/decision/{key}")
    Document decide(@PathVariable String pid,@PathVariable String key,@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var p=store.load(pid,a,"reviewer");
        var row=criteria(p).get(key);
        require(row!=null && REVIEW.contains(p.get("status")),FORBIDDEN,"An active assignment is required.");
        var decisions=new Document(doc(p,"decisions"));
        var previous=doc(decisions,key);
        require(p.get("updated_at")!=null && p.get("updated_at").equals(data.get("version"))
                && !"Changes requested".equals(previous.get("status")),CONFLICT,
                "Project changed. Refresh before confirming.");
        var claim=doc(doc(p,"responses"),key);
        require(data.getOrDefault("points",0) instanceof Integer n && n>=0,UNPROCESSABLE_ENTITY);
        var result=new AssessmentRules().decision(new AssessmentRules.Decision(yes(row,"mandatory"),
                ((Number)claim.getOrDefault("claimed_points",0)).intValue(),text(data,"action",1,12),
                text(data,"feedback",0,2000),data.getInteger("points",0)));
        var decision=new Document(result).append("actor",a.name()).append("reviewer_id",a.id());
        var rec=new Document(doc(p,"reviewer_recommendations"));
        if ("Changes requested".equals(decision.get("status"))) rec.remove(key);
        else rec.put(key,pick(decision,"recommended_points met feedback"));
        decisions.put(key,decision);
        store.save(p,new Document("status","under_review").append("decisions",decisions).append("reviewer_recommendations",rec),
                roomEvent(history(key,a,decision.getString("status"),previous,decision),a));
        String title=p.get("name")+" · "+row.get("code")+" · "+decision.get("status"),query="?credit="+java.net.URLEncoder.encode(key,java.nio.charset.StandardCharsets.UTF_8);
        store.roomNotice(p.getString("client_id"),title,"/portal/projects/"+pid+query);
        // Collaborators who may edit this criterion receive the correction request as well.
        if ("Changes requested".equals(decision.get("status"))) for (var m:rows(p,"members"))
            if (yes(m,"accepted") && !yes(m,"blocked") && new Room(store,p,a,m.getString("level"),m,Room.rights(m)).permitted(key,"edit"))
                store.roomNotice(m.getString("id"),title,"/portal/shared/"+pid+query);
        return decision;
    }
    private static Document roomEvent(Document push,Actor a) {
        doc(push,"score_history").append("role",a.role());
        return push;
    }
    /** One entry for each value that changed, as in the existing score timeline. */
    private static Document changes(Document before,Document after,Actor a,String kind) {
        var list=new ArrayList<Document>();
        after.forEach((key,value)->{
            if (!Objects.equals(before.get(key),value)) list.add(new Document("criterion",key).append("kind",kind).append("at",now())
                    .append("actor",a.name()).append("actor_id",a.id()).append("before",before.get(key)).append("after",value));
        });
        return list.isEmpty()?new Document():new Document("score_history",new Document("$each",list));
    }
    /** Client-visible result per criterion. It carries no reviewer identity. */
    private static Document shared(Document p,Document recommendations) {
        var shared=new Document();
        criteria(p).forEach((key,row)->{
            var rec=doc(recommendations,key);
            if (rec.isEmpty()) { shared.put(key,null); return; }
            double requested=((Number)doc(doc(p,"responses"),key).getOrDefault("claimed_points",0)).doubleValue();
            double recommended=((Number)rec.getOrDefault("recommended_points",0)).doubleValue();
            String state=yes(row,"mandatory")?(yes(rec,"met")?"Met":"Changes needed"):
                    requested==0 && recommended==0?"Not claimed":recommended==0?"Rejected":recommended<requested?"Partially accepted":"Accepted";
            var view=new Document("status",state);
            view.putAll(rec);
            shared.put(key,view);
        });
        return shared;
    }
    static Document history(String key,Actor a,String kind,Document before,Document after,String file) {
        var push=history(key,a,kind,before,after);
        doc(push,"score_history").append("file_id",file);
        return push;
    }
    static Document history(String key,Actor a,String kind,Document before,Document after) {
        return new Document("score_history",new Document("criterion",key).append("actor",a.name()).append("actor_id",a.id())
                .append("at",now()).append("kind",kind).append("before",before).append("after",after));
    }

    @PostMapping("/collaboration/{pid}/correction/{key}")
    Document correct(@PathVariable String pid,@PathVariable String key,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        a.only("client");
        var room=Room.open(store,pid,a);
        require(room.permitted(key,"edit"),FORBIDDEN);
        var p=room.p();
        var b=body(data);
        var decisions=new Document(doc(p,"decisions"));
        var old=doc(decisions,key);
        var row=criteria(p).get(key);
        require(row!=null && "under_review".equals(p.get("status")) && "Changes requested".equals(old.get("status")),FORBIDDEN,
                "Only a requested correction is editable.");
        String reply=text(b,"reply",0,1500);
        require(b.get("reply")!=null && !b.get("reply").equals(""),UNPROCESSABLE_ENTITY);
        require(p.get("updated_at")!=null && p.get("updated_at").equals(b.get("version")) && !reply.isEmpty(),CONFLICT,
                "Check your reply and refresh the latest version.");
        var answer=validate(row,doc(b,"response"),"claimed_points",p.getString("occupancy_type"));
        require(yes(row,"mandatory") || claimed(answer,"claimed_points"),UNPROCESSABLE_ENTITY,"Enter a positive claim for resubmission.");
        require(!yes(row,"mandatory") || yes(answer,"met"),UNPROCESSABLE_ENTITY,"Confirm mandatory compliance before resubmitting.");
        var responses=new Document(doc(p,"responses"));
        var previous=doc(responses,key);
        RoomWork.claim(room,key,answer);
        responses.put(key,answer);
        decisions.put(key,new Document(old).append("status","Resubmitted").append("reply",reply)
                .append("author",a.name()).append("at",now()).append("previous",previous));
        store.save(p,new Document("responses",responses).append("decisions",decisions),roomEvent(history(key,a,"Correction submitted",previous,answer),a));
        store.roomNotice(p.getString("reviewer_id"),row.get("name")+" · Resubmitted","/reviewer/projects/"+pid+"?credit="
                +java.net.URLEncoder.encode(key,java.nio.charset.StandardCharsets.UTF_8));
        return new Document("saved",true);
    }

    @PostMapping("/reviewer/projects/{project_id}/request-changes")
    Document request(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var p=active(project_id,a,CLOSED);
        require(doc(p,"decisions").isEmpty(),CONFLICT,"Request changes on the individual criterion.");
        String comment=text(data,"comment",0,10000);
        require(!comment.isEmpty(),UNPROCESSABLE_ENTITY,"Describe the changes requested.");
        var shared=shared(p,doc(p,"reviewer_recommendations"));
        var update=new Document("status","changes_requested").append("shared_review",shared).append("reviewer_comment",comment);
        var push=changes(doc(p,"shared_review"),shared,a,"Review");
        store.save(p,update,push.append("timeline",event(p,a,"Changes Requested","changes_requested",comment)));
        store.notice(p.getString("client_id"),"Changes requested","Reviewer requested changes for "+named(p,"your project")+".","warning",null);
        return new Document("status","changes_requested");
    }

    @PostMapping("/reviewer/projects/{project_id}/forward")
    Document forward(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var p=active(project_id,a,"This project cannot be forwarded from its current state.");
        var rec=checked(p,confirmed(p,true),"recommended_points");
        var gaps=missing(p,rec,"recommended_points");
        require(gaps.isEmpty(),CONFLICT,"Complete missing or rejected evidence before forwarding: "+first(gaps));
        var result=score(p,rec,"recommended_points");
        require(yes(result,"mandatory_ok"),BAD_REQUEST,"Mark all mandatory criteria as met in your recommendation before forwarding.");
        var shared=shared(p,rec);
        var set=new Document("status","forwarded").append("forwarded_by",a.id()).append("forwarded_at",now())
                .append("reviewer_recommendations",rec).append("recommended_score",result).append("shared_review",shared);
        if (data.get("comment")!=null) set.put("reviewer_comment",text(data,"comment",0,10000));
        store.save(p,set,changes(doc(p,"shared_review"),shared,a,"Review").append("timeline",event(p,a,"Forwarded to Admin","forwarded")));
        store.notice(p.getString("client_id"),"Review completed","Reviewer completed the assessment of "+named(p,"your project")
                +" and forwarded it for the final decision.","success",null);
        return new Document("status","forwarded").append("recommended_score",result);
    }

    @PostMapping("/admin/portal/projects/{project_id}/finalize")
    Document finalizeProject(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var p=store.load(project_id,a,"admin");
        require(!yes(p,"is_demo") && p.get("demo_batch_id")==null,FORBIDDEN);
        require(!yes(template(p),"under_configuration"),CONFLICT,"This project type has no configured checklist.");
        require("forwarded".equals(p.get("status")),CONFLICT,"Only a forwarded review may be finalised.");
        var b=body(data);
        String decision=text(b,"decision",1,15);
        require(Set.of("certified","rejected").contains(decision),UNPROCESSABLE_ENTITY);
        var answers=checked(p,doc(b,"final"),"final_points");
        var result=score(p,answers,"final_points");
        var cert=doc(b,"certificate");
        boolean approved=decision.equals("certified");
        if (approved) {
            var gaps=missing(p,answers,"final_points");
            require(gaps.isEmpty(),CONFLICT,"Evidence missing for final points: "+first(gaps));
            require(!Set.of("Pending","Uncertified").contains(result.get("band")),UNPROCESSABLE_ENTITY,"The minimum rating threshold has not been met.");
            require(yes(result,"mandatory_ok"),BAD_REQUEST,"All mandatory criteria must be met to certify this project.");
            require(!text(cert,"number",0,200).isEmpty(),BAD_REQUEST,"A certificate number is required to certify this project.");
        }
        var record=pick(cert,"issued_date valid_until notes").append("certificate_number",cert.get("number"))
                .append("decision",decision).append("band",approved?result.get("band"):"Rejected")
                .append("final_total",result.get("claimed_total")).append("total_max",result.get("total_max"))
                .append("finalized_by",a.id()).append("finalized_at",now());
        String base="/api/uploads/certificates/"+project_id;
        if (approved) record.append("certificate_pdf_url",base+"-certificate.pdf").append("docket_pdf_url",base+"-docket.pdf");
        record.append("review_report_pdf_url",base+"-review-report.pdf");
        var update=new Document("official_record",record).append("status",decision).append("final_score",result);
        var changes=new Document(update).append("final_responses",answers);
        ReviewEarnings.stage(store,p,changes);
        store.save(p,changes,
                changes(new Document(),answers,a,"Final").append("timeline",
                        event(p,a,approved?"Internal assessment approved":"Internal assessment rejected",decision,cert.get("number"))));
        ReviewEarnings.deliver(store,p);
        String outcome=approved?"approved":"rejected";
        store.notice(p.getString("client_id"),approved?"Internal assessment approved":"Project decision completed","Internal review of "+named(p,"your project")
                +" was "+outcome+"."+(cert.get("number")==null?"":" Certificate: "+cert.get("number")+"."),approved?"success":"warning",null);
        store.notice(p.getString("reviewer_id"),"Review completed","Admin finalized "+named(p,"the project")+" as "+outcome+".","success",null);
        String key="finalized-"+project_id+"-"+record.get("finalized_at");
        store.letters.post(key+"-client",p.getString("client_id"),"ClimateWallah project decision completed",Letters.message(
                "Your project {} was {} in our internal assessment. Official certification is issued separately by the rating authority. "
                +"Sign in to view the final score and download the available reports.",named(p,"project"),outcome),true);
        store.letters.post(key+"-reviewer",p.getString("reviewer_id"),"ClimateWallah review finalized",Letters.message(
                "The project {} you reviewed has been finalized as {} internally.",named(p,"project"),outcome),true);
        store.audit(a,"project_finalized",project_id,"Project "+decision,new Document("decision",decision)
                .append("certificate_number",cert.get("number")).append("final_total",result.get("claimed_total")));
        return update;
    }
}

package com.climatewallah.certification;

import java.util.*;
import jakarta.servlet.http.*;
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

    private Document active(String id,Actor a) {
        var p=store.load(id,a,"reviewer");
        require(REVIEW.contains(p.get("status")),CONFLICT);
        return p;
    }

    private static double area(Document p) {
        var info=doc(p,"building_info");
        for (String key:List.of("target","built_up")) {
            try {
                double value=Double.parseDouble(String.valueOf(info.get(key+"_area")));
                if (!Double.isFinite(value) || value<=0) continue;
                String unit=Objects.toString(info.get(key+"_unit"),"sq.m").toLowerCase(Locale.ROOT).replace(" ","");
                return Math.round(value*(Set.of("sq.m","sqm","m2","m²","").contains(unit)?10.7639104167:1));
            } catch (NumberFormatException ignored) { }
        }
        return 0;
    }
    boolean complimentary(Document p,Actor a,boolean expert) {
        var payment=doc(p,"review_payment");
        boolean paid="paid".equals(payment.get("status"));
        if(paid&&expert)require("expert".equals(doc(payment,"quote").get("service","expert")),CONFLICT);
        if (!yes(store.policy(),"paid_mode") || (!paid && !expert && free(p))) return true;
        if (paid) return false;
        if ("client".equals(a.role()) && "climatewallah-showcase-v04".equals(a.batch()) && a.batch().equals(p.get("demo_batch_id"))
                && yes(p,"is_demo") && "demo_waived".equals(payment.get("status")) && "demonstration".equals(payment.get("provider"))
                && payment.get("amount_paise") instanceof Number n && n.doubleValue()==0) return true;
        double size=area(p);
        require(size>0,PAYMENT_REQUIRED);
        for (var tier:rows(store.policy(),"area_tiers")) if (tier.get("max_sqft") instanceof Number max && size<=max.doubleValue()) {
            require(tier.getOrDefault(expert?"expert_paise":"base_paise",tier.get("base_paise")) instanceof Number price && price.doubleValue()==0,PAYMENT_REQUIRED);
            return false;
        }
        throw new ResponseStatusException(PAYMENT_REQUIRED);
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
        require("draft".equals(p.get("status")) && yes(p,"draft_authorized") && yes(p,"assisted") && yes(p,"draft_submit"),FORBIDDEN);
        return submitChecked(p,a);
    }

    private Document submitChecked(Document p,Actor a) {
        editable(p);
        boolean assigned=p.get("reviewer_id")!=null;
        require(assigned || p.get("expert_request")==null,CONFLICT);
        var score=score(p);
        require(yes(score,"mandatory_ok"),BAD_REQUEST);
        require(missing(p,doc(p,"responses"),"claimed_points").isEmpty(),UNPROCESSABLE_ENTITY);
        int version=((Number)p.getOrDefault("version",0)).intValue()+1;
        String status=assigned?"under_review":"submitted",at=now();
        var snapshot=pick(p,"responses evidence media").append("version",version).append("score",score).append("submitted_at",at);
        var set=new Document("submitted_at",at).append("submitted_by",a.id()).append("version",version).append("status",status)
                .append("draft_submit",false).append("draft_stage","").append("complimentary_submission",complimentary(p,a,false));
        if (yes(p,"draft_authorized")) set.append("assisted",false).append("draft_authorized",false);
        store.save(p,set,new Document("snapshots",snapshot).append("timeline",event(p,a,"Submitted",status)));
        if (assigned) store.notifyUser(p.getString(a.role().equals("client")?"reviewer_id":"client_id"),"Project submitted for review",p);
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
        var projects=store.projects.find(filter).projection(fields).sort(new Document(admin?"created_at":"submitted_at",-1))
                .limit(admin?1000:500).into(new ArrayList<>());
        var ids=new HashSet<String>();
        for (var p:projects) {
            ids.add(p.getString("client_id"));
            if (admin && p.get("reviewer_id")!=null) ids.add(p.getString("reviewer_id"));
        }
        var directory=people(ids);
        return projects.stream().map(p->{
            var row=ClientProjects.summary(p).append("expert_requested",p.get("expert_request")!=null)
                    .append("draft_authorized",p.get("draft_authorized")).append("draft_stage",p.get("draft_stage"))
                    .append("client",directory.getOrDefault(p.get("client_id"),new Document()));
            if (admin && p.get("reviewer_id")!=null) row.put("reviewer",pick(directory.getOrDefault(p.get("reviewer_id"),new Document()),"name email"));
            return row;
        }).toList();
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
    private static Document confirmed(Document p,boolean strict) {
        var result=new Document();
        criteria(p).forEach((key,row)->{
            var decision=doc(doc(p,"decisions"),key);
            String state=Objects.toString(decision.get("status"),"");
            if (FINAL.contains(state)) result.put(key,pick(decision,"recommended_points met feedback"));
            else if (strict) require(!yes(row,"mandatory") && !claimed(doc(doc(p,"responses"),key),"claimed_points")
                    && !Set.of("Changes requested","Resubmitted").contains(state),CONFLICT);
        });
        return result;
    }

    @PutMapping("/reviewer/projects/{project_id}/recommendations")
    Document recommend(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var p=active(project_id,a);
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
        var p=active(pid,a);
        var row=criteria(p).get(key);
        require(row!=null,FORBIDDEN);
        var decisions=new Document(doc(p,"decisions"));
        var previous=doc(decisions,key);
        require(p.get("updated_at")!=null && p.get("updated_at").equals(data.get("version"))
                && !"Changes requested".equals(previous.get("status")),CONFLICT);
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
                history(key,a,decision.getString("status"),previous,decision));
        store.notifyUser(p.getString("client_id"),row.get("code")+" · "+decision.get("status"),p);
        return decision;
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
        require(row!=null && "under_review".equals(p.get("status")) && "Changes requested".equals(old.get("status")),FORBIDDEN);
        require(p.get("updated_at")!=null && p.get("updated_at").equals(b.get("version")),CONFLICT);
        var answer=validate(row,doc(b,"response"),"claimed_points",p.getString("occupancy_type"));
        require(yes(row,"mandatory")?yes(answer,"met"):claimed(answer,"claimed_points"),UNPROCESSABLE_ENTITY);
        var responses=new Document(doc(p,"responses"));
        var previous=doc(responses,key);
        RoomWork.claim(room,key,answer);
        responses.put(key,answer);
        decisions.put(key,new Document(old).append("status","Resubmitted").append("reply",text(b,"reply",1,1500))
                .append("author",a.name()).append("at",now()).append("previous",previous));
        store.save(p,new Document("responses",responses).append("decisions",decisions),history(key,a,"Correction submitted",previous,answer));
        store.notifyUser(p.getString("reviewer_id"),row.get("code")+" · Resubmitted",p);
        return new Document("saved",true);
    }

    @PostMapping("/reviewer/projects/{project_id}/request-changes")
    Document request(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var p=active(project_id,a);
        require(doc(p,"decisions").isEmpty(),CONFLICT);
        var shared=new Document();
        criteria(p).forEach((key,row)->{
            var rec=doc(doc(p,"reviewer_recommendations"),key);
            if (rec.isEmpty()) return;
            double requested=((Number)doc(doc(p,"responses"),key).getOrDefault("claimed_points",0)).doubleValue();
            double recommended=((Number)rec.getOrDefault("recommended_points",0)).doubleValue();
            String state=yes(row,"mandatory")?(yes(rec,"met")?"Met":"Changes needed"):
                    requested==0 && recommended==0?"Not claimed":recommended==0?"Rejected":recommended<requested?"Partially accepted":"Accepted";
            shared.put(key,new Document(rec).append("status",state));
        });
        var update=new Document("status","changes_requested").append("shared_review",shared).append("reviewer_comment",text(data,"comment",1,10000));
        store.save(p,update,new Document("timeline",event(p,a,"Changes Requested","changes_requested")));
        store.notifyUser(p.getString("client_id"),"Changes requested",p);
        return new Document("status","changes_requested");
    }

    @PostMapping("/reviewer/projects/{project_id}/forward")
    Document forward(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var p=active(project_id,a);
        var rec=checked(p,confirmed(p,true),"recommended_points");
        require(missing(p,rec,"recommended_points").isEmpty(),CONFLICT);
        var result=score(p,rec,"recommended_points");
        require(yes(result,"mandatory_ok"),BAD_REQUEST);
        var set=new Document("status","forwarded").append("forwarded_by",a.id()).append("forwarded_at",now())
                .append("reviewer_recommendations",rec).append("recommended_score",result).append("shared_review",doc(p,"decisions"));
        if (data.get("comment")!=null) set.put("reviewer_comment",text(data,"comment",0,10000));
        store.save(p,set,new Document("timeline",event(p,a,"Forwarded to Admin","forwarded")));
        store.notifyUser(p.getString("client_id"),"Review completed",p);
        return new Document("status","forwarded").append("recommended_score",result);
    }

    @PostMapping("/admin/portal/projects/{project_id}/finalize")
    Document finalizeProject(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var p=store.load(project_id,a,"admin");
        require(!yes(p,"is_demo") && p.get("demo_batch_id")==null,FORBIDDEN);
        require("forwarded".equals(p.get("status")) && !yes(template(p),"under_configuration"),CONFLICT);
        var b=body(data);
        String decision=text(b,"decision",1,15);
        require(Set.of("certified","rejected").contains(decision),UNPROCESSABLE_ENTITY);
        var answers=checked(p,doc(b,"final"),"final_points");
        var result=score(p,answers,"final_points");
        var cert=doc(b,"certificate");
        boolean approved=decision.equals("certified");
        if (approved) {
            require(missing(p,answers,"final_points").isEmpty(),CONFLICT);
            require(!Set.of("Pending","Uncertified").contains(result.get("band")),UNPROCESSABLE_ENTITY);
            require(yes(result,"mandatory_ok") && !text(cert,"number",1,200).isBlank(),BAD_REQUEST);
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
                new Document("timeline",event(p,a,approved?"Internal assessment approved":"Internal assessment rejected",decision)));
        ReviewEarnings.deliver(store,p);
        store.notifyUser(p.getString("client_id"),"Internal assessment "+decision,p);
        return update;
    }
}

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
final class ProjectAssessment {
    private final ProjectStore store;
    ProjectAssessment(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }

    private static boolean positive(Object value) {
        try { double n=Double.parseDouble(String.valueOf(value)); return Double.isFinite(n) && n>0; }
        catch (NumberFormatException ex) { return false; }
    }

    @PostMapping("/client/projects")
    Document create(@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        a.only("client");
        var b=body(data);
        String code=text(b,"certification_type",0,60).toUpperCase(Locale.ROOT);
        if (code.isEmpty()) code="IGBC";
        String type=text(b,"project_type",1,100),occ=text(b,"occupancy_type",0,12);
        if (occ.isEmpty()) occ="owner";
        require(Set.of("Commercial","Residential","Hotel","Hospital").contains(type) && Set.of("owner","tenant").contains(occ),UNPROCESSABLE_ENTITY);
        var program=store.db.getCollection("certification_types").find(and(eq("code",code),eq("active",true))).first();
        require(program!=null,BAD_REQUEST);
        require(!Boolean.TRUE.equals(program.getOrDefault("coming_soon",Set.of("WELL","LEED").contains(code)))
                && (!code.equals("IGBC") || type.equals("Commercial")),CONFLICT);
        var info=doc(b,"building_info");
        require(positive(info.get("target_area")) || positive(info.get("built_up_area")),BAD_REQUEST);
        var published=store.db.getCollection("certification_checklists").find(and(eq("certification_code",code),
                eq("project_type",type),exists("published_template",true))).projection(new Document("published_template",1)).first();
        var tpl=shape(published==null?new Document():doc(published,"published_template"),code,type,occ);
        String at=now();
        var p=new Document("id",uid()).append("client_id",a.id()).append("name",text(b,"name",2,250))
                .append("certification_type",code).append("project_type",type).append("occupancy_type",occ)
                .append("template_snapshot",tpl).append("rating_system_id",tpl.get("id")).append("under_configuration",tpl.get("under_configuration"))
                .append("building_info",info).append("team",rows(b,"team")).append("version",0).append("current_category_index",0)
                .append("reviewer_id",null).append("created_at",at).append("updated_at",at);
        for (var k:List.of("privacy","location","settings")) p.put(k,doc(b,k));
        for (var k:List.of("responses","evidence")) p.put(k,new Document());
        for (var k:List.of("media","snapshots","completed_categories")) p.put(k,List.of());
        if (!a.batch().isBlank()) p.append("is_demo",true).append("demo_batch_id",a.batch())
                .append("review_payment",new Document("status","demo_waived").append("provider","demonstration").append("amount_paise",0));
        var settings=doc(b,"settings");
        if (criteria(p).keySet().stream().anyMatch(k->k.startsWith("gnb4-"))) {
            Object raw=settings.getOrDefault("stages",settings.getOrDefault("stage","Precertification"));
            require(raw!=null,UNPROCESSABLE_ENTITY);
            List<?> stages=raw instanceof List<?> list?list:List.of(raw);
            require(!stages.isEmpty() && stages.size()<=2 && stages.stream().allMatch(x->"Certification".equals(x)||"Precertification".equals(x))
                    && new HashSet<>(stages).size()==stages.size(),UNPROCESSABLE_ENTITY);
            p.append("evidence_stage",stages.getFirst()).append("evidence_stages",stages);
        }
        p.append("timeline",List.of(event(p,a,"Project Created","draft"))).append("status","draft");
        store.projects.insertOne(p);
        return ClientProjects.summary(p);
    }

    @DeleteMapping("/client/projects/{project_id}")
    Document delete(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        var p=store.load(project_id,a,"client");
        require("DELETE".equals(b.get("confirmation")),UNPROCESSABLE_ENTITY,"Type DELETE to confirm.");
        require("draft".equals(p.get("status")) && p.get("reviewer_id")==null && p.get("submitted_at")==null
                && rows(p,"snapshots").isEmpty() && !"paid".equals(doc(p,"review_payment").get("status")),CONFLICT,
                "Only unsubmitted drafts can be deleted.");
        require(store.pay.getCollection("payment_orders").find(and(eq("project_id",project_id),
                nin("status","failed","cancelled","expired"))).first()==null,CONFLICT,"Resolve the project payment before deleting this draft.");
        store.save(p,new Document("status","deleted").append("deleted_at",now()),new Document("timeline",event(p,a,"Draft removed","deleted")));
        return new Document("deleted",true);
    }

    @PutMapping("/client/projects/{project_id}/contacts")
    List<Document> contacts(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody List<Document> contacts) {
        var p=store.load(project_id,a,"client");
        require("draft".equals(p.get("status")),CONFLICT);
        require(contacts.size()<=100,UNPROCESSABLE_ENTITY);
        var seen=new HashSet<String>();
        var team=new ArrayList<Document>();
        for (var contact:contacts) {
            String email=text(contact,"email",3,254).toLowerCase(Locale.ROOT);
            require(email.matches("[^@\\s]+@[^@\\s]+[.][^@\\s]+") && seen.add(email),UNPROCESSABLE_ENTITY,"Use distinct contacts with names, up to 100.");
            team.add(new Document("email",email).append("role",text(contact,"role",0,80)).append("name",text(contact,"name",1,100)));
        }
        store.save(p,new Document("team",team),new Document("timeline",event(p,a,"Project contacts updated","draft"))
                .append("room_history",new Document("kind","Project contacts").append("actor_id",a.id()).append("actor",a.name()).append("at",now())
                        .append("before",p.get("team")).append("after",team).append("private",true)));
        return team;
    }

    @GetMapping("/client/projects/{project_id}")
    Document detail(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        var p=store.load(project_id,a,"client");
        var out=pick(p,"id name client_id project_type certification_type occupancy_type building_id reporting_year submitted_at forwarded_at snapshots score_history assignment draft_professional draft_reply edit_authorized building_info location privacy settings evidence_stage evidence_stages team media evidence rating_system_id template_snapshot under_configuration status responses completed_categories current_category_index version reviewer_id created_at updated_at timeline review_payment decisions official_record assignment_version expert_request draft_stage draft_authorized draft_submit draft_note assisted");
        if (p.containsKey("reviewer_comment")) out.put("reviewer_comment",p.get("reviewer_comment"));
        if (p.get("official_record")!=null) out.put("final_score",score(p,doc(p,"final_responses"),"final_points"));
        return out.append("score",score(p));
    }

    private Document withGuides(Document p) {
        var snapshot=template(p);
        var published=store.db.getCollection("certification_checklists").find(and(
                eq("certification_code",p.getOrDefault("certification_type","IGBC")),eq("project_type",p.get("project_type")),
                exists("published_template",true))).projection(new Document("published_template.categories",1)).first();
        if (published==null) return snapshot;
        var guides=new HashMap<String,Document>();
        for (var c:rows(doc(published,"published_template"),"categories")) if (!Boolean.FALSE.equals(c.get("active")))
            for (var row:rows(c,"criteria")) if (!Boolean.FALSE.equals(row.get("active"))) guides.put(row.getString("id"),row);
        // Only refresh published reference links. Section structure, maxima and evidence requirements stay pinned.
        var categories=new ArrayList<Document>();
        for (var c:rows(snapshot,"categories")) {
            var entries=new ArrayList<Document>();
            for (var row:rows(c,"criteria")) {
                var copy=new Document(row);
                var current=guides.get(row.getString("id"));
                if (current!=null) for (String k:List.of("guide_id","tutorial_url"))
                    if (current.containsKey(k)) copy.put(k,current.get(k));
                entries.add(copy);
            }
            categories.add(new Document(c).append("criteria",entries));
        }
        return new Document(snapshot).append("categories",categories);
    }
    @GetMapping("/client/projects/{project_id}/template")
    Document snapshot(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        return withGuides(store.load(project_id,a,"client"));
    }

    private static int current(Document p) { return ((Number)p.getOrDefault("current_category_index",0)).intValue(); }
    private static List<Document> states(Document p) {
        var list=new ArrayList<Document>();
        var done=p.getList("completed_categories",String.class,List.of());
        for (var c:rows(template(p),"categories")) {
            int i=list.size(),remaining=0;
            var keys=new ArrayList<String>();
            for (var row:rows(c,"criteria")) {
                String key=row.getString("id");
                var answer=doc(doc(p,"responses"),key);
                if (yes(row,"mandatory") && !yes(answer,"met")) remaining++;
                if (yes(row,"mandatory") || claimed(answer,"claimed_points")) keys.add(key);
            }
            String state=done.contains(c.get("id"))?"complete":i==current(p)?"current":i<current(p)?"unlocked":"locked";
            list.add(pick(c,"id slug name order max_points").append("state",state)
                    .append("required_remaining",remaining).append("review_keys",keys));
        }
        return list;
    }
    private static Document overview(Document p) {
        return new Document("score",score(p)).append("sections",states(p)).append("evidence_stage",p.get("evidence_stage"))
                .append("evidence_stages",p.get("evidence_stages")).append("editable",!yes(template(p),"under_configuration")
                        && List.of("draft","changes_requested").contains(p.get("status")));
    }

    @GetMapping("/client/projects/{project_id}/assessment")
    Document assessment(@PathVariable String project_id,@RequestAttribute("actor") Actor a) {
        var p=store.load(project_id,a,"client");
        var info=pick(p,"id name project_type occupancy_type status certification_type");
        for (String key:"reviewer_id assignment_version updated_at expert_request draft_reply draft_professional draft_stage draft_authorized draft_submit draft_note assisted".split(" "))
            info.put(key,p.get(key));
        var result=overview(p).append("project",info.append("rating_system",template(p).get("name")).append("version",template(p).get("version")))
                .append("missing_evidence",missing(p,doc(p,"responses"),"claimed_points")).append("decisions",doc(p,"decisions"))
                .append("under_configuration",yes(template(p),"under_configuration")).append("complimentary",!yes(store.policy(),"paid_mode") || free(p));
        for (String key:List.of("timeline","team","media")) result.put(key,p.getOrDefault(key,List.of()));
        for (String key:List.of("official_record","review_payment")) result.put(key,p.get(key));
        result.put("reviewer_comment","changes_requested".equals(p.get("status"))?p.get("reviewer_comment"):null);
        return result;
    }

    private static int index(Document p,String slug) {
        require(!yes(template(p),"under_configuration"),CONFLICT);
        var cats=rows(template(p),"categories");
        for (int i=0;i<cats.size();i++) if (slug.equals(cats.get(i).get("slug"))) {
            require(i<=current(p),FORBIDDEN);
            return i;
        }
        throw new ResponseStatusException(NOT_FOUND);
    }
    private static boolean expert(Document p) { return "draft".equals(p.get("status")) && p.get("expert_request")!=null; }

    @GetMapping("/client/projects/{project_id}/assessment/{slug}")
    Document section(@PathVariable String project_id,@PathVariable String slug,@RequestAttribute("actor") Actor a) {
        var p=store.load(project_id,a,"client");
        var cats=rows(withGuides(p),"categories");
        int i=index(p,slug);
        var c=cats.get(i);
        var entries=new ArrayList<Document>();
        for (var r:rows(c,"criteria")) {
            String key=r.getString("id");
            entries.add(new Document(r).append("response",doc(doc(p,"responses"),key)).append("evidence",rows(doc(p,"evidence"),key))
                    .append("decision",doc(p,"decisions").getOrDefault(key,doc(p,"shared_review").get(key)))
                    .append("final",doc(p,"final_responses").get(key)).append("history",rows(p,"score_history").stream()
                            .filter(h->key.equals(h.get("criterion"))).toList()));
        }
        return overview(p).append("section",new Document(c).append("criteria",entries))
                .append("section_revision",expert(p)?doc(p,"section_revisions").getOrDefault("s"+i,""):null)
                .append("prev_slug",i>0?cats.get(i-1).get("slug"):null).append("is_last",i==cats.size()-1)
                .append("next_slug",i+1<cats.size()?cats.get(i+1).get("slug"):null)
                .append("summary",pick(p,"name project_type status occupancy_type"));
    }

    @PutMapping("/client/projects/{project_id}/assessment/{slug}")
    Document saveSection(@PathVariable String project_id,@PathVariable String slug,@RequestAttribute("actor") Actor a,
                         @RequestBody Map<String,Object> data) {
        var p=store.load(project_id,a,"client");
        return save(p,index(p,slug),a,body(data));
    }

    @PutMapping("/client/projects/{project_id}/responses")
    Document saveResponses(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var p=store.load(project_id,a,"client");
        require(!expert(p),CONFLICT);
        return save(p,-1,a,body(data));
    }

    private Document save(Document p,int i,Actor a,Document data) {
        editable(p);
        var cats=rows(template(p),"categories");
        var allowed=new HashMap<String,Document>();
        for (int k=0;k<cats.size();k++) if (i==k || i<0 && k<=current(p))
            for (var r:rows(cats.get(k),"criteria")) allowed.put(r.getString("id"),r);
        var revisions=new Document(doc(p,"section_revisions"));
        String revision=null;
        if (expert(p)) {
            require(revisions.getOrDefault("s"+i,"").equals(data.get("section_revision")),CONFLICT,
                    "Someone changed this section. Copy your edits and reload before saving.");
            revision=uid();
            revisions.put("s"+i,revision);
        }
        var merged=new Document(doc(p,"responses"));
        var changes=new ArrayList<Document>();
        require(data.getOrDefault("responses",new Document()) instanceof Document,UNPROCESSABLE_ENTITY);
        doc(data,"responses").forEach((key,value)->{
            require(value instanceof Document,UNPROCESSABLE_ENTITY);
            require(i>=0||allowed.containsKey(key),UNPROCESSABLE_ENTITY,"Unknown or locked requirement.");
            var answer=validate(allowed.get(key),(Document)value,"claimed_points",p.getString("occupancy_type"));
            Object before=merged.put(key,answer);
            if (!answer.equals(before)) changes.add(new Document("criterion",key).append("at",now()).append("actor_id",a.id())
                    .append("actor",a.name()).append("before",before).append("after",answer).append("kind",i<0?"Edit":"draft".equals(p.get("status"))?"Draft":"Revision"));
        });
        var set=new Document("responses",merged).append("section_revisions",revisions);
        boolean proceed=i>=0 && data.get("completed_categories") instanceof List<?> done && !done.isEmpty();
        if (proceed) {
            for (var row:allowed.values()) require(!yes(row,"mandatory") || yes(doc(merged,row.getString("id")),"met"),BAD_REQUEST,
                    "Complete all mandatory (prerequisite) items in this section before continuing.");
            var completed=new LinkedHashSet<>(p.getList("completed_categories",String.class,List.of()));
            completed.add(cats.get(i).getString("id"));
            set.append("completed_categories",new ArrayList<>(completed)).append("current_category_index",Math.max(current(p),Math.min(cats.size()-1,i+1)));
        }
        store.save(p,set,changes.isEmpty()?new Document():new Document("score_history",new Document("$each",changes)));
        return overview(p).append("saved",true).append("section_revision",revision)
                .append("next_slug",proceed && i+1<cats.size()?cats.get(i+1).get("slug"):null);
    }
}

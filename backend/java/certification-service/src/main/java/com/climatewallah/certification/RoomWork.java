package com.climatewallah.certification;

import java.util.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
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
final class RoomWork {
    private final ProjectStore store;
    private final ProjectFiles files;
    private final ProjectReview review;
    private final RoomChat chat;
    RoomWork(ProjectStore store,ProjectFiles files,ProjectReview review,RoomChat chat) { this.store=store; this.files=files; this.review=review; this.chat=chat; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    static void claim(Room r,String key,Document answer){
        if(r.rights().contains("claim"))return;
        var prev=doc(doc(r.p(),"responses"),key);
        require(((Number)prev.getOrDefault("claimed_points",0)).doubleValue()==((Number)answer.getOrDefault("claimed_points",0)).doubleValue(),FORBIDDEN);
    }
    private static int section(Document p,String key){
        var list=rows(template(p),"categories");
        for(int i=0;i<list.size()&&i<=p.getInteger("current_category_index",0);i++)
            for(var row:rows(list.get(i),"criteria"))if(key.equals(row.get("id")))return i;
        throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
    }
    private Document fields(Room r,String key,Document value){
        int idx=section(r.p(),key);
        var fields=new Document("responses",new Document(doc(r.p(),"responses")).append(key,value));
        if(r.expert())fields.append("section_revisions.s"+idx,uid());
        return fields;
    }
    @PutMapping("/collaboration/{pid}/contribute")
    Document contribute(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data){
        var b=body(data);
        String key=text(b,"key",1,250);
        var r=Room.open(store,pid,a);var p=r.p();
        require(a.role().equals("client")&&Set.of("draft","changes_requested").contains(p.get("status")),FORBIDDEN,"Editing unavailable.");
        require(r.permitted(key,"edit"),FORBIDDEN,"This section is outside your access.");
        if(r.expert()||b.get("version")!=null)require(Objects.equals(p.get("updated_at"),b.get("version")),CONFLICT,"Project changed. Reopen the assessment before saving.");
        require(b.get("response") instanceof Document,UNPROCESSABLE_ENTITY);
        var value=validate(criteria(p).get(key),doc(b,"response"),"claimed_points",p.getString("occupancy_type"));
        claim(r,key,value);
        r.change(fields(r,key,value),r.log("Contribution").append("criterion",key).append("before",doc(p,"responses").get(key)).append("after",value));
        return new Document("saved",true);
    }
    /** The client side may work on this requirement now. */
    static boolean open(Room r,String key){
        var p=r.p();
        boolean correction="under_review".equals(p.get("status"))&&"Changes requested".equals(doc(doc(p,"decisions"),key).get("status"));
        return r.a().role().equals("client")&&(correction||Set.of("draft","changes_requested").contains(p.get("status")));
    }
    static boolean own(Room r,String key,Document file){
        return r.permitted(key,"replace")&&r.a().id().equals(file.get("uploaded_by"))&&staged(r.p(),file.getString("stage"));
    }
    @PostMapping("/collaboration/{pid}/contribute/file")
    Document upload(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam String key,@RequestParam MultipartFile file,
                    @RequestParam(defaultValue="") String document,@RequestParam(defaultValue="") String replace_id,
                    @RequestParam(name="stage",defaultValue="") String chosen) throws IOException {
        var r=Room.open(store,pid,a);var p=r.p();
        require(open(r,key),FORBIDDEN,"Editing unavailable.");
        require(r.permitted(key,"upload"),FORBIDDEN,"This section is outside your access.");
        if(!replace_id.isEmpty())require(rows(doc(p,"evidence"),key).stream().anyMatch(f->replace_id.equals(f.get("id"))&&own(r,key,f)),FORBIDDEN,
                "Only your own current-stage evidence can be replaced.");
        var row=criteria(p).get(key);String stage=stage(p,chosen);
        require(row!=null&&(!replace_id.isEmpty()||document.isEmpty()||doc(row,"documents").getList(stage==null?"":stage,String.class,List.of()).contains(document)),
                UNPROCESSABLE_ENTITY,"Unknown requirement or document.");
        section(p,key);
        require(file.getSize()>0,UNPROCESSABLE_ENTITY,"Select a non-empty document.");
        var before=replace_id.isEmpty()?null:new Document("file",rows(doc(p,"evidence"),key).stream().filter(f->replace_id.equals(f.get("id"))).findFirst().orElseThrow().get("original_name"));
        var event=r.log(before==null?"Evidence":"Evidence replaced").append("criterion",key);
        if(before!=null)event.append("before",before);
        event.append("after",new Document("file",Objects.toString(file.getOriginalFilename(),"")));
        files.persist(p,a,file,"evidence",key,replace_id.isEmpty()?null:replace_id,stage,document,new Document(),event,null);
        return new Document("saved",true);
    }
    private boolean assisting(Document p){
        return yes(p,"assisted")&&(Set.of("submitted","assigned","under_review").contains(p.get("status"))||
                "draft".equals(p.get("status"))&&yes(p,"draft_authorized"));
    }
    @PostMapping("/collaboration/{pid}/reviewer-claim")
    Document reviewer(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam String key,@RequestParam String response,
                      @RequestParam String reason,@RequestParam boolean confirmed,@RequestParam(defaultValue="") String version,
                      @RequestParam(defaultValue="") String document,@RequestParam(required=false) MultipartFile file,
                      @RequestParam(name="stage",defaultValue="") String chosen) throws IOException {
        var r=Room.open(store,pid,a);var p=r.p();
        require(a.role().equals("reviewer")&&assisting(p),FORBIDDEN,"Assigned reviewer and active client permission required.");
        require(!doc(p,"decisions").containsKey(key),CONFLICT,"Request a correction before changing a reviewed claim.");
        require(version.equals(p.get("updated_at")),CONFLICT,"Project changed. Refresh before editing.");
        require(confirmed&&!reason.isBlank()&&reason.strip().length()<=1000,UNPROCESSABLE_ENTITY,"Confirm client details and give a reason of up to 1000 characters.");
        require(criteria(p).get(key)!=null&&response.length()<=100000,UNPROCESSABLE_ENTITY,"Invalid criterion or response size.");
        Document input;
        try{input=body(new tools.jackson.databind.json.JsonMapper().readValue(response,Document.class));}
        catch(RuntimeException e){throw new ResponseStatusException(UNPROCESSABLE_ENTITY);}
        var value=validate(criteria(p).get(key),input,"claimed_points",p.getString("occupancy_type"));
        var old=doc(p,"responses").get(key);
        require(!value.equals(old)||file!=null,UNPROCESSABLE_ENTITY,"Change the response or attach evidence first.");
        var patch=fields(r,key,value);
        for(String k:List.of("reviewer_recommendations","shared_review")){
            var d=new Document(doc(p,k));if(d.containsKey(key)){d.remove(key);patch.put(k,d);}
        }
        var event=r.log("Reviewer update").append("criterion",key).append("before",old).append("after",value)
                .append("reason",reason.strip()).append("client_confirmed",true);
        String stage=stage(p,chosen);
        if(file==null)r.change(patch,event);
        else{
            require(file.getSize()>0,UNPROCESSABLE_ENTITY,"Select a non-empty document.");
            files.persist(p,a,file,"evidence",key,null,stage,document,patch,event,null);
        }
        boolean posted=true;
        try{chat.send(pid,a,"I updated the assessment. Please check the project activity.","Message","",null);}
        catch(RuntimeException|IOException e){posted=false;}
        return new Document("saved",true).append("posted",posted).append("score",score(p));
    }
    @PutMapping("/collaboration/{pid}/info")
    Document info(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        a.only("client");
        var r=Room.open(store,pid,a);r.need("info");r.version(b);
        require("draft".equals(r.p().get("status")),CONFLICT);
        String name=text(b,"name",1,140),city=text(b,"city",0,100);
        require(b.containsKey("city")&&(name+city).chars().noneMatch(ch->ch=='<'||ch=='>'),UNPROCESSABLE_ENTITY);
        r.change(new Document("name",name).append("location.city",city),r.log("Project information")
                .append("before",pick(r.p(),"name").append("city",doc(r.p(),"location").get("city"))).append("after",pick(b,"name city")));
        return new Document("saved",true);
    }
    @GetMapping("/collaboration/{pid}/draft-work")
    Document draft(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);require(r.member()==null,FORBIDDEN);
        return pick(r.p(),"status").append("version",r.p().get("updated_at"));
    }
    @PutMapping("/collaboration/{pid}/draft-work")
    Document draft(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var r=Room.open(store,pid,a);var p=r.p();
        require("draft".equals(p.get("status")),CONFLICT,"This draft is closed.");
        String action=text(b,"action",1,40),note=text(b,"note",0,500),assigned=p.getString("reviewer_id");
        var patch=new Document();
        String title,recipient=null;
        switch(action){
            case "request_expert" -> {
                require(r.owner(),FORBIDDEN,"Only the client owner may request expert assistance.");
                require(yes(b,"confirmed"),UNPROCESSABLE_ENTITY,"Confirm collaborative editing before requesting assistance.");
                require(assigned==null&&!r.expert()&&!yes(p,"under_configuration")&&!yes(template(p),"under_configuration"),CONFLICT,"This draft is already assigned, requested or unavailable.");
                review.complimentary(p,a,true);
                patch.append("draft_authorized",true).append("draft_submit",false).append("draft_stage","Awaiting assignment")
                        .append("expert_request",new Document("complimentary",!"paid".equals(doc(p,"review_payment").get("status")))
                                .append("by",a.id()).append("at",now()).append("note",note).append("role","reviewer"));
                title="Expert assistance requested";
            }
            case "reply" -> {
                require(r.owner()&&r.expert()&&assigned!=null,FORBIDDEN,"You cannot perform this draft action.");
                require("Awaiting information".equals(p.get("draft_stage"))&&!note.isBlank(),UNPROCESSABLE_ENTITY,"Reply to an open information request.");
                patch.append("draft_stage","In progress").append("draft_reply",note);
                title="Client supplied information";recipient=assigned;
            }
            case "authorize","cancel" -> {
                require(r.owner()&&assigned==null,FORBIDDEN,"You cannot perform this draft action.");
                require(!r.expert(),CONFLICT,"Expert assistance is already requested.");
                boolean enabled=action.equals("authorize");
                patch.append("draft_authorized",enabled).append("draft_submit",false).append("draft_stage",enabled?"Awaiting assignment":"");
                title=enabled?"Draft assignment authorized":"Draft authorization cancelled";
            }
            case "allow_submit","deny_submit" -> {
                require(r.owner()&&assigned!=null,FORBIDDEN,"You cannot perform this draft action.");
                boolean allow=action.equals("allow_submit");
                require(r.assignment(b.getOrDefault("assignment_version",0)),CONFLICT,"Professional changed. Refresh before granting submission access.");
                require(!allow||yes(p,"assisted"),CONFLICT,"Enable editing in Team & access first.");
                if(allow)review.complimentary(p,a,false);
                patch.append("draft_submit",allow);title=allow?"Submission allowed":"Submission disabled";recipient=assigned;
            }
            case "in_progress","awaiting_information" -> {
                require(r.role().equals("reviewer")&&yes(p,"draft_authorized"),FORBIDDEN,"You cannot perform this draft action.");
                boolean ask=action.equals("awaiting_information");require(!ask||!note.isBlank(),UNPROCESSABLE_ENTITY,"Describe the information needed.");
                title=ask?"Awaiting information":"In progress";
                patch.append("draft_stage",title).append("draft_note",ask?note:"");
                if(r.expert())patch.append("draft_reply","");
                recipient=p.getString("client_id");
            }
            default -> throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        }
        store.save(p,new Document(patch),new Document("timeline",event(p,a,title,"draft").append("note",Set.of("request_expert","reply","awaiting_information").contains(action)?note:"")));
        if(action.equals("request_expert")){
            for(var admin:store.identity.getCollection("admins").find(and(ne("active",false),or(ne("delegated",true),
                    and(eq("permissions.certification","manage"),ne("blocked_actions","assign"))))))
                store.notifyUser(admin.getString("id"),title,p,"/admin/certification/projects?project="+p.get("id"));
        }else store.notifyUser(recipient,title,p);
        return patch;
    }
    @PostMapping("/collaboration/{pid}/complete-section/{section_id}")
    Document complete(@PathVariable String pid,@PathVariable String section_id,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);var p=r.p();
        require(a.role().equals("reviewer")&&assisting(p)&&"draft".equals(p.get("status")),FORBIDDEN,"Draft editing permission required.");
        var sections=rows(template(p),"categories");
        int i=p.getInteger("current_category_index",0);
        require(i>=0&&i<sections.size()&&section_id.equals(sections.get(i).get("id")),CONFLICT,"Refresh and complete the current section first.");
        for(var row:rows(sections.get(i),"criteria"))if(yes(row,"mandatory"))require(yes(doc(doc(p,"responses"),row.getString("id")),"met"),BAD_REQUEST,
                "Complete the mandatory requirements in this section first.");
        var done=new ArrayList<>(p.getList("completed_categories",String.class,List.of()));
        require(!done.contains(section_id),CONFLICT,"Section already completed.");done.add(section_id);
        r.change(new Document("completed_categories",done).append("current_category_index",Math.min(i+1,sections.size()-1)),
                r.log("Draft section completed").append("section",section_id));
        return new Document("completed",section_id);
    }
}

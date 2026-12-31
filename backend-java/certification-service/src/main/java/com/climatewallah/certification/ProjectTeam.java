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
final class ProjectTeam {
    private final ProjectStore store;
    private final Invitations invitations;
    ProjectTeam(ProjectStore store,Invitations invitations) { this.store=store; this.invitations=invitations; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private com.mongodb.client.MongoCollection<Document> team(){return store.identity.getCollection("team_members");}
    @GetMapping("/collaboration/shared")
    List<Document> shared(@RequestAttribute("actor") Actor a){
        a.only("client");
        var out=new ArrayList<Document>();
        var active=new HashMap<String,Document>();
        for(var m:team().find(and(eq("uid",a.id()),eq("status","active"))))active.put(m.getString("id"),m);
        for(var p:store.projects.find(and(eq("members.id",a.id()),ne("status","deleted")))
                .projection(Document.parse("{id:1,name:1,members:1,client_id:1,is_demo:1,demo_batch_id:1}")).limit(500)){
            var m=Room.findMember(p,a.id());
            var t=active.get(m.get("team_id"));
            if(yes(m,"blocked") || (!yes(m,"accepted")&&!Room.fresh(m)) || (m.get("team_id")!=null &&
                    (t==null||!Room.same(p,t)||!p.get("client_id").equals(t.get("owner")))))continue;
            out.add(pick(p,"id name").append("accepted",yes(m,"accepted")).append("level",m.get("level")));
        }
        return out;
    }
    @GetMapping("/collaboration/{pid}/access")
    Document access(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);
        r.manage();
        var p=r.p();
        var people=new ArrayList<Document>();
        for(var m:team().find(and(eq("owner",p.get("client_id")),eq("status","active"))).sort(new Document("name",1)).limit(1000))
            if(Room.same(p,m))people.add(pick(m,"uid name designation email level"));
        return new Document("assignment_version",p.getOrDefault("assignment_version",0)).append("expert",r.expert())
                .append("owner",r.owner()).append("me",a.id()).append("members",rows(p,"members")).append("team",people)
                .append("version",p.get("updated_at")).append("locked",r.locked()).append("assisted",yes(p,"assisted"))
                .append("presets",Room.PRESETS).append("sections",rows(template(p),"categories").stream().map(c->pick(c,"name slug")).toList());
    }
    @PutMapping("/collaboration/{pid}/access")
    Document assign(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data){
        var r=Room.open(store,pid,a);
        r.manage();
        var b=body(data);
        r.version(b);
        require(b.get("assignments") instanceof List<?> l && !l.isEmpty() && l.size()<=50 && l.stream().allMatch(Document.class::isInstance),UNPROCESSABLE_ENTITY);
        return apply(r,rows(b,"assignments"));
    }
    private Document apply(Room r,List<Document> grants){
        require(!r.locked(),CONFLICT);
        var p=r.p();
        var ids=new HashSet<String>();
        for(var g:grants){
            String id=text(g,"uid",1,100);
            require(ids.add(id)&&!id.equals(r.a().id())&&!id.equals(p.get("client_id")),UNPROCESSABLE_ENTITY);
        }
        var people=new HashMap<String,Document>();
        for(var m:team().find(and(eq("owner",p.get("client_id")),eq("status","active"),in("uid",ids))))
            if(Room.same(p,m))people.put(m.getString("uid"),m);
        var members=new LinkedHashMap<String,Document>();
        for(var m:rows(p,"members"))members.put(m.getString("id"),m);
        var before=new Document();
        var after=new Document();
        var mail=new ArrayList<Invitations.Guest>();
        for(var g:grants){
            String id=text(g,"uid",1,100);
            var person=people.get(id);
            var old=members.getOrDefault(id,new Document());
            require(person!=null&&!yes(old,"blocked")&&!(yes(g,"resend")&&yes(old,"accepted")),CONFLICT);
            require(r.owner()||!("manager".equals(g.get("level"))||"manager".equals(old.get("level"))),FORBIDDEN);
            boolean existing=person.get("id").equals(old.get("team_id"));
            var m=r.grant(g).append("id",id).append("team_id",person.get("id")).append("name",person.get("name"))
                    .append("accepted",existing&&yes(old,"accepted")).append("expires",old.get("expires"));
            if(!existing||yes(g,"resend")){m.put("expires",Room.deadline());mail.add(new Invitations.Guest(person.getString("email"),m.getString("expires")));}
            String label=person.get("name")+" · "+id.substring(Math.max(0,id.length()-6));
            before.put(label,old.isEmpty()?"Unassigned":shared(old));after.put(label,shared(m));members.put(id,m);
        }
        r.change(new Document("members",new ArrayList<>(members.values())),r.log("Project access updated").append("private",true)
                .append("before",before).append("after",after));
        for(String id:ids)store.roomNotice(id,(yes(members.get(id),"accepted")?"Project access updated":"Project invitation")+" · "+p.get("name"),"/portal/projects");
        return new Document("saved",ids.size()).append("unavailable",invitations.send(host(r.a()),mail,p.getString("name")));
    }
    /** The inviting person, whose name and organization the message shows. */
    private Document host(Actor a){
        var u=store.users.find(eq("id",a.id())).first();
        return u==null?new Document("name",a.name()):u;
    }
    @PostMapping("/collaboration/{pid}/invite")
    Document invite(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var r=Room.open(store,pid,a);
        require(r.owner()&&!r.locked(),FORBIDDEN,"Owner access to an open project required.");
        var p=r.p();
        String level=text(b,"level",1,20);
        require(Set.of("viewer","editor").contains(level),UNPROCESSABLE_ENTITY);
        var u=store.users.find(and(eq("email",text(b,"email",3,254).toLowerCase(Locale.ROOT)),eq("active",true),eq("role","client"),eq("email_verified",true))).first();
        require(u!=null && !u.get("id").equals(a.id()) && Room.same(p,u),UNPROCESSABLE_ENTITY,"Enter another verified client account email.");
        var person=team().find(and(eq("owner",a.id()),eq("uid",u.get("id")),eq("status","active"))).first();
        require(person!=null,CONFLICT,"Invite this person to My Team and wait for acceptance first.");
        String id=u.getString("id");
        var old=Room.findMember(p,id);
        require(old==null||!yes(old,"accepted"),CONFLICT,"This project is already assigned.");
        var member=r.grant(b).append("id",id).append("name",u.get("name")).append("team_id",person.get("id"))
                .append("expires",Room.deadline()).append("accepted",false);
        var members=new ArrayList<>(rows(p,"members").stream().filter(m -> !id.equals(m.get("id"))).toList());
        members.add(member);
        r.change(new Document("members",members),r.log("Invitation").append("member",pick(member,"id name level team_id expires accepted")));
        store.roomNotice(id,"Project invitation","/portal/projects");
        return new Document("invited",true).append("delivery",invitations.send(host(a),new Invitations.Guest(u.getString("email"),member.getString("expires")),p.getString("name"),false));
    }
    @PostMapping("/collaboration/{pid}/accept")
    Document accept(@PathVariable String pid,@RequestAttribute("actor") Actor a){return respond(pid,a,true);}
    @PostMapping("/collaboration/{pid}/decline")
    Document decline(@PathVariable String pid,@RequestAttribute("actor") Actor a){return respond(pid,a,false);}
    private Document respond(String pid,Actor a,boolean accept){
        a.only("client");
        var p=store.projects.find(and(eq("id",pid),ne("status","deleted"))).first();
        require(p!=null,CONFLICT,"Invitation unavailable.");
        var m=Room.findMember(p,a.id());
        require(m!=null&&!yes(m,"accepted"),CONFLICT,"Invitation unavailable.");
        var list=new ArrayList<>(rows(p,"members"));
        if(accept){
            var u=store.users.find(and(eq("id",a.id()),eq("active",true),eq("email_verified",true))).first();
            require(u!=null&&Room.same(p,u)&&Room.live(store,p,m)&&Room.fresh(m)&&
                    !Set.of("forwarded","certified","rejected").contains(p.get("status")),CONFLICT,"Invitation unavailable or expired.");
            m.put("accepted",true);
        }else list.remove(m);
        var result=accept?"accepted":"declined";
        store.save(p,new Document("members",list),new Document("room_history",new Document("kind","Invitation "+result)
                .append("at",now()).append("role",a.role()).append("actor",a.name()).append("actor_id",a.id())));
        store.roomNotice(p.getString("client_id"),a.name()+" "+result+" the invitation","/portal/team");
        return new Document(result,true);
    }
    private static Document shared(Document member){
        var row=new Document();
        for(String k:List.of("level","permissions","sections","expires"))row.put(k,member.get(k));
        return row;
    }
    @PutMapping("/collaboration/{pid}/members/{uid}")
    Document level(@PathVariable String pid,@PathVariable String uid,@RequestParam String level,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);
        var m=Room.findMember(r.p(),uid);
        require(r.owner()&&m!=null&&!yes(m,"blocked")&&!r.locked(),FORBIDDEN,"Cannot change this access.");
        require(Set.of("viewer","editor").contains(level),UNPROCESSABLE_ENTITY);
        var log=r.log("Access · "+m.get("name")).append("member_id",uid)
                .append("before",new Document("role",m.get("level"))).append("after",new Document("role",level));
        m.append("level",level).append("permissions",new ArrayList<>(Room.PRESETS.get(level)));
        r.change(pick(r.p(),"members"),log);store.roomNotice(uid,"Access updated · "+r.p().get("name"),"/portal/projects");
        return new Document("saved",true);
    }
    @DeleteMapping("/collaboration/{pid}/members/{uid}")
    Document remove(@PathVariable String pid,@PathVariable String uid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);r.manage();
        var m=Room.findMember(r.p(),uid);
        require(!r.locked()&&m!=null&&(r.owner()||!"manager".equals(m.get("level"))),NOT_FOUND,"Member unavailable.");
        r.change(new Document("members",rows(r.p(),"members").stream().filter(x->x!=m).toList()),r.log("Revoked · "+m.get("name"))
                .append("member_id",uid).append("before",new Document("role",m.get("level"))));
        store.roomNotice(uid,"Access revoked · "+r.p().get("name"),"/portal/projects");
        return new Document("removed",true);
    }
    @PutMapping("/collaboration/{pid}/assistance")
    Document assistance(@PathVariable String pid,@RequestParam boolean enabled,@RequestParam(defaultValue="0") int assignment_version,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);
        require(r.owner()&&!r.locked(),FORBIDDEN,"Cannot change assistance.");
        require(!r.expert(),CONFLICT,"Editing is included during expert preparation.");
        require(r.assignment(assignment_version),CONFLICT,"Professional changed. Refresh team access first.");
        r.change(new Document("assisted",enabled).append("draft_submit",enabled&&yes(r.p(),"draft_submit")),r.log("Reviewer assistance").append("enabled",enabled));
        return new Document("assisted",enabled);
    }
}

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
final class TeamDirectory {
    private final ProjectStore store;
    TeamDirectory(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private com.mongodb.client.MongoCollection<Document> team(){return store.identity.getCollection("team_members");}
    private Document account(Actor a){
        a.only("client");
        var u=store.users.find(and(eq("id",a.id()),eq("active",true),eq("role","client"))).first();
        require(u!=null && u.get("email") instanceof String,FORBIDDEN);
        return u;
    }
    private Document person(Document b){
        require(b!=null,UNPROCESSABLE_ENTITY);
        var email=text(b,"email",3,254).toLowerCase(Locale.ROOT);
        require(email.matches("[^ @]+@[^ @]+[.][^ @]+") && Room.PRESETS.containsKey(text(b,"level",1,20)),UNPROCESSABLE_ENTITY);
        return new Document("email",email).append("name",text(b,"name",1,100)).append("designation",text(b,"designation",1,100)).append("level",b.get("level"));
    }
    private Document log(Actor a,String kind){return new Document("actor",a.name()).append("at",now()).append("kind",kind);}
    @GetMapping("/team")
    Document list(@RequestAttribute("actor") Actor a){
        var u=account(a);
        var mine=team().find(and(eq("owner",a.id()),ne("status","removed"))).projection(new Document("_id",0))
                .sort(new Document("updated",-1)).limit(1000).into(new ArrayList<>());
        for(var m:mine)if("pending".equals(m.get("status"))&&!Room.fresh(m))m.put("status","expired");
        var incoming=new ArrayList<Document>();
        if(yes(u,"email_verified"))for(var m:team().find(and(eq("email",u.get("email")),eq("status","pending"))))
            if(Room.same(u,m)&&Room.fresh(m))incoming.add(pick(m,"id inviter designation expires level"));
        var projects=store.projects.find(and(eq("client_id",a.id()),ne("status","deleted")))
                .projection(Document.parse("{_id:0,id:1,name:1,status:1,members:1}")).limit(1000).into(new ArrayList<>());
        return new Document("members",mine).append("incoming",incoming).append("projects",projects);
    }
    @PostMapping("/team")
    Document create(@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var u=account(a);
        var m=person(b);
        var email=m.getString("email");
        require(!email.equalsIgnoreCase(u.getString("email")),UNPROCESSABLE_ENTITY);
        var target=store.users.find(eq("email",email)).first();
        if(target!=null)require(Room.same(u,target)&&"client".equals(target.get("role"))&&yes(target,"email_verified")&&yes(target,"active"),UNPROCESSABLE_ENTITY);
        else require(!yes(u,"is_demo"),UNPROCESSABLE_ENTITY);
        m.putAll(pick(u,"is_demo demo_batch_id"));
        m.append("_id",a.id()+"|"+email).append("id",uid()).append("owner",a.id()).append("inviter",a.name()).append("updated",now())
                .append("expires",Room.deadline()).append("status","pending").append("history",List.of(log(a,"Invitation sent")));
        try{team().insertOne(m);}catch(com.mongodb.MongoWriteException e){if(e.getCode()!=11000)throw e;throw new ResponseStatusException(CONFLICT);}
        if(target!=null)store.notifyUser(target.getString("id"),"Team invitation",m,"/portal/team");
        return new Document("delivery","unavailable");
    }
    @PostMapping("/team/{mid}/{action}")
    Document manage(@PathVariable String mid,@PathVariable String action,@RequestAttribute("actor") Actor a,@RequestBody(required=false) Document b){
        var u=account(a);
        boolean reply=Set.of("accept","decline").contains(action);
        var m=team().find(and(eq("id",mid),reply?eq("email",u.get("email")):eq("owner",a.id()),ne("status","removed"))).first();
        require(m!=null && Room.same(u,m),NOT_FOUND);
        var patch=new Document("updated",now());
        String status=m.getString("status");
        switch(action){
            case "accept","decline" -> {
                require(yes(u,"email_verified")&&status.equals("pending")&&Room.fresh(m),CONFLICT);
                patch.append("status",action.equals("accept")?"active":"declined").append("uid",a.id());
            }
            case "edit" -> {patch.putAll(person(b));require(patch.get("email").equals(m.get("email")),CONFLICT);}
            case "resend" -> {
                require(Set.of("pending","declined","expired").contains(status),CONFLICT);
                patch.append("id",uid()).append("expires",Room.deadline()).append("status","pending").append("reminders",List.of());
            }
            case "block" -> {require(status.equals("active"),CONFLICT);patch.put("status","blocked");}
            case "unblock" -> {require(status.equals("blocked"),CONFLICT);patch.put("status","active");}
            case "remove" -> patch.put("status","removed");
            default -> throw new ResponseStatusException(CONFLICT);
        }
        var event=log(a,action);
        require(team().updateOne(pick(m,"_id id updated status"),new Document("$set",patch).append("$push",new Document("history",event))).getModifiedCount()==1,CONFLICT);
        String id=m.getString("uid");
        if(id!=null && Set.of("block","unblock","remove").contains(action)){
            var set=new Document("updated_at",now());
            var changes=new Document("$set",set).append("$push",new Document("room_history",log(a,action+" · "+m.get("name")).append("private",true)));
            if(action.equals("remove"))changes.append("$pull",new Document("members",new Document("id",id)));
            else set.put("members.$.blocked",action.equals("block"));
            store.projects.updateMany(and(eq("client_id",a.id()),eq("members.id",id)),changes);
            var audit=new Document("$inc",new Document("access_version",1)).append("$push",new Document("access_history",event));
            if(action.equals("remove"))audit.append("$pull",new Document("audit_members",new Document("team_id",mid)));
            store.energy.getCollection("energy_audits").updateMany(and(eq("client_id",a.id()),eq("audit_members.team_id",mid)),audit);
        }
        if(action.equals("remove")){
            var history=new ArrayList<>(rows(m,"history"));history.add(event);
            store.identity.getCollection("team_events").insertOne(new Document("owner",a.id()).append("member",mid).append("history",history));
            team().deleteOne(and(eq("id",mid),eq("status","removed")));
        }
        if(action.equals("resend")){
            var target=store.users.find(eq("email",m.get("email"))).first();
            if(target!=null&&Room.same(m,target))id=target.getString("id");
        }
        store.notifyUser(reply?m.getString("owner"):id,"Team · "+action,m,"/portal/team");
        return new Document("delivery",action.equals("resend")?"unavailable":null);
    }
}

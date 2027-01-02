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

import java.time.*;

record Room(ProjectStore store,Document p,Actor a,String role,Document member,Set<String> rights) {
    static final Map<String,Set<String>> PRESETS=new LinkedHashMap<>();
    static final Map<String,String> CHANNEL=Map.of("Message","send_chat","Meeting","meetings","Inspection","inspections","Action","actions");
    static {
        var rights=new TreeSet<String>();
        for (String row:List.of("viewer project assessment documents read_chat","contributor download send_chat upload replace",
                "editor edit claim meetings actions inspections","manager info")) {
            var parts=row.split(" ");
            rights.addAll(Arrays.asList(parts).subList(1,parts.length));
            PRESETS.put(parts[0],new TreeSet<>(rights));
        }
    }
    static String deadline(){return Instant.now().plus(Duration.ofDays(7)).toString();}
    static boolean fresh(Document m){
        try{return Instant.parse(m.getString("expires")).isAfter(Instant.now());}
        catch(RuntimeException e){return false;}
    }
    static boolean same(Document p,Document m){
        return yes(p,"is_demo")==yes(m,"is_demo") && Objects.equals(p.get("demo_batch_id"),m.get("demo_batch_id"));
    }
    static boolean live(ProjectStore s,Document p,Document m){
        if(m==null || yes(m,"blocked")) return false;
        if(m.get("team_id")==null) return true;
        var team=s.identity.getCollection("team_members").find(and(eq("id",m.get("team_id")),eq("owner",p.get("client_id")),
                eq("uid",m.get("id")),eq("status","active"))).first();
        return team!=null && same(p,team);
    }
    static Document findMember(Document p,String id){
        return rows(p,"members").stream().filter(m->id.equals(m.get("id"))).findFirst().orElse(null);
    }
    static Set<String> rights(Document m){
        String level=text(m,"level",1,20);
        var out=new TreeSet<>(PRESETS.getOrDefault(level,Set.of()));
        if(level.equals("custom") || level.equals("manager"))
            for(String k:m.getList("permissions",String.class,List.of()))
                if(level.equals("custom")?PRESETS.get("manager").contains(k):Set.of("manage_team","submit").contains(k)) out.add(k);
        return out;
    }
    static Room open(ProjectStore s,String pid,Actor a){
        return open(s,pid,a,null);
    }
    static Room open(ProjectStore s,String pid,Actor a,String fields){
        var query=s.projects.find(and(eq("id",pid),ne("status","deleted")));
        if(fields!=null){
            var projection=new Document();
            for(String key:("id status name client_id reviewer_id members updated_at "+fields).strip().split(" "))projection.put(key,1);
            query.projection(projection);
        }
        var p=query.first();
        require(p!=null,NOT_FOUND);
        String role=a.role();
        if(role.equals("reviewer")) require(a.id().equals(p.get("reviewer_id")),NOT_FOUND);
        else if(role.equals("client")){
            if(!a.id().equals(p.get("client_id"))){
                var m=findMember(p,a.id());
                require(live(s,p,m) && yes(m,"accepted") && rights(m).contains("project"),NOT_FOUND);
                return new Room(s,p,a,m.getString("level"),m,rights(m));
            }
            role="owner";
        } else a.only("admin");
        return new Room(s,p,a,role,null,PRESETS.get("manager"));
    }
    boolean assignment(Object requested){
        return requested instanceof Number n && n.longValue()>=0 && n.doubleValue()==n.longValue() &&
                p.getOrDefault("assignment_version",0) instanceof Number current && current.longValue()==n.longValue();
    }
    boolean owner(){return role.equals("owner");}
    boolean locked(){return Set.of("forwarded","certified","rejected").contains(p.get("status"));}
    boolean expert(){return "draft".equals(p.get("status")) && !doc(p,"expert_request").isEmpty();}
    void need(String action){require(rights.contains(action),FORBIDDEN,"Your project access does not allow this action.");}
    void manage(){require(owner() || rights.contains("manage_team"),FORBIDDEN,"Team management permission required.");}
    String scope(Document c){
        if(member==null || member.get("sections")==null)return "edit";
        return doc(member,"sections").get(c.getString("slug"),"none");
    }
    boolean permitted(String key,String action){
        if(!rights.contains(action))return false;
        boolean write=Set.of("edit","upload","replace","claim").contains(action);
        for(var c:rows(template(p),"categories"))
            if((scope(c).equals("edit") || (!write && scope(c).equals("view"))) &&
                    rows(c,"criteria").stream().anyMatch(r->key.equals(r.get("id"))))return true;
        return false;
    }
    void version(Document b){require(Objects.equals(p.get("updated_at"),text(b,"version",1,100)),CONFLICT);}
    Document log(String kind){
        return new Document("kind",kind).append("actor_id",a.id()).append("actor",a.name()).append("role",a.role()).append("at",now());
    }
    void change(Document fields,Document event){
        store.save(p,fields,new Document(event.containsKey("criterion")?"score_history":"room_history",event));
    }
    Document grant(Document b){
        String level=text(b,"level",1,20);
        require(PRESETS.containsKey(level)||level.equals("custom"),UNPROCESSABLE_ENTITY);
        if(level.equals("custom")){
            require(b.getOrDefault("permissions",List.of()) instanceof List<?> l && l.size()<=24 &&
                    l.stream().allMatch(x->x instanceof String && PRESETS.get("manager").contains(x)),UNPROCESSABLE_ENTITY);
        }
        var g=new Document("level",level);
        if(level.equals("custom"))g.put("permissions",b.getOrDefault("permissions",List.of()));
        var actions=rights(g);
        actions.add("project");
        for(var k:List.of("manage_team","submit"))if(yes(b,k)){
            require(level.equals("manager") && owner(),UNPROCESSABLE_ENTITY);
            actions.add(k);
        }
        Map.of("download","documents","upload","documents","replace","upload","edit","assessment","claim","edit",
                "send_chat","read_chat","meetings","read_chat","actions","read_chat","inspections","read_chat")
            .forEach((k,v)->require(!actions.contains(k)||actions.contains(v),UNPROCESSABLE_ENTITY));
        if(b.get("sections")!=null){
            var sections=doc(b,"sections");
            var categories=rows(template(p),"categories");
            require(sections.size()==categories.size(),UNPROCESSABLE_ENTITY);
            for(var c:categories){
                Object mode=sections.get(c.getString("slug"));
                require(mode instanceof String && Set.of("view","edit","none").contains(mode)
                        && (!(yes(b,"manage_team")||yes(b,"submit")) || mode.equals("edit")),UNPROCESSABLE_ENTITY);
            }
        }
        return g.append("permissions",new ArrayList<>(actions)).append("sections",b.get("sections"));
    }
}

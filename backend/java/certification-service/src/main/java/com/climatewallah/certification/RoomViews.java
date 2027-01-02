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
final class RoomViews {
    private final ProjectStore store;
    RoomViews(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    @GetMapping("/collaboration/{pid}")
    Document details(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="full") String view){
        require(Set.of("summary","checklist","activity","full").contains(view),UNPROCESSABLE_ENTITY);
        var r=Room.open(store,pid,a);
        var p=r.p();
        var sections=new ArrayList<Document>();
        var keys=new HashSet<String>();
        if((view.equals("full")||view.equals("checklist"))&&(r.rights().contains("assessment")||r.rights().contains("documents")))
            for(var c:rows(template(p),"categories")){
                if(r.scope(c).equals("none")||c.getInteger("order",0)>p.getInteger("current_category_index",0))continue;
                sections.add(new Document(c).append("can_edit",r.scope(c).equals("edit")));
                for(var row:rows(c,"criteria"))keys.add(row.getString("id"));
            }
        var out=pick(p,"name status").append("me",a.id()).append("role",r.role()).append("locked",r.locked())
                .append("expert_stage",r.expert()?p.get("draft_stage"):null).append("version",p.get("updated_at")).append("sections",sections)
                .append("permissions",r.rights()).append("stage",p.get("evidence_stage")).append("evidence_stages",stages(p)).append("tenant","tenant".equals(p.get("occupancy_type")))
                .append("city",r.rights().contains("info")?doc(p,"location").get("city",""):"").append("assisted",yes(p,"assisted"))
                .append("members",r.owner()?rows(p,"members"):List.of()).append("editable",a.role().equals("client")&&r.rights().contains("edit")
                        &&Set.of("draft","changes_requested").contains(p.get("status")));
        for(String k:List.of("responses","decisions","evidence")){
            var subset=new Document();
            if(r.rights().contains(k.equals("evidence")?"documents":"assessment"))
                doc(p,k).forEach((key,v)->{if(keys.contains(key))subset.put(key,v);});
            out.put(k,subset);
        }
        return out.append("history",r.member()==null&&(view.equals("activity")||view.equals("full"))?events(r):List.of());
    }
    private List<Document> events(Room r){
        var p=r.p();
        var list=new ArrayList<>(rows(p,"score_history"));
        for(var e:rows(p,"room_history"))if(e.get("criterion")==null)list.add(e);
        if(!r.owner()&&!r.role().equals("admin"))list.removeIf(e->yes(e,"private"));
        list.sort(Comparator.comparing(e->e.get("at","")));
        return list;
    }
    @GetMapping("/collaboration/{pid}/activity")
    Document activity(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="0") int offset){
        require(offset>=0,UNPROCESSABLE_ENTITY);
        var r=Room.open(store,pid,a,"template_snapshot project_type occupancy_type certification_type evidence");
        var index=criteria(r.p());
        var pipeline=new ArrayList<org.bson.conversions.Bson>();
        pipeline.add(new Document("$match",pick(r.p(),"_id updated_at status client_id reviewer_id members")));
        var scoreHistory=new Document("$ifNull",List.of("$score_history",List.of()));
        var roomHistory=new Document("$filter",new Document("input",new Document("$ifNull",List.of("$room_history",List.of())))
                .append("as","e").append("cond",new Document("$not",List.of("$$e.criterion"))));
        var timeline=new Document("$ifNull",List.of("$timeline",List.of()));
        pipeline.add(new Document("$project",new Document("events",new Document("$concatArrays",List.of(scoreHistory,roomHistory,timeline)))));
        pipeline.add(new Document("$unwind",new Document("path","$events").append("includeArrayIndex","pos")));
        if(!r.owner()&&!r.role().equals("admin"))pipeline.add(com.mongodb.client.model.Aggregates.match(ne("events.private",true)));
        if(r.member()!=null){
            var keys=new HashSet<String>();var docs=new HashSet<String>();
            for(var section:rows(template(r.p()),"categories"))if(!r.scope(section).equals("none"))
                for(var row:rows(section,"criteria")){
                    if(r.rights().contains("assessment"))keys.add(row.getString("id"));
                    if(r.rights().contains("documents"))docs.add(row.getString("id"));
                }
            var both=new HashSet<>(keys);both.retainAll(docs);
            pipeline.add(com.mongodb.client.model.Aggregates.match(or(exists("events.criterion",false),in("events.criterion",both),
                    and(in("events.criterion",keys),in("events.kind","Draft","Contribution","Correction submitted")),
                    and(in("events.criterion",docs),in("events.kind","Evidence","Evidence replaced","Evidence edited","Original restored")))));
            if(!r.rights().contains("read_chat"))pipeline.add(com.mongodb.client.model.Aggregates.match(exists("events.channel",false)));
        }
        pipeline.add(new Document("$sort",new Document("events.at",-1).append("pos",-1)));
        pipeline.add(new Document("$skip",offset));
        pipeline.add(new Document("$limit",11));
        pipeline.add(new Document("$replaceRoot",new Document("newRoot","$events")));
        var list=store.projects.aggregate(pipeline).into(new ArrayList<>());
        var page=list.stream().limit(10).toList();
        for(var e:page){
            String key=e.getString("criterion");
            e.putIfAbsent("title","");
            if(key==null||!index.containsKey(key))continue;
            e.put("title",index.get(key).get("name"));
            if(!r.permitted(key,"documents"))continue;
            var after=doc(e,"after");
            Object id=e.getOrDefault("file_id",after.get("id"));
            var matches=rows(doc(r.p(),"evidence"),key).stream().filter(f->id!=null?id.equals(f.get("id")):
                    after.get("file")!=null&&after.get("file").equals(f.get("original_name"))).toList();
            if(matches.size()==1)e.put("attachment",matches.getFirst());
        }
        return new Document("items",page).append("more",list.size()>10);
    }
    @GetMapping("/collaboration/{pid}/project-files")
    List<Document> files(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);require(r.member()==null,FORBIDDEN);
        var out=new ArrayList<Document>();
        for(var f:rows(r.p(),"media"))out.add(pick(f,"filename original_name id edited").append("group","Project"));
        var index=criteria(r.p());
        for(var key:doc(r.p(),"evidence").keySet())for(var f:rows(doc(r.p(),"evidence"),key))
            out.add(pick(f,"filename original_name id edited").append("group","Evidence").append("title",index.getOrDefault(key,new Document()).get("name")));
        for(var m:store.db.getCollection("room_messages").find(and(eq("project",pid),ne("filename",null)))
                .projection(new Document("id",1).append("filename",1)).sort(new Document("created_at",-1)))
            out.add(pick(m,"id").append("group","Chat").append("original_name",m.get("filename")));
        return out;
    }
    @GetMapping("/collaboration/v1/portfolio")
    Document portfolio(@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="") String after){
        a.only("client","admin");require(after.length()<=128,UNPROCESSABLE_ENTITY);
        var q=new Document("status",new Document("$ne","deleted")).append("id",new Document("$gt",after));
        if(a.role().equals("client"))q.append("client_id",a.id());
        var items=new ArrayList<Document>();
        boolean more=false;
        var projection=new Document();
        for(String key:"id name client_id status location occupancy_type project_type certification_type responses template_snapshot reporting_year created_at authority_award.verified authority_award.level official_record.final_total".split(" "))projection.put(key,1);
        for(var p:store.projects.find(q).projection(projection).sort(new Document("id",1)).limit(101)){
            if(items.size()==100){more=true;break;}
            var award=doc(p,"authority_award");
            String year=Objects.toString(p.get("reporting_year"),Objects.toString(p.get("created_at"),""));
            items.add(pick(ClientProjects.summary(p),"id name city certification_type occupancy_type status claimed_total total_max under_configuration")
                    .append("year",year.substring(0,Math.min(4,year.length()))).append("version",doc(p,"template_snapshot").get("version"))
                    .append("final",doc(p,"official_record").get("final_total")).append("authority_level",yes(award,"verified")?award.get("level"):null));
        }
        return new Document("schema","climatewallah.portfolio.v1").append("items",items).append("next",more?items.getLast().get("id"):null);
    }
    private List<String> ids(Document snap,String key){
        return rows(doc(snap,"evidence"),key).stream().map(f->f.get("id","")).sorted().toList();
    }
    @GetMapping("/collaboration/{pid}/v1/passport")
    Document passport(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="false") boolean download,HttpServletResponse response){
        var r=Room.open(store,pid,a);require(r.member()==null,FORBIDDEN);
        response.setHeader("X-Content-Type-Options","nosniff");
        if(download)response.setHeader("Content-Disposition","attachment; filename=ClimateWallah-passport-v1.json");
        var p=r.p();
        var score=score(p);
        var index=criteria(p);
        var versions=new ArrayList<Document>();
        var prev=new Document();
        for(var snap:rows(p,"snapshots")){
            var keys=new TreeSet<String>();
            for(var s:List.of(prev,snap))for(String k:List.of("responses","evidence"))keys.addAll(doc(s,k).keySet());
            var changed=new ArrayList<String>();
            for(String k:keys)if(!Objects.equals(doc(prev,"responses").get(k),doc(snap,"responses").get(k))||!ids(prev,k).equals(ids(snap,k)))
                changed.add(index.getOrDefault(k,new Document()).get("code",k));
            versions.add(new Document("revision",snap.get("version")).append("at",snap.get("submitted_at"))
                    .append("claimed",doc(snap,"score").get("claimed_total")).append("changed",changed));
            prev=snap;
        }
        var categories=new ArrayList<Document>();
        for(var c:rows(template(p),"categories"))categories.add(pick(c,"name").append("maximum",c.get("max_points"))
                .append("claimed",doc(score,"categories").get(c.get("id"))).append("final",doc(doc(p,"final_score"),"categories").get(c.get("id"))));
        var award=doc(p,"authority_award");
        var decision=doc(p,"official_record");
        return pick(p,"name status").append("schema","climatewallah.building-passport.v1").append("project",pid).append("city",doc(p,"location").get("city"))
                .append("occupancy",p.get("occupancy_type")).append("system",p.get("certification_type")).append("rating_version",template(p).get("version"))
                .append("claimed",score.get("claimed_total")).append("maximum",score.get("total_max")).append("categories",categories).append("submissions",versions)
                .append("internal",new Document("decision",decision.get("decision")).append("band",decision.get("band")).append("points",decision.get("final_total")).append("at",decision.get("finalized_at")))
                .append("authority",yes(award,"verified")?pick(award,"level number verified_at"):null);
    }
    static Document report(Document p){
        double total=0;
        var gaps=new ArrayList<String>();var options=new ArrayList<Document>();var files=new ArrayList<Document>();
        var seen=new HashSet<String>();
        for(var item:criteria(p).values()){
            String key=item.getString("id");
            var value=doc(doc(p,"responses"),key);
            if(yes(item,"mandatory")){if(!yes(value,"met"))gaps.add(item.getString("code"));}
            else{
                double points=((Number)value.getOrDefault("claimed_points",0)).doubleValue();
                total+=points;
                double gain=((Number)item.get("max_points")).doubleValue()-points;
                if(gain>0)options.add(new Document("id",key).append("gain",gain).append("label",item.get("code")+" · "+item.get("name")));
            }
            for(var file:rows(doc(p,"evidence"),key)){
                var scan=doc(file,"screening");
                var flags=new ArrayList<>(scan.getList("flags",String.class,List.of("Not screened")));
                if(scan.getString("digest")!=null&&!seen.add(scan.getString("digest")))flags.add("Duplicate content in project");
                if(!ProjectFiles.versions(file).isEmpty())flags.add("Edited in ClimateWallah, original available");
                files.add(pick(file,"id status").append("code",item.get("code")).append("file",file.get("original_name")).append("flags",flags));
            }
        }
        return new Document("points",total).append("gaps",gaps).append("options",options).append("files",files)
                .append("missing",missing(p,doc(p,"responses"),"claimed_points")).append("stage",p.get("evidence_stage")).append("evidence_stages",stages(p));
    }
    @GetMapping("/collaboration/{pid}/readiness")
    Document readiness(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);require(r.member()==null,FORBIDDEN);
        return report(r.p());
    }
}

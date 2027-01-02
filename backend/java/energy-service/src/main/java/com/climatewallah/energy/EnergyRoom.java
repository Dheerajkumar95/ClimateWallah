package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.*;
import com.mongodb.client.model.IndexOptions;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyRoom {
    private static final List<String> CHANNELS=List.of("Message","Meeting","Action","Inspection");
    private final EnergyWorkspace workspace;
    private final AuditGrants grants;
    private final EnergyActivity activity;
    private final RoomFiles files;
    private final MongoCollection<Document> messages;
    private final MongoCollection<Document> events;

    EnergyRoom(EnergyWorkspace workspace,AuditGrants grants,EnergyActivity activity,RoomFiles files,MongoDatabase db) {
        this.workspace=workspace;
        this.grants=grants;
        this.activity=activity;
        this.files=files;
        messages=db.getCollection("energy_messages");
        events=db.getCollection("energy_events");
        messages.createIndex(new Document("id",1),new IndexOptions().unique(true));
        for (String field : List.of("created_at","changed_at"))
            messages.createIndex(new Document("audit_id",1).append("kind",1).append(field,-1).append("id",-1));
    }

    @ModelAttribute
    void authorize(HttpServletRequest req,HttpServletResponse resp) { workspace.authorize(req,resp); }

    private Document room(String id,Actor actor,boolean write) {
        var audit=grants.scoped(id,actor,null,false);
        if (Boolean.TRUE.equals(audit.get("shared"))) {
            var m=AuditGrants.member(audit,actor.id());
            if (!Boolean.TRUE.equals(m.get("chat"))) throw new ResponseStatusException(FORBIDDEN);
            boolean locked="viewer".equals(m.get("level"));
            if (write && locked) throw new ResponseStatusException(FORBIDDEN);
            audit.put("readonly",locked);
        }
        // Delegated administrators with view access follow the discussion without posting.
        if (actor.viewer()) {
            if (write) throw new ResponseStatusException(FORBIDDEN);
            audit.put("readonly",true);
        }
        return audit;
    }

    @GetMapping("/audits/{id}/room")
    Document summary(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        var a=room(id,actor,false);
        return new Document("me",actor.id()).append("name",a.get("name")).append("role",actor.role())
                .append("locked",a.getOrDefault("readonly",false)).append("permissions",
                        List.of("read_chat","download","send_chat","meetings","actions","inspections","upload"));
    }

    private Document alert(Document a,Actor actor,String channel,String event,Document details) {
        var pending=EnergyActivity.event(a,actor,event,details,null);
        if (event==null) pending.remove("record");
        var alerts=new ArrayList<Document>();
        grants.recipients(a,actor).forEach((uid,prefix) -> {
            String key=UUID.randomUUID().toString();
            var alert=new Document("id",key).append("key",key).append("user_id",uid)
                    .append("title","Audit "+channel.toLowerCase(Locale.ROOT)+" · "+a.get("name"))
                    .append("message","Open project chat for details.").append("read",false)
                    .append("level","info").append("created_at",Instant.now().toString())
                    .append("href","/"+prefix+"/energy?audit="+a.get("id")+"&chat="+channel);
            if (workspace.batch(a)!=null) alert.append("is_demo",true).append("demo_batch_id",workspace.batch(a));
            alerts.add(alert);
        });
        return pending.append("alerts",alerts);
    }

    @PostMapping("/audits/{id}/messages")
    Document legacy(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) throws IOException {
        if (!(body.get("text") instanceof String value)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return send(id,actor,value,"Message","",null);
    }

    @PostMapping("/audits/{id}/room/messages")
    Document send(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestParam(defaultValue="") String body,
                  @RequestParam(defaultValue="Message") String kind,@RequestParam(defaultValue="") String due,
                  @RequestParam(required=false) MultipartFile file) throws IOException {
        var a=room(id,actor,true);
        String text=body.strip();
        if (!CHANNELS.contains(kind) || (text.isEmpty() && file==null) || text.length()>4000)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        boolean chat=kind.equals("Message");
        String scheduled="";
        if (!chat) {
            try { scheduled=EnergyReview.normalized(EnergyReview.parseSlot(due)); }
            catch (ResponseStatusException invalid) { throw new ResponseStatusException(UNPROCESSABLE_ENTITY); }
        }
        String now=EnergyReview.normalized(Instant.now());
        String mid=UUID.randomUUID().toString();
        var row=new Document("audit_id",id).append("id",mid).append("author_id",actor.id()).append("author_name",actor.name())
                .append("role",a.containsKey("shared")?"team":actor.role()).append("kind",kind).append("text",text)
                .append("due",scheduled).append("created_at",now).append("changed_at",now).append("seen",List.of()).append("delivered",List.of());
        if (workspace.batch(a)!=null) row.append("is_demo",true).append("demo_batch_id",workspace.batch(a));
        if (file!=null) files.upload(row,file);
        try {
            if (file!=null) a=room(id,actor,true);
            var details=details(row).append("after",new Document("status",chat?"Shared":"Open").append("scheduled",scheduled));
            String action=chat ? (file==null?null:"File shared") : kind+" created";
            activity.insert("energy_messages",row,alert(a,actor,kind,action,details));
        } catch (RuntimeException error) {
            if (file!=null && messages.countDocuments(eq("id",mid))==0) files.discard(row);
            throw error;
        }
        return new Document("ok",true).append("id",mid);
    }

    private static Document details(Document row) {
        String title=Objects.toString(row.get("text"),"");
        return new Document("channel",row.get("kind")).append("message_id",row.get("id")).append("filename",row.get("filename"))
                .append("title",title.substring(0,Math.min(96,title.length())));
    }

    private Bson fromOthers(Actor actor) {
        return or(and(exists("updated_by",false),ne("author_id",actor.id())),and(exists("updated_by"),ne("updated_by",actor.id())));
    }

    @GetMapping("/audits/{id}/room/feed")
    Document feed(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestParam(defaultValue="Message") String kind,
                  @RequestParam(defaultValue="") String before,@RequestParam(defaultValue="") String cursor,
                  @RequestParam(defaultValue="") String revision) {
        room(id,actor,false);
        if (!CHANNELS.contains(kind)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var unseen=and(eq("audit_id",id),ne("seen",actor.id()),fromOthers(actor));
        var unread=new ArrayList<String>();
        messages.aggregate(List.of(new Document("$match",unseen),new Document("$group",new Document("_id",
                new Document("$ifNull",List.of("$kind","Message")))))).forEach(row -> unread.add(row.getString("_id")));
        var query=and(eq("audit_id",id),kind.equals("Message") ? or(eq("kind",null),eq("kind",kind)) : eq("kind",kind));
        var latest=messages.find(query).sort(new Document("changed_at",-1).append("id",-1))
                .projection(new Document("changed_at",1).append("id",1)).first();
        String token=latest==null?"empty":Objects.toString(latest.get("changed_at"),"")+latest.get("id");
        if (before.isEmpty() && token.equals(revision)) return new Document("unchanged",true).append("unread",unread);
        if (!before.isEmpty()) query=and(query,or(lt("created_at",before),and(eq("created_at",before),lt("id",cursor))));
        var rows=messages.find(query).projection(new Document("_id",0).append("file_id",0).append("pendingActivity",0))
                .sort(new Document("created_at",-1).append("id",-1)).limit(41).into(new ArrayList<>());
        boolean more=rows.size()>40;
        if (more) rows.removeLast();
        Collections.reverse(rows);
        for (var row : rows) {
            row.append("kind",kind).append("sender",row.get("author_id"))
                    .append("name",row.get("author_name")==null?row.get("role"):row.get("author_name"))
                    .append("body",row.getOrDefault("text",""));
            row.putIfAbsent("seen",List.of());
            row.putIfAbsent("delivered",List.of());
        }
        return new Document("rows",rows).append("more",more).append("revision",token).append("unread",unread);
    }

    @PutMapping("/audits/{id}/room/receipts")
    Document receipts(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        room(id,actor,false);
        if (!(data.get("ids") instanceof List<?> ids) || ids.size()>100 || ids.stream().anyMatch(v -> !(v instanceof String))
                || !(data.get("seen") instanceof Boolean seen)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var patch=new Document("delivered",actor.id());
        if (seen) patch.put("seen",actor.id());
        messages.updateMany(and(eq("audit_id",id),in("id",ids),ne(seen?"seen":"delivered",actor.id()),fromOthers(actor)),
                new Document("$addToSet",patch).append("$set",new Document("changed_at",EnergyReview.normalized(Instant.now()))));
        return new Document("ok",true);
    }

    @PutMapping("/audits/{id}/room/tasks/{mid}")
    Document task(@PathVariable String id,@PathVariable String mid,@RequestAttribute("actor") Actor actor,@RequestParam boolean done) {
        var a=room(id,actor,true);
        var q=and(eq("audit_id",id),eq("id",mid),in("kind","Meeting","Action","Inspection"));
        var row=messages.find(q).first();
        if (row==null) throw new ResponseStatusException(NOT_FOUND);
        String kind=row.getString("kind");
        if (kind.equals("Meeting") && (!done || EnergyReview.parseSlot(row.get("due")).isAfter(Instant.now())))
            throw new ResponseStatusException(CONFLICT);
        var details=details(row).append("before",new Document("status",done?"Open":"Completed"))
                .append("after",new Document("status",done?"Completed":"Open"));
        var stamp=EnergyReview.normalized(Instant.now());
        var changes=new Document("done",done).append("changed_at",stamp).append("updated_by",actor.id())
                .append("last_update",new Document("actor",actor.name()).append("at",stamp))
                .append("seen",List.of(actor.id())).append("delivered",List.of());
        activity.change("energy_messages",and(q,done?ne("done",true):eq("done",true),eq("due",row.get("due"))),
                new Document("$set",changes),alert(a,actor,kind,kind+(done?" completed":" reopened"),details));
        return new Document("done",done);
    }

    private Document attachment(String id,String mid,Actor actor) {
        room(id,actor,false);
        var row=messages.find(and(eq("audit_id",id),eq("id",mid),exists("file_id"))).first();
        if (row==null) throw new ResponseStatusException(NOT_FOUND);
        return row;
    }

    @GetMapping("/audits/{id}/room/messages/{mid}/file")
    ResponseEntity<byte[]> file(@PathVariable String id,@PathVariable String mid,@RequestAttribute("actor") Actor actor) {
        var row=attachment(id,mid,actor);
        String disposition=ContentDisposition.attachment().filename(row.getString("filename"),StandardCharsets.UTF_8).build().toString();
        return ResponseEntity.ok().header("Content-Disposition",disposition).header("X-Content-Type-Options","nosniff")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).cacheControl(CacheControl.noStore()).body(files.read(row));
    }

    @GetMapping("/audits/{id}/room/messages/{mid}/preview")
    Document preview(@PathVariable String id,@PathVariable String mid,@RequestAttribute("actor") Actor actor,
                     @RequestParam(defaultValue="1") int page) {
        var row=attachment(id,mid,actor);
        return RoomFiles.render(files.read(row),row.getString("filename"),page);
    }

    @GetMapping("/audits/{id}/room/activity")
    Document activity(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestParam(defaultValue="0") int offset) {
        var audit=room(id,actor,false);
        if (offset<0) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var query=eq("audit_id",id);
        if (audit.containsKey("shared")) query=and(query,in("details.channel",CHANNELS));
        var rows=events.find(query).sort(new Document("created_at",-1).append("id",-1)).skip(offset).limit(11).into(new ArrayList<>());
        var items=new ArrayList<Document>();
        for (var row : rows.subList(0,Math.min(10,rows.size()))) {
            var details=row.get("details",new Document());
            var item=new Document("at",row.get("created_at")).append("actor",row.get("actor_name")).append("role",row.get("actor_role"))
                    .append("kind",row.get("event")).append("title",details.getOrDefault("title",details.getOrDefault("section_title",details.get("month"))));
            for (var key : List.of("message_id","filename","before","after")) if (details.containsKey(key)) item.put(key,details.get(key));
            items.add(item);
        }
        return new Document("items",items).append("more",rows.size()>10);
    }
}

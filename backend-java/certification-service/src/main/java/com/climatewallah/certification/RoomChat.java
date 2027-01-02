package com.climatewallah.certification;

import java.util.*;
import java.time.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.ResponseEntity;
import com.mongodb.client.gridfs.*;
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
final class RoomChat {
    private final ProjectStore store;
    RoomChat(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private com.mongodb.client.MongoCollection<Document> messages(){return store.db.getCollection("room_messages");}
    private GridFSBucket bucket(){return GridFSBuckets.create(store.db,"room_files");}
    private static Instant schedule(String due,boolean legacy){
        try{return OffsetDateTime.parse(due).toInstant();}
        catch(DateTimeException ex){
            if(legacy)try{return LocalDateTime.parse(due).atZone(ZoneId.of("Asia/Kolkata")).toInstant();}
            catch(DateTimeException ignored){}
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        }
    }
    private void alert(Room r,Document row,Document event){
        var p=r.p();
        String kind=row.getString("kind");
        if(event!=null){
            String body=row.getString("body");
            event.append("channel",kind).append("message_id",row.get("id")).append("filename",row.get("filename"))
                    .append("title",body.substring(0,Math.min(96,body.length())));
            store.projects.updateOne(eq("_id",p.get("_id")),new Document("$push",new Document("room_history",event)));
        }
        var ids=new HashSet<String>();
        ids.add(p.getString("client_id"));ids.add(p.getString("reviewer_id"));
        for(var m:rows(p,"members"))if(yes(m,"accepted")&&Room.rights(m).contains("read_chat")&&Room.live(store,p,m))ids.add(m.getString("id"));
        ids.remove(r.a().id());
        ids.remove(null);
        for(var id:ids){
            String prefix=id.equals(p.get("client_id"))?"/portal/projects/":id.equals(p.get("reviewer_id"))?"/reviewer/projects/":"/portal/shared/";
            store.roomNotice(id,kind+" · "+p.get("name"),prefix+p.get("id")+"?chat="+kind);
        }
    }
    @PostMapping("/collaboration/{pid}/messages")
    Document send(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="") String body,
            @RequestParam(defaultValue="Message") String kind,@RequestParam(defaultValue="") String due,
            @RequestParam(required=false) MultipartFile file) throws java.io.IOException {
        var r=Room.open(store,pid,a,"is_demo demo_batch_id");
        require(!r.locked(),FORBIDDEN);
        require(Room.CHANNEL.containsKey(kind)&&(!body.isBlank()||file!=null)&&body.length()<=4000&&due.length()<=40,UNPROCESSABLE_ENTITY);
        r.need(Room.CHANNEL.get(kind));
        if(kind.equals("Message"))due="";
        if(kind.equals("Meeting")||!due.isEmpty())due=schedule(due,false).toString();
        String id=uid(),time=now();
        var row=new Document("id",id).append("project",pid).append("body",body.strip()).append("kind",kind).append("due",due)
                .append("role",r.role()).append("sender",a.id()).append("name",a.name()).append("created_at",time)
                .append("changed_at",time).append("delivered",List.of()).append("seen",List.of());
        if(file!=null){
            r.need("upload");
            String filename=Objects.toString(file.getOriginalFilename(),"");
            require(filename.length()<=255&&filename.matches("(?i)[^\\p{Cntrl}/\\\\]+[.](pdf|jpe?g|png|webp|xlsx|docx|csv)")
                    &&file.getSize()>0&&file.getSize()<=10485760,UNPROCESSABLE_ENTITY);
            byte[] data=file.getBytes();
            ProjectFiles.inspect(filename.substring(filename.lastIndexOf('.')).toLowerCase(Locale.ROOT),data);
            var key=bucket().uploadFromStream(id,new java.io.ByteArrayInputStream(data),
                    new com.mongodb.client.gridfs.model.GridFSUploadOptions().metadata(new Document("project",pid)));
            row.append("key",key).append("filename",filename);
        }
        try{messages().insertOne(row);}catch(com.mongodb.MongoWriteException e){
            if(file!=null)bucket().delete(row.getObjectId("key"));
            throw e;
        }
        alert(r,row,!kind.equals("Message")?r.log(kind+" created"):file!=null?r.log("File shared"):null);
        return pick(row,"id");
    }
    private Room read(String pid,Actor a){
        var r=Room.open(store,pid,a,"is_demo demo_batch_id");
        r.need("read_chat");return r;
    }
    @GetMapping("/collaboration/{pid}/messages")
    List<Document> list(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="") String before){
        read(pid,a);
        var q=new Document("project",pid);
        if(!before.isEmpty())q.put("created_at",new Document("$lt",before));
        var out=messages().find(q).projection(new Document("_id",0).append("key",0))
                .sort(new Document("created_at",-1).append("id",-1)).limit(100).into(new ArrayList<>());
        Collections.reverse(out);return out;
    }
    @PutMapping("/collaboration/{pid}/receipts")
    Document receipt(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        read(pid,a);
        require(b.get("ids") instanceof List<?> l && l.size()<=100 && l.stream().allMatch(String.class::isInstance)&&b.get("seen") instanceof Boolean,UNPROCESSABLE_ENTITY);
        var patch=new Document("delivered",a.id());
        if(yes(b,"seen"))patch.append("seen",a.id());
        messages().updateMany(and(eq("project",pid),in("id",b.getList("ids",String.class)),ne(yes(b,"seen")?"seen":"delivered",a.id()),
                or(ne("sender",a.id()),and(exists("updated_by"),ne("updated_by",a.id())))),
                new Document("$addToSet",patch).append("$set",new Document("changed_at",now())));
        return new Document("ok",true);
    }
    @GetMapping("/collaboration/{pid}/messages/{mid}/file")
    ResponseEntity<byte[]> file(@PathVariable String pid,@PathVariable String mid,@RequestAttribute("actor") Actor a){
        read(pid,a).need("download");
        var m=messages().find(and(eq("project",pid),eq("id",mid))).first();
        require(m!=null&&m.get("key") instanceof org.bson.types.ObjectId,NOT_FOUND);
        return ResponseEntity.ok().header("Content-Type","application/octet-stream").header("X-Content-Type-Options","nosniff")
                .header("Content-Disposition",org.springframework.http.ContentDisposition.attachment()
                        .filename(m.getString("filename"),java.nio.charset.StandardCharsets.UTF_8).build().toString()).body(stored(store,pid,m));
    }
    static byte[] stored(ProjectStore store,String pid,Document message){
        var files=GridFSBuckets.create(store.db,"room_files");
        var f=files.find(and(eq("_id",message.get("key")),eq("metadata.project",pid),eq("filename",message.get("id")))).first();
        require(f!=null&&f.getLength()<=10485760,NOT_FOUND);
        var out=new java.io.ByteArrayOutputStream();
        files.downloadToStream(f.getObjectId(),out);return out.toByteArray();
    }
    @PutMapping("/collaboration/{pid}/tasks/{mid}")
    Document task(@PathVariable String pid,@PathVariable String mid,@RequestParam boolean done,@RequestAttribute("actor") Actor a){
        var r=read(pid,a);require(!r.locked(),FORBIDDEN);
        var row=messages().find(and(eq("project",pid),eq("id",mid),in("kind","Action","Meeting","Inspection"))).first();
        require(row!=null,NOT_FOUND);
        var kind=row.getString("kind");
        r.need(Room.CHANNEL.get(kind));
        if(done&&kind.equals("Meeting"))require(!schedule(row.get("due",""),true).isAfter(Instant.now()),CONFLICT);
        var event=r.log(kind+(done?" completed":" reopened"));
        var patch=new Document("done",done).append("last_update",event).append("changed_at",event.get("at")).append("seen",List.of(a.id())).append("updated_by",a.id());
        require(messages().updateOne(and(eq("_id",row.get("_id")),done?ne("done",true):eq("done",true)),
                new Document("$set",patch).append("$push",new Document("updates",event))).getMatchedCount()==1,CONFLICT);
        alert(r,row,event);
        return new Document("done",done);
    }
    @GetMapping("/collaboration/{pid}/feed")
    Document feed(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="") String before,
            @RequestParam(defaultValue="") String cursor,@RequestParam(defaultValue="") String revision,@RequestParam(defaultValue="") String kind){
        read(pid,a);
        var q=new Document("project",pid);
        var out=new Document();
        if(!kind.isEmpty()){
            require(Room.CHANNEL.containsKey(kind),UNPROCESSABLE_ENTITY);
            q.append("kind",kind);
            out.append("unread",messages().distinct("kind",and(eq("project",pid),ne("seen",a.id()),
                    or(and(exists("updated_by",false),ne("sender",a.id())),and(exists("updated_by"),ne("updated_by",a.id())))),
                    String.class).into(new ArrayList<>()));
        }
        var latest=messages().find(q).projection(new Document("changed_at",1).append("id",1)).sort(new Document("changed_at",-1).append("id",-1)).first();
        String token=latest==null?"empty":latest.get("changed_at","")+latest.getString("id");
        if(before.isEmpty()&&revision.equals(token))return out.append("unchanged",true);
        if(!before.isEmpty())q.append("$or",List.of(new Document("created_at",new Document("$lt",before)),
                new Document("created_at",before).append("id",new Document("$lt",cursor))));
        var list=messages().find(q).projection(Document.parse("{_id:0,key:0,updates:0,changed_at:0}"))
                .sort(new Document("created_at",-1).append("id",-1)).limit(41).into(new ArrayList<>());
        out.append("revision",token).append("more",list.size()>40);
        if(list.size()>40)list.removeLast();
        Collections.reverse(list);
        return out.append("rows",list);
    }
    @GetMapping("/collaboration/{pid}/agenda")
    Document agenda(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="false") boolean closed,
                    @RequestParam(defaultValue="0") int offset){
        read(pid,a);require(offset>=0,UNPROCESSABLE_ENTITY);
        var list=messages().find(and(eq("project",pid),in("kind","Action","Meeting","Inspection"),closed?eq("done",true):ne("done",true)))
                .projection(Document.parse("{_id:0,key:0,delivered:0,seen:0,updates:0}"))
                .sort(new Document("due",1).append("id",1)).skip(offset).limit(26).into(new ArrayList<>());
        return new Document("items",list.stream().limit(25).toList()).append("more",list.size()>25);
    }
}

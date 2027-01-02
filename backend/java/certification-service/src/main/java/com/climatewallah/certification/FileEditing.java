package com.climatewallah.certification;

import java.util.*;
import jakarta.servlet.http.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.climatewallah.platform.web.*;
import static org.springframework.http.HttpStatus.*;
import static com.climatewallah.certification.Checklist.*;
import static com.climatewallah.certification.ProjectStore.*;
import com.climatewallah.certification.ProjectStore.Actor;

/**
 * Changes a PDF or photo of a project into a new version. The person who may replace a file may edit it. The version before stays
 * stored and readable, and the record says who changed what and when.
 */
@RestController
@Profile("project-preview")
@RequestMapping("/api/collaboration/{pid}/files/{fid}/edit")
final class FileEditing {
    private static final int VERSIONS=20;
    private final ProjectStore store;
    private final ProjectFiles files;
    private final EditPlanner planner;

    FileEditing(ProjectStore store,ProjectFiles files,@Value("${CW_AI_BRIDGE_PORT:18912}") int port,@Value("${CW_AI_BRIDGE_TOKEN:}") String token) {
        this.store=store;
        this.files=files;
        planner=new EditPlanner(port,token);
    }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }

    /** A file of the project with its requirement. General project media has none. */
    private record Item(String key,Document file) {}

    private static Item find(Document p,String id) {
        for (var file:rows(p,"media")) if (id.equals(file.get("id"))) return new Item(null,file);
        for (String key:doc(p,"evidence").keySet()) for (var file:rows(doc(p,"evidence"),key)) if (id.equals(file.get("id"))) return new Item(key,file);
        throw new ResponseStatusException(NOT_FOUND,"This file was changed or removed. Refresh the page.");
    }

    private Item open(Room r,String fid) {
        r.a().only("client");
        var item=find(r.p(),fid);
        if (item.key()!=null && !r.owner()) require(r.permitted(item.key(),"documents"),FORBIDDEN);
        boolean ownerCan=r.owner() && Set.of("draft","changes_requested").contains(r.p().get("status")) && !yes(template(r.p()),"under_configuration");
        require(ownerCan || item.key()!=null && RoomWork.open(r,item.key()) && RoomWork.own(r,item.key(),item.file()),FORBIDDEN,
                "You can edit a file while you may replace it.");
        require(FileEditor.supports(item.file().getString("filename")),UNPROCESSABLE_ENTITY,"Only PDF files and photos can be edited.");
        return item;
    }

    private FileEditor.Source source(Document p,Document file) {
        return new FileEditor.Source(file.getString("original_name"),files.read(p,file));
    }

    private FileEditor.Edited apply(Room r,Item item,Document body) {
        require(body.getOrDefault("steps",List.of()) instanceof List<?> all && all.stream().allMatch(Document.class::isInstance),UNPROCESSABLE_ENTITY);
        return FileEditor.apply(source(r.p(),item.file()),body.getList("steps",Document.class,List.of()),id->{
            var other=find(r.p(),id);
            require(r.owner() || other.key()!=null && r.permitted(other.key(),"download"),FORBIDDEN);
            return source(r.p(),other.file());
        });
    }

    private static int page(Document body) {
        require(body.getOrDefault("page",1) instanceof Integer n && n>0,UNPROCESSABLE_ENTITY);
        return body.getInteger("page",1);
    }

    @PostMapping("/preview")
    Document preview(@PathVariable String pid,@PathVariable String fid,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var body=body(data);
        var r=Room.open(store,pid,a);
        var result=apply(r,open(r,fid),body);
        return PagePreview.render(result.data(),result.name(),page(body)).append("changes",result.changes()).append("size",result.data().length);
    }

    @PostMapping("/plan")
    Document plan(@PathVariable String pid,@PathVariable String fid,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var body=body(data);
        var r=Room.open(store,pid,a);
        var item=open(r,fid);
        require(yes(body,"consent"),FORBIDDEN,"Allow sending this file to the AI service first.");
        require(!yes(r.p(),"is_demo") && a.batch().isBlank(),FORBIDDEN,"AI help is not available for demo projects.");
        var current=apply(r,item,body);
        return planner.plan(text(body,"instruction",3,1000),page(body),new FileEditor.Source(current.name(),current.data()));
    }

    @PostMapping("")
    Document save(@PathVariable String pid,@PathVariable String fid,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> data) {
        var r=Room.open(store,pid,a);
        var item=open(r,fid);
        var old=item.file();
        var changes=new ArrayList<>(rows(doc(old,"edited"),"changes"));
        require(changes.size()<VERSIONS,CONFLICT,"This file has "+VERSIONS+" edited versions. Restore the original or upload a new file.");
        var result=apply(r,item,body(data));
        require(!result.changes().isEmpty(),UNPROCESSABLE_ENTITY,"Make a change first.");
        require(result.data().length<=ProjectFiles.LIMIT,UNPROCESSABLE_ENTITY,"The edited file is larger than 15 MB. Reduce the size of the photo or remove pages.");
        changes.add(new Document("file",pick(old,"id filename original_name content_type size url uploaded_at uploaded_by"))
                .append("at",now()).append("by",a.name()).append("by_id",a.id()).append("role",a.role()).append("steps",result.changes()));
        return replace(r,item,result.name(),result.data(),"Evidence edited",String.join(". ",result.changes()),new Document("changes",changes));
    }

    @PostMapping("/restore")
    Document restore(@PathVariable String pid,@PathVariable String fid,@RequestAttribute("actor") Actor a) {
        var r=Room.open(store,pid,a);
        var item=open(r,fid);
        var versions=ProjectFiles.versions(item.file());
        require(!versions.isEmpty(),CONFLICT,"This file is the original.");
        var original=versions.getFirst();
        return replace(r,item,original.getString("original_name"),files.read(r.p(),original),"Original restored",null,null);
    }

    private Document replace(Room r,Item item,String name,byte[] data,String kind,String note,Document edited) {
        var old=item.file();
        Document event=null;
        if (item.key()!=null) {
            event=r.log(kind).append("criterion",item.key()).append("before",new Document("file",old.get("original_name")))
                    .append("after",new Document("file",name));
            if (note!=null) event.append("note",note);
        }
        return files.persistBytes(r.p(),r.a(),name,data,item.key()==null?"media":"evidence",item.key(),old.getString("id"),null,null,
                new Document(),event,old.getString("source_file"),edited);
    }
}

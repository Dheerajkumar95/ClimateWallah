package com.climatewallah.certification;

import java.util.*;
import java.time.*;
import com.climatewallah.platform.web.*;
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
final class RoomAwards {
    private final ProjectStore store;
    RoomAwards(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private Document state(Document p){
        var events=rows(p,"filing_events");
        var last=events.isEmpty()?new Document():events.getLast();
        String status=yes(doc(p,"authority_award"),"verified")?"Verified":last.get("status","Ready");
        return new Document("revision",events.size()).append("status",status).append("reference",last.get("reference",""))
                .append("events",events).append("next",FilingRules.NEXT.getOrDefault(status,List.of()));
    }
    private Room admin(String pid,Actor a){
        require("admin".equals(a.role()),FORBIDDEN,"An approved IGBC assessment and administrator access are required.");
        var r=Room.open(store,pid,a);var p=r.p();
        require(!yes(p,"is_demo")&&a.batch().isBlank()&&"certified".equals(p.get("status"))&&"IGBC".equals(p.get("certification_type")),FORBIDDEN,
                "An approved IGBC assessment and administrator access are required.");
        return r;
    }
    @GetMapping("/collaboration/{pid}/award/status")
    Document status(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);var p=r.p();
        require(r.owner()||r.role().equals("admin"),FORBIDDEN);
        var award=doc(p,"authority_award");
        return new Document("filing",state(p)).append("eligible","certified".equals(p.get("status")))
                .append("award",!r.owner()||yes(award,"verified")?award:new Document());
    }
    @PostMapping("/collaboration/{pid}/award/filing")
    Document filing(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var r=admin(pid,a);var p=r.p();
        var events=new ArrayList<FilingRules.Event>();
        var award=doc(p,"authority_award");
        require(b.get("expected_revision") instanceof Integer,UNPROCESSABLE_ENTITY);
        FilingRules.Event next;
        try{
            for(var row:rows(p,"filing_events"))events.add(new FilingRules.Event(row.getString("status"),row.getString("reference"),
                    LocalDate.parse(row.getString("occurred")),row.getString("note"),row.getString("actor"),Instant.parse(row.getString("at"))));
            next=new FilingRules().next(new FilingRules.Update(events,yes(award,"verified"),b.getInteger("expected_revision"),
                    text(b,"status",1,40),text(b,"reference",1,100),LocalDate.parse(text(b,"occurred",10,10)),text(b,"note",0,1000),a.name()));
        }catch(DateTimeException e){throw new ResponseStatusException(UNPROCESSABLE_ENTITY);}
        var entry=new Document("status",next.status()).append("reference",next.reference()).append("occurred",next.occurred().toString())
                .append("note",next.note()).append("actor",next.actor()).append("at",next.at().toString());
        var push=new Document("filing_events",entry).append("room_history",r.log("External filing · "+next.status()).append("private",true));
        var patch=new Document("filing_revision",events.size()+1);
        if(next.status().equals("Declined")&&!award.isEmpty()){
            patch.append("authority_award",null);
            push.append("superseded_awards",award);
        }
        store.save(p,patch,push);
        store.roomNotice(p.getString("client_id"),"IGBC filing · "+next.status(),"/portal/projects/"+pid);
        return new Document("recorded",true);
    }
    private GridFSBucket bucket(){return GridFSBuckets.create(store.db,"authority_awards");}
    @PostMapping("/collaboration/{pid}/award/upload")
    Document upload(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestParam String number,@RequestParam String level,
                    @RequestParam MultipartFile file)throws java.io.IOException{
        var r=admin(pid,a);var p=r.p();
        require(!"Declined".equals(state(p).get("status")),FORBIDDEN);
        require(!yes(doc(p,"authority_award"),"verified"),CONFLICT);
        require(!number.isBlank()&&number.length()<=120&&Set.of("Certified","Silver","Gold","Platinum").contains(level)&&file.getSize()<=8388608,UNPROCESSABLE_ENTITY);
        byte[] bytes=file.getBytes();
        ProjectFiles.inspect(".pdf",bytes);
        int end=Math.min(bytes.length,2048);
        require(new String(bytes,bytes.length-end,end,java.nio.charset.StandardCharsets.ISO_8859_1).contains("%%EOF"),UNPROCESSABLE_ENTITY);
        String id=uid();
        var award=new Document("id",id).append("number",number.strip()).append("level",level).append("uploaded_by",a.id()).append("uploaded_at",now()).append("verified",false);
        var fileId=bucket().uploadFromStream(id,new java.io.ByteArrayInputStream(bytes),new com.mongodb.client.gridfs.model.GridFSUploadOptions().metadata(new Document("project",pid)));
        try{r.change(new Document("authority_award",award),r.log("Authority PDF uploaded").append("award",id));}
        catch(ResponseStatusException ex){bucket().delete(fileId);throw ex;}
        return award;
    }
    private byte[] bytes(String pid,Document award){
        var file=bucket().find(and(eq("filename",award.get("id")),eq("metadata.project",pid))).first();
        require(file!=null&&file.getLength()<=8388608,NOT_FOUND);
        var out=new java.io.ByteArrayOutputStream();
        bucket().downloadToStream(file.getObjectId(),out);return out.toByteArray();
    }
    @GetMapping("/collaboration/{pid}/award/pdf")
    ResponseEntity<byte[]> pdf(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        var r=Room.open(store,pid,a);var award=doc(r.p(),"authority_award");
        require(!award.isEmpty()&&(r.role().equals("admin")||r.owner()&&yes(award,"verified")),NOT_FOUND);
        return ResponseEntity.ok().header("Content-Type","application/pdf").header("Content-Security-Policy","sandbox")
                .header("Content-Disposition","inline; filename=IGBC-certificate.pdf").body(bytes(pid,award));
    }
    private static boolean recent(String at){
        try{return Instant.parse(at).isAfter(Instant.now().minus(Duration.ofMinutes(10)));}
        catch(DateTimeException|NullPointerException unknown){return false;}
    }
    @PostMapping("/collaboration/{pid}/award/{aid}/publish")
    Document publish(@PathVariable String pid,@PathVariable String aid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var r=admin(pid,a);var p=r.p();var award=doc(p,"authority_award");
        require(yes(b,"verified_against_authority"),UNPROCESSABLE_ENTITY);
        require(!"Declined".equals(state(p).get("status"))&&aid.equals(award.get("id"))&&text(b,"number",1,120).equals(award.get("number")),FORBIDDEN,
                "Check administrator rights and certificate reference.");
        // A delivery that failed, or that stopped half way more than ten minutes ago, may be repeated.
        require(!"sent".equals(award.get("delivery"))&&!("sending".equals(award.get("delivery"))&&recent(award.getString("verified_at"))),CONFLICT,
                "Delivery already queued or completed.");
        var owner=store.users.find(and(eq("id",p.get("client_id")),eq("active",true),eq("email_verified",true))).first();
        require(owner!=null,CONFLICT,"Verified recipient required.");
        var pdf=bytes(pid,award);
        var verified=new Document(award).append("verified",true).append("verified_by",a.id()).append("verified_at",now()).append("delivery","sending");
        r.change(new Document("authority_award",verified),r.log("Administrator verified award").append("award",aid));
        String text="Congratulations! Your official IGBC certificate is attached. A copy is available in your project.";
        String result=store.letters.now(owner.getString("email"),"Your IGBC certificate is available",Letters.message(text),
                List.of(new Mailer.Attachment("IGBC-certificate.pdf","application/pdf",pdf)))?"sent":"failed";
        store.projects.updateOne(and(eq("id",pid),eq("authority_award.id",aid)),new Document("$set",new Document("authority_award.delivery",result)));
        // A repeated delivery does not announce the same certificate again.
        if(!yes(award,"verified"))store.roomNotice(p.getString("client_id"),"Official certificate available","/portal/projects/"+pid);
        return new Document("delivery",result);
    }
}

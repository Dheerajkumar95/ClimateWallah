package com.climatewallah.payments;

import java.io.IOException;
import java.util.*;
import com.climatewallah.platform.web.Letters;
import com.climatewallah.platform.web.PagePreview;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static com.climatewallah.payments.Billing.*;
import static org.springframework.http.HttpStatus.*;

/**
 * Corrects the role of a person who registered as reviewer instead of auditor, or the other way round. The account keeps its
 * email, because one email holds one role. The steps: the person asks, an administrator checks, a Super Admin decides and the
 * person agrees. Only the last step changes the account.
 */
@RestController
@Profile("payments-preview")
@RequestMapping("/api")
final class RoleChange extends Secured {
    static final String ROWS="professional_role_changes";
    private static final Map<String,String> NAMES=Map.of("reviewer","Reviewer","auditor","Auditor");
    private static final List<String> WRITABLE=List.of("draft","changes_requested"),WAITING=List.of("requested","checked");
    private static final Set<String> PROJECTS=Set.of("Commercial","Residential","Hotel","Hospital");
    private static final int FILES=5;

    private final Professionals files;
    private final MongoCollection<Document> rows;

    RoleChange(Billing b,Professionals files) {
        super(b);
        this.files=files;
        rows=b.db.getCollection(ROWS);
        com.climatewallah.platform.web.Indexes.unique(rows,new Document("id",1),null);
        com.climatewallah.platform.web.Indexes.unique(rows,new Document("user_id",1),eq("open",true));
        rows.createIndex(new Document("user_id",1).append("created_at",-1));
        rows.createIndex(new Document("status",1).append("submitted_at",-1));
    }

    private static String other(String role) { return role.equals("reviewer")?"auditor":"reviewer"; }

    /** Work that still needs this person in the present role. */
    private long active(String user,String role) {
        boolean energy=role.equals("auditor");
        return b.projects(energy).countDocuments(and(eq(role+"_id",user),nin("status",energy?List.of("completed","deleted"):List.of("certified","rejected","deleted"))));
    }
    private void idle(String user,String role) {
        check(b.users.countDocuments(and(eq("id",user),eq(role+"_status","suspended")))==0,CONFLICT,"A suspended account cannot change its role.");
        long open=active(user,role);
        check(open==0,CONFLICT,open==1?"One assigned project is still open. It must be completed or reassigned first."
                :open+" assigned projects are still open. They must be completed or reassigned first.");
    }

    static String agreement(String from,String to) {
        String a=NAMES.get(from),z=NAMES.get(to);
        return "I asked for this change. My account changes from "+a+" to "+z+". I no longer receive "+a.toLowerCase(Locale.ROOT)+" work and my "+a.toLowerCase(Locale.ROOT)
                +" ID is replaced by a new ID. My verification is checked again for the new role. This email address can hold only one role, and changing back needs a new request.";
    }

    private static List<Document> attached(Document row) { return row.getList("files",Document.class,List.of()); }

    private Document view(Document row,boolean admin) {
        var out=pick(row,"id from to status reason details comment recommendation created_at submitted_at checked_at decided_at completed_at agreement version");
        out.append("files",attached(row).stream().map(f -> pick(f,"id original_name content_type size uploaded_at")).toList())
                .append("agreement_text",agreement(row.getString("from"),row.getString("to")));
        var history=row.getList("history",Document.class,List.of());
        if (admin) return out.append("history",Kyc.people(b,history));
        // The advice of the first administrator is for the Super Admin.
        out.remove("recommendation");
        return out.append("history",history.stream().map(h -> h.get("action").equals("checked")?pick(h,"at action"):pick(h,"at action comment")).toList());
    }

    private Document open(String user) { return rows.find(and(eq("user_id",user),eq("open",true))).first(); }

    private Document state(Document user) {
        String id=user.getString("id"),role=user.getString("role");
        var past=new ArrayList<Document>();
        for (var row:rows.find(and(eq("user_id",id),eq("open",false))).sort(new Document("created_at",-1)).limit(20)) past.add(view(row,false));
        var row=open(id);
        return new Document("role",role).append("target",other(role)).append("public_id",user.get("public_id")).append("active_work",active(id,role))
                .append("known",pick(user,"qualification credential specialization experience_years specialisation rating_systems project_types"))
                .append("request",row==null?null:view(row,false)).append("past",past);
    }

    private Document person(Actor a) {
        a.only("reviewer","auditor");
        a.external();
        return b.person(a);
    }

    @GetMapping("/professional/role-change")
    Document mine(@RequestAttribute("actor") Actor a) {
        a.only("reviewer","auditor");
        return state(b.person(a));
    }

    private static List<String> list(Document data,String key) {
        check(data.get(key) instanceof List<?> all && !all.isEmpty() && all.size()<=50 && all.stream().allMatch(v -> v instanceof String s && !s.isBlank() && s.length()<=100),
                BAD_REQUEST,"Choose at least one option.");
        return ((List<?>)data.get(key)).stream().map(Object::toString).distinct().toList();
    }

    /** What the registration of the other role asks for. Without these values the person could not receive work. */
    private Document details(Document data,String role) {
        if (role.equals("auditor")) return new Document("qualification",str(data,"qualification",2,500)).append("credential",str(data,"credential",2,150))
                .append("specialization",str(data,"specialization",2,150));
        var codes=list(data,"rating_systems").stream().map(c -> c.toUpperCase(Locale.ROOT)).toList();
        check(b.cert.getCollection("certification_types").distinct("code",and(eq("active",true),in("code",codes)),String.class).into(new ArrayList<>()).size()==codes.size(),
                BAD_REQUEST,"Select only active certification systems.");
        var types=list(data,"project_types");
        check(PROJECTS.containsAll(types),UNPROCESSABLE_ENTITY);
        return new Document("experience_years",(int)integer(data,"experience_years",0,80)).append("specialisation",str(data,"specialisation",0,500))
                .append("rating_systems",codes).append("project_types",types);
    }

    private Bson guard(Document row) { return and(eq("_id",row.get("_id")),eq("status",row.get("status")),eq("version",row.get("version"))); }

    private Document change(Document row,Bson... changes) {
        var all=new ArrayList<>(List.of(changes));
        all.add(inc("version",1));
        all.add(set("updated_at",now()));
        var saved=rows.findOneAndUpdate(guard(row),combine(all),new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        check(saved!=null,CONFLICT,"This request changed in the meantime. Open it again.");
        return saved;
    }

    private Document writable(String user) {
        var row=found(open(user));
        check(WRITABLE.contains(row.getString("status")),CONFLICT,"Your request was already sent and cannot be changed now.");
        return row;
    }

    @PutMapping("/professional/role-change")
    synchronized Document save(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var user=person(a);
        String reason=str(data,"reason",10,2000),from=a.role(),to=other(from);
        check(!Kyc.aadhaar(reason),BAD_REQUEST,"Do not enter an Aadhaar number here.");
        var details=details(Kyc.part(data,"details"),to);
        idle(a.id(),from);
        var row=open(a.id());
        if (row==null) {
            String at=now();
            rows.insertOne(new Document("id",uid()).append("user_id",a.id()).append("open",true).append("from",from).append("to",to).append("status","draft")
                    .append("reason",reason).append("details",details).append("files",List.of()).append("history",List.of()).append("version",1)
                    .append("created_at",at).append("updated_at",at));
        } else change(writable(a.id()),set("reason",reason),set("details",details));
        return state(user);
    }

    @PostMapping("/professional/role-change/files")
    synchronized Document attach(@RequestAttribute("actor") Actor a,@RequestParam MultipartFile file) throws IOException {
        var user=person(a);
        var row=writable(a.id());
        check(attached(row).size()<FILES,CONFLICT,"You can attach up to five files.");
        check(!Kyc.aadhaar(Objects.toString(file.getOriginalFilename(),"")),BAD_REQUEST,"The file name contains an Aadhaar number. Rename the file first.");
        Kyc.readable(file,true);
        var saved=files.file(file,a.id(),"role_change").append("reviewer_id",a.id());
        try { change(row,push("files",saved)); }
        catch (RuntimeException failed) { files.erase(saved); throw failed; }
        return state(user);
    }

    private static Document file(Document row,String id) { return found(attached(row).stream().filter(f -> f.get("id").equals(id)).findFirst().orElse(null)); }

    @DeleteMapping("/professional/role-change/files/{id}")
    synchronized Document detach(@RequestAttribute("actor") Actor a,@PathVariable String id) {
        var user=person(a);
        var row=writable(a.id());
        var old=file(row,id);
        change(row,pull("files",new Document("id",id)));
        files.erase(old);
        return state(user);
    }

    @GetMapping("/professional/role-change/files/{id}")
    ResponseEntity<byte[]> own(@RequestAttribute("actor") Actor a,@PathVariable String id) {
        a.only("reviewer","auditor");
        return files.download(file(found(rows.find(and(eq("user_id",a.id()),eq("files.id",id))).first()),id));
    }

    @PostMapping("/professional/role-change/submit")
    synchronized Document submit(@RequestAttribute("actor") Actor a) {
        var user=person(a);
        var row=writable(a.id());
        idle(a.id(),a.role());
        String at=now();
        change(row,set("status","requested"),set("submitted_at",at),set("comment",""),unset("recommendation"),unset("checked_at"),push("history",Kyc.entry(a,"requested",row.getString("reason"))));
        Kyc.tell(b,"role-"+row.get("id")+"-"+at,"Role change waiting for a check",user.get("name")+" · "+NAMES.get(row.getString("from"))+" to "+NAMES.get(row.getString("to")));
        return state(user);
    }

    @PostMapping("/professional/role-change/withdraw")
    synchronized Document withdraw(@RequestAttribute("actor") Actor a) {
        var user=person(a);
        var row=found(open(a.id()));
        change(row,set("status","withdrawn"),set("open",false),push("history",Kyc.entry(a,"withdrawn","")));
        return state(user);
    }

    private String nextId(String role) {
        if (role.equals("auditor")) return "AUD-"+uid().replace("-","").substring(0,10).toUpperCase(Locale.ROOT);
        var counters=b.identity.getCollection("counters");
        var key=eq("_id","public_id:reviewer");
        if (counters.find(key).first()==null) {
            long highest=0;
            for (var user:b.users.find(regex("public_id","^REV-[0-9]{6,12}$")).projection(projection("public_id"))) highest=Math.max(highest,Long.parseLong(user.getString("public_id").substring(4)));
            counters.updateOne(key,max("seq",highest),new UpdateOptions().upsert(true));
        }
        var next=counters.findOneAndUpdate(key,inc("seq",1),new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return String.format(Locale.ROOT,"REV-%06d",number(next,"seq",1));
    }

    /** Runs again without harm when the service stopped between two writes. */
    @PostMapping("/professional/role-change/agree")
    synchronized Document agree(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        var user=person(a);
        var row=found(open(a.id()));
        check(row.get("status").equals("approved"),CONFLICT,"The Super Admin has not approved this change.");
        check(yes(data,"agree"),BAD_REQUEST,"Accept the declaration to continue.");
        String from=row.getString("from"),to=row.getString("to"),at=now(),number=user.getString("public_id");
        if (a.role().equals(from)) {
            idle(a.id(),from);
            var account=new Document(doc(row,"details")).append("role",to).append("public_id",nextId(to)).append(to+"_status",to.equals("reviewer")?"pending_documents":"pending")
                    .append("requires_subscription",true).append("updated_at",at);
            if (to.equals("reviewer")) account.append("max_workload",5);
            else account.append("registration_source","self");
            number=account.getString("public_id");
            var done=b.users.updateOne(and(eq("id",a.id()),eq("role",from)),combine(new Document("$set",account),unset(from+"_status"),unset("kyc_verified_at"),
                    push("role_history",new Document("request_id",row.get("id")).append("from",from).append("to",to).append("at",at)
                            .append("old_id",user.get("public_id")).append("new_id",number))));
            check(done.getMatchedCount()==1,CONFLICT);
        }
        String words="Your role is now "+NAMES.get(to)+". Check your verification form and send it again.";
        Kyc.restart(b,a.id(),to,words,Kyc.entry(a,"role_changed",NAMES.get(from)+" to "+NAMES.get(to)));
        change(row,set("status","completed"),set("open",false),set("completed_at",at),set("new_id",number),
                set("agreement",new Document("text",agreement(from,to)).append("at",at)),push("history",Kyc.entry(a,"agreed","")));
        b.log(a,"role_changed","professional",a.id(),"Role changed: "+NAMES.get(from)+" to "+NAMES.get(to),new Document("request_id",row.get("id")).append("from",from).append("to",to));
        b.notify(a.id(),"role-"+row.get("id")+"-done","Your role has changed",words,"success");
        Kyc.tell(b,"role-"+row.get("id")+"-done","Role change completed",user.get("name")+" · "+NAMES.get(from)+" to "+NAMES.get(to));
        mail(a.id(),to,"Your role has changed",words,"/portal/login");
        // The sign-in belongs to the old role.
        b.identity.getCollection("auth_sessions").deleteMany(eq("uid",a.id()));
        return new Document("role",to).append("public_id",number).append("message",words);
    }

    private void mail(String user,String role,String subject,String words,String path) {
        String link=b.letters.mailer().site()+path;
        b.letters.post("role-"+uid(),user,"ClimateWallah: "+subject,new Letters.Body(words+"\n\n"+link,Kyc.html(words)+"<p><a href='"+link+"'>"+link+"</a></p>"),true);
    }

    private Document sent(String id) { return found(rows.find(and(eq("id",id),exists("submitted_at"))).first()); }

    private Document report(Document row,boolean full) {
        var user=found(b.users.find(eq("id",row.get("user_id"))).first());
        var form=b.db.getCollection("professional_kyc").find(eq("_id",user.get("id"))).projection(new Document("status",1)).first();
        boolean moved=!row.get("from").equals(user.get("role"));
        return view(row,true).append("person",pick(user,"id name email public_id role").append("account_status",user.get(user.get("role")+"_status")).append("role_history",user.get("role_history",List.of())))
                .append("current",pick(user,"qualification credential specialization experience_years specialisation rating_systems project_types"))
                .append("kyc_status",form==null?null:form.get("status")).append("active_work",moved?0:active(user.getString("id"),row.getString("from"))).append("can_decide",full);
    }

    @GetMapping("/admin/portal/professional-role-changes")
    List<Document> list(@RequestAttribute("actor") Actor a) {
        a.admin();
        var found=rows.find(exists("submitted_at")).projection(projection("id user_id from to status submitted_at decided_at completed_at")).sort(new Document("submitted_at",-1)).limit(1000).into(new ArrayList<>());
        var people=new HashMap<Object,Document>();
        for (var user:b.users.find(in("id",found.stream().map(r -> r.getString("user_id")).toList())).projection(projection("id name email public_id"))) people.put(user.get("id"),user);
        for (var row:found) row.append("person",people.getOrDefault(row.remove("user_id"),new Document()));
        return found;
    }

    @GetMapping("/admin/portal/professional-role-changes/{id}")
    Document one(@RequestAttribute("actor") Actor a,@PathVariable String id) { a.admin(); return report(sent(id),!a.delegated()); }

    @GetMapping("/admin/portal/professional-role-changes/{id}/files/{file_id}")
    ResponseEntity<byte[]> paper(@RequestAttribute("actor") Actor a,@PathVariable String id,@PathVariable String file_id) { a.admin(); return files.download(file(sent(id),file_id)); }

    @GetMapping("/admin/portal/professional-role-changes/{id}/files/{file_id}/picture")
    Document picture(@RequestAttribute("actor") Actor a,@PathVariable String id,@PathVariable String file_id,@RequestParam(defaultValue="1") int page) {
        a.admin();
        var file=file(sent(id),file_id);
        return PagePreview.render(files.download(file).getBody(),file.getString("original_name"),page);
    }

    private static void fresh(Document row,Document data,Collection<String> states) {
        check(states.contains(row.getString("status")) && number(data,"version",-1)==number(row,"version",0),CONFLICT,"This request changed in the meantime. Open it again.");
    }

    /** The first look. It advises the Super Admin and changes nothing for the person. */
    @PostMapping("/admin/portal/professional-role-changes/{id}/check")
    synchronized Document look(@RequestAttribute("actor") Actor a,@PathVariable String id,@RequestBody Document data) {
        a.admin();
        var row=sent(id);
        fresh(row,data,WAITING);
        String comment=str(data,"comment",3,2000);
        check(data.get("recommend") instanceof Boolean,UNPROCESSABLE_ENTITY);
        boolean yes=yes(data,"recommend");
        var saved=change(row,set("status","checked"),set("recommendation",new Document("approve",yes).append("comment",comment)),set("checked_at",now()),
                push("history",Kyc.entry(a,"checked",(yes?"Recommended. ":"Not recommended. ")+comment)));
        b.log(a,"role_change_checked","professional",row.getString("user_id"),"Role change checked",new Document("request_id",id).append("recommend",yes));
        for (var admin:b.identity.getCollection("admins").find(and(ne("active",false),ne("delegated",true))).projection(new Document("id",1)).limit(100))
            if (admin.get("id") instanceof String to && !to.equals(a.id())) b.notify(to,"role-"+id+"-checked-"+saved.get("version")+"-"+to,"Role change waiting for your decision",yes?"Recommended":"Not recommended","info");
        return report(saved,!a.delegated());
    }

    @PostMapping("/admin/portal/professional-role-changes/{id}/decision")
    synchronized Document decide(@RequestAttribute("actor") Actor a,@PathVariable String id,@RequestBody Document data) {
        a.admin();
        check(!a.delegated(),FORBIDDEN,"Only a Super Admin can decide on a role change.");
        var row=sent(id);
        String action=str(data,"decision",1,30),comment=str(data,"comment",0,2000);
        check(Set.of("approved","rejected","changes_requested").contains(action),UNPROCESSABLE_ENTITY);
        // An approval can still be taken back until the person agrees.
        fresh(row,data,action.equals("rejected")?List.of("requested","checked","approved"):WAITING);
        check(action.equals("approved") || comment.length()>=3,BAD_REQUEST,"Write a reason for the applicant.");
        if (action.equals("approved")) idle(row.getString("user_id"),row.getString("from"));
        var saved=change(row,set("status",action),set("comment",comment),set("decided_at",now()),set("open",!action.equals("rejected")),push("history",Kyc.entry(a,action,comment)));
        b.log(a,"role_change_"+action,"professional",row.getString("user_id"),"Role change "+action.replace('_',' '),new Document("request_id",id).append("comment",comment));
        String words=switch (action) {
            case "approved" -> "Your role change is approved. Read the declaration and agree to finish it.";
            case "rejected" -> "Your role change was not accepted.";
            default -> "Please correct your role change request and send it again.";
        };
        if (!comment.isEmpty()) words+=" "+comment;
        b.notify(row.getString("user_id"),"role-"+id+"-"+saved.get("version"),"Role change update",words,switch (action) {case "approved" -> "success";case "rejected" -> "error";default -> "warning";});
        mail(row.getString("user_id"),row.getString("from"),"Role change update",words,"/"+row.get("from")+"/role-change");
        return report(saved,true);
    }
}

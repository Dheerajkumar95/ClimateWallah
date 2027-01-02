package com.climatewallah.certification;

import java.util.*;
import com.climatewallah.platform.web.Letters;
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
final class ProjectAdmin {
    private final ProjectStore store;
    ProjectAdmin(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private static final List<String> ACTIVE=List.of("draft","assigned","under_review","changes_requested");
    private static final List<String> DONE=List.of("forwarded","certified","rejected");
    private static final String PROFILE="id name email phone city state public_id organization reviewer_status active email_verified available project_types rating_systems specialisation specialization qualification experience experience_years role address bio designation registration_source reviewer_admin_comment reviewed_at reviewed_by approved_at guidelines_accepted_at last_login_at max_workload requires_subscription created_at updated_at is_demo demo_batch_id";
    private static long num(Document row,String key,long fallback) {
        return row.get(key) instanceof Number n?n.longValue():fallback;
    }
    private static boolean needsPlan(Document u,Document policy) {
        return yes(policy,"paid_mode") && !yes(u,"is_demo") && yes(u,"requires_subscription")
                && num(policy,"reviewer_monthly_plan_paise",29900)>0;
    }
    private static Document subscription(Document u,Document policy) {
        if (!needsPlan(u,policy)) return new Document("active",true).append("status","active").append("grandfathered",true)
                .append("ends_at",null).append("days_remaining",null);
        var sub=doc(u,"subscription");
        var state=pick(sub,"starts_at").append("ends_at",sub.get("ends_at"));
        try {
            long seconds=java.time.Duration.between(java.time.Instant.now(),java.time.Instant.parse(sub.getString("ends_at"))).getSeconds();
            boolean active=seconds>0 && "active".equals(sub.get("status"));
            return state.append("active",active).append("status",active?"active":"expired").append("days_remaining",Math.max(0,(seconds+86399)/86400));
        } catch(java.time.DateTimeException|NullPointerException ex) {
            return state.append("active",false).append("status","not_started").append("days_remaining",0);
        }
    }
    private Document reviewer(Document u,Document settings,long active,long done) {
        var sub=subscription(u,settings);
        boolean approved="approved".equals(u.getOrDefault("reviewer_status","approved"));
        boolean eligible=approved && yes(sub,"active");
        long max=num(u,"max_workload",5);
        return pick(u,PROFILE).append("active_assignments",active).append("completed_reviews",done).append("max_workload",max)
                .append("subscription_state",sub).append("eligible",eligible)
                .append("eligibility_reason",!approved?"Reviewer KYC is not approved.":eligible?null:"Reviewer plan is inactive or expired.")
                .append("available",eligible && !Boolean.FALSE.equals(u.get("available")) && active<max);
    }
    private long activeCount(String id) {
        return store.projects.countDocuments(and(eq("reviewer_id",id),in("status",ACTIVE)));
    }
    private Document account(String id,String role) {
        var user=store.users.find(and(eq("id",id),eq("role",role))).first();
        require(user!=null,NOT_FOUND,role.equals("client")?"Client not found":"Reviewer not found");
        return user;
    }
    private List<Document> directory(String role) {
        boolean reviewers=role.equals("reviewer");
        var policy=reviewers?store.policy():new Document();
        var query=new Document("role",role);
        if (reviewers) query.append("active",new Document("$ne",false));
        var fields=new Document("_id",0).append("subscription.status",1).append("subscription.ends_at",1);
        for (String key:PROFILE.split(" ")) fields.put(key,1);
        var users=store.users.find(query).projection(fields).sort(new Document("created_at",-1)).limit(1000).into(new ArrayList<>());
        var ids=users.stream().map(u->u.getString("id")).toList();
        var counts=new HashMap<String,long[]>();
        String id=role+"_id";
        store.projects.aggregate(List.of(new Document("$match",new Document(id,new Document("$in",ids)).append("status",new Document("$ne","deleted"))),
                new Document("$group",new Document("_id",new Document("person","$"+id).append("status","$status")).append("n",new Document("$sum",1)))))
                .forEach(r->{
                    var group=doc(r,"_id");
                    var totals=counts.computeIfAbsent(group.getString("person"),k->new long[3]);
                    long n=num(r,"n",0);
                    totals[0]+=n;
                    if (ACTIVE.contains(group.get("status"))) totals[1]+=n;
                    if (DONE.contains(group.get("status"))) totals[2]+=n;
                });
        // The existing page filters on these lists, so absent values stay explicit.
        if (reviewers) users.forEach(u->{
            for (String key:List.of("project_types","rating_systems")) u.putIfAbsent(key,List.of());
            u.putIfAbsent("specialisation",null);
        });
        return users.stream().map(u->{
            var totals=counts.getOrDefault(u.getString("id"),new long[3]);
            return reviewers?reviewer(u,policy,totals[1],totals[2]):pick(u,PROFILE).append("project_count",totals[0]);
        }).toList();
    }
    @GetMapping("/admin/portal/clients")
    List<Document> clients(@RequestAttribute("actor") Actor a) { a.only("admin"); return directory("client"); }
    @GetMapping("/admin/portal/reviewers")
    List<Document> reviewers(@RequestAttribute("actor") Actor a) { a.only("admin"); return directory("reviewer"); }
    @GetMapping("/admin/portal/certification-projects/assignment/options")
    List<Document> options(@RequestAttribute("actor") Actor a) {
        return reviewers(a).stream().map(u->{
            var row=new Document();
            for (String key:"id name is_demo demo_batch_id specialisation project_types active_assignments max_workload available eligibility_reason".split(" "))
                row.put(key,u.get(key));
            return row;
        }).toList();
    }
    private Document profile(String id,String role) {
        var user=account(id,role);
        boolean rev=role.equals("reviewer");
        var counts=new Document();
        if (!rev) for (String state:"draft submitted assigned under_review changes_requested forwarded certified rejected".split(" ")) counts.put(state,0L);
        var projects=new ArrayList<Document>();
        String other=rev?"client":"reviewer";
        var ids=new HashSet<String>();
        store.projects.find(and(eq(role+"_id",id),ne("status","deleted"))).sort(new Document(rev?"updated_at":"created_at",-1)).limit(1000).batchSize(ClientProjects.BATCH)
                .projection(new Document("evidence",0).append("snapshots",0).append("score_history",0).append("room_history",0))
                .forEach(p->{
                    String status=p.getString("status");
                    counts.put(status,num(counts,status,0)+1);
                    var row=ClientProjects.summary(p);
                    if (p.get(other+"_id") instanceof String target) { ids.add(target); row.put("party",target); }
                    projects.add(row);
                });
        var people=new HashMap<String,Document>();
        store.users.find(in("id",ids)).projection(new Document("id",1).append("name",1).append("email",1))
                .forEach(u->people.put(u.getString("id"),pick(u,"name email")));
        projects.forEach(p->p.put(other,people.get(p.remove("party"))));
        var out=rev?reviewer(user,store.policy(),ACTIVE.stream().mapToLong(k->num(counts,k,0)).sum(),
                DONE.stream().mapToLong(k->num(counts,k,0)).sum()):pick(user,PROFILE);
        if (rev) {
            out.put("documents",store.pay.getCollection("reviewer_documents").find(eq("reviewer_id",id))
                    .projection(new Document("_id",0).append("key",0)).sort(new Document("uploaded_at",-1)).limit(100).into(new ArrayList<>()));
            out.put("earnings",store.pay.getCollection("reviewer_earnings").find(eq("reviewer_id",id))
                    .projection(new Document("_id",0)).sort(new Document("created_at",-1)).limit(500).into(new ArrayList<>()));
        }
        return out.append("projects",projects).append("project_count",projects.size()).append("status_counts",counts);
    }
    @GetMapping("/admin/portal/clients/{client_id}")
    Document client(@PathVariable String client_id,@RequestAttribute("actor") Actor a) { a.only("admin"); return profile(client_id,"client"); }
    @GetMapping("/admin/portal/reviewers/{reviewer_id}")
    Document person(@PathVariable String reviewer_id,@RequestAttribute("actor") Actor a) { a.only("admin"); return profile(reviewer_id,"reviewer"); }

    private static String hash(Document b,String key) {
        String pwd=text(b,key,8,72);
        require(pwd.equals(b.get(key)) && pwd.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72 &&
                pwd.matches(".*[A-Z].*") && pwd.matches(".*[a-z].*") && pwd.matches(".*[0-9].*"),UNPROCESSABLE_ENTITY);
        return new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode(pwd);
    }
    private String nextId() {
        var counters=store.identity.getCollection("counters");
        var filter=eq("_id","public_id:reviewer");
        if (counters.find(filter).first()==null) {
            long highest=0;
            for(var user:store.users.find(regex("public_id","^REV-[0-9]{6,12}$")).projection(new Document("public_id",1)))
                highest=Math.max(highest,Long.parseLong(user.getString("public_id").substring(4)));
            counters.updateOne(filter,new Document("$max",new Document("seq",highest)),new com.mongodb.client.model.UpdateOptions().upsert(true));
        }
        var result=counters.findOneAndUpdate(filter,new Document("$inc",new Document("seq",1)));
        return String.format(Locale.ROOT,"REV-%06d",num(result,"seq",0)+1);
    }
    @PostMapping("/admin/portal/reviewers")
    synchronized Document create(@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        a.only("admin");
        String email=text(b,"email",5,254).toLowerCase(Locale.ROOT);
        require(email.matches("[^@\\s]+@[^@\\s]+[.][^@\\s]+"),UNPROCESSABLE_ENTITY);
        require(store.users.find(eq("email",email)).first()==null && store.identity.getCollection("admins").find(eq("email",email)).first()==null,CONFLICT);
        var row=new Document("name",text(b,"name",2,150)).append("email",email).append("password_hash",hash(b,"password"))
                .append("role","reviewer").append("id",uid()).append("public_id",nextId()).append("active",true)
                .append("email_verified",true).append("reviewer_status","approved").append("requires_subscription",true)
                .append("max_workload",Math.max(1,num(b,"max_workload",5))).append("created_at",now()).append("updated_at",now());
        for (String k:List.of("project_types","rating_systems")) {
            require(b.getOrDefault(k,List.of()) instanceof List<?> values && values.stream().allMatch(String.class::isInstance),UNPROCESSABLE_ENTITY);
            row.put(k,b.getOrDefault(k,List.of()));
        }
        if (b.get("specialisation")!=null) row.put("specialisation",text(b,"specialisation",0,500));
        try { store.users.insertOne(row); }
        catch (com.mongodb.MongoWriteException ex) {
            if (ex.getCode()==11000) throw new ResponseStatusException(CONFLICT);
            throw ex;
        }
        return pick(row,PROFILE+" role");
    }
    private void updateReviewer(String id,Document fields) {
        require(store.users.updateOne(and(eq("id",id),eq("role","reviewer"),ne("active",false)),
                new Document("$set",fields.append("updated_at",now()))).getMatchedCount()==1,NOT_FOUND);
        store.identity.getCollection("auth_sessions").deleteMany(eq("uid",id));
        store.identity.getCollection("pending_password_resets").deleteMany(eq("uid",id));
    }
    @PatchMapping("/admin/portal/reviewers/{reviewer_id}/password")
    Document password(@PathVariable String reviewer_id,@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        a.only("admin");
        require(Objects.equals(b.get("new_password"),b.get("confirm_password")),BAD_REQUEST);
        updateReviewer(reviewer_id,new Document("password_hash",hash(b,"new_password")).append("password_updated_at",now()));
        return new Document("message","Reviewer password updated successfully.");
    }
    @DeleteMapping("/admin/portal/reviewers/{reviewer_id}")
    synchronized Document remove(@PathVariable String reviewer_id,@RequestAttribute("actor") Actor a) {
        a.only("admin");
        require(activeCount(reviewer_id)==0,CONFLICT);
        updateReviewer(reviewer_id,new Document("active",false).append("deleted_by",a.id()).append("deleted_at",now()));
        return new Document("message","Reviewer deleted successfully.");
    }

    @PostMapping("/admin/portal/assign")
    synchronized Document assign(@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        a.only("admin");
        String id=text(b,"project_id",1,150),target=text(b,"reviewer_id",1,150);
        var p=store.load(id,a,"admin");
        boolean draft="draft".equals(p.get("status")),replace=p.get("reviewer_id")!=null;
        long revision=num(p,"assignment_version",0);
        var previous=p.get("reviewer_id");
        require(Objects.equals(p.get("reviewer_id"),b.get("previous_id"))
                && b.getOrDefault("assignment_version",0) instanceof Number v && v.doubleValue()==revision,CONFLICT,
                "The assignment changed. Refresh and select the professional again.");
        if (replace) require(yes(b,"confirmed") && !text(b,"reason",0,500).isEmpty(),UNPROCESSABLE_ENTITY,
                "Enter a reason and confirm the transfer of access.");
        require(!draft || yes(p,"draft_authorized"),CONFLICT,"Client authorization is required for draft assignments.");
        require(ACTIVE.contains(p.get("status")) || "submitted".equals(p.get("status")),CONFLICT,"Locked or completed work cannot be reassigned.");
        require(!target.equals(p.get("reviewer_id")),CONFLICT,"This reviewer is already assigned.");
        require(!draft || !yes(template(p),"under_configuration"),CONFLICT,"Checklist under configuration.");
        var u=account(target,"reviewer");
        var policy=store.policy();
        require(!Boolean.FALSE.equals(u.get("active")),CONFLICT,"Reviewer account is inactive.");
        require(!Boolean.FALSE.equals(u.get("available")),CONFLICT,"Reviewer is unavailable.");
        var candidate=reviewer(u,policy,activeCount(target),0);
        require(yes(candidate,"eligible"),CONFLICT,candidate.getString("eligibility_reason"));
        require(yes(candidate,"available"),CONFLICT,"Reviewer has reached the maximum active workload.");
        require(yes(p,"is_demo")==yes(u,"is_demo") && Objects.equals(p.get("demo_batch_id"),u.get("demo_batch_id")),FORBIDDEN);
        String status=replace?p.getString("status"):draft?"draft":"assigned";
        var assignment=new Document("assigned_at",now()).append("instructions",b.get("instructions")==null?null:text(b,"instructions",0,1000))
                .append("priority",b.containsKey("priority")?text(b,"priority",0,30):"normal").append("due_date",b.get("due_date"));
        var history=new Document("id",uid()).append("action",replace?"reassigned":"assigned").append("at",now()).append("by",a.name())
                .append("previous_reviewer_id",p.get("reviewer_id")).append("reviewer_id",target).append("reviewer_name",u.get("name"))
                .append("version",revision+1);
        String oldName=null;
        if (replace) {
            var prior=store.users.find(eq("id",previous)).projection(new Document("name",1)).first();
            oldName=prior==null?Objects.toString(previous):named(prior,Objects.toString(previous));
            history.append("before",p.get("assignment")).append("after",assignment).append("reason",text(b,"reason",1,500))
                    .append("admin_id",a.id()).append("status",status).append("previous_name",oldName).append("new_name",u.get("name"));
        } else history.append("due_date",assignment.get("due_date")).append("priority",assignment.get("priority"))
                .append("instructions",assignment.get("instructions"));
        var set=new Document("reviewer_id",target).append("assignment_version",revision+1).append("assignment",assignment)
                .append("status",status).append("assisted",draft && (!replace || p.get("expert_request")!=null)).append("draft_submit",false);
        if (draft) set.append("draft_professional",u.get("name")).append("draft_stage","In progress");
        long limit=num(policy,"reviewer_monthly_limit",0);
        String key=target+"-"+java.time.YearMonth.now(java.time.ZoneOffset.UTC);
        var plans=store.pay.getCollection("plan_usage");
        boolean reserved=false;
        if (yes(policy,"paid_mode") && !yes(u,"is_demo")) {
            plans.updateOne(eq("_id",key),new Document("$setOnInsert",new Document("projects",List.of())),new com.mongodb.client.model.UpdateOptions().upsert(true));
            var guard=limit<=0?eq("_id",key):and(eq("_id",key),or(eq("projects",id),exists("projects."+(limit-1),false)));
            var r=plans.updateOne(guard,new Document("$addToSet",new Document("projects",id)));
            require(r.getMatchedCount()==1,CONFLICT);
            reserved=r.getModifiedCount()==1;
        }
        try {
            store.save(p,set,new Document("assignment_history",history).append("timeline",event(p,a,replace?"Reviewer reassigned":"Reviewer Assigned",status,
                    replace?oldName+" → "+u.get("name"):u.get("name"))));
        } catch (ResponseStatusException ex) {
            if (reserved && store.projects.find(and(eq("id",id),eq("reviewer_id",target))).first()==null)
                plans.updateOne(eq("_id",key),new Document("$pull",new Document("projects",id)));
            throw ex;
        }
        store.db.getCollection("review_assignments").insertOne(new Document("id",history.get("id")).append("project_id",id)
                .append("reviewer_id",target).append("assigned_at",history.get("at")).append("assigned_by",a.id()));
        boolean delivered=true;
        if (replace) {
            String name=named(p,"Project");
            // The transfer is final at this point. A failed notice is reported and does not undo it.
            try {
                store.notice((String)previous,"Assignment ended",name+" · Your project access has ended.","info",null);
                store.notice(target,"Project reassigned to you",name+" · Review the existing work and handover.","info","/reviewer/projects/"+id);
                store.notice(p.getString("client_id"),"Reviewer changed",name+" · "+oldName+" → "+u.get("name"),"info","/portal/projects/"+id);
            } catch (com.mongodb.MongoException failure) { delivered=false; }
            store.audit(a,"reviewer_reassigned",id,"Reviewer changed",new Document("before",previous).append("after",target));
        } else {
            store.notice(target,"New project assignment","You have been assigned to "+named(p,"a certification project")
                    +". Due: "+(b.get("due_date")==null?"not specified":b.get("due_date"))+".","info",null);
            store.notice(p.getString("client_id"),"Reviewer assigned","A reviewer has been assigned to "+named(p,"your project")+".","success",null);
            // Drafts are prepared together in the application. A formal review also reaches both people by mail.
            if (!draft) {
                String letter="assigned-"+history.get("id");
                store.letters.post(letter+"-reviewer",target,"New ClimateWallah review assignment",Letters.message(
                        "You have been assigned to review {}. Due date: {}. Please sign in to begin the assessment.",
                        named(p,"a certification project"),b.get("due_date")==null || "".equals(b.get("due_date"))?"not specified":b.get("due_date")),true);
                store.letters.post(letter+"-client",p.getString("client_id"),"Reviewer assigned to your ClimateWallah project",Letters.message(
                        "A reviewer has been assigned to {}. You can track progress from your portal dashboard.",named(p,"your project")),true);
            }
            store.audit(a,"reviewer_assigned",id,"Reviewer assignment updated",new Document("reviewer_id",target)
                    .append("due_date",b.get("due_date")).append("priority",assignment.get("priority")));
        }
        var result=new Document("assigned",true).append("reassigned",replace);
        return replace?result.append("ok",true).append("notifications_sent",delivered).append("assignment_version",revision+1):result;
    }
    @PostMapping("/admin/portal/projects/{project_id}/unassign")
    Document unassign(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="0") long assignment_version) {
        var p=store.load(project_id,a,"admin");
        require(p.get("reviewer_id")!=null,CONFLICT,"No reviewer assigned.");
        require(List.of("submitted","assigned","under_review","changes_requested").contains(p.get("status")),CONFLICT,
                "A completed review cannot be reopened by unassigning its reviewer.");
        require(assignment_version==num(p,"assignment_version",0),CONFLICT,"Assignment changed. Refresh before removing.");
        String previous=p.getString("reviewer_id");
        var history=new Document("id",uid()).append("action","removed").append("reviewer_id",p.get("reviewer_id")).append("at",now()).append("by",a.name());
        store.save(p,new Document("reviewer_id",null).append("assignment",null).append("assisted",false).append("draft_submit",false)
                .append("status","submitted").append("assignment_version",assignment_version+1),
                new Document("assignment_history",history).append("timeline",event(p,a,"Reviewer Removed","submitted")));
        store.notice(previous,"Assignment removed","Your assignment for "+named(p,"a project")+" has been removed by Admin.","warning",null);
        store.notice(p.getString("client_id"),"Reviewer assignment updated","The reviewer assignment for "+named(p,"your project")+" is being updated.","warning",null);
        store.audit(a,"reviewer_unassigned",project_id,"Reviewer removed from project",new Document("previous_reviewer_id",previous));
        return new Document("unassigned",true);
    }
    private Document statuses() {
        var counts=new Document();
        store.projects.aggregate(List.of(new Document("$match",new Document("status",new Document("$ne","deleted"))),
                new Document("$group",new Document("_id","$status").append("n",new Document("$sum",1)))))
                .forEach(row->counts.put(Objects.toString(row.get("_id"),"draft"),num(row,"n",0)));
        return counts;
    }
    @GetMapping("/admin/portal/dashboard")
    Document dashboard(@RequestAttribute("actor") Actor a) {
        a.only("admin");
        var counts=statuses();
        var result=new Document("clients",store.users.countDocuments(eq("role","client")))
                .append("reviewers",store.users.countDocuments(eq("role","reviewer")))
                .append("projects",counts.keySet().stream().mapToLong(k->num(counts,k,0)).sum())
                .append("unassigned",store.projects.countDocuments(and(eq("reviewer_id",null),
                        or(in("status","submitted","changes_requested"),and(eq("status","draft"),eq("draft_authorized",true))))))
                .append("drafts",num(counts,"draft",0)).append("awaiting_admin",num(counts,"forwarded",0));
        for (String k:List.of("submitted","assigned","under_review","changes_requested","certified","rejected")) result.put(k,num(counts,k,0));
        var earnings=store.pay.getCollection("reviewer_earnings").aggregate(List.of(new Document("$match",new Document("status","approved")),
                new Document("$group",new Document("_id",null).append("total",new Document("$sum",new Document("$ifNull",List.of("$gross_paise","$base_paise"))))))).first();
        return result.append("approved_earnings_paise",earnings==null?0:num(earnings,"total",0))
                .append("pending_reviewer_applications",store.users.countDocuments(and(eq("role","reviewer"),in("reviewer_status","pending_documents","pending_review","changes_requested"))))
                .append("expired_reviewer_plans",store.users.countDocuments(and(eq("role","reviewer"),eq("requires_subscription",true),
                        or(lt("subscription.ends_at",now()),exists("subscription",false)))));
    }
    @GetMapping("/admin/portal/analytics")
    Document analytics(@RequestAttribute("actor") Actor a) {
        a.only("admin");
        var counts=statuses();
        long n=counts.keySet().stream().mapToLong(k->num(counts,k,0)).sum();
        var months=new TreeMap<String,Document>();
        long total=0,paid=0;
        for (var o:store.pay.getCollection("payment_orders").find(eq("status","paid"))
                .projection(new Document("amount_paise",1).append("paid_at",1).append("created_at",1)).limit(10000)) {
            String at=Objects.toString(o.get("paid_at"),Objects.toString(o.get("created_at"),""));
            String month=at.length()>=7?at.substring(0,7):"Unknown";
            var row=months.computeIfAbsent(month,k->new Document("month",k));
            long sum=num(o,"amount_paise",0);
            total+=sum;
            paid++;
            row.append("revenue_paise",num(row,"revenue_paise",0)+sum).append("payments",num(row,"payments",0)+1);
        }
        var days=new DoubleSummaryStatistics();
        for (var p:store.projects.find(and(exists("official_record.finalized_at",true),exists("submitted_at",true)))
                .projection(new Document("submitted_at",1).append("official_record.finalized_at",1)).limit(10000)) {
            try {
                days.accept(java.time.Duration.between(java.time.Instant.parse(p.getString("submitted_at")),
                        java.time.Instant.parse(doc(p,"official_record").getString("finalized_at"))).toSeconds()/86400d);
            } catch(java.time.DateTimeException|NullPointerException ignored) { }
        }
        return new Document("total_revenue_paise",total).append("paid_transactions",paid).append("status_counts",counts)
                .append("monthly_revenue",months.values().stream().skip(Math.max(0,months.size()-12)).toList())
                .append("average_turnaround_days",Math.round(days.getAverage()*10)/10d)
                .append("completion_rate",n==0?0:Math.round(1000d*(num(counts,"certified",0)+num(counts,"rejected",0))/n)/10d);
    }
}

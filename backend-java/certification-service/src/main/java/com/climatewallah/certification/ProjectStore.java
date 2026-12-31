package com.climatewallah.certification;

import com.climatewallah.platform.web.*;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.util.*;
import java.time.Instant;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;
import static com.climatewallah.certification.Checklist.*;

@Component
@Profile("project-preview")
final class ProjectStore implements AutoCloseable {
    final MongoDatabase db,pay,identity,views,energy;
    final MongoCollection<Document> projects,users;
    private final SessionClient sessions;
    final Letters letters;
    record Actor(String id,String role,String name,String batch) {
        void only(String... roles) { require(List.of(roles).contains(role),FORBIDDEN); }
    }
    ProjectStore(MongoDatabase db,MongoClient mongo,@Value("${cw.projects.identity-port:18081}") int port,
                 org.springframework.core.env.Environment env) {
        this.db=db;
        String suffix=db.getName().replaceFirst("^cw_cert_(stage|preview)_","");
        pay=mongo.getDatabase("cw_pay_preview_"+suffix);
        identity=mongo.getDatabase("cw_identity_preview_"+suffix);
        views=mongo.getDatabase("cw_views_preview_"+suffix);
        energy=mongo.getDatabase("cw_energy_preview_"+suffix);
        projects=db.getCollection("certification_projects");
        users=identity.getCollection("users");
        sessions=new SessionClient(port,SessionClient.Target.CERTIFICATION);
        letters=new Letters(new Mailer(env),db,users);
        if (db.getName().startsWith("cw_cert_preview_")) {
            projects.createIndex(new Document("id",1),new com.mongodb.client.model.IndexOptions().unique(true));
            projects.createIndex(new Document("reviewer_id",1).append("submitted_at",-1));
            projects.createIndex(new Document("client_id",1).append("created_at",-1));
            for(String field:List.of("created_at","updated_at"))projects.createIndex(new Document(field,1));
            projects.createIndex(new Document("status",1).append("updated_at",-1));
            for(var p:projects.find(exists("pending_review_earning.id")).projection(new Document("id",1).append("pending_review_earning",1)))
                ReviewEarnings.deliver(this,p);
            var messages=db.getCollection("room_messages");
            messages.createIndex(new Document("project",1).append("id",1),new com.mongodb.client.model.IndexOptions().unique(true));
            for(var key:List.of("created_at","changed_at")){
                messages.createIndex(new Document("project",1).append("kind",1).append(key,-1).append("id",-1));
                messages.createIndex(new Document("project",1).append(key,-1).append("id",-1));
            }
            com.climatewallah.platform.web.Indexes.unique(identity.getCollection("team_members"),new Document("id",1),null);
            db.getCollection("certification_files.files").createIndex(new Document("metadata.project_id",1).append("metadata.id",1));
            identity.getCollection("team_members").createIndex(new Document("owner",1).append("status",1).append("uid",1));
        }
    }
    void auth(HttpServletRequest req,HttpServletResponse resp) {
        resp.setHeader("Cache-Control","private, no-store");
        var user=sessions.authorize(req,resp);
        String role=user.path("role").asString(""),id=user.path("id").asString("");
        require(!id.isBlank() && Set.of("client","admin","reviewer").contains(role),FORBIDDEN);
        if (!Set.of("GET","HEAD").contains(req.getMethod())) require(db.getName().startsWith("cw_cert_preview_"),FORBIDDEN);
        req.setAttribute("actor",new Actor(id,role,user.path("name").asString(role),user.path("batch").asString("")));
    }
    @Override public void close() { letters.close(); }
    static String now() { return Instant.now().toString(); }
    static String uid() { return UUID.randomUUID().toString(); }
    static Document body(Map<String,Object> input) {
        return (Document)plain(input,0);
    }
    private static Object plain(Object input,int depth) {
        require(depth<=40,UNPROCESSABLE_ENTITY);
        if (input instanceof Map<?,?> map) {
            var clean=new Document();
            map.forEach((k,v)->{
                require(k instanceof String && !k.toString().startsWith("$") && k.toString().indexOf(0)<0,UNPROCESSABLE_ENTITY);
                clean.put((String)k,plain(v,depth+1));
            });
            return clean;
        }
        if (input instanceof List<?> list) return list.stream().map(v->plain(v,depth+1)).toList();
        return input;
    }
    Document load(String id,Actor actor,String... roles) {
        actor.only(roles);
        var filter=new Document("id",id).append("status",new Document("$ne","deleted"));
        if (!actor.role().equals("admin")) filter.append(actor.role()+"_id",actor.id());
        var p=projects.find(filter).first();
        require(p!=null,NOT_FOUND);
        return p;
    }
    Document policy() {
        var row=pay.getCollection("marketplace_settings").find(eq("id","billing")).first();
        require(row!=null && row.get("paid_mode") instanceof Boolean,SERVICE_UNAVAILABLE);
        return row;
    }
    static boolean free(Document p) {
        return yes(p,"complimentary_submission") || yes(doc(p,"expert_request"),"complimentary");
    }
    static void editable(Document p) {
        editable(p,"Project can no longer be edited.");
    }
    static void editable(Document p,String locked) {
        require(!yes(template(p),"under_configuration"),CONFLICT,"Checklist under configuration.");
        require(List.of("draft","changes_requested").contains(p.get("status")),CONFLICT,locked);
    }
    static Document event(Document p,Actor a,String title,String state) {
        return new Document("event",title).append("actor_id",a.id()).append("actor",a.name())
                .append("at",now()).append("from",p.get("status")).append("to",state);
    }
    static Document event(Document p,Actor a,String title,String state,Object note) {
        var row=event(p,a,title,state);
        return note==null || note.toString().isEmpty()?row:row.append("note",note);
    }
    void save(Document p,Document set,Document push) {
        var guard=new Document();
        for (var k:"_id status updated_at assignment_version reviewer_id client_id version draft_submit assisted review_payment".split(" "))
            guard.put(k,p.get(k));
        set.put("updated_at",now());
        var update=new Document("$set",set);
        if (!push.isEmpty()) update.append("$push",push);
        require(projects.updateOne(guard,update).getMatchedCount()==1,CONFLICT);
        p.putAll(set);
    }
    /** Sensitive decisions appear on the existing audit page, which the payment data owner serves. */
    void audit(Actor a,String action,String project,String summary,Document metadata) {
        var who=identity.getCollection("admins").find(eq("id",a.id())).projection(new Document("email",1)).first();
        pay.getCollection("audit_logs").insertOne(new Document("id",uid()).append("actor_id",a.id())
                .append("actor_email",who==null?null:who.get("email")).append("actor_role",a.role()).append("action",action)
                .append("entity_type","certification_project").append("entity_id",project).append("summary",summary)
                .append("metadata",metadata).append("created_at",now()));
    }
    void notifyUser(String id,String title,Document p) {
        notifyUser(id,title,p,null);
    }
    void notifyUser(String id,String title,Document p,String href) {
        notice(id,title,Objects.toString(p.get("name"),""),"info",href);
    }
    /** Room events link to the workspace, as in the existing application. */
    void roomNotice(String id,String title,String href) {
        notice(id,title,"Open the project workspace for details.","info",href);
    }
    void notice(String id,String title,String message,String level,String href) {
        if (id==null) return;
        String key=uid();
        var row=new Document("id",key).append("key",key).append("user_id",id).append("title",title).append("message",message)
                .append("read",false).append("level",level).append("created_at",now());
        if (href!=null) row.append("href",href);
        views.getCollection("notifications").insertOne(row);
    }
    static String named(Document p,String fallback) {
        String name=Objects.toString(p.get("name"),"");
        return name.isBlank()?fallback:name;
    }
}

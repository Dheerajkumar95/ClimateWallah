package com.climatewallah.insights;

import com.climatewallah.platform.web.SessionClient;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@Configuration(proxyBeanMethods=false)
@Profile("notification-preview")
class NotificationStore {
    @Bean(destroyMethod="close")
    MongoClient viewClient(@Value("${cw.views.uri}") String uri) { return com.climatewallah.platform.web.Mongo.open(uri); }

    @Bean
    MongoCollection<Document> notices(MongoClient client,@Value("${cw.views.database}") String name) {
        if (!name.matches("cw_views_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Preview only");
        var rows = client.getDatabase(name).getCollection("notifications");
        rows.createIndex(new Document("user_id",1).append("created_at",-1));
        rows.createIndex(new Document("user_id",1).append("read",1));
        rows.createIndex(new Document("user_id",1).append("id",1));
        return rows;
    }
}

@RestController
@Profile("notification-preview")
@RequestMapping("/api")
final class Notifications {
    private final MongoCollection<Document> rows;
    private final SessionClient sessions;
    private static final Map<String,String> ROOTS = Map.of("client","/portal","reviewer","/reviewer",
            "auditor","/auditor","admin","/admin");

    Notifications(MongoCollection<Document> rows,@Value("${cw.views.identity-port:18081}") int port) {
        this.rows = rows;
        sessions = new SessionClient(port,SessionClient.Target.NOTIFICATIONS);
    }

    record Actor(String id,String role,boolean delegated) {
        String require(String... allowed) {
            if (!List.of(allowed).contains(role)) throw new ResponseStatusException(FORBIDDEN);
            if (delegated) throw new ResponseStatusException(FORBIDDEN,"This action is outside your assigned permissions.");
            return id;
        }
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) {
        var data = sessions.authorize(request,response);
        var id = data.path("id");
        var role = data.path("role");
        if (!id.isString() || id.asString().isBlank() || !role.isString() || !ROOTS.containsKey(role.asString())
                || !data.path("delegated").isBoolean()) throw new ResponseStatusException(FORBIDDEN);
        request.setAttribute("actor",new Actor(id.asString(),role.asString(),data.path("delegated").asBoolean()));
    }

    private List<Document> list(String id,boolean unread,int limit) {
        var filter = eq("user_id",id);
        return rows.find(unread ? and(filter,ne("read",true)) : filter).projection(new Document("_id",0))
                .sort(new Document("created_at",-1)).limit(limit).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
    }

    static String href(Object value,String role) {
        String root = ROOTS.get(role);
        if (root==null || !(value instanceof String link) || link.chars().anyMatch(c -> c<32)) return null;
        String path = link.split("[?#]",2)[0];
        if (path.contains("\\") || path.contains("%") || Arrays.asList(path.split("/")).contains("..")) return null;
        return path.equals(root) || path.startsWith(root+"/") ? link : null;
    }

    private static String text(Document row,String field,String fallback) {
        return row.get(field) instanceof String s && !s.isEmpty() ? s : fallback;
    }

    static Document view(Document row,String role) {
        Object stamp = row.get("created_at");
        return new Document("id",row.get("id")).append("title",text(row,"title","Workspace update"))
                .append("message",text(row,"message","")).append("read",Boolean.TRUE.equals(row.get("read")))
                .append("level",text(row,"level","info")).append("created_at",stamp instanceof Date d ? d.toInstant().toString() : stamp)
                .append("href",href(text(row,"href",text(row,"link","")),role));
    }

    @GetMapping("/workspace/notifications")
    Map<String,Object> workspace(@RequestAttribute("actor") Actor actor,
            @RequestParam(defaultValue="false") boolean unread_only,@RequestParam(defaultValue="30") int limit) {
        if (limit<1 || limit>100) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var items = list(actor.id(),unread_only,limit).stream().map(row -> view(row,actor.role())).toList();
        return Map.of("items",items,"unread_count",rows.countDocuments(and(eq("user_id",actor.id()),ne("read",true))));
    }

    @PostMapping("/workspace/notifications/read-all")
    Map<String,Object> all(@RequestAttribute("actor") Actor actor) {
        var result = rows.updateMany(and(eq("user_id",actor.id()),ne("read",true)),readUpdate(true));
        return Map.of("ok",true,"updated",result.getModifiedCount());
    }

    private Document readUpdate(boolean stamp) {
        var fields = new Document("read",true);
        if (stamp) fields.append("read_at",Instant.now().toString());
        return new Document("$set",fields);
    }

    private boolean mark(String user,String id,boolean stamp) {
        return rows.updateOne(and(eq("user_id",user),eq("id",id)),readUpdate(stamp)).getMatchedCount()>0;
    }

    @PostMapping("/workspace/notifications/{notification_id}/read")
    Map<String,Boolean> read(@RequestAttribute("actor") Actor actor,@PathVariable String notification_id) {
        if (!mark(actor.id(),notification_id,true)) throw new ResponseStatusException(NOT_FOUND);
        return Map.of("ok",true);
    }

    @GetMapping("/client/notifications")
    List<Document> client(@RequestAttribute("actor") Actor actor) { return list(actor.require("client"),false,100); }

    @GetMapping("/reviewer/notifications")
    List<Document> reviewer(@RequestAttribute("actor") Actor actor) { return list(actor.require("reviewer","auditor"),false,100); }

    @GetMapping("/energy/auditor/notifications")
    List<Document> auditor(@RequestAttribute("actor") Actor actor) { return list(actor.require("auditor"),false,100); }

    @GetMapping("/admin/portal/notifications")
    List<Document> admin(@RequestAttribute("actor") Actor actor) { return list(actor.require("admin"),false,100); }

    @PostMapping("/client/notifications/{notification_id}/read")
    Map<String,Boolean> clientRead(@RequestAttribute("actor") Actor actor,@PathVariable String notification_id) {
        mark(actor.require("client"),notification_id,true);
        return Map.of("read",true);
    }

    @PostMapping("/reviewer/notifications/{notification_id}/read")
    Map<String,Boolean> reviewerRead(@RequestAttribute("actor") Actor actor,@PathVariable String notification_id) {
        mark(actor.require("reviewer","auditor"),notification_id,true);
        return Map.of("read",true);
    }

    @PostMapping("/energy/auditor/notifications/{id}/read")
    Map<String,Boolean> auditorRead(@RequestAttribute("actor") Actor actor,@PathVariable String id) {
        mark(actor.require("auditor"),id,false);
        return Map.of("ok",true);
    }
}

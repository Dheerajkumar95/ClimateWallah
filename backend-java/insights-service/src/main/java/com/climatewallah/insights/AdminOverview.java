package com.climatewallah.insights;

import com.climatewallah.platform.web.SessionClient;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

/** Permission-scoped admin metrics, ported from backend/app/services/admin_overview.py. Integer paise, IST windows. */
@RestController
@Profile("notification-preview")
@RequestMapping("/api/admin")
final class AdminOverview {
    static final List<String> PROJECTS=List.of("total","active","pending","completed");
    static final List<String> PEOPLE=List.of("client","reviewer","auditor");
    private static final ZoneOffset IST=ZoneOffset.ofHoursMinutes(5,30);
    private static final DateTimeFormatter SECONDS=DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx");
    private static final DateTimeFormatter MICROS=DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSxxx");
    private static final int LIMIT=8;
    private final SessionClient sessions;
    private final MongoDatabase cert,energy,pay,identity;

    record Admin(Set<String> modules,List<String> cards) {}
    private record Activity(List<Document> queue,List<Document> recent) {}

    AdminOverview(MongoClient client,@Value("${cw.views.database}") String name,
                  @Value("${cw.views.identity-port:18081}") int port) {
        if (!name.matches("cw_views_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Isolated preview required");
        cert=client.getDatabase(name.replace("cw_views_","cw_cert_"));
        energy=client.getDatabase(name.replace("cw_views_","cw_energy_"));
        pay=client.getDatabase(name.replace("cw_views_","cw_pay_"));
        identity=client.getDatabase(name.replace("cw_views_","cw_identity_"));
        sessions=new SessionClient(port,SessionClient.Target.OVERVIEW);
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) {
        var data=sessions.authorize(request,response);
        if (!data.path("id").isString() || !data.path("modules").isArray() || !data.path("cards").isArray())
            throw new ResponseStatusException(FORBIDDEN);
        var modules=new HashSet<String>();
        data.path("modules").forEach(item->modules.add(item.asString("")));
        var cards=new ArrayList<String>();
        data.path("cards").forEach(item->cards.add(item.asString("")));
        request.setAttribute("admin",new Admin(modules,cards));
    }

    @GetMapping("/overview")
    Document summary(@RequestAttribute("admin") Admin admin,@RequestParam(required=false) String period) {
        // An empty value is invalid input, not a request for the default window.
        if (period==null) period="30";
        if (!Set.of("7","30","12m").contains(period)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return overview(admin,period,Instant.now());
    }

    /** Two consecutive windows, oldest first. */
    static List<LocalDate> periods(LocalDate today,String span) {
        if (span.equals("12m"))
            return IntStream.rangeClosed(-23,0).mapToObj(offset->today.withDayOfMonth(1).plusMonths(offset)).toList();
        int days=2*Integer.parseInt(span);
        return IntStream.range(0,days).mapToObj(index->today.minusDays(days-1-index)).toList();
    }

    /** Stored timestamps are ISO strings, so bounds use the same UTC text form. */
    static String midnight(LocalDate day) {
        return day.atStartOfDay().atOffset(IST).withOffsetSameInstant(ZoneOffset.UTC).format(SECONDS);
    }

    private static List<Document> grouped(MongoDatabase db,String collection,Document match,String stamp,boolean monthly,
                                          Object key,Object amount) {
        var date=new Document("$convert",new Document("input","$"+stamp).append("to","date").append("onError",null).append("onNull",null));
        var bucket=new Document("$dateToString",new Document("date",date).append("timezone","Asia/Kolkata")
                .append("format",monthly?"%Y-%m-01":"%Y-%m-%d"));
        List<Bson> stages=List.of(new Document("$match",match),new Document("$group",new Document("_id",
                new Document("day",bucket).append("key",key)).append("amount",new Document("$sum",amount))));
        return db.getCollection(collection).aggregate(stages).maxTime(5,TimeUnit.SECONDS).into(new ArrayList<>());
    }

    private static List<Document> latest(MongoCollection<Document> rows,Document filter,String module) {
        var fields=new Document("_id",0);
        for (String key:List.of("id","name","status","updated_at","created_at")) fields.put(key,1);
        var found=rows.find(filter).projection(fields).sort(new Document("updated_at",-1)).limit(LIMIT)
                .maxTime(5,TimeUnit.SECONDS).into(new ArrayList<>());
        for (var row:found) {
            for (String key:List.of("updated_at","created_at"))
                if (row.get(key) instanceof Date date) row.put(key,date.toInstant().toString());
            row.append("module",module);
        }
        return found;
    }

    private static Document visible() {
        return new Document("is_demo",new Document("$ne",true)).append("status",new Document("$ne","deleted"));
    }

    private static List<Document> projects(MongoDatabase db,String collection,String module,Document scope,boolean monthly,Activity activity) {
        var pending=module.equals("certification")?List.of("submitted","forwarded"):List.of("submitted");
        var completed=List.of("completed","closed","reviewed","certified","rejected");
        var key=new Document("$switch",new Document("branches",List.of(
                new Document("case",new Document("$in",List.of("$status",pending))).append("then","pending"),
                new Document("case",new Document("$in",List.of("$status",completed))).append("then","completed")))
                .append("default","active"));
        var rows=db.getCollection(collection);
        activity.queue().addAll(latest(rows,visible().append("status",new Document("$in",pending)),module));
        activity.recent().addAll(latest(rows,visible(),module));
        return grouped(db,collection,visible().append("created_at",scope),"created_at",monthly,key,1);
    }

    private static List<Document> newest(List<Document> rows) {
        rows.sort(Comparator.comparing(row->{
            for (String key:List.of("updated_at","created_at"))
                if (row.get(key)!=null && !row.get(key).toString().isEmpty()) return row.get(key).toString();
            return "";
        },Comparator.reverseOrder()));
        return List.copyOf(rows.subList(0,Math.min(LIMIT,rows.size())));
    }

    Document overview(Admin admin,String span,Instant now) {
        var today=now.atOffset(IST).toLocalDate();
        var days=periods(today,span);
        boolean monthly=span.equals("12m");
        var scope=new Document("$gte",midnight(days.getFirst())).append("$lt",midnight(today.plusDays(1)));
        var series=new LinkedHashMap<String,long[]>();
        var rows=new ArrayList<Document>();
        var activity=new Activity(new ArrayList<>(),new ArrayList<>());
        if (admin.modules().contains("certification"))
            rows.addAll(projects(cert,"certification_projects","certification",scope,monthly,activity));
        if (admin.modules().contains("energy"))
            rows.addAll(projects(energy,"energy_audits","energy",scope,monthly,activity));
        if (admin.modules().contains("certification") || admin.modules().contains("energy"))
            PROJECTS.forEach(key->series.put(key,new long[days.size()]));
        if (admin.modules().contains("billing")) {
            series.put("revenue",new long[days.size()]);
            var net=new Document("$subtract",List.of("$amount_paise",new Document("$ifNull",List.of("$refunded_paise",0))));
            rows.addAll(grouped(pay,"payment_orders",new Document("status","paid").append("paid_at",scope).append("currency","INR")
                    .append("payment_mode",new Document("$ne","test")).append("is_demo",new Document("$ne",true)),
                    "paid_at",monthly,"revenue",net));
        }
        if (admin.modules().contains("people")) {
            PEOPLE.forEach(key->series.put(key,new long[days.size()]));
            rows.addAll(grouped(identity,"users",new Document("created_at",scope).append("role",new Document("$in",PEOPLE))
                    .append("is_demo",new Document("$ne",true)),"created_at",monthly,"$role",1));
        }
        var labels=days.stream().map(LocalDate::toString).toList();
        for (var row:rows) {
            var group=row.get("_id",Document.class);
            int index=labels.indexOf(group.getString("day"));
            if (index<0) continue;
            long amount=((Number)row.get("amount")).longValue();
            String key=group.getString("key");
            series.get(key)[index]+=amount;
            if (PROJECTS.contains(key)) series.get("total")[index]+=amount;
        }
        var cards=admin.cards().stream().filter(series::containsKey).toList();
        return new Document("series",series).append("days",labels).append("updated",now.atOffset(ZoneOffset.UTC).format(MICROS))
                .append("cards",cards.isEmpty()?series.keySet().stream().limit(4).toList():cards)
                .append("queue",newest(activity.queue())).append("recent",newest(activity.recent()));
    }
}

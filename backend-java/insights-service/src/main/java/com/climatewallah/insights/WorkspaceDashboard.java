package com.climatewallah.insights;

import com.climatewallah.insights.Notifications.Actor;
import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("notification-preview")
@RequestMapping("/api/workspace")
final class WorkspaceDashboard {
    private final Notifications auth;
    private final MongoDatabase energy,cert,identity,views;

    WorkspaceDashboard(Notifications auth,MongoClient client,@Value("${cw.views.database}") String name) {
        this.auth=auth;
        if (!name.matches("cw_views_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Isolated preview required");
        views=client.getDatabase(name);
        energy=client.getDatabase(name.replace("cw_views_","cw_energy_"));
        cert=client.getDatabase(name.replace("cw_views_","cw_cert_"));
        identity=client.getDatabase(name.replace("cw_views_","cw_identity_"));
    }

    @ModelAttribute void authorize(HttpServletRequest req,HttpServletResponse resp) { auth.authorize(req,resp); }

    private static Document projection(String keys) {
        var result=new Document("_id",0);
        for (String k:keys.split(" ")) result.put(k,1);
        return result;
    }

    private static List<Document> rows(MongoDatabase db,String collection,Bson query,String fields) {
        return db.getCollection(collection).find(query).projection(projection(fields)).maxTime(5,TimeUnit.SECONDS)
                .batchSize(300).into(new ArrayList<>());
    }

    private static int year(String month,boolean fy) {
        var date=YearMonth.parse(month);
        return date.getYear()-(fy && date.getMonthValue()<4?1:0);
    }
    private static String stamp(Object v) { return v instanceof Date d?d.toInstant().toString():Objects.toString(v,""); }
    private static Integer projectYear(Document project,boolean fy) {
        var explicit=project.get("reporting_year");
        if ((explicit instanceof Integer || explicit instanceof Long) && ((Number)explicit).longValue()>=1900
                && ((Number)explicit).longValue()<=9998) return ((Number)explicit).intValue();
        var created=stamp(project.get("created_at"));
        if (created.length()<7) return null;
        try { return year(created.substring(0,7),fy); } catch (DateTimeException invalid) { return null; }
    }

    private static String status(Document row) { return Objects.toString(row.get("status"),""); }
    private static boolean closed(Document row) { return Set.of("completed","rejected").contains(status(row)); }
    private static List<String> slots(Document row) {
        if (row.get("selected")!=null) return List.of(stamp(row.get("selected")));
        return row.get("slots") instanceof List<?> items?items.stream().map(WorkspaceDashboard::stamp).toList():List.of();
    }
    private static boolean future(Document row,Instant now) {
        if (!Set.of("proposed","confirmed").contains(status(row))) return false;
        for (String slot:slots(row)) {
            try { if (Instant.parse(slot).isAfter(now)) return true; } catch (DateTimeException ignored) { }
        }
        return false;
    }
    private static int sum(List<Document> rows,String key) { return rows.stream().mapToInt(r->r.getInteger(key)).sum(); }

    private static Document stats(List<Document> audits,List<Document> projects,List<Document> actions,List<Document> visits,
                                  List<Document> monthly,int reviews,int buildings) {
        var now=Instant.now();
        var done=Set.of("completed","closed","reviewed");
        var finalStates=Set.of("certified","rejected","completed","closed");
        var pending=Set.of("assigned","submitted","under_review","changes_requested");
        long finished=audits.stream().filter(a->done.contains(status(a))).count();
        long completed=projects.stream().filter(p->finalStates.contains(status(p))).count();
        int expected=sum(audits,"expected_bills"),confirmed=sum(audits,"confirmed_bills"),uploaded=sum(audits,"uploaded_bills");
        var result=new Document("buildings",buildings).append("audits",audits.size()).append("completed_audits",finished)
                .append("active_audits",audits.size()-finished).append("projects",projects.size()).append("completed_projects",completed)
                .append("active_projects",projects.size()-completed)
                .append("reviewed_projects",completed+projects.stream().filter(p->"forwarded".equals(status(p))).count())
                .append("pending_review_projects",projects.stream().filter(p->pending.contains(status(p))).count())
                .append("expected_bills",expected).append("confirmed_bills",confirmed).append("missing_bills",expected-uploaded)
                .append("review_pending_bills",uploaded-confirmed).append("professional_reports",reviews)
                .append("open_actions",actions.stream().filter(a->!closed(a)).count())
                .append("upcoming_visits",visits.stream().filter(v->future(v,now)).count());
        for (String key:List.of("kwh","payable")) {
            var values=monthly.stream().map(m->m.get(key)).filter(Objects::nonNull).mapToDouble(v->((Number)v).doubleValue()).summaryStatistics();
            result.put("total_"+key,values.getCount()==0?null:Math.rint(values.getSum()*100)/100);
        }
        return result;
    }

    private static Document preferences(Document account,String role) {
        var allowed=switch(role) {
            case "client" -> Set.of("energy","certification","verified","bills");
            case "auditor" -> Set.of("audits","reports","coverage","visits");
            case "reviewer" -> Set.of("assigned","waiting","submitted","completion");
            default -> Set.of("leads","bookings","enquiries","assessments","finder","followups","projects","services","industries","team","posts","downloads");
        };
        var defaults=new Document("order",List.of()).append("hidden",List.of()).append("density","comfortable");
        if (!(account.get("dashboard_preferences") instanceof Document p)) return defaults;
        var out=new Document(defaults);
        for (String key:List.of("order","hidden")) {
            if (!(p.getOrDefault(key,List.of()) instanceof List<?> list) || list.size()>12 || new HashSet<>(list).size()!=list.size()
                    || list.stream().anyMatch(v->!(v instanceof String) || !allowed.contains(v))) return defaults;
            out.put(key,list);
        }
        if ("compact".equals(p.get("density"))) out.put("density","compact");
        return out;
    }

    @GetMapping("/dashboard")
    Document dashboard(@RequestAttribute("actor") Actor actor,@RequestParam(required=false) Integer year,
                       @RequestParam(defaultValue="calendar") String period,@RequestParam(name="building_id",defaultValue="") String building) {
        var uid=actor.require("client","reviewer","auditor","admin");
        var role=actor.role();
        int now=Year.now(ZoneOffset.UTC).getValue(),selected=year==null?now:year;
        if (selected<1900 || selected>9998 || !Set.of("financial","calendar").contains(period) || building.length()>150)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        boolean fy=period.equals("financial"),admin="admin".equals(role),client="client".equals(role);
        var account=identity.getCollection(admin?"admins":"users").find(admin?eq("id",uid):and(eq("id",uid),eq("role",role)))
                .projection(projection("auditor_status dashboard_preferences")).first();
        if (account==null) throw new ResponseStatusException(FORBIDDEN);
        var start=YearMonth.of(selected,fy?4:1);
        var months=java.util.stream.IntStream.range(0,12).mapToObj(i->start.plusMonths(i).toString()).toList();
        var years=new TreeSet<Integer>(Comparator.reverseOrder());
        years.add(now);
        years.add(selected);
        var active=ne("status","deleted");
        var audits=new ArrayList<Document>();
        var projects=new ArrayList<Document>();
        if (admin || client || ("auditor".equals(role) && "approved".equals(account.get("auditor_status"))))
            audits.addAll(rows(energy,"energy_audits",admin?active:and(active,eq(client?"client_id":"auditor_id",uid)),
                    "id name city status client_id building_id start expected is_demo"));
        if (!"auditor".equals(role)) projects.addAll(rows(cert,"certification_projects",
                admin?active:and(active,eq(client?"client_id":"reviewer_id",uid)),
                "id name status project_type certification_type building_id created_at updated_at reporting_year is_demo"));
        var ids=new HashSet<String>();
        for (var set:List.of(audits,projects)) for (var row:set) if (row.get("building_id") instanceof String id && !id.isEmpty()) ids.add(id);
        var buildings=rows(energy,"energy_buildings",admin?new Document():client?eq("client_id",uid):in("id",ids),"id name city kind area is_demo");
        buildings.sort(Comparator.comparing(b->Objects.toString(b.get("name"),""),String.CASE_INSENSITIVE_ORDER));
        if (!building.isEmpty() && buildings.stream().noneMatch(b->building.equals(b.get("id")))) throw new ResponseStatusException(NOT_FOUND);
        ids.clear();
        audits.removeIf(a->{
            var dates=DashboardEnergy.months(a);
            for (String m:dates) years.add(year(m,fy));
            return Collections.disjoint(dates,months) || !building.isEmpty() && !building.equals(a.get("building_id"));
        });
        projects.removeIf(p->{
            var y=projectYear(p,fy);
            if (y!=null) years.add(y);
            return y==null || y!=selected || !building.isEmpty() && !building.equals(p.get("building_id"));
        });
        for (var set:List.of(audits,projects)) for (var row:set) if (row.get("building_id") instanceof String id && !id.isEmpty()) ids.add(id);
        audits.sort(Comparator.comparing(a->stamp(a.get("start")),Comparator.reverseOrder()));
        projects.sort(Comparator.comparing(p->stamp(p.get("updated_at")!=null?p.get("updated_at"):p.get("created_at")),Comparator.reverseOrder()));
        var auditIds=audits.stream().map(a->a.getString("id")).toList();
        var scope=in("audit_id",auditIds);
        var bills=rows(energy,"energy_bills",and(scope,in("month",months)),
                "audit_id month confirmed created_at confirmed_at sha256 data.month data.account data.meter data.kwh data.payable data.supply_voltage");
        var reviews=rows(energy,"energy_reviews",and(scope,exists("revoked_at",false),ne("status","pending")),"id audit_id");
        var actions=rows(energy,"energy_actions",scope,"id audit_id title priority status deadline created_at");
        var visits=rows(energy,"energy_visits",scope,"id audit_id status purpose selected slots created_at");
        var reviewed=new HashSet<String>();
        reviews.forEach(r->reviewed.add(r.getString("audit_id")));
        var rollup=new DashboardEnergy(months,bills);
        var auditRows=audits.stream().map(a->rollup.audit(a,role,reviewed)).toList();
        var monthly=rollup.finish();
        var names=new HashMap<Object,Object>();
        auditRows.forEach(a->names.put(a.get("id"),a.get("name")));
        for (var set:List.of(actions,visits)) for (var row:set) {
            row.put("audit_name",names.get(row.get("audit_id")));
            row.put("href",DashboardEnergy.link(role,row.getString("audit_id")));
            for (String key:List.of("created_at","selected")) if (row.get(key) instanceof Date d) row.put(key,d.toInstant().toString());
        }
        actions.sort(Comparator.comparing(WorkspaceDashboard::closed).thenComparing(a->switch(Objects.toString(a.get("priority"),"")) {
            case "high" -> 0; case "low" -> 2; default -> 1;
        }).thenComparing(a->Objects.toString(a.get("deadline"),"9999")));
        visits.sort(Comparator.comparing(v->slots(v).stream().findFirst().orElse("")));
        String prefix=client?"/portal/projects/":admin?"/admin/certification/projects?project=":"/reviewer/projects/";
        var projectRows=projects.stream().map(p->{
            var row=new Document();
            for (String key:List.of("id","name","project_type","certification_type","status")) row.put(key,p.get(key));
            return row.append("is_demo",Boolean.TRUE.equals(p.get("is_demo"))).append("href",prefix+DashboardEnergy.encode(p.getString("id")))
                    .append("created_at",p.get("created_at")==null?null:stamp(p.get("created_at")));
        }).toList();
        var activity=views.getCollection("notifications").find(and(eq("user_id",uid),gte("created_at",start+"-01"),
                lt("created_at",start.plusMonths(12)+"-01"))).sort(new Document("created_at",-1)).limit(8).into(new ArrayList<>())
                .stream().map(row->Notifications.view(row,role)).toList();
        boolean demo=java.util.stream.Stream.concat(auditRows.stream(),projectRows.stream()).anyMatch(r->Boolean.TRUE.equals(r.get("is_demo")));
        return new Document("year",selected).append("role",role).append("period",period).append("preferences",preferences(account,role))
                .append("period_label",fy?"FY "+selected+"–"+String.valueOf(selected+1).substring(2):String.valueOf(selected))
                .append("months",months).append("available_years",years).append("buildings",buildings)
                .append("stats",stats(auditRows,projectRows,actions,visits,monthly,reviews.size(),ids.size()))
                .append("monthly",monthly).append("audits",auditRows).append("projects",projectRows).append("actions",actions)
                .append("visits",visits).append("activity",activity).append("quality",rollup.quality(demo));
    }
}

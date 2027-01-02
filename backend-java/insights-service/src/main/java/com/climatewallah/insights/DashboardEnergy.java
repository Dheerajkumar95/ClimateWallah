package com.climatewallah.insights;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.TextStyle;
import java.util.*;
import java.util.regex.Pattern;
import org.bson.Document;

final class DashboardEnergy {
    private static final Pattern VOLTAGE=Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*(k?v(?:olts?)?)",Pattern.CASE_INSENSITIVE);
    private final Map<String,Document> monthly=new LinkedHashMap<>();
    private final Map<Key,Document> bills=new HashMap<>();
    private final Set<List<?>> seen=new HashSet<>();
    private int duplicates,mixed;
    private record Key(String audit,String month) {}

    DashboardEnergy(List<String> months,List<Document> source) {
        for (var m:months) monthly.put(m,new Document("month",m).append("label",YearMonth.parse(m).getMonth()
                .getDisplayName(TextStyle.SHORT,Locale.ENGLISH)).append("kwh",null).append("payable",null)
                .append("confirmed",0).append("expected",0).append("coverage",0).append("kwh_records",0).append("payable_records",0));
        for (var bill:source) bills.merge(new Key(bill.getString("audit_id"),bill.getString("month")),bill,
                (a,b)->stamp(b).compareTo(stamp(a))>0?b:a);
    }

    static String stamp(Document row) {
        Object value=row.get("confirmed_at")!=null?row.get("confirmed_at"):row.get("created_at");
        return value instanceof Date date?date.toInstant().toString():Objects.toString(value,"");
    }
    static String encode(String id) { return URLEncoder.encode(id,StandardCharsets.UTF_8).replace("+","%20"); }
    static String link(String role,String id) {
        return "/"+("client".equals(role)?"portal":role)+"/energy?audit="+encode(id);
    }
    static List<String> months(Document audit) {
        if (audit.get("expected") instanceof List<?> expected)
            return expected.stream().filter(String.class::isInstance).map(String.class::cast)
                    .filter(m->m.matches("[0-9]{4}-(0[1-9]|1[0-2])")).distinct().sorted().toList();
        try {
            var start=YearMonth.parse(Objects.toString(audit.get("start"),""));
            if (start.getYear()<1900 || start.getYear()>9998) return List.of();
            return java.util.stream.IntStream.range(0,12).mapToObj(i->start.plusMonths(i).toString()).toList();
        } catch (DateTimeException e) { return List.of(); }
    }
    private static Double amount(Object value) {
        if (value==null || value instanceof Boolean) return null;
        try {
            double v=Double.parseDouble(value.toString());
            return Double.isFinite(v) && v>=0?v:null;
        } catch (NumberFormatException e) { return null; }
    }
    private static void increment(Document row,String field) { row.put(field,row.getInteger(field,0)+1); }
    private static boolean confirmed(Document bill,String month) {
        return bill!=null && Boolean.TRUE.equals(bill.get("confirmed"))
                && bill.get("data") instanceof Document data && month.equals(data.get("month"));
    }
    private void record(Document audit,Document bill,String month) {
        var data=bill.get("data",Document.class);
        var owner=audit.get("client_id")==null?audit.get("id"):audit.get("client_id");
        List<?> key;
        if (bill.get("sha256") instanceof String hash && !hash.isBlank()) key=List.of(owner,"sha",hash);
        else if (!Objects.toString(data.get("account"),"").isEmpty()) key=Arrays.asList(owner,"account",data.get("account"),data.get("meter"),month);
        else key=List.of(audit.get("id"),"month",month);
        if (!seen.add(key)) { duplicates++; return; }
        var point=monthly.get(month);
        if (data.get("supply_voltage") instanceof String voltage && voltage.length()<=250) {
            var m=VOLTAGE.matcher(voltage.strip());
            if (m.matches()) {
                double v=Double.parseDouble(m.group(1))*(m.group(2).toLowerCase(Locale.ROOT).startsWith("k")?1000:1);
                if (Double.isFinite(v) && v>0) {
                    point.put("voltage_min",Math.min(point.get("voltage_min",v),v));
                    point.put("voltage_max",Math.max(point.get("voltage_max",v),v));
                    increment(point,"voltage_records");
                }
            }
        }
        for (String field:List.of("kwh","payable")) {
            var v=amount(data.get(field));
            if (v==null) continue;
            point.put(field,(point.get(field) instanceof Double prior?prior:0d)+v);
            increment(point,field+"_records");
        }
    }

    Document audit(Document audit,String role,Set<String> reviewed) {
        var id=audit.getString("id");
        var months=months(audit).stream().filter(monthly::containsKey).toList();
        var accounts=new HashSet<String>();
        for (var m:months) {
            var bill=bills.get(new Key(id,m));
            if (confirmed(bill,m)) {
                String account=Objects.toString(bill.get("data",Document.class).get("account"),"");
                if (!account.isEmpty()) accounts.add(account);
            }
        }
        if (accounts.size()>1) mixed++;
        var status=new ArrayList<Document>();
        var missing=new ArrayList<String>();
        int confirmed=0;
        for (var month:months) {
            var bill=bills.get(new Key(id,month));
            var point=monthly.get(month);
            increment(point,"expected");
            boolean good=confirmed(bill,month);
            if (bill==null) missing.add(month);
            status.add(new Document("month",month).append("status",good?"confirmed":bill!=null?"uploaded":"missing"));
            if (!good) continue;
            confirmed++;
            increment(point,"confirmed");
            if (accounts.size()<=1) record(audit,bill,month);
        }
        return new Document("id",id).append("name",Objects.toString(audit.get("name"),"Energy audit"))
                .append("city",Objects.toString(audit.get("city"),"")).append("building_id",audit.get("building_id"))
                .append("start",audit.get("start")).append("is_demo",Boolean.TRUE.equals(audit.get("is_demo")))
                .append("status",reviewed.contains(id)?"reviewed":audit.getOrDefault("status","draft"))
                .append("expected_bills",months.size()).append("uploaded_bills",months.size()-missing.size())
                .append("confirmed_bills",confirmed).append("missing_months",missing).append("month_status",status)
                .append("href",link(role,id));
    }

    List<Document> finish() {
        for (var point:monthly.values()) {
            int expected=point.getInteger("expected");
            if (expected>0) point.put("coverage",(int)Math.rint(100d*point.getInteger("confirmed")/expected));
            for (String field:List.of("kwh","payable"))
                if (point.get(field) instanceof Double v) point.put(field,Math.rint(v*100)/100);
        }
        return List.copyOf(monthly.values());
    }

    Document quality(boolean demo) {
        boolean partial=monthly.values().stream().anyMatch(p->p.getInteger("expected")>p.getInteger("confirmed")
                || p.getInteger("kwh_records")<p.getInteger("confirmed") || p.getInteger("payable_records")<p.getInteger("confirmed"));
        return new Document("mixed_account_audits_excluded",mixed).append("duplicate_bills_excluded",duplicates)
                .append("partial",partial).append("demo_records_included",demo)
                .append("note","Energy values are known totals from confirmed bills in the selected consumption period. Missing or unconfirmed values are not treated as zero. Coverage counts audit-months; duplicate evidence is summed once. Projects use their reporting year, or creation year for older records.");
    }
}

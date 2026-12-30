package com.climatewallah.insights;

import java.time.*;
import java.util.*;
import java.math.*;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("rehearsal")
final class ProfessionalMetrics {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    record Assignment(String assigned_at,String due_date) {}
    record Score(Double claimed_total) {}
    record Row(String status,String assigned_at,String forwarded_at,String review_completed_at,
               Assignment assignment,Score recommended_score,Score final_score) {}
    record Input(List<Row> rows, boolean auditor, Instant now) {}

    private static ZonedDateTime local(String value) {
        if (value==null) return null;
        try { return OffsetDateTime.parse(value).atZoneSameInstant(IST); }
        catch (DateTimeException invalid) {
            try { return LocalDateTime.parse(value).atOffset(ZoneOffset.UTC).atZoneSameInstant(IST); }
            catch (DateTimeException ignored) { return null; }
        }
    }

    private static double round(double value) {
        return new BigDecimal(value).setScale(1,RoundingMode.HALF_EVEN).doubleValue();
    }

    @PostMapping("/internal/insights/professional")
    Map<String,Object> metrics(@RequestBody Input input) {
        var now = Objects.requireNonNullElseGet(input.now(),Instant::now).atZone(IST);
        var done = input.auditor()?Set.of("completed"):Set.of("forwarded","certified","rejected");
        var counts = new HashMap<String,Integer>();
        var buckets = new TreeMap<YearMonth,Integer>();
        for (int i=0;i<6;i++) buckets.put(YearMonth.from(now).minusMonths(i),0);
        var hours = new ArrayList<Double>();
        int total=0,resolved=0,onTime=0,dated=0,overdue=0,compared=0;
        double changes=0;
        for (Row row : input.rows()) {
            String status=Objects.toString(row.status(),"");
            if (status.equals("deleted")) continue;
            counts.merge(status,1,Integer::sum);
            total++;
            var assignment = Objects.requireNonNullElse(row.assignment(),new Assignment(null,null));
            var start = local(input.auditor()?row.assigned_at():assignment.assigned_at());
            var end = local(input.auditor()?row.review_completed_at():row.forwarded_at());
            LocalDate due = null;
            try { due=LocalDate.parse(Objects.toString(assignment.due_date(),"")); }
            catch (DateTimeException ignored) { /* no deadline */ }
            if (!done.contains(status)) {
                if (due!=null && due.isBefore(now.toLocalDate())) overdue++;
                continue;
            }
            resolved++;
            if (end!=null && !end.isAfter(now) && (start==null || !start.isAfter(end))) {
                buckets.computeIfPresent(YearMonth.from(end),(k,v)->v+1);
                if (start!=null) hours.add(Duration.between(start,end).toMillis()/3600000.0);
                if (due!=null) {
                    dated++;
                    if (!end.toLocalDate().isAfter(due)) onTime++;
                }
            }
            if (!input.auditor() && !status.equals("forwarded") && row.recommended_score()!=null && row.final_score()!=null
                    && row.recommended_score().claimed_total()!=null && row.final_score().claimed_total()!=null) {
                changes+=Math.abs(row.recommended_score().claimed_total()-row.final_score().claimed_total());
                compared++;
            }
        }
        Collections.sort(hours);
        int n=hours.size();
        var out = new LinkedHashMap<String,Object>();
        out.put("total",total);
        out.put("active",total-resolved);
        out.put("returned",counts.getOrDefault("changes_requested",0));
        out.put("completed",resolved);
        out.put("completion",total==0?null:(int)Math.rint(100.0*resolved/total));
        out.put("finalized",counts.getOrDefault("certified",0));
        out.put("rejected",counts.getOrDefault("rejected",0));
        out.put("median_hours",n==0?null:round((hours.get((n-1)/2)+hours.get(n/2))/2));
        out.put("timed",n);
        out.put("on_time",onTime);
        out.put("dated",dated);
        out.put("overdue",overdue);
        out.put("mean_change",compared==0?null:round(changes/compared));
        out.put("compared",compared);
        out.put("months",buckets.entrySet().stream().map(e->Map.of("month",e.getKey().toString(),"count",e.getValue())).toList());
        return out;
    }
}

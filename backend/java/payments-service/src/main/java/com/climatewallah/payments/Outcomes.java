package com.climatewallah.payments;

import java.util.*;
import java.time.*;
import java.math.*;
import java.io.*;
import jakarta.servlet.http.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;
import static com.climatewallah.payments.Billing.*;

final class Outcomes {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static Instant at(Object v){
        try{return Instant.parse(Objects.toString(v,""));}catch(DateTimeException ex){return null;}
    }
    static Document metrics(Billing b,Actor a){
        boolean energy=a.role().equals("auditor");
        var completed=energy?Set.of("completed"):Set.of("certified","rejected","forwarded");
        var months=new TreeMap<String,Integer>();
        for(int i=0;i<6;i++)months.put(YearMonth.now(IST).minusMonths(i).toString(),0);
        int total=0,resolved=0,dated=0,onTime=0,overdue=0,compared=0;
        var counts=new HashMap<String,Integer>();var hours=new ArrayList<Double>();double change=0;
        var fields=projection("status assigned_at assignment.assigned_at assignment.due_date review_completed_at forwarded_at recommended_score.claimed_total final_score.claimed_total");
        for(var row:b.projects(energy).find(and(eq(a.role()+"_id",a.id()),ne("status","deleted"))).projection(fields)){
            String status=row.get("status","");counts.merge(status,1,Integer::sum);total++;
            var assignment=doc(row,"assignment");
            LocalDate due=null;
            try{due=LocalDate.parse(Objects.toString(assignment.get("due_date"),""));}catch(DateTimeException ignored){}
            if(!completed.contains(status)){if(due!=null&&due.isBefore(LocalDate.now(IST)))overdue++;continue;}
            resolved++;
            var start=at((energy?row:assignment).get("assigned_at"));var end=at(row.get(energy?"review_completed_at":"forwarded_at"));
            if(end!=null&&!end.isAfter(Instant.now())&&(start==null||!start.isAfter(end))){
                var date=end.atZone(IST).toLocalDate();months.computeIfPresent(YearMonth.from(date).toString(),(k,v)->v+1);
                if(start!=null)hours.add(Duration.between(start,end).toSeconds()/3600.0);
                if(due!=null){dated++;if(!date.isAfter(due))onTime++;}
            }
            if(Set.of("certified","rejected").contains(status)&&doc(row,"recommended_score").get("claimed_total") instanceof Number rec&&
                    doc(row,"final_score").get("claimed_total") instanceof Number score){compared++;change+=Math.abs(rec.doubleValue()-score.doubleValue());}
        }
        hours.sort(Double::compare);int n=hours.size();
        var out=new Document("total",total).append("active",total-resolved).append("completed",resolved).append("returned",counts.getOrDefault("changes_requested",0))
            .append("completion",total==0?null:Math.rint(100.0*resolved/total)).append("finalized",counts.getOrDefault("certified",0))
            .append("rejected",counts.getOrDefault("rejected",0)).append("median_hours",n==0?null:Math.rint(5*(hours.get((n-1)/2)+hours.get(n/2)))/10)
            .append("timed",n).append("on_time",onTime).append("dated",dated).append("overdue",overdue)
            .append("compared",compared).append("mean_change",compared==0?null:Math.rint(change*10/compared)/10)
            .append("months",months.entrySet().stream().map(e->new Document("month",e.getKey()).append("count",e.getValue())).toList());
        if(energy){
            var requests=b.energy.getCollection("energy_requests");
            out.append("requests",requests.countDocuments(eq("requested_by",a.id()))).append("resolved",requests.countDocuments(and(eq("requested_by",a.id()),eq("status","resolved"))));
        }
        return out;
    }
}

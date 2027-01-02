package com.climatewallah.energy;

import java.time.*;
import java.util.*;
import java.util.stream.IntStream;
import org.bson.Document;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

final class EnergyInput {
    static final Set<String> STATES=Set.of("proposed","under_review","in_progress","completed","rejected");

    private static void require(boolean ok) {
        if (!ok) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
    }

    static List<String> months(String start) {
        if (start==null || !start.matches("[0-9]{4}-(0[1-9]|1[0-2])")) throw new ResponseStatusException(BAD_REQUEST);
        var first=YearMonth.parse(start);
        if (first.getYear()<1900 || first.getYear()>9998) throw new ResponseStatusException(BAD_REQUEST);
        return IntStream.range(0,12).mapToObj(i -> first.plusMonths(i).toString()).toList();
    }

    private static String text(Map<String,Object> data,String key,int min,int max,String fallback) {
        Object raw=data.getOrDefault(key,fallback);
        if (!(raw instanceof String value)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        int n=value.codePointCount(0,value.length());
        require(n>=min && n<=max);
        return value;
    }

    private static Double amount(Object value,boolean positive) {
        if (value==null) return null;
        if (!(value instanceof Number || value instanceof String)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        try {
            double n=Double.parseDouble(value.toString());
            require(Double.isFinite(n) && (positive ? n>0 : n>=0));
            return n;
        } catch (NumberFormatException error) { throw new ResponseStatusException(UNPROCESSABLE_ENTITY); }
    }

    private static Integer count(Object raw,int max) {
        Double n=amount(raw,true);
        require(n!=null && n<=max && n==Math.rint(n));
        return n.intValue();
    }

    static Document building(Map<String,Object> data,boolean audit) {
        var row=new Document("name",text(data,"name",2,150,null)).append("city",text(data,"city",2,100,null))
                .append("address",text(data,"address",0,500,"")).append("area",amount(data.get("area"),true));
        if (!audit) return row.append("kind",text(data,"kind",0,80,"Commercial"));
        String start=text(data,"start",0,32,null);
        Object building=data.get("building_id");
        require(building==null || building instanceof String);
        return row.append("start",start).append("expected",months(start)).append("building_id",building)
                .append("auditor_id",null).append("status","draft");
    }

    static String status(Map<String,Object> data,String fallback) {
        String value=text(data,"status",1,30,fallback);
        require(STATES.contains(value));
        return value;
    }

    static Document action(Map<String,Object> data) {
        String priority=text(data,"priority",1,10,"medium");
        require(Set.of("high","medium","low").contains(priority));
        String due=text(data,"deadline",0,10,"");
        if (!due.isEmpty()) {
            try { LocalDate.parse(due); }
            catch (DateTimeException error) { throw new ResponseStatusException(BAD_REQUEST); }
        }
        return new Document("title",text(data,"title",3,200,null)).append("priority",priority)
                .append("owner",text(data,"owner",0,120,"")).append("deadline",due)
                .append("annual_saving_inr",amount(data.get("annual_saving_inr"),false))
                .append("investment_inr",amount(data.get("investment_inr"),false)).append("status",status(data,"proposed"));
    }

    static Document asset(Map<String,Object> data) {
        String tag=text(data,"tag",1,80,null).strip();
        if (tag.isEmpty()) throw new ResponseStatusException(BAD_REQUEST);
        var row=new Document("tag",tag).append("equipment",text(data,"equipment",2,100,null))
                .append("quantity",count(data.getOrDefault("quantity",1),100000))
                .append("stars",data.get("stars")==null ? null : count(data.get("stars"),5))
                .append("annual_kwh",amount(data.get("annual_kwh"),false)).append("iseer",amount(data.get("iseer"),true))
                .append("rating_status","user_supplied_not_officially_verified");
        Map.of("brand",100,"model",150,"capacity",100,"label_period",150,"source",1000)
                .forEach((key,max) -> row.put(key,text(data,key,0,max,"")));
        return row;
    }
}

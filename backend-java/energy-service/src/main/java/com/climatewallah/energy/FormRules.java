package com.climatewallah.energy;

import java.time.*;
import java.util.*;
import org.bson.Document;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

final class FormRules {
    private FormRules() {}
    static final String PROJECT="1_Project_Site",BILLS="11_Energy_Bills";

    private static void require(boolean valid,String reason) {
        if (!valid) throw new ResponseStatusException(BAD_REQUEST,reason);
    }

    static Object normalize(Document section,String key,Object raw) {
        var field=section.get("cells",Document.class).get(key,Document.class);
        require(field!=null,key+": this cell is not an editable input");
        require(!Boolean.TRUE.equals(field.get("bill_derived")),key+": confirm these values on the original monthly bill");
        if (raw==null || "".equals(raw)) return null;
        String label=field.get("label")+": ";
        require(raw instanceof String || raw instanceof Number,label+"enter a valid "+field.get("type")+" value");
        if ("number".equals(field.get("type"))) {
            double value;
            try { value=Double.parseDouble(raw.toString()); }
            catch (NumberFormatException ex) { throw new ResponseStatusException(BAD_REQUEST,label+"enter a number"); }
            require(Double.isFinite(value),label+"enter a finite number");
            var min=(Number)field.getOrDefault("min",0);
            var max=(Number)field.getOrDefault("max",1_000_000_000_000L);
            require(value>=min.doubleValue() && value<=max.doubleValue(),label+"value must be between "+min+" and "+max);
            if (field.get("exclusive_min") instanceof Number n) require(value>n.doubleValue(),label+"value must be greater than "+n);
            if (value==Math.rint(value)) return (long)value;
            require(!Boolean.TRUE.equals(field.get("integer")),label+"enter a whole number");
            return value;
        }
        require(raw instanceof String,label+"enter text");
        var value=raw.toString().strip();
        if (value.isEmpty()) return null;
        require(value.codePointCount(0,value.length())<=field.getInteger("max_length",2000),label+"value is too long");
        if ("date".equals(field.get("type"))) {
            boolean valid=value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
            try { valid=valid && LocalDate.parse(value).getYear()>0; }
            catch (DateTimeException e) { valid=false; }
            require(valid,label+"use a valid YYYY-MM-DD date");
        }
        if (field.get("options") instanceof List<?> options && !options.isEmpty()) require(options.contains(value),label+"choose an available option");
        return value;
    }

    static List<Integer> active(Document section,Document group,Document cells) {
        var rows=new ArrayList<Integer>();
        for (int i=group.getInteger("row_start");i<=group.getInteger("row_end");i++) {
            for (var col:group.getList("columns",Document.class)) {
                var key=col.getString("key")+i;
                if (section.get("cells",Document.class).containsKey(key) && cells.get(key)!=null) {
                    rows.add(i);
                    break;
                }
            }
        }
        return rows;
    }

    private static void ordered(Document cells,String first,String second,String reason) {
        if (cells.get(first) instanceof Number a && cells.get(second) instanceof Number b)
            require(a.doubleValue()>=b.doubleValue(),reason);
    }

    static Document validate(Document section,Map<?,?> raw,boolean complete,boolean na,String notes) {
        require(raw.size()<=5000,"Provide a bounded dictionary of form cells");
        require(notes.length()<=4000,"Section notes must be text up to 4,000 characters");
        var cells=new Document();
        raw.forEach((key,value) -> cells.put(key.toString(),normalize(section,key.toString(),value)));
        if (na) {
            require(section.getBoolean("allow_not_applicable",false),"This section cannot be marked not applicable");
            require(notes.strip().length()>=10,"Explain why this section does not apply (at least 10 characters)");
            require(cells.values().stream().allMatch(Objects::isNull),"Remove entered data before marking the section not applicable");
            return cells;
        }
        String id=section.getString("id");
        if (PROJECT.equals(id)) ordered(cells,"D39","D42","Conditioned area cannot exceed above-ground built-up area");
        if ("5_Fenestration".equals(id)) for (int i=5;i<=13;i++)
            ordered(cells,"C"+i,"D"+i,"Row "+i+": glazed area cannot exceed gross wall/roof area");
        if (!complete || BILLS.equals(id)) return cells;
        var fields=section.get("cells",Document.class);
        if (Set.of(PROJECT,"2_Operations","12_Document_Checklist").contains(id)) {
            var missing=new LinkedHashSet<String>();
            for (String key:fields.keySet()) if (fields.get(key,Document.class).getBoolean("required",false) && cells.get(key)==null)
                missing.add(fields.get(key,Document.class).getString("label"));
            require(missing.isEmpty(),"Complete required fields: "+String.join(", ",missing));
        } else if ("3_Schedules".equals(id)) {
            var rows=new TreeMap<Integer,Integer>();
            for (int i=5;i<=22;i++) for (char c='C';c<='Z';c++) if (cells.get(""+c+i)!=null) rows.merge(i,1,Integer::sum);
            require(!rows.isEmpty(),"Enter at least one complete 24-hour schedule, or explain why schedules do not apply");
            rows.forEach((row,count) -> require(count==24,"Schedule row "+row+": enter all 24 hours; use 0 for a verified inactive hour"));
        } else {
            boolean any=false;
            for (var group:section.getList("groups",Document.class)) {
                if (!"table".equals(group.get("type"))) continue;
                for (int i:active(section,group,cells)) {
                    any=true;
                    var missing=new ArrayList<String>();
                    for (var col:group.getList("columns",Document.class)) {
                        var key=col.getString("key")+i;
                        if (fields.get(key) instanceof Document f && f.getBoolean("required",false) && cells.get(key)==null) missing.add(col.getString("label"));
                    }
                    require(missing.isEmpty(),group.get("title")+", row "+(i-group.getInteger("row_start")+1)+": complete "+String.join(", ",missing));
                }
            }
            require(any,"Enter at least one complete data row, or explain why this section does not apply");
        }
        return cells;
    }
}

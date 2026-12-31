package com.climatewallah.energy;

import java.time.*;
import java.util.*;
import org.bson.Document;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

final class FormRules {
    private FormRules() {}
    static final String PROJECT="1_Project_Site",BILLS="11_Energy_Bills";

    private static void require(boolean valid) {
        if (!valid) throw new ResponseStatusException(BAD_REQUEST,"Invalid building data");
    }

    static Object normalize(Document section,String key,Object raw) {
        var field=section.get("cells",Document.class).get(key,Document.class);
        require(field!=null && !Boolean.TRUE.equals(field.get("bill_derived")));
        if (raw==null || "".equals(raw)) return null;
        if ("number".equals(field.get("type"))) {
            require(raw instanceof Number || raw instanceof String);
            double value;
            try { value=Double.parseDouble(raw.toString()); }
            catch (NumberFormatException ex) { throw new ResponseStatusException(BAD_REQUEST); }
            require(Double.isFinite(value) && value>=((Number)field.getOrDefault("min",0)).doubleValue()
                    && value<=((Number)field.getOrDefault("max",1e12)).doubleValue());
            if (field.get("exclusive_min") instanceof Number n) require(value>n.doubleValue());
            if (value==Math.rint(value)) return (long)value;
            require(!Boolean.TRUE.equals(field.get("integer")));
            return value;
        }
        require(raw instanceof String);
        var value=raw.toString().strip();
        if (value.isEmpty()) return null;
        require(value.codePointCount(0,value.length())<=field.getInteger("max_length",2000));
        if ("date".equals(field.get("type"))) {
            require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"));
            try { require(LocalDate.parse(value).getYear()>0); }
            catch (DateTimeException e) { throw new ResponseStatusException(BAD_REQUEST); }
        }
        if (field.get("options") instanceof List<?> options && !options.isEmpty()) require(options.contains(value));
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

    private static void ordered(Document cells,String first,String second) {
        if (cells.get(first) instanceof Number a && cells.get(second) instanceof Number b)
            require(a.doubleValue()>=b.doubleValue());
    }

    static Document validate(Document section,Map<?,?> raw,boolean complete,boolean na,String notes) {
        require(raw.size()<=5000 && notes.length()<=4000);
        var cells=new Document();
        raw.forEach((key,value) -> cells.put(key.toString(),normalize(section,key.toString(),value)));
        if (na) {
            require(section.getBoolean("allow_not_applicable",false) && notes.strip().length()>=10 &&
                    cells.values().stream().allMatch(Objects::isNull));
            return cells;
        }
        String id=section.getString("id");
        if (PROJECT.equals(id)) ordered(cells,"D39","D42");
        if ("5_Fenestration".equals(id)) for (int i=5;i<=13;i++) ordered(cells,"C"+i,"D"+i);
        if (!complete || BILLS.equals(id)) return cells;
        var fields=section.get("cells",Document.class);
        if (Set.of(PROJECT,"2_Operations","12_Document_Checklist").contains(id)) {
            for (String key:fields.keySet()) if (fields.get(key,Document.class).getBoolean("required",false))
                require(cells.get(key)!=null);
        } else if ("3_Schedules".equals(id)) {
            boolean any=false;
            for (int i=5;i<=22;i++) {
                int count=0;
                for (char c='C';c<='Z';c++) if (cells.get(""+c+i)!=null) count++;
                require(count==0 || count==24);
                any|=count>0;
            }
            require(any);
        } else {
            boolean any=false;
            for (var group:section.getList("groups",Document.class)) {
                if (!"table".equals(group.get("type"))) continue;
                for (int i:active(section,group,cells)) {
                    any=true;
                    for (var col:group.getList("columns",Document.class)) {
                        var key=col.getString("key")+i;
                        if (fields.get(key) instanceof Document f && f.getBoolean("required",false)) require(cells.get(key)!=null);
                    }
                }
            }
            require(any);
        }
        return cells;
    }
}

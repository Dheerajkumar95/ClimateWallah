package com.climatewallah.energy;

import java.util.*;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;
import org.bson.Document;

final class FormCalculations {
    private final Document cells,section,project;
    private final Document out=new Document();

    FormCalculations(Document section,Document cells,Document project) {
        this.cells=cells;
        this.section=section;
        this.project=project;
        for (var key:section.get("calculated_cells",Document.class).keySet()) out.put(key,null);
    }

    private Double n(String key) {
        var v=out.getOrDefault(key,cells.get(key));
        return v instanceof Number number && Double.isFinite(number.doubleValue()) ? number.doubleValue() : null;
    }
    private void put(String key,double result) {
        if (Double.isFinite(result)) out.put(key,Math.rint(result*1e8)/1e8);
    }
    private void calc(String target,ToDoubleFunction<double[]> fn,String... keys) {
        double[] args=new double[keys.length];
        for (int i=0;i<keys.length;i++) {
            Double v=n(keys[i]);
            if (v==null) return;
            args[i]=v;
        }
        put(target,fn.applyAsDouble(args));
    }
    private void ratio(String key,String a,String b) { calc(key,x->x[0]/x[1],a,b); }
    private void product(String key,String a,String b) { calc(key,x->x[0]*x[1],a,b); }
    private void sum(String key,String... keys) { if (keys.length>0) calc(key,x->Arrays.stream(x).sum(),keys); }
    private static List<Integer> range(int low,int high) { return IntStream.rangeClosed(low,high).boxed().toList(); }
    private static String[] col(String column,List<Integer> rows) { return rows.stream().map(r->column+r).toArray(String[]::new); }
    private List<Integer> active() { return FormRules.active(section,section.getList("groups",Document.class).getFirst(),cells); }
    private void weighted(String target,String weight,String value,List<Integer> rows) {
        double total=0,den=0;
        for (int i:rows) {
            Double w=n(weight+i),v=n(value+i);
            if (w==null || v==null) return;
            total+=w*v;
            den+=w;
        }
        put(target,total/den);
    }

    Document calculate() {
        switch (section.getString("id")) {
            case FormRules.PROJECT -> {
                sum("D41","D39","D40");
                calc("D43",x->x[0]-x[1],"D39","D42");
                ratio("D44","D42","D39");
            }
            case "3_Schedules" -> {
                for (int r:range(5,22)) if (r<17 || r>=20)
                    sum("AA"+r,IntStream.rangeClosed('C','Z').mapToObj(c->""+(char)c+r).toArray(String[]::new));
            }
            case "4_Envelope_Opaque" -> envelope();
            case "5_Fenestration" -> windows();
            case "6_Zones_Spaces" -> zones();
            case "7_HVAC" -> {
                for (int r:range(6,12)) calc("G"+r,x->1000*x[0]/x[1],"F"+r,"D"+r);
                for (int r:range(16,22)) {
                    ratio("G"+r,"F"+r,"E"+r);
                    calc("H"+r,x->3.517/x[0],"G"+r);
                }
                for (int r:range(26,32)) {
                    calc("F"+r,x->3.517*x[0]/x[1],"D"+r,"E"+r);
                    product("L"+r,"D"+r,"K"+r);
                }
                for (int r:range(46,52)) ratio("I"+r,"H"+r,"E"+r);
            }
            case "8_Lighting" -> lights();
            case "9_Electrical_Assets" -> equipment();
            case "10_Plug_Process" -> {
                for (int r:range(6,22)) if (r<=12 || r>=16) {
                    calc("E"+r,x->x[0]*x[1]/1000,"C"+r,"D"+r);
                    calc("H"+r,x->x[0]*x[1]*x[2],"E"+r,"F"+r,"G"+r);
                }
            }
            case FormRules.BILLS -> bills();
            default -> { }
        }
        return out;
    }

    private void envelope() {
        for (int r:range(5,40)) calc("J"+r,x->x[0]/1000/x[1],"F"+r,"G"+r);
        for (int r:range(44,51)) {
            Object assembly=cells.get("A"+r);
            if (assembly!=null) sum("C"+r,col("J",range(5,40).stream().filter(i->assembly.equals(cells.get("A"+i))).toList()));
            sum("E"+r,"C"+r,"D"+r);
            calc("F"+r,x->1/x[0],"E"+r);
            if (n("F"+r)!=null && n("G"+r)!=null)
                out.put("H"+r,(n("F"+r)<=n("G"+r)?"Yes":"No")+" — entered limit only");
        }
    }
    private void windows() {
        for (int r:range(5,13)) {
            ratio("E"+r,"D"+r,"C"+r);
            product("Q"+r,"L"+r,"P"+r);
        }
        sum("C14",col("C",range(5,12)));
        sum("D14",col("D",range(5,12)));
        ratio("E14","D14","C14");
        var rows=range(5,13).stream().filter(i->n("D"+i)!=null && n("D"+i)>0).toList();
        weighted("K14","D","K",rows);
        weighted("L14","D","L",rows);
        for (int i:range(17,19)) out.put("E"+i,"Requires applicable code verification");
        if (project.get("D47") instanceof Number area && area.doubleValue()>0 && n("D13")!=null) put("E20",n("D13")/area.doubleValue());
    }
    private void zones() {
        var rows=active();
        for (int r:rows) ratio("J"+r,"D"+r,"I"+r);
        sum("D67",col("D",rows));
        sum("D70",col("I",rows));
        if (!rows.isEmpty() && rows.stream().allMatch(r->n("D"+r)!=null && ("Y".equals(cells.get("E"+r)) || "N".equals(cells.get("E"+r))))) {
            for (var status:List.of("Y","N")) put(status.equals("Y")?"D68":"D69",rows.stream()
                    .filter(r->status.equals(cells.get("E"+r))).mapToDouble(r->n("D"+r)).sum());
        }
        weighted("D71","D","K",rows);
        weighted("D72","D","L",rows);
        if (n("D68")!=null && project.get("D42") instanceof Number area) put("D73",n("D68")-area.doubleValue());
    }
    private void lights() {
        var rows=active();
        if (rows.isEmpty()) return;
        for (int r:rows) {
            product("I"+r,"G"+r,"H"+r);
            ratio("J"+r,"I"+r,"D"+r);
        }
        calc("E58",x->Arrays.stream(x).sum()/1000,col("I",rows));
        var areas=new HashMap<List<Object>,Double>();
        for (int r:rows) {
            var floor=cells.get("A"+r);
            var zone=cells.get("B"+r);
            var area=n("D"+r);
            if (floor==null || zone==null || area==null) return;
            var existing=areas.putIfAbsent(List.of(floor,zone),area);
            if (existing!=null && !existing.equals(area)) return;
        }
        put("E57",areas.values().stream().mapToDouble(Double::doubleValue).sum());
        calc("E59",x->x[0]*1000/x[1],"E58","E57");
    }
    private void equipment() {
        for (int r:range(6,12)) ratio("H"+r,"G"+r,"C"+r);
        for (int r:range(16,22)) {
            product("E"+r,"C"+r,"D"+r);
            ratio("H"+r,"G"+r,"E"+r);
            calc("J"+r,x->x[0]/x[1]-x[0],"G"+r,"I"+r);
        }
        for (int r:range(26,32)) {
            calc("E"+r,x->x[0]/(x[1]*x[2]),"D"+r,"B"+r,"O"+r);
            ratio("I"+r,"H"+r,"G"+r);
            ratio("K"+r,"J"+r,"I"+r);
        }
        for (int r:range(36,42)) {
            var label=Objects.toString(cells.get("B"+r),"").toLowerCase(Locale.ROOT);
            if (label.contains("pv") || label.contains("solar")) ratio("H"+r,"G"+r,"C"+r);
        }
        for (int r:range(56,62)) calc("G"+r,x->x[0]*x[1]*x[2],"C"+r,"D"+r,"F"+r);
    }
    private void bills() {
        var rows=range(5,16);
        for (int r:rows) {
            sum("J"+r,"C"+r,"G"+r,"I"+r);
            ratio("K"+r,"F"+r,"C"+r);
        }
        for (String c:"BCFGHIJLN".split("")) sum(c+"17",col(c,rows));
        calc("D17",x->Arrays.stream(x).max().orElseThrow(),col("D",rows));
        for (String c:List.of("E","M")) calc(c+"17",x->Arrays.stream(x).average().orElseThrow(),col(c,rows));
        ratio("K17","F17","C17");
        ratio("F21","G17","J17");
        ratio("F22","I17","J17");
        if (n("J17")!=null) {
            if (project.get("D39") instanceof Number a && project.get("D40") instanceof Number b && a.doubleValue()+b.doubleValue()>0)
                put("F19",n("J17")/(a.doubleValue()+b.doubleValue()));
            if (project.get("D42") instanceof Number a && a.doubleValue()>0) put("F20",n("J17")/a.doubleValue());
        }
        calc("F23",x->x[0]/(x[1]*24)/(x[2]*x[3]),"C17","B17","D17","E17");
    }
}

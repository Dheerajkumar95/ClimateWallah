package com.climatewallah.certification;

import java.util.*;
import java.io.*;
import org.bson.Document;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import tools.jackson.databind.json.JsonMapper;

/** Immutable source templates. Only project snapshots are exposed. */
final class Checklist {
    private static final JsonMapper JSON=new JsonMapper();
    private static final Document DEFAULTS=defaults();
    static Document fallback() { return Document.parse(doc(DEFAULTS,"commercial").toJson()); }
    private static Document defaults() {
        try (var stream=Checklist.class.getResourceAsStream("/cert-defaults.json")) {
            return Document.parse(new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) { throw new IllegalStateException(e); }
    }
    static void require(boolean ok,org.springframework.http.HttpStatus status) {
        if (!ok) throw new ResponseStatusException(status);
    }
    /** Use this form where the person needs the reason to correct their input. */
    static void require(boolean ok,org.springframework.http.HttpStatus status,String reason) {
        if (!ok) throw new ResponseStatusException(status,reason);
    }
    static Document doc(Document p,String key) {
        return p.get(key) instanceof Document d?d:new Document();
    }
    static List<Document> rows(Document p,String key) {
        return p.getList(key,Document.class,List.of());
    }
    static boolean yes(Document p,String key) { return Boolean.TRUE.equals(p.get(key)); }
    static String text(Document p,String key,int min,int max) {
        if (!(p.getOrDefault(key,"") instanceof String s) || s.strip().length()<min || s.length()>max)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return s.strip();
    }
    static Document pick(Document source,String fields) {
        var out=new Document();
        for (var key:fields.split(" ")) if (source.containsKey(key)) out.put(key,source.get(key));
        return out;
    }
    static Document template(Document p) {
        var tpl=doc(p,"template_snapshot");
        if (!tpl.isEmpty()) return tpl;
        if ("Commercial".equals(p.get("project_type")) && "IGBC".equals(p.getOrDefault("certification_type","IGBC")))
            return doc(doc(DEFAULTS,"legacy"),"tenant".equals(p.get("occupancy_type"))?"tenant":"owner");
        return new Document("under_configuration",true);
    }
    private static List<Document> active(Document raw,String key) {
        return rows(raw,key).stream().filter(r->!Boolean.FALSE.equals(r.get("active")))
                .sorted(Comparator.comparingInt(r->((Number)r.getOrDefault("order",0)).intValue())).toList();
    }
    static Document shape(Document raw,String code,String type,String occ) {
        if (raw.isEmpty() && code.equals("IGBC") && type.equals("Commercial")) raw=doc(DEFAULTS,"commercial");
        var cats=new ArrayList<Document>();
        var ids=new HashSet<String>();
        for (var c:active(raw,"categories")) {
            var criteria=new ArrayList<Document>();
            for (var r:active(c,"criteria")) {
                String id=r.getString("id");
                require(id!=null && !id.contains(".") && !id.startsWith("$") && !id.isBlank() && ids.add(id),CONFLICT);
                var row=pick(r,"id name code mandatory description documents guide_id tutorial_url");
                row.append("max_points",yes(r,"mandatory")?0:r.getOrDefault("max_"+occ,0)).append("order",criteria.size())
                        .append("evidence_required",r.getOrDefault("evidence_required",true));
                row.putIfAbsent("mandatory",false);
                for (var key:List.of("description","guide_id","tutorial_url")) row.putIfAbsent(key,"");
                row.putIfAbsent("documents",new Document());
                criteria.add(row);
            }
            String name=c.getString("name");
            cats.add(pick(c,"id name").append("slug",c.getOrDefault("slug",doc(DEFAULTS,"slugs").getOrDefault(name,name.toLowerCase(Locale.ROOT).replace(' ','-'))))
                    .append("order",cats.size()).append("criteria",criteria).append("max_points",doc(c,"max_points").getOrDefault(occ,0)));
        }
        return pick(raw,"id name").append("certification_code",code).append("project_type",type).append("occupancy",occ)
                .append("version",Objects.toString(raw.get("version"),"1")).append("under_configuration",cats.isEmpty())
                .append("categories",cats).append("total_max",doc(raw,"total_max").getOrDefault(occ,0))
                .append("thresholds",raw.getOrDefault("thresholds",doc(DEFAULTS,"commercial").get("thresholds")));
    }
    static Map<String,Document> criteria(Document p) {
        var map=new LinkedHashMap<String,Document>();
        for (var c:rows(template(p),"categories")) for (var row:rows(c,"criteria")) map.put(row.getString("id"),row);
        return map;
    }
    static Document score(Document p,Document responses,String field) {
        var answers=new HashMap<String,Map<String,Object>>();
        responses.forEach((k,v)->answers.put(k,doc(responses,k)));
        var tpl=JSON.convertValue(template(p),AssessmentRules.Template.class);
        var s=AssessmentRules.calculate(new AssessmentRules.Request(tpl,answers,field,Map.of()));
        return new Document("under_configuration",s.under_configuration()).append("claimed_total",s.claimed_total())
                .append("mandatory_ok",s.mandatory_ok()).append("total_max",s.total_max()).append("band",s.band())
                .append("categories",new Document(new java.util.LinkedHashMap<String,Object>(s.categories())));
    }
    static Document score(Document p) { return score(p,doc(p,"responses"),"claimed_points"); }
    static boolean claimed(Document value,String field) { return value.get(field) instanceof Number n && n.doubleValue()>0; }
    static Document validate(Document row,Document input,String field,String occupancy) {
        boolean claim=field.equals("claimed_points");
        require(row!=null,UNPROCESSABLE_ENTITY,claim?"Unknown criterion for this section.":"Unknown score or criterion.");
        require(input.getOrDefault("met",false) instanceof Boolean,UNPROCESSABLE_ENTITY,"Invalid checklist response.");
        Object points=input.getOrDefault(field,0);
        if (!field.equals("claimed_points") && "".equals(points)) points=0;
        double max=yes(row,"mandatory")?0:((Number)row.get("max_points")).doubleValue();
        Object limit=yes(row,"mandatory")?0:row.get("max_points");
        require(points instanceof Number n && n.doubleValue()>=0 && n.doubleValue()<=max,UNPROCESSABLE_ENTITY,"Points must be between 0 and "+limit+".");
        require(!row.getString("id").startsWith("gnb4-") || ((Number)points).doubleValue()==Math.floor(((Number)points).doubleValue()),
                UNPROCESSABLE_ENTITY,"Claim whole points for this checklist.");
        if (!field.equals("claimed_points")) {
            var rec=yes(row,"mandatory")?new Document("met",yes(input,"met")):new Document(field,points);
            if (input.containsKey("feedback")) rec.put("feedback",text(input,"feedback",0,2000));
            return rec;
        }
        require(input.getOrDefault("notes","") instanceof String,UNPROCESSABLE_ENTITY);
        if (input.containsKey("pathway")) {
            var paths=switch(row.getString("id")) {
                case "gnb4-ee-credit-2" -> "owner".equals(occupancy)?List.of("ecsbc","ashrae","prescriptive"):List.of("ecsbc","ashrae");
                case "gnb4-ee-credit-3" -> List.of("onsite","offsite","combined");
                default -> List.<String>of();
            };
            require(input.get("pathway") instanceof String path && paths.contains(path),UNPROCESSABLE_ENTITY,
                    "Invalid calculation method for this criterion and occupancy.");
        }
        require(input.getOrDefault("inputs",List.of()) instanceof List<?> cells && cells.size()<=20 &&
                cells.stream().allMatch(x->x==null || x instanceof Boolean || x instanceof String s && s.length()<=40),UNPROCESSABLE_ENTITY);
        require(input.getOrDefault("exceptions",new Document()) instanceof Document notes && notes.size()<=100 &&
                notes.entrySet().stream().allMatch(e->!e.getKey().startsWith("$") && e.getValue() instanceof String s && s.length()<=500),UNPROCESSABLE_ENTITY);
        return pick(input,"met claimed_points notes inputs exceptions pathway");
    }
    /** The one or two stages that the client chose for this project. Empty for a project without stages. */
    static List<String> stages(Document p) {
        return p.getList("evidence_stages",String.class,p.get("evidence_stage")==null?List.<String>of():List.of(p.getString("evidence_stage")));
    }
    static boolean staged(Document p,String stage) { return stage==null?stages(p).isEmpty():stages(p).contains(stage); }
    /** The stage of a new file. Without a choice it is the first stage of the project. */
    static String stage(Document p,String chosen) {
        require(chosen.isEmpty() || stages(p).contains(chosen),UNPROCESSABLE_ENTITY,"Unknown document stage.");
        return chosen.isEmpty()?p.getString("evidence_stage"):chosen;
    }
    static List<String> missing(Document p,Document answers,String field) {
        var gaps=new ArrayList<String>();
        for (var stage:stages(p)) {
            criteria(p).forEach((key,row)->{
                if (!yes(row,"evidence_required") || !(yes(row,"mandatory") || claimed(doc(answers,key),field))) return;
                var files=rows(doc(p,"evidence"),key).stream().filter(f->stage.equals(f.get("stage")) && !"rejected".equals(f.get("status"))).toList();
                var labels=doc(row,"documents").getList(stage,String.class,List.of());
                // With two stages the same document can be missing twice.
                String code=row.getString("code")+(stages(p).size()>1?" · "+stage:"");
                if (files.isEmpty() && (labels.isEmpty() || labels.stream().anyMatch(l->!l.startsWith("? ")))) gaps.add(code);
                else for (String label:labels) {
                    var exemptions=doc(doc(doc(p,"responses"),key),"exceptions");
                    if ((label.startsWith("! ") || label.startsWith("? ") && Objects.toString(exemptions.get(label),"").isBlank())
                            && files.stream().noneMatch(f->label.equals(f.get("document")))) gaps.add(code+" · "+label.substring(2));
                }
            });
        }
        return gaps;
    }
}

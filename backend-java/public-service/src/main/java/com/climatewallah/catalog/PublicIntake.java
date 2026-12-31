package com.climatewallah.catalog;

import com.climatewallah.platform.web.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.springframework.core.io.ClassPathResource;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api/public")
final class PublicIntake implements AutoCloseable {
    private final MongoDatabase db;
    private final Document config;
    private final Letters letters;
    private final PublicQuota quota;
    /** Longest text of one field. The website forms stay far below it. Only a message may be longer. */
    private static final int TEXT=1000,MESSAGE=4000;

    PublicIntake(MongoDatabase db,org.springframework.core.env.Environment env,PublicQuota quota) throws IOException {
        this.quota=quota;
        if (!db.getName().startsWith("cw_public_preview_")) throw new IllegalArgumentException("Preview only");
        this.db=db;
        // Only the desk receives mail from here, so no account is looked up.
        letters=new Letters(new Mailer(env),db,null);
        try (var input=new ClassPathResource("assessment-rules.json").getInputStream()) {
            config=Document.parse(new String(input.readAllBytes(),StandardCharsets.UTF_8));
        }
        for (String name:List.of("enquiries","bookings"))
            db.getCollection(name).createIndex(new Document("ip",1).append("ts",-1));
        db.getCollection("enquiries").createIndex(new Document("email",1).append("ts",-1));
    }

    @ModelAttribute void headers(HttpServletResponse response) { response.setHeader("Cache-Control","no-store"); }

    private static void require(boolean ok) { if (!ok) throw new ResponseStatusException(UNPROCESSABLE_ENTITY); }

    private static Document contact(Map<String,Object> input,String fields,boolean required) {
        var row=new Document("id",UUID.randomUUID().toString()).append("created_at",Instant.now().toString());
        for (String key:("name email company phone "+fields).strip().split(" ")) {
            Object value=input.get(key);
            require(value==null || value instanceof String text && text.length()<=("message".equals(key)?MESSAGE:TEXT));
            row.put(key,Objects.toString(value,""));
        }
        if (required) {
            require(row.getString("name").strip().length()>=2 && row.getString("name").length()<=120);
            var email=row.getString("email").strip().toLowerCase(Locale.ROOT);
            require(email.length()<=254 && email.matches("[^@\\s<>]+@(?:[a-z0-9-]+\\.)+[a-z0-9-]+"));
            row.put("email",email);
        }
        return row;
    }

    private void lead(String type,Document row,String service) {
        var lead=new Document("id",UUID.randomUUID().toString()).append("source",type).append("status","New")
                .append("created_at",Instant.now().toString()).append("interested_service",Objects.toString(service,""))
                .append("email",row.getString("email").toLowerCase(Locale.ROOT));
        for (String key:List.of("name","company","phone","message","utm_source","utm_medium","utm_campaign","ref_id","admin_note","follow_up_date"))
            lead.put(key,row.getOrDefault(key,""));
        db.getCollection("leads").insertOne(lead);
    }

    @PostMapping("/resources/{rid}/download")
    Document download(@PathVariable String rid,@RequestBody Map<String,Object> input,HttpServletRequest request) {
        quota.take(request);
        var row=contact(input,"",false);
        var resource=db.getCollection("resources").findOneAndUpdate(and(eq("id",rid),eq("status","published")),
                Updates.inc("download_count",1),new FindOneAndUpdateOptions().projection(Projections.include("file_url","title","require_lead")));
        if (resource==null) throw new ResponseStatusException(NOT_FOUND);
        if (resource.getBoolean("require_lead",false) && !row.getString("email").isBlank())
            lead("Resource Download",row,resource.getString("title"));
        return new Document("url",resource.getOrDefault("file_url",""));
    }

    private synchronized void submit(String name,String ip,Document row) {
        var rows=db.getCollection(name);
        double now=System.currentTimeMillis()/1000d;
        var recent=gt("ts",now-60);
        if (rows.countDocuments(and(eq("ip",ip),recent),new CountOptions().limit(3))>=3) throw new ResponseStatusException(TOO_MANY_REQUESTS);
        if ("enquiries".equals(name) && rows.find(and(eq("email",row.get("email")),eq("message",row.get("message")),recent))
                .projection(Projections.include("_id")).first()!=null) throw new ResponseStatusException(BAD_REQUEST);
        row.append("ip",ip).append("ts",now).append("status","New").append("admin_note","");
        rows.insertOne(new Document(row));
        boolean booking="bookings".equals(name);
        lead(booking?"Discovery Call":"Contact Form",row,row.getString(booking?"service":"service_of_interest"));
        tell(name+"-"+row.get("id"),booking?new Document(row).append("subject","New Discovery Call Booking").append("service_of_interest",row.get("service"))
                .append("source_page","Book a Consultation").append("message","Preferred: "+row.get("preferred_date")+" "+row.get("preferred_time")+" | Mode: "
                        +row.get("meeting_mode")+" | Type: "+row.get("project_type")+" | Location: "+row.get("project_location")+"\n\n"+row.get("message")):row);
    }

    /** The desk hears about every enquiry and booking. */
    private void tell(String key,Document row) {
        var cells=new StringBuilder();
        for (var field:List.of(List.of("Name","name"),List.of("Email","email"),List.of("Phone","phone"),List.of("Company","company"),List.of("Subject","subject"),
                List.of("Service of Interest","service_of_interest"),List.of("Source Page","source_page")))
            cells.append("<tr><td style=\"padding:8px 12px;font-weight:600;color:#103e34\">").append(field.get(0)).append("</td><td style=\"padding:8px 12px;color:#111827\">")
                    .append(safe(row,field.get(1))).append("</td></tr>");
        String title=value(row,"subject").equals("-")?value(row,"name").equals("-")?"Website":value(row,"name"):value(row,"subject");
        letters.desk(key,"New RES enquiry: "+title.replaceAll("\\p{Cntrl}+"," "),new Letters.Body(
                "A new RES website enquiry has been received.\n\nName: "+value(row,"name")+"\nEmail: "+value(row,"email")+"\nPhone: "+value(row,"phone")
                        +"\nMessage: "+value(row,"message"),
                "<h2 style=\"color:#103e34\">New RES Website Enquiry</h2><table style=\"width:100%;border-collapse:collapse\">"+cells
                        +"</table><div style=\"margin-top:18px;padding:14px;background:#F6F8FA;border-radius:10px;color:#111827\"><strong>Message</strong><div style=\"margin-top:8px\">"
                        +safe(row,"message").replace("\n","<br>")+"</div></div>"));
    }
    private static String value(Document row,String key) {
        String text=Objects.toString(row.get(key),"");
        return text.isEmpty()?"-":text;
    }
    private static String safe(Document row,String key) { return org.springframework.web.util.HtmlUtils.htmlEscape(value(row,key),"UTF-8"); }

    @Override public void close() { letters.close(); }

    @PostMapping("/bookings")
    Document booking(@RequestBody Map<String,Object> input,HttpServletRequest request) {
        submit("bookings",request.getRemoteAddr(),contact(input,
                "service project_type preferred_date preferred_time meeting_mode project_location message",true));
        return new Document("message","Thank you. Your consultation request has been received.");
    }

    @PostMapping("/enquiries")
    Document enquiry(@RequestBody Map<String,Object> input,HttpServletRequest request) {
        var row=contact(input,"subject service_of_interest source_page message",true);
        require(row.getString("message").length()>=5 && row.getString("message").length()<=4000);
        submit("enquiries",request.getRemoteAddr(),row);
        return new Document("message","Thank you. Your enquiry has been received.");
    }

    @PostMapping("/certification-finder")
    Document finder(@RequestBody Map<String,Object> input,HttpServletRequest request) {
        quota.take(request);
        var row=contact(input,"building_type location construction_type project_stage floor_area desired_outcome timeline budget_range",true);
        if (!(input.getOrDefault("priorities",List.of()) instanceof List<?> priorities) ||
                priorities.size()>50 || priorities.stream().anyMatch(p->!(p instanceof String text) || text.length()>TEXT)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        row.put("priorities",priorities);
        var rules=db.getCollection("certification_rules").find(eq("active",true)).sort(new Document("display_order",1))
                .limit(100).into(new ArrayList<>());
        var scores=new ArrayList<Document>();
        var fallback=new ArrayList<Document>();
        for (var rule:rules) {
            var reasons=new ArrayList<String>();
            String type=row.getString("building_type"),construction=row.getString("construction_type"),outcome=row.getString("desired_outcome");
            int score=0;
            if (!type.isEmpty() && rule.getList("building_types",String.class,List.of()).contains(type)) {
                score+=2;
                reasons.add("suited to "+type+" projects");
            }
            if (!construction.isEmpty() && rule.getList("construction_types",String.class,List.of()).contains(construction)) {
                score++;
                reasons.add("supports "+construction.toLowerCase(Locale.ROOT));
            }
            var overlap=new TreeSet<>(rule.getList("priorities",String.class,List.of()));
            overlap.retainAll(priorities);
            if (!overlap.isEmpty()) {
                score+=overlap.size();
                reasons.add("aligns with your priorities: "+String.join(", ",overlap));
            }
            if (!outcome.isBlank() && Objects.toString(rule.get("framework"),"").toUpperCase(Locale.ROOT).contains(outcome.toUpperCase(Locale.ROOT))) {
                score+=2;
                reasons.add("matches your desired certification outcome");
            }
            if (score==0) reasons.add("A commonly applicable framework worth exploring");
            var suggestion=new Document("framework",rule.get("framework")).append("score",score)
                    .append("why",rule.getOrDefault("blurb","")).append("reasons",reasons);
            if (score>0) scores.add(suggestion);
            else fallback.add(suggestion);
        }
        scores.sort(Comparator.comparingInt((Document d)->d.getInteger("score")).reversed());
        var result=new Document("suggestions",scores.isEmpty()?fallback.stream().limit(3).toList():scores.stream().limit(4).toList())
                .append("disclaimer",config.get("DISCLAIMER")).append("next_steps",List.of("Book a consultation with RES",
                        "Share detailed project drawings and goals","Receive a tailored certification roadmap"));
        row.putAll(result);
        db.getCollection("certification_results").insertOne(row);
        lead("Certification Finder",row,"Building Certification");
        return result;
    }

    private static double number(Object value,double fallback) {
        try {
            double n=Double.parseDouble(String.valueOf(value));
            return Double.isFinite(n)?n:fallback;
        } catch (NumberFormatException e) { return fallback; }
    }

    @PostMapping("/assessment")
    Document assessment(@RequestBody Map<String,Object> input,HttpServletRequest request) {
        quota.take(request);
        var row=contact(input,"",true);
        if (!(input.getOrDefault("answers",Map.of()) instanceof Map<?,?> answers)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var totals=new LinkedHashMap<String,Double>();
        var maxima=new HashMap<String,Double>();
        for (var question:db.getCollection("assessment_questions").find(eq("active",true)).limit(100)) {
            var picked=answers.get(question.get("id"));
            if (picked==null) continue;
            var options=question.getList("options",Document.class,List.of());
            double index=number(picked,-1);
            double score=index>=0 && index<options.size() && index==Math.floor(index)?number(options.get((int)index).get("score"),0):0;
            double weight=number(question.get("weight"),1);
            if (weight==0) weight=1;
            String category=Objects.toString(question.get("category"),"General");
            totals.merge(category,score*weight,Double::sum);
            maxima.merge(category,4*weight,Double::sum);
        }
        var scores=new Document();
        var gaps=new ArrayList<String>();
        var recommendations=new ArrayList<String>();
        var services=new TreeSet<String>();
        int total=0;
        for (var category:totals.keySet()) {
            int score=maxima.get(category)==0?0:(int)Math.rint(totals.get(category)/maxima.get(category)*100);
            scores.put(category,score);
            total+=score;
            if (score>=60) continue;
            gaps.add(category);
            if (config.get("CATEGORY_RECS",Document.class).get(category) instanceof String rec) recommendations.add(rec);
            if (config.get("CATEGORY_SERVICE",Document.class).get(category) instanceof String service) services.add(service);
        }
        int overall=scores.isEmpty()?0:(int)Math.rint((double)total/scores.size());
        String band="Getting Started";
        for (var bounds:config.getList("BANDS",List.class))
            if (overall>=(int)bounds.get(0) && overall<=(int)bounds.get(1)) band=bounds.get(2).toString();
        var result=new Document("overall_score",overall).append("band",band).append("category_scores",scores)
                .append("gaps",gaps).append("recommendations",recommendations).append("suggested_services",List.copyOf(services));
        row.putAll(result);
        db.getCollection("assessment_results").insertOne(row);
        lead("Readiness Assessment",row,"");
        return result.append("disclaimer","This readiness score is indicative only and not a formal audit.");
    }
}

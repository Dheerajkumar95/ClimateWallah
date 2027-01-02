package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.client.MongoDatabase;
import jakarta.servlet.http.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyAnalysis {
    private final EnergyWorkspace workspace;
    private final EnergyActivity activity;
    private final MongoDatabase db;
    private final int port;
    private final String token;
    // The Python worker accepts HTTP/1.1. An upgrade offer makes production uvicorn drop the request body.
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json=JsonMapper.builder().build();

    private final EnergySchema schema;

    EnergyAnalysis(EnergySchema schema,EnergyWorkspace workspace,EnergyActivity activity,MongoDatabase db,
                   @Value("${CW_AI_BRIDGE_PORT:18912}") int port,@Value("${CW_AI_BRIDGE_TOKEN:}") String token) {
        this.schema=schema;
        this.workspace=workspace;
        this.activity=activity;
        this.db=db;
        this.port=port;
        this.token=token;
    }

    @ModelAttribute void authorize(HttpServletRequest request,HttpServletResponse response) {
        workspace.authorize(request,response);
        response.setHeader("Cache-Control","no-store");
    }

    private static Document fields(String names) {
        var projection=new Document("_id",0);
        for (var key:names.split(" ")) projection.put(key,1);
        return projection;
    }

    Document inputs(String id,Actor actor) {
        var scope=workspace.audit(id,actor);
        var audit=db.getCollection("energy_audits").find(and(eq("_id",scope.get("_id")),ne("status","deleted"),
                eq("client_id",scope.get("client_id")),eq("auditor_id",scope.get("auditor_id"))))
                .projection(fields("id client_id auditor_id workflow_version name city address area start expected status form workbook is_demo demo_batch_id input_revision analysis_generation analysis_report_id")).first();
        if (audit==null) throw new ResponseStatusException(CONFLICT);
        return audit;
    }

    Document snapshot(Document audit) {
        var bills=db.getCollection("energy_bills").find(eq("audit_id",audit.get("id")))
                .projection(fields("id audit_id month confirmed sha256 data")).limit(301).into(new ArrayList<>());
        var rules=db.getCollection("energy_tariffs").find(eq("approved",true))
                .projection(fields("id provider tariff unit start end rate floor absolute_floor historical_required source approved"))
                .limit(1001).into(new ArrayList<>());
        if (bills.size()>300 || rules.size()>1000) throw new ResponseStatusException(CONFLICT);
        var safe=new Document(audit);
        safe.remove("analysis_generation");
        safe.remove("analysis_report_id");
        safe.putIfAbsent("input_revision",0);
        return new Document("audit",safe).append("bills",bills).append("rules",rules)
                .append("reference",safe.get("id")).append("revision",safe.get("input_revision"));
    }

    Document bridge(String operation,Document payload) {
        return exchange(operation,json.writeValueAsBytes(payload),true);
    }

    /** The worker repeats these checks. This gives the person the exact step that is still open. */
    void assertReady(Document audit,List<Document> bills) {
        confirmed(audit.getList("expected",String.class,List.of()),bills);
        if (audit.getInteger("workflow_version",1)<2) return;
        var done=audit.get("form",new Document()).get("sections",new Document());
        for (var section:schema.sections())
            require(done.get(section.getString("id"),new Document()).getBoolean("complete",false),
                    "Complete the building-data steps before continuing: "+section.get("title"));
    }

    static void confirmed(List<String> expected,List<Document> bills) {
        if (expected.size()!=12) throw new ResponseStatusException(BAD_REQUEST,"Choose the first month of the twelve-month audit period");
        var selected=bills.stream().filter(b -> Boolean.TRUE.equals(b.get("confirmed")) && expected.contains(b.get("month"))
                && b.get("data") instanceof Document).map(b -> b.get("data",Document.class)).toList();
        var months=new HashSet<Object>();
        var accounts=new HashSet<String>();
        var meters=new HashSet<String>();
        for (var data:selected) {
            months.add(data.get("month"));
            if (data.get("account") instanceof String s && !s.isEmpty()) accounts.add(s);
            if (data.get("meter") instanceof String s && !s.isEmpty()) meters.add(s.strip().toLowerCase(Locale.ROOT));
        }
        require(selected.size()==12 && months.containsAll(expected) && accounts.size()<=1,
                "Upload and confirm all twelve monthly bills for the same electricity account before continuing");
        for (var data:selected) for (var key:List.of("provider","account"))
            require(data.get(key) instanceof String s && !s.isEmpty(),"Confirm the electricity provider and consumer account on each monthly bill");
        for (var data:selected) require(data.get("kwh")!=null && data.get("payable")!=null,
                "Confirm the energy (kWh) and bill amount for every month; missing values cannot be treated as zero");
        require(meters.size()<=1,"These bills contain different meter identifiers. Reconcile meter replacements or create separate connection audits before generating a report.");
    }

    private static void require(boolean ok,String reason) {
        if (!ok) throw new ResponseStatusException(CONFLICT,reason);
    }

    private Document exchange(String operation,byte[] data,boolean fingerprint) {
        if (token.length()<32 || port<1 || port>65535) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        if (data.length>(operation.equals("label")?8_000_000:2_000_000)) throw new ResponseStatusException(org.springframework.http.HttpStatus.valueOf(413));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/v1/"+operation))
                .header("Authorization","Bearer "+token).header("Content-Type",operation.equals("label")?"image/jpeg":"application/json")
                .header("X-Owner-Consent",Boolean.toString(operation.equals("label")))
                .timeout(Duration.ofSeconds(operation.equals("label")?65:35)).POST(HttpRequest.BodyPublishers.ofByteArray(data)).build();
        try {
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if (!fingerprint && Set.of(400,409,422,503).contains(response.statusCode()))
                throw new ResponseStatusException(org.springframework.http.HttpStatus.valueOf(response.statusCode()));
            if (response.statusCode()==422) throw new ResponseStatusException(CONFLICT,"Validate the audit inputs");
            if (response.statusCode()!=200) throw new ResponseStatusException(BAD_GATEWAY);
            var result=Document.parse(response.body());
            if (!fingerprint) return result;
            if (!(result.get("input_fingerprint") instanceof String hash) || hash.isBlank())
                throw new ResponseStatusException(BAD_GATEWAY);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        } catch (IOException | org.bson.json.JsonParseException e) {
            throw new ResponseStatusException(BAD_GATEWAY);
        }
    }

    private boolean stale(Document report,Document audit) {
        var fingerprint=bridge("fingerprint",snapshot(audit)).getString("input_fingerprint");
        return !fingerprint.equals(report.get("input_fingerprint"));
    }

    @GetMapping("/audits/{id}/analysis")
    Document state(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        var job=workspace.generation(id,actor);
        if ("generating".equals(job.get("status"))) return job;
        var audit=inputs(id,actor);
        var empty=new Document("status","not_generated");
        if (!(audit.get("analysis_report_id") instanceof String rid)) return empty;
        var report=db.getCollection("energy_ai_reports").find(and(eq("id",rid),eq("audit_id",id)))
                .projection(new Document("_id",0)).first();
        if (report==null) return empty;
        report.put("status",stale(report,audit)?"stale":"ready");
        report.remove("input_fingerprint");
        return report;
    }

    private static double fraction(Object value,double min) {
        if (!(value instanceof Number n) || !(n.doubleValue()>=min && n.doubleValue()<=1))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return n.doubleValue();
    }

    @PostMapping("/audits/{id}/analysis/generate")
    Document generate(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> body) {
        actor.require("client","auditor");
        if (!Set.of("consent","headroom_fraction","tod_shift_fraction").containsAll(body.keySet())
                || !(body.getOrDefault("consent",false) instanceof Boolean consent))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var audit=inputs(id,actor);
        if (consent && (actor.batch()!=null || Boolean.TRUE.equals(audit.get("is_demo")) || audit.get("demo_batch_id")!=null))
            throw new ResponseStatusException(FORBIDDEN);
        var rid=UUID.randomUUID().toString();
        double headroom=fraction(body.getOrDefault("headroom_fraction",0.25),0.1);
        double shift=fraction(body.getOrDefault("tod_shift_fraction",0.2),Double.MIN_VALUE);
        var payload=snapshot(audit);
        assertReady(audit,payload.getList("bills",Document.class));
        payload.append("eventId",rid).append("consent",consent)
                .append("actor",new Document("id",actor.id()).append("role",actor.role()))
                .append("headroom_fraction",headroom)
                .append("tod_shift_fraction",shift);
        if ("generating".equals(workspace.generation(id,actor).get("status"))) throw new ResponseStatusException(CONFLICT);
        var audits=db.getCollection("energy_audits");
        var scope=and(eq("id",id),ne("status","deleted"),eq("client_id",audit.get("client_id")),eq("auditor_id",audit.get("auditor_id")));
        var lease=UUID.randomUUID().toString();
        var job=new Document("token",lease).append("state","generating").append("started_at",Instant.now().toString());
        var claim=and(scope,eq("analysis_generation",audit.get("analysis_generation")),eq("input_revision",audit.get("input_revision")));
        if (audits.updateOne(claim,set("analysis_generation",job)).getModifiedCount()!=1) throw new ResponseStatusException(CONFLICT);
        var mine=and(eq("id",id),eq("analysis_generation.token",lease),eq("analysis_generation.state","generating"));
        try {
            var report=bridge("analysis",payload);
            if (!rid.equals(report.get("id")) || !id.equals(report.get("audit_id")) || !actor.id().equals(report.get("generated_by")))
                throw new ResponseStatusException(BAD_GATEWAY);
            var current=inputs(id,actor);
            boolean changed=stale(report,current);
            report.put("status",changed?"stale":"ready");
            for (var key:List.of("is_demo","demo_batch_id")) if (audit.containsKey(key)) report.put(key,audit.get(key));
            db.getCollection("energy_ai_reports").insertOne(new Document(report));
            activity.change("energy_audits",and(scope,mine,eq("input_revision",current.get("input_revision"))),
                    combine(set("analysis_report_id",rid),set("analysis_generation.state","completed"),
                            set("report_inputs_changed",changed),set("updated_at",Instant.now().toString())),
                    EnergyActivity.event(current,actor,"Analysis generated",new Document("report_id",rid)
                            .append("method",report.get("method")).append("stale",changed),null));
            report.remove("input_fingerprint");
            return report;
        } finally {
            audits.updateOne(mine,set("analysis_generation.state","failed"));
        }
    }

    @GetMapping("/audits/{id}/analysis/pdf")
    ResponseEntity<byte[]> generated(@PathVariable String id,@RequestAttribute("actor") Actor actor) throws IOException {
        var report=state(id,actor);
        if (!"ready".equals(report.get("status"))) throw new ResponseStatusException(CONFLICT);
        try (var pdf=new EnergyPdf()) { return pdf.analysis(report); }
    }

    @GetMapping("/audits/{id}/professional-reviews/{rid}/pdf")
    ResponseEntity<byte[]> professional(@PathVariable String id,@PathVariable String rid,@RequestAttribute("actor") Actor actor,
                                        @Value("${FRONTEND_URL:}") String origin) throws IOException {
        workspace.audit(id,actor);
        var record=db.getCollection("energy_reviews").find(and(eq("audit_id",id),eq("id",rid)))
                .projection(fields("id building status revoked_at created_at auditor_name credential scope observations limitations analysis signature_images signed_at")).first();
        if (record==null) throw new ResponseStatusException(NOT_FOUND);
        if ("pending".equals(record.get("status"))) throw new ResponseStatusException(CONFLICT);
        if (record.get("revoked_at")!=null) throw new ResponseStatusException(GONE);
        try (var pdf=new EnergyPdf()) { return pdf.review(record,origin); }
    }

    private static Double total(List<Document> rows,String key) {
        if (rows.isEmpty()) return null;
        double sum=0;
        for (var row:rows) {
            if (!(row.get(key) instanceof Number n)) return null;
            sum+=n.doubleValue();
        }
        return sum;
    }

    static Document summary(List<Document> rows,List<String> expected,Object area) {
        var missing=new TreeSet<>(expected);
        var accounts=new HashSet<String>();
        var findings=new ArrayList<Document>();
        for (var row:rows) {
            var month=row.getString("month");
            missing.remove(month);
            if (row.get("account") instanceof String account && !account.isBlank()) accounts.add(account);
            if (row.get("demand_unit")!=null && row.get("recorded_demand") instanceof Number recorded) {
                if (row.get("contract_demand") instanceof Number contracted && contracted.doubleValue()>0
                        && recorded.doubleValue()/contracted.doubleValue()<.75)
                    findings.add(new Document("month",month).append("type","Demand review").append("detail","Recorded demand below 75% of comparable contract demand; investigate annual peak and tariff floor before reducing contract."));
                if (row.get("billed_demand") instanceof Number billed && billed.doubleValue()>recorded.doubleValue())
                    findings.add(new Document("month",month).append("type","Billing floor").append("detail","Billed demand exceeds recorded demand; verify applicable minimum demand rule."));
            }
            if (row.get("pf") instanceof Number pf && pf.doubleValue()<.9)
                findings.add(new Document("month",month).append("type","Power factor").append("detail","Low PF screening flag; verify tariff and investigate electrical system."));
            if (row.get("wheeling_kwh") instanceof Number wheeling && wheeling.doubleValue()>0)
                findings.add(new Document("month",month).append("type","Open access").append("detail","Request supplier invoice and settlement statement before calculating total procurement savings."));
        }
        boolean mismatch=accounts.size()>1;
        if (mismatch) findings.add(new Document("month","Multiple").append("type","Account mismatch").append("detail","More than one account in a single-connection audit. Separate and reconcile before aggregating."));
        boolean complete=missing.isEmpty() && !mismatch;
        Double kwh=mismatch?null:total(rows,"kwh");
        Double epi=complete && rows.size()==expected.size() && kwh!=null && area instanceof Number size && size.doubleValue()>0
                ? kwh/size.doubleValue() : null;
        return new Document("confirmed_bills",rows.size()).append("missing_months",new ArrayList<>(missing))
                .append("total_kwh",kwh).append("total_payable",mismatch?null:total(rows,"payable"))
                .append("complete",complete).append("epi_screening",epi).append("findings",findings);
    }

    @GetMapping("/audits/{id}/report")
    ResponseEntity<byte[]> report(@PathVariable String id,@RequestAttribute("actor") Actor actor) throws IOException {
        var audit=inputs(id,actor);
        if (audit.getInteger("workflow_version",1)>=2 || audit.get("analysis_report_id")!=null) return generated(id,actor);
        var expected=audit.getList("expected",String.class,List.of());
        var rows=new ArrayList<Document>();
        db.getCollection("energy_bills").find(and(eq("audit_id",id),eq("confirmed",true),in("month",expected)))
                .projection(fields("data month")).sort(new Document("month",1)).limit(300)
                .forEach(b -> {
                    if (b.get("data") instanceof Document data && b.get("month").equals(data.get("month"))) rows.add(data);
                });
        try (var pdf=new EnergyPdf()) { return pdf.preliminary(audit,rows,summary(rows,expected,audit.get("area"))); }
    }


    private Document settings(Actor actor,String action,Document body) {
        actor.require("admin");
        var data=new Document("action",action).append("actor",actor.id()).append("database",db.getName()).append("settings",body);
        var response=exchange("settings",json.writeValueAsBytes(data),false);
        response.keySet().retainAll(Set.of("provider","enabled","model","has_key","configured","key_source",
                "credential_error","updated_at","ok","message"));
        return response;
    }

    @GetMapping("/admin/ai-settings")
    Document configuration(@RequestAttribute("actor") Actor actor) {
        return settings(actor,"read",new Document());
    }

    @PutMapping("/admin/ai-settings")
    Document configure(@RequestAttribute("actor") Actor actor,@RequestBody Document body) {
        actor.require("admin");
        if (!(body.get("model") instanceof String model) || !model.matches("gemini-[A-Za-z0-9._-]{1,100}")
                || !(body.getOrDefault("enabled",true) instanceof Boolean)
                || !(body.getOrDefault("clear_key",false) instanceof Boolean))
            throw new ResponseStatusException(BAD_REQUEST);
        if (body.get("api_key")!=null && (!(body.get("api_key") instanceof String secret) ||
                (!secret.isBlank() && (!secret.strip().matches("\\S{15,512}") || Boolean.TRUE.equals(body.get("clear_key"))))))
            throw new ResponseStatusException(BAD_REQUEST);
        body.keySet().retainAll(Set.of("model","api_key","enabled","clear_key"));
        return settings(actor,"save",body);
    }

    @PostMapping("/admin/ai-settings/test")
    Document connection(@RequestAttribute("actor") Actor actor) {
        return settings(actor,"test",new Document());
    }

    @PostMapping("/audits/{id}/assets/scan")
    Document scan(@PathVariable String id,@RequestAttribute("actor") Actor actor,
                  @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                  @RequestParam(defaultValue="false") boolean consent) {
        actor.require("client","auditor");
        var audit=workspace.audit(id,actor);
        if (actor.batch()!=null || workspace.batch(audit)!=null || audit.get("demo_batch_id")!=null)
            throw new ResponseStatusException(FORBIDDEN);
        if (!consent) throw new ResponseStatusException(BAD_REQUEST);
        if (file.getSize()>5_000_000) throw new ResponseStatusException(org.springframework.http.HttpStatus.valueOf(413));
        return exchange("label",clean(file),false);
    }

    private static byte[] clean(org.springframework.web.multipart.MultipartFile file) {
        try (var stream=file.getInputStream();var input=javax.imageio.ImageIO.createImageInputStream(stream)) {
            var readers=javax.imageio.ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException();
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if (!Set.of("jpeg","jpg","png","webp").contains(reader.getFormatName().toLowerCase(Locale.ROOT))
                        || w<1 || h<1 || (long)w*h>20_000_000) throw new IOException();
                double scale=Math.min(1,1800d/Math.max(w,h));
                var image=new java.awt.image.BufferedImage(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),
                        java.awt.image.BufferedImage.TYPE_INT_RGB);
                var g=image.createGraphics();
                try {
                    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(reader.read(0),0,0,image.getWidth(),image.getHeight(),null);
                } finally { g.dispose(); }
                var out=new ByteArrayOutputStream();
                if (!javax.imageio.ImageIO.write(image,"jpeg",out)) throw new IOException();
                return out.toByteArray();
            } finally { reader.dispose(); }
        } catch (IOException | RuntimeException e) { throw new ResponseStatusException(BAD_REQUEST); }
    }
}

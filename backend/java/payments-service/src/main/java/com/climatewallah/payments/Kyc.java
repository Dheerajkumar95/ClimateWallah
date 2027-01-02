package com.climatewallah.payments;

import java.io.IOException;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import com.climatewallah.platform.web.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static com.climatewallah.payments.Billing.*;
import static org.springframework.http.HttpStatus.*;

/**
 * Identity check of reviewers and auditors. The applicant fills the form, an administrator with access to people decides.
 * The full Aadhaar number is never stored: only the last four digits, and only a copy with a masked number.
 */
@RestController
@Profile("payments-preview")
@RequestMapping("/api")
final class Kyc extends Secured {
    private static final Set<String> OPEN=Set.of("draft","changes_requested");
    private static final List<String> TEXTS=List.of("legal_name","date_of_birth","gender","citizenship","phone","alternate_phone",
            "address_line1","address_line2","city","state","postal_code","country");
    private static final Map<String,String> NEEDED=new LinkedHashMap<>();
    static {
        NEEDED.put("legal_name","Full name as on your ID");
        NEEDED.put("date_of_birth","Date of birth");
        NEEDED.put("gender","Gender");
        NEEDED.put("citizenship","Citizenship");
        NEEDED.put("phone","Mobile number");
        NEEDED.put("address_line1","Address");
        NEEDED.put("city","City");
        NEEDED.put("state","State");
        NEEDED.put("postal_code","PIN or postal code");
        NEEDED.put("country","Country");
    }
    private static final Map<String,String> IDENTITY=Map.of("aadhaar","Masked Aadhaar","passport","Passport","driving_licence","Driving licence","voter_id","Voter ID");
    private static final Pattern NUMBER=Pattern.compile("(?<![0-9])[2-9][0-9]{3}[ -]?[0-9]{4}[ -]?[0-9]{4}(?![ -]?[0-9])");

    private final Professionals files;
    private final KycFields form;
    private final SmsCodes sms;
    private final Duplicates others;
    private final MongoCollection<Document> records,documents,limits;

    Kyc(Billing b,Professionals files,KycFields form,SmsCodes sms,Duplicates others) {
        super(b);
        this.files=files;
        this.form=form;
        this.sms=sms;
        this.others=others;
        records=b.db.getCollection("professional_kyc");
        documents=b.db.getCollection("professional_kyc_documents");
        limits=b.db.getCollection("sms_limits");
        records.createIndex(new Document("status",1).append("submitted_at",1));
        documents.createIndex(new Document("reviewer_id",1));
        documents.createIndex(new Document("id",1));
        limits.createIndex(new Document("until",1),new IndexOptions().expireAfter(0L,java.util.concurrent.TimeUnit.SECONDS));
    }

    /** The check digit of the number tells an Aadhaar number from most other numbers with twelve digits. */
    static boolean aadhaar(String text) {
        int[][] d={{0,1,2,3,4,5,6,7,8,9},{1,2,3,4,0,6,7,8,9,5},{2,3,4,0,1,7,8,9,5,6},{3,4,0,1,2,8,9,5,6,7},{4,0,1,2,3,9,5,6,7,8},
                {5,9,8,7,6,0,4,3,2,1},{6,5,9,8,7,1,0,4,3,2},{7,6,5,9,8,2,1,0,4,3},{8,7,6,5,9,3,2,1,0,4},{9,8,7,6,5,4,3,2,1,0}};
        int[][] p={{0,1,2,3,4,5,6,7,8,9},{1,5,7,6,2,8,3,0,9,4},{5,8,0,3,7,9,6,1,4,2},{8,9,1,6,0,4,3,5,2,7},{9,4,5,3,1,2,6,8,7,0},
                {4,2,8,6,5,7,3,9,0,1},{2,7,9,3,8,0,6,4,1,5},{7,0,4,6,9,1,3,2,5,8}};
        var found=NUMBER.matcher(text);
        while (found.find()) {
            String digits=found.group().replaceAll("[ -]","");
            int sum=0;
            for (int i=0;i<12;i++) sum=d[sum][p[i%8][digits.charAt(11-i)-'0']];
            if (sum==0) return true;
        }
        return false;
    }

    /** A nested object of a request body arrives as a plain map. */
    @SuppressWarnings("unchecked")
    static Document part(Document data,String key) { return data.get(key) instanceof Map<?,?> map?new Document((Map<String,Object>)map):new Document(); }

    static String phone(String value) {
        String number=value.replaceAll("[ ()-]","");
        if (number.matches("0?[6-9][0-9]{9}")) return "+91"+number.substring(number.length()-10);
        check(number.matches("[+][1-9][0-9]{7,14}") && (!number.startsWith("+91") || number.matches("[+]91[6-9][0-9]{9}")),BAD_REQUEST,
                "Enter a valid mobile number. Add the country code for a number outside India.");
        return number;
    }

    private static LocalDate date(String value,String what) {
        try { return LocalDate.parse(value); }
        catch (DateTimeException wrong) { throw new ResponseStatusException(BAD_REQUEST,"Enter a valid "+what+"."); }
    }

    private static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Kolkata")); }

    private Document record(Actor a,Document user) {
        var saved=records.find(eq("_id",a.id())).first();
        if (saved!=null) return saved;
        var details=new Document();
        if (user.get("name") instanceof String name) details.append("legal_name",name);
        for (String key:List.of("gender","citizenship","city","phone","alternate_phone")) if (user.get(key) instanceof String value) details.append(key,value);
        return new Document("_id",a.id()).append("role",a.role()).append("status","draft").append("details",details).append("answers",new Document());
    }

    private static void open(Document record) {
        check(OPEN.contains(record.getString("status")),CONFLICT,"Your verification was already sent and cannot be changed now.");
    }

    private List<Document> papers(String user) {
        return documents.find(eq("reviewer_id",user)).projection(new Document("_id",0).append("key",0).append("reviewer_id",0)).sort(new Document("uploaded_at",1)).into(new ArrayList<>());
    }

    /** A file for a field that left the form stays in the record, but it no longer needs a check. */
    private static List<Document> asked(List<Document> papers,List<Document> fields) {
        var ids=fields.stream().map(f -> f.get("id")).toList();
        return papers.stream().filter(p -> ids.contains(p.get("document_type"))).toList();
    }

    private static boolean indian(Document details) { return "Indian".equalsIgnoreCase(details.get("citizenship","")); }

    private static boolean required(Document field,Document details) {
        return yes(field,"required") && (!field.get("id").equals("pan") || indian(details));
    }

    private boolean verified(Document record) {
        var proof=doc(record,"phone_verified");
        return proof.get("phone")!=null && proof.get("phone").equals(doc(record,"details").get("phone"));
    }

    private List<String> missing(Document record,Document user,List<Document> fields,List<Document> papers) {
        var out=new ArrayList<String>();
        var details=doc(record,"details");
        NEEDED.forEach((key,label) -> { if (details.get(key,"").isBlank()) out.add(label); });
        if (sms.on() && !verified(record)) out.add("Mobile number verification");
        for (var field:fields) {
            if (!required(field,details)) continue;
            boolean there=field.get("kind").equals("text") ? !doc(record,"answers").get(field.getString("id"),"").isBlank()
                    : papers.stream().anyMatch(p -> p.get("document_type").equals(field.get("id")));
            if (!there) out.add(field.getString("label"));
        }
        for (var paper:asked(papers,fields)) if ("redo".equals(paper.get("mark"))) out.add("New copy: "+paper.get("label"));
        var bank=doc(user,"payout_profile");
        if (bank.get("bank_last4")==null) out.add("Bank account");
        if (indian(details) && bank.get("pan_last4")==null) out.add("PAN number");
        return out;
    }

    private Document view(Document record,Document user) {
        var fields=form.of(record.getString("role"));
        var papers=papers(record.getString("_id"));
        papers.forEach(p -> p.keySet().removeAll(Set.of("sha256","marked_by")));
        // The list that was valid when the form was sent stays with it, so a later change does not confuse the check.
        if (!OPEN.contains(record.getString("status")) && record.get("form") instanceof List<?>) fields=record.getList("form",Document.class);
        var out=pick(record,"role status details answers comment submitted_at decided_at updated_at");
        out.append("fields",fields).append("documents",papers).append("bank",Professionals.bank(user))
                .append("phone_check",sms.on()).append("phone_verified",verified(record))
                .append("missing",OPEN.contains(record.getString("status"))?missing(record,user,fields,papers):List.of());
        var history=new ArrayList<Document>();
        for (var row:record.getList("history",Document.class,List.of())) history.add(pick(row,"at action comment"));
        return out.append("history",history);
    }

    @GetMapping("/professional/kyc")
    Document mine(@RequestAttribute("actor") Actor a) {
        a.only("reviewer","auditor");
        var user=b.person(a);
        return view(record(a,user),user);
    }

    private static Document details(Document data,Document old) {
        var out=new Document(old);
        for (String key:TEXTS) {
            if (!data.containsKey(key)) continue;
            String value=str(data,key,0,key.startsWith("address")?250:120);
            check(value.chars().noneMatch(Character::isISOControl) && !aadhaar(value),BAD_REQUEST,"Do not enter an Aadhaar number here.");
            if (!value.isEmpty()) switch (key) {
                case "phone","alternate_phone" -> value=phone(value);
                case "gender" -> check(Set.of("female","male","other","undisclosed").contains(value),BAD_REQUEST,"Choose a gender option.");
                case "date_of_birth" -> {
                    var born=date(value,"date of birth");
                    check(!born.isAfter(today().minusYears(18)) && born.isAfter(today().minusYears(100)),BAD_REQUEST,"You must be at least 18 years old.");
                }
                default -> { }
            }
            out.put(key,value);
        }
        String code=out.get("postal_code","");
        check(code.isEmpty() || (out.get("country","").equalsIgnoreCase("India")?code.matches("[1-9][0-9]{5}"):code.matches("[A-Za-z0-9 -]{2,12}")),
                BAD_REQUEST,"Enter a valid PIN or postal code.");
        check(out.get("phone","").isEmpty() || !out.get("phone","").equals(out.get("alternate_phone")),BAD_REQUEST,"The alternate number must be different.");
        return out;
    }

    private Document store(Document record,Document changes) {
        var insert=new Document("role",record.get("role")).append("created_at",now());
        for (String key:List.of("status","details","answers")) if (!changes.containsKey(key)) insert.append(key,record.get(key));
        changes.append("updated_at",now());
        records.updateOne(eq("_id",record.get("_id")),new Document("$set",changes).append("$setOnInsert",insert),new UpdateOptions().upsert(true));
        return records.find(eq("_id",record.get("_id"))).first();
    }

    @PutMapping("/professional/kyc")
    synchronized Document save(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        a.only("reviewer","auditor");
        a.external();
        var user=b.person(a);
        var record=record(a,user);
        open(record);
        var answers=new Document(doc(record,"answers"));
        for (var field:form.of(a.role())) if (field.get("kind").equals("text") && part(data,"answers").containsKey(field.getString("id"))) {
            String value=str(part(data,"answers"),field.getString("id"),0,500);
            check(!aadhaar(value),BAD_REQUEST,"Do not enter an Aadhaar number here.");
            answers.put(field.getString("id"),value);
        }
        var details=details(part(data,"details"),doc(record,"details"));
        others.refusePhone(a.id(),details.get("phone",""));
        return view(store(record,new Document("details",details).append("answers",answers)),user);
    }

    private static String sha(byte[] data) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** A file that the administrator cannot open would only come back, so it is refused at once. */
    static void readable(MultipartFile file,boolean identity) throws IOException {
        String name=Objects.toString(file.getOriginalFilename(),"");
        if (!name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            PagePreview.render(file.getBytes(),name,1);
            return;
        }
        try (var pdf=Loader.loadPDF(file.getBytes())) {
            check(pdf.getNumberOfPages()>0 && pdf.getNumberOfPages()<=100,BAD_REQUEST,"The PDF must have between 1 and 100 pages.");
            check(!identity || !aadhaar(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf)),BAD_REQUEST,
                    "This file shows the full Aadhaar number. Download the masked Aadhaar from the UIDAI website and upload that.");
        } catch (InvalidPasswordException locked) {
            throw new ResponseStatusException(BAD_REQUEST,"This PDF has a password. Upload a copy without a password.");
        } catch (IOException broken) {
            throw new ResponseStatusException(BAD_REQUEST,"This PDF cannot be opened. Upload another copy.");
        }
    }

    @PostMapping("/professional/kyc/documents")
    synchronized Document upload(@RequestAttribute("actor") Actor a,@RequestParam String field,@RequestParam MultipartFile file,
                    @RequestParam(defaultValue="") String number,@RequestParam(defaultValue="") String expires_on,
                    @RequestParam(defaultValue="") String identity_type,@RequestParam(defaultValue="false") boolean masked) throws IOException {
        a.only("reviewer","auditor");
        a.external();
        var user=b.person(a);
        var record=record(a,user);
        open(record);
        var chosen=found(form.of(a.role()).stream().filter(f -> f.get("id").equals(field) && f.get("kind").equals("document")).findFirst().orElse(null));
        boolean identity=field.equals("identity");
        var extra=new Document();
        if (identity) {
            check(IDENTITY.containsKey(identity_type),BAD_REQUEST,"Choose the type of identity document.");
            check(number.matches("[A-Za-z0-9]{4}"),BAD_REQUEST,"Enter only the last 4 characters of the document number.");
            check(!identity_type.equals("aadhaar") || masked && number.matches("[0-9]{4}"),BAD_REQUEST,"Confirm that the first 8 digits of the Aadhaar number are hidden.");
            extra.append("identity_type",identity_type).append("identity_label",IDENTITY.get(identity_type)).append("number_last4",number.toUpperCase(Locale.ROOT));
        } else if (yes(chosen,"details")) {
            String value=number.strip();
            check(!value.isEmpty() && value.length()<=80 && value.chars().noneMatch(Character::isISOControl),BAD_REQUEST,"Enter the certificate number.");
            extra.append("number",value);
            if (!expires_on.isBlank()) {
                check(!date(expires_on,"expiry date").isBefore(today()),BAD_REQUEST,"This certificate has expired.");
                extra.append("expires_on",expires_on);
            }
        }
        String key=a.id()+"|"+field;
        kept(key);
        String name=Objects.toString(file.getOriginalFilename(),"");
        check(name.matches("(?i).+[.](pdf|png|jpg|jpeg|webp)") && file.getSize()>0,BAD_REQUEST,"Upload a PDF, JPG, PNG or WEBP file.");
        check(!field.equals("photo") || !name.toLowerCase(Locale.ROOT).endsWith(".pdf"),BAD_REQUEST,"Upload the photo as JPG, PNG or WEBP.");
        check(!aadhaar(name),BAD_REQUEST,"The file name contains an Aadhaar number. Rename the file first.");
        readable(file,identity);
        var row=files.file(file,a.id(),"kyc").append("sha256",sha(file.getBytes())).append("reviewer_id",a.id()).append("document_type",field).append("label",chosen.get("label"));
        row.putAll(extra);
        store(record,new Document());
        var old=documents.findOneAndReplace(eq("_id",key),row.append("_id",key),new FindOneAndReplaceOptions().upsert(true));
        if (old!=null) files.erase(old);
        return view(record(a,user),user);
    }

    /** A document that was found correct stays as it was checked, also while the applicant corrects others. */
    private void kept(String key) {
        check(documents.countDocuments(and(eq("_id",key),eq("mark","ok")))==0,CONFLICT,"This document was already accepted.");
    }

    @DeleteMapping("/professional/kyc/documents/{field}")
    synchronized Document remove(@RequestAttribute("actor") Actor a,@PathVariable String field) {
        a.only("reviewer","auditor");
        var user=b.person(a);
        open(record(a,user));
        kept(a.id()+"|"+field);
        files.erase(found(documents.findOneAndDelete(eq("_id",a.id()+"|"+field))));
        return view(record(a,user),user);
    }

    @GetMapping("/professional/kyc/documents/{id}")
    ResponseEntity<byte[]> open(@RequestAttribute("actor") Actor a,@PathVariable String id) {
        a.only("reviewer","auditor");
        return files.download(found(documents.find(and(eq("id",id),eq("reviewer_id",a.id()))).first()));
    }

    /** Counts per person and per number, so nobody can flood another person's phone. */
    private void take(String label,int most,int seconds) {
        var now=Instant.now();
        limits.deleteOne(and(eq("_id",label),lte("until",Date.from(now))));
        var row=limits.findOneAndUpdate(eq("_id",label),combine(inc("count",1),setOnInsert("until",Date.from(now.plusSeconds(seconds)))),
                new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        check(row.getInteger("count")<=most,TOO_MANY_REQUESTS,"Please wait before trying again.");
    }

    @PostMapping("/professional/kyc/phone/code")
    synchronized Document code(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        a.only("reviewer","auditor");
        a.external();
        var user=b.person(a);
        var record=record(a,user);
        open(record);
        check(sms.on(),CONFLICT,"Mobile verification is switched off.");
        String number=phone(str(data,"phone",1,30));
        others.refusePhone(a.id(),number);
        take("wait:"+a.id(),1,60);
        take("day:"+a.id(),5,86400);
        take("number:"+number,5,86400);
        sms.send(number);
        limits.deleteOne(eq("_id","try:"+a.id()));
        store(record,new Document("details",details(new Document("phone",number),doc(record,"details"))).append("phone_asked",number));
        return new Document("message","Code sent by SMS.").append("phone",number).append("wait_seconds",60);
    }

    @PostMapping("/professional/kyc/phone/confirm")
    synchronized Document prove(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        a.only("reviewer","auditor");
        a.external();
        var user=b.person(a);
        var record=record(a,user);
        open(record);
        String number=phone(str(data,"phone",1,30)),code=str(data,"code",6,6);
        check(code.matches("[0-9]{6}") && number.equals(record.get("phone_asked")),BAD_REQUEST,"Request a new code first.");
        take("try:"+a.id(),5,600);
        check(sms.matches(number,code),BAD_REQUEST,"The code is wrong or has expired.");
        return view(store(record,new Document("phone_verified",new Document("phone",number).append("at",now())).append("phone_asked",null)),user);
    }

    static Document entry(Actor by,String action,String comment) {
        return new Document("id",uid()).append("at",now()).append("by",by.id()).append("by_role",by.role()).append("action",action).append("comment",comment);
    }

    @PostMapping("/professional/kyc/submit")
    synchronized Document submit(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        a.only("reviewer","auditor");
        a.external();
        var user=b.person(a);
        var record=record(a,user);
        open(record);
        check(yes(data,"accurate") && yes(data,"independent") && yes(data,"data_use"),BAD_REQUEST,"Accept all three declarations to continue.");
        var fields=form.of(a.role());
        var papers=papers(a.id());
        var gaps=missing(record,user,fields,papers);
        check(gaps.isEmpty(),BAD_REQUEST,"Still missing: "+String.join(", ",gaps)+".");
        others.refuse(user,doc(record,"details"));
        for (var paper:asked(papers,fields)) check(!(paper.get("expires_on") instanceof String end) || !LocalDate.parse(end).isBefore(today()),BAD_REQUEST,
                "This certificate has expired: "+paper.get("label")+".");
        String at=now(),state=a.role()+"_status";
        var result=records.updateOne(and(eq("_id",a.id()),in("status",OPEN)),combine(set("status","under_review"),set("submitted_at",at),set("updated_at",at),
                set("form",fields),set("consents",new Document("accurate",true).append("independent",true).append("data_use",true).append("at",at)),
                push("history",entry(a,"submitted",""))));
        check(result.getModifiedCount()==1,CONFLICT);
        boolean reviewer=a.role().equals("reviewer");
        // A professional who already works keeps the account status while the check runs.
        b.users.updateOne(and(eq("id",a.id()),nin(state,"approved","suspended")),combine(set(state,reviewer?"pending_review":"pending"),set("updated_at",at)));
        if (reviewer) b.users.updateOne(eq("id",a.id()),set("guidelines_accepted_at",at));
        tell(b,"kyc-"+a.id()+"-"+at,"Verification waiting for a check",Objects.toString(user.get("name"),"")+" · "+(reviewer?"Reviewer":"Auditor"));
        return view(record(a,user),user);
    }

    /** Every administrator who may check people gets the notice. */
    static void tell(Billing b,String key,String title,String text) {
        for (var admin:b.identity.getCollection("admins").find(and(ne("active",false),or(ne("delegated",true),in("permissions.people","view","manage"))))
                .projection(new Document("id",1)).limit(100))
            if (admin.get("id") instanceof String to) b.notify(to,key+"-"+to,title,text,"info");
    }

    static String plain(Object name) { return Objects.toString(name,"").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}]+"," ").strip(); }

    /** Points for the person who checks. None of them decides anything. */
    private List<String> hints(Document record,Document user,List<Document> papers) {
        var out=new ArrayList<String>();
        var details=doc(record,"details");
        var bank=doc(user,"payout_profile");
        if (bank.get("encrypted") instanceof String token && b.open("profile:"+user.get("id"),token).get("pan","").matches(".{3}[^P].*"))
            out.add("The fourth letter of the PAN is not P, so it does not belong to an individual.");
        if (!plain(details.get("legal_name")).equals(plain(user.get("name")))) out.add("The name on the ID differs from the account name.");
        if (bank.get("account_holder_name")!=null && !plain(bank.get("account_holder_name")).equals(plain(details.get("legal_name"))))
            out.add("The bank account holder differs from the name on the ID.");
        if (!verified(record)) out.add("The mobile number is not verified by SMS.");
        for (var paper:papers) if (paper.get("expires_on") instanceof String end && LocalDate.parse(end).isBefore(today())) out.add("Expired: "+paper.get("label")+".");
        return out;
    }

    private static Document summary(Document record,Document user) {
        return pick(user,"id name email public_id role").append("status",record.get("status")).append("submitted_at",record.get("submitted_at"))
                .append("decided_at",record.get("decided_at")).append("account_status",user.get(user.get("role")+"_status"));
    }

    @GetMapping("/admin/portal/professional-kyc")
    Document list(@RequestAttribute("actor") Actor a) {
        a.admin();
        // A form that was never sent is private to its owner.
        var rows=records.find(exists("submitted_at")).projection(projection("status submitted_at decided_at").append("_id",1)).sort(new Document("submitted_at",-1)).limit(1000).into(new ArrayList<>());
        var people=new HashMap<String,Document>();
        for (var user:b.users.find(in("id",rows.stream().map(r -> r.getString("_id")).toList())).projection(projection("id name email public_id role reviewer_status auditor_status")))
            people.put(user.getString("id"),user);
        var items=rows.stream().filter(r -> people.containsKey(r.getString("_id"))).map(r -> summary(r,people.get(r.getString("_id")))).toList();
        return new Document("items",items).append("manage_form",!a.delegated());
    }

    private Document sent(String id) {
        return found(records.find(and(eq("_id",id),exists("submitted_at"))).first());
    }
    private Document owner(String id) { return found(b.users.find(and(eq("id",id),in("role",KycFields.ROLES))).first()); }

    private Document report(String id) {
        var record=sent(id);
        var user=owner(id);
        var papers=papers(id);
        var out=summary(record,user);
        out.putAll(pick(record,"details answers comment consents"));
        return out.append("fields",record.get("form")).append("documents",papers).append("bank",Professionals.bank(user)).append("phone_verified",verified(record))
                .append("hints",hints(record,user,papers)).append("similar",others.similar(user,record,papers)).append("history",people(b,record.getList("history",Document.class,List.of())))
                .append("role_history",user.get("role_history",List.of()))
                .append("role_change",b.db.getCollection(RoleChange.ROWS).find(and(eq("user_id",id),eq("open",true),ne("status","draft"))).projection(projection("id status")).first());
    }

    static List<Document> people(Billing b,List<Document> history) {
        var names=new HashMap<String,Object>();
        for (var admin:b.identity.getCollection("admins").find(in("id",history.stream().map(h -> h.getString("by")).toList())).projection(projection("id name"))) names.put(admin.getString("id"),admin.get("name"));
        return history.stream().map(h -> pick(h,"at action comment").append("by",names.getOrDefault(h.getString("by"),"Applicant"))).toList();
    }

    @GetMapping("/admin/portal/professional-kyc/{user_id}")
    Document one(@RequestAttribute("actor") Actor a,@PathVariable String user_id) { a.admin(); return report(user_id); }

    @GetMapping("/admin/portal/professional-kyc/{user_id}/documents/{id}")
    ResponseEntity<byte[]> paper(@RequestAttribute("actor") Actor a,@PathVariable String user_id,@PathVariable String id) {
        a.admin();
        sent(user_id);
        var row=found(documents.find(and(eq("id",id),eq("reviewer_id",user_id))).first());
        var file=files.download(row);
        b.log(a,"kyc_document_opened","professional_kyc",user_id,"Verification document opened: "+row.get("label"),new Document("document_type",row.get("document_type")));
        return file;
    }

    /** One page as a picture, so the administrator sees it beside the values without opening a file. */
    @GetMapping("/admin/portal/professional-kyc/{user_id}/documents/{id}/picture")
    Document picture(@RequestAttribute("actor") Actor a,@PathVariable String user_id,@PathVariable String id,@RequestParam(defaultValue="1") int page) {
        a.admin();
        sent(user_id);
        var row=found(documents.find(and(eq("id",id),eq("reviewer_id",user_id))).first());
        return PagePreview.render(files.download(row).getBody(),row.getString("original_name"),page);
    }

    @PutMapping("/admin/portal/professional-kyc/{user_id}/documents/{id}/mark")
    synchronized Document mark(@RequestAttribute("actor") Actor a,@PathVariable String user_id,@PathVariable String id,@RequestBody Document data) {
        a.admin();
        String mark=str(data,"mark",0,10),note=str(data,"note",0,500);
        check(Set.of("ok","redo","").contains(mark),UNPROCESSABLE_ENTITY);
        check(!mark.equals("redo") || note.length()>=3,BAD_REQUEST,"Write what is wrong with this document.");
        check(!OPEN.contains(sent(user_id).getString("status")),CONFLICT,"The applicant is correcting this form now.");
        check(documents.updateOne(and(eq("id",id),eq("reviewer_id",user_id)),combine(set("mark",mark),set("note",mark.equals("redo")?note:""),
                set("marked_by",a.id()),set("marked_at",now()))).getMatchedCount()==1,NOT_FOUND);
        return report(user_id);
    }

    /** The full numbers are needed to compare them with the cheque and the PAN card. Each look is recorded. */
    @PostMapping("/admin/portal/professional-kyc/{user_id}/bank")
    Document reveal(@RequestAttribute("actor") Actor a,@PathVariable String user_id) {
        a.admin();
        sent(user_id);
        var saved=doc(owner(user_id),"payout_profile");
        check(saved.get("encrypted") instanceof String,NOT_FOUND);
        b.log(a,"kyc_bank_viewed","professional_kyc",user_id,"Full bank and PAN numbers viewed",new Document());
        return pick(b.open("profile:"+user_id,saved.getString("encrypted")),"account_holder_name account_number ifsc upi_id pan");
    }

    private static final Map<String,Set<String>> DECISIONS=Map.of("approved",Set.of("under_review"),"rejected",Set.of("under_review"),
            "changes_requested",Set.of("under_review","rejected","approved"));

    @PostMapping("/admin/portal/professional-kyc/{user_id}/decision")
    synchronized Document decide(@RequestAttribute("actor") Actor a,@PathVariable String user_id,@RequestBody Document data) {
        a.admin();
        var record=sent(user_id);
        var user=owner(user_id);
        String action=str(data,"decision",1,30),comment=str(data,"comment",0,2000);
        check(DECISIONS.containsKey(action),UNPROCESSABLE_ENTITY);
        check(DECISIONS.get(action).contains(record.getString("status")) && Objects.equals(record.get("submitted_at"),data.get("submitted_at")),CONFLICT,
                "This verification changed in the meantime. Open it again.");
        var asked=asked(papers(user_id),record.getList("form",Document.class,List.of()));
        var again=asked.stream().filter(p -> "redo".equals(p.get("mark"))).toList();
        check(!action.equals("approved") || again.isEmpty(),CONFLICT,"A document is marked for a new copy. Ask for changes or mark it as correct.");
        check(!action.equals("approved") || asked.stream().allMatch(p -> "ok".equals(p.get("mark"))),CONFLICT,"Check every document before you approve.");
        check(action.equals("approved") || comment.length()>=3 || action.equals("changes_requested") && !again.isEmpty(),BAD_REQUEST,"Write a reason for the applicant.");
        if (action.equals("changes_requested") && !again.isEmpty())
            comment=(comment+"\n"+String.join("\n",again.stream().map(p -> p.get("label")+": "+p.get("note")).toList())).strip();
        if (action.equals("approved")) others.refuse(user,doc(record,"details"));
        var erase=new ArrayList<Document>();
        if (data.get("erase") instanceof List<?> ids) {
            check(action.equals("changes_requested") || ids.isEmpty(),BAD_REQUEST,"Delete a file only together with a request for changes.");
            for (Object id:ids) erase.add(found(documents.find(and(eq("id",id),eq("reviewer_id",user_id))).first()));
        }
        String at=now(),role=user.getString("role"),state=role+"_status";
        var changed=records.updateOne(and(eq("_id",user_id),eq("status",record.get("status")),eq("submitted_at",record.get("submitted_at"))),
                combine(set("status",action),set("comment",comment),set("decided_at",at),set("decided_by",a.id()),set("updated_at",at),push("history",entry(a,action,comment))));
        check(changed.getModifiedCount()==1,CONFLICT);
        for (var paper:erase) {
            documents.deleteOne(eq("_id",paper.get("_id")));
            files.erase(paper);
        }
        var account=new Document(state,action).append("updated_at",at);
        if (role.equals("reviewer")) account.append("reviewer_admin_comment",comment).append("reviewed_at",at).append("reviewed_by",a.id());
        else {
            account.append("decision_by",a.id()).append("decision_at",at).append("decision_reason",comment);
            if (action.equals("approved")) account.append("requires_subscription",true).append("approved_at",at).append("approved_by",a.id());
        }
        // Suspending and releasing an account stays a separate decision.
        b.users.updateOne(and(eq("id",user_id),nin(state,"approved","suspended")),new Document("$set",account));
        if (action.equals("approved")) {
            var details=doc(record,"details");
            b.users.updateOne(eq("id",user_id),new Document("$set",pick(details,"phone alternate_phone gender citizenship").append("kyc_verified_at",at)));
            // Only the bank details that were part of this check count as verified.
            b.users.updateOne(and(eq("id",user_id),eq("payout_profile.encrypted",doc(user,"payout_profile").get("encrypted"))),set("payout_profile.verified",true));
        } else b.users.updateOne(eq("id",user_id),unset("kyc_verified_at"));
        b.log(a,"kyc_"+action,"professional_kyc",user_id,"Verification "+action.replace('_',' '),new Document("decision",action).append("comment",comment)
                .append("erased",erase.stream().map(p -> p.get("document_type")).toList()));
        String words=switch (action) {
            case "approved" -> "Your identity and documents are verified.";
            case "rejected" -> "Your verification was not accepted.";
            default -> "Please correct your verification form and send it again.";
        };
        b.notify(user_id,"kyc-"+uid(),"Verification update",comment.isEmpty()?words:words+" "+comment,switch (action) {case "approved" -> "success";case "rejected" -> "error";default -> "warning";});
        String link=b.letters.mailer().site()+"/"+role+"/kyc";
        b.letters.post("kyc-"+uid(),user_id,"ClimateWallah verification update",new Letters.Body(words+(comment.isEmpty()?"":"\n\n"+comment)+"\n\n"+link,
                html(words)+(comment.isEmpty()?"":html(comment))+"<p><a href='"+link+"'>"+link+"</a></p>"),true);
        return report(user_id);
    }

    /** Two braces are a place holder of the letter, so typed ones are parted. */
    static String html(String words) { return Letters.message(words.replace("{}","{ }")).html(); }

    /** After a change of role the same person is checked again for the new role. Accepted documents stay accepted. */
    static void restart(Billing b,String user,String role,String comment,Document entry) {
        b.db.getCollection("professional_kyc").updateOne(and(eq("_id",user),ne("role",role)),combine(set("role",role),set("status","changes_requested"),
                set("comment",comment),set("updated_at",now()),unset("form"),push("history",entry)));
    }

    /** The older approval must not skip a form that is waiting or was refused. */
    static void finished(Billing b,String user) {
        var record=b.db.getCollection("professional_kyc").find(eq("_id",user)).projection(new Document("status",1)).first();
        check(record==null || "approved".equals(record.get("status")),CONFLICT,"Check the verification form of this person first.");
    }
}

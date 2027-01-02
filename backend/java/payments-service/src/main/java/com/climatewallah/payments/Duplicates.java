package com.climatewallah.payments;

import java.util.*;
import com.mongodb.client.model.Projections;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.payments.Billing.*;
import static org.springframework.http.HttpStatus.*;

/**
 * One person holds one professional account. Details of another checked account are refused, similar details are shown to the
 * administrator. Details are compared after decryption, so no readable or hashed copy of a bank or PAN number is stored.
 */
@Component
@Profile("payments-preview")
final class Duplicates {
    private static final Map<String,String> SEALED=new LinkedHashMap<>();
    static {
        SEALED.put("pan","PAN");
        SEALED.put("account_number","bank account");
        SEALED.put("upi_id","UPI ID");
    }
    private final Billing b;

    Duplicates(Billing b) { this.b=b; }

    /** An unfinished form or a refused person cannot block the real owner of a number. */
    private record Other(Document user,Document record,boolean blocks) {}

    private List<Other> others(String id) {
        var records=new HashMap<String,Document>();
        for (var record:b.db.getCollection("professional_kyc").find().projection(projection("status details").append("_id",1))) records.put(record.getString("_id"),record);
        var out=new ArrayList<Other>();
        for (var user:b.users.find(and(in("role",KycFields.ROLES),ne("id",id),ne("is_demo",true)))
                .projection(Projections.fields(Projections.excludeId(),Projections.include("id","name","email","public_id","role","phone","active","reviewer_status","auditor_status","payout_profile.encrypted")))) {
            var record=records.getOrDefault(user.getString("id"),new Document());
            String status=record.get("status","");
            boolean used="approved".equals(user.get(user.getString("role")+"_status")) || Set.of("under_review","changes_requested","approved").contains(status);
            out.add(new Other(user,record,used && !Boolean.FALSE.equals(user.get("active"))));
        }
        return out;
    }

    private static String digits(Object phone) {
        String all=Objects.toString(phone,"").replaceAll("[^0-9]","");
        return all.length()>10?all.substring(all.length()-10):all;
    }

    private static boolean phone(String number,Other other) {
        String mine=digits(number);
        return mine.length()>=8 && (mine.equals(digits(other.user().get("phone"))) || mine.equals(digits(doc(other.record(),"details").get("phone"))));
    }

    /** One unreadable old record must not stop the check of the others. */
    private Document sealed(Document user) {
        if (!(doc(user,"payout_profile").get("encrypted") instanceof String token)) return new Document();
        try { return b.open("profile:"+user.get("id"),token); }
        catch (org.springframework.web.server.ResponseStatusException unreadable) { return new Document(); }
    }

    private static boolean same(Document mine,Document other,String key) {
        String value=mine.get(key,"");
        return !value.isEmpty() && value.equals(other.get(key,"")) && (!key.equals("account_number") || Objects.equals(mine.get("ifsc"),other.get("ifsc")));
    }

    void refusePhone(String id,String number) {
        check(others(id).stream().noneMatch(o -> o.blocks() && phone(number,o)),CONFLICT,"This mobile number is already used by another reviewer or auditor account.");
    }

    void refuseBank(String id,Document details) {
        for (var other:others(id)) if (other.blocks()) {
            var saved=sealed(other.user());
            SEALED.forEach((key,label) -> check(!same(details,saved,key),CONFLICT,"This "+label+" is already used by another reviewer or auditor account."));
        }
    }

    void refuse(Document user,Document details) {
        refusePhone(user.getString("id"),details.get("phone",""));
        refuseBank(user.getString("id"),sealed(user));
    }

    private static String mailbox(Object email) {
        String[] parts=Objects.toString(email,"").toLowerCase(Locale.ROOT).split("@");
        if (parts.length!=2) return "";
        String name=parts[0].replaceFirst("[+].*$","");
        return (Set.of("gmail.com","googlemail.com").contains(parts[1])?name.replace(".",""):name)+"@"+parts[1];
    }

    private static Document note(String text,Document user) { return new Document("text",text).append("account",pick(user,"id name email public_id role")); }

    /** Everything that another account has in common with this person. */
    List<Document> similar(Document user,Document record,List<Document> papers) {
        String id=user.getString("id");
        var out=new ArrayList<Document>();
        var details=doc(record,"details");
        var mine=sealed(user);
        var known=new HashMap<String,Document>();
        for (var other:others(id)) {
            known.put(other.user().getString("id"),other.user());
            var theirs=doc(other.record(),"details");
            var saved=sealed(other.user());
            SEALED.forEach((key,label) -> { if (same(mine,saved,key)) out.add(note("Same "+label,other.user())); });
            if (phone(details.get("phone",""),other)) out.add(note("Same mobile number",other.user()));
            if (!mailbox(user.get("email")).isEmpty() && mailbox(user.get("email")).equals(mailbox(other.user().get("email")))) out.add(note("Same mailbox with a different spelling",other.user()));
            if (!Kyc.plain(details.get("legal_name")).isEmpty() && Objects.equals(details.get("date_of_birth"),theirs.get("date_of_birth"))
                    && Kyc.plain(details.get("legal_name")).equals(Kyc.plain(theirs.get("legal_name")))) out.add(note("Same name and date of birth",other.user()));
        }
        // A client who reviews projects may have a conflict of interest. That is a question for the administrator, not an error.
        String number=digits(details.get("phone"));
        if (number.length()>=8) for (var client:b.users.find(and(eq("role","client"),regex("phone",String.join("[ ()-]*",number.split(""))+"$")))
                .projection(projection("id name email public_id role")).limit(5)) out.add(note("Same mobile number as a client",client));
        var files=b.db.getCollection("professional_kyc_documents");
        for (var paper:papers) {
            var same=new ArrayList<org.bson.conversions.Bson>(List.of(eq("sha256",paper.get("sha256"))));
            if (paper.get("number") instanceof String certificate) same.add(and(eq("document_type",paper.get("document_type")),eq("number",certificate)));
            if (paper.get("number_last4") instanceof String last) same.add(and(eq("identity_type",paper.get("identity_type")),eq("number_last4",last)));
            for (var match:files.find(and(ne("reviewer_id",id),or(same))).limit(5)) {
                var owner=known.get(match.getString("reviewer_id"));
                if (owner==null) continue;
                String what=Objects.equals(match.get("sha256"),paper.get("sha256"))?"Same file: ":paper.get("number")!=null?"Same certificate number: ":"Same last 4 characters of the ID: ";
                out.add(note(what+paper.get("label"),owner));
            }
        }
        return out;
    }
}

package com.climatewallah.payments;

import java.util.*;
import com.climatewallah.platform.web.Mailer;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.payments.Billing.*;
import static org.springframework.http.HttpStatus.*;

/**
 * The switch for codes sent to a mobile number. The SMS company makes and checks the code, so it never reaches this
 * application's database. It stays off until a full administrator stores the key of a company and switches it on.
 */
@Component
@Profile("payments-preview")
final class SmsCodes {
    private static final String ID="sms";
    private final Billing b;
    private final List<SmsProvider> companies;
    private final boolean fixture;
    private final org.springframework.core.env.Environment env;

    SmsCodes(Billing b,List<SmsProvider> companies,@Value("${cw.pay.fixture-port:0}") int fixture,org.springframework.core.env.Environment env) {
        this.b=b;
        this.companies=companies;
        this.fixture=fixture>0;
        this.env=env;
    }

    private Document settings() { return Objects.requireNonNullElseGet(b.settings.find(eq("id",ID)).first(),Document::new); }
    boolean on() { return yes(settings(),"enabled"); }

    private Optional<SmsProvider> company(Object id) { return companies.stream().filter(c -> c.id().equals(id)).findFirst(); }

    /** The values of one company are sealed together. Another company never receives them. */
    private Document values(Document s,SmsProvider company) {
        return company.id().equals(s.get("provider")) && s.get("encrypted") instanceof String token?b.open(ID,token):new Document();
    }

    Document view() {
        var s=settings();
        var list=new ArrayList<Document>();
        for (var company:companies) {
            var saved=values(s,company);
            list.add(new Document("id",company.id()).append("label",company.label()).append("settings",company.settings().stream().map(f ->
                    new Document("key",f.key()).append("label",f.label()).append("secret",f.secret()).append("saved",saved.get(f.key())!=null)
                            .append("value",f.secret()?null:saved.get(f.key()))).toList()));
        }
        return new Document("enabled",yes(s,"enabled")).append("provider",s.get("provider")).append("providers",list).append("updated_at",s.get("updated_at"));
    }

    Document save(Actor a,Document data) {
        var company=company(str(data,"provider",1,40));
        check(company.isPresent(),BAD_REQUEST,"Choose an SMS company from the list.");
        var old=settings();
        var values=values(old,company.get());
        var sent=Kyc.part(data,"values");
        boolean enabled=yes(data,"enabled"),changed=!company.get().id().equals(old.get("provider"));
        for (var field:company.get().settings()) {
            String value=str(sent,field.key(),0,256);
            check(value.isEmpty() || value.matches(field.pattern()),BAD_REQUEST,field.label()+" has a wrong format.");
            if (!value.isEmpty()) {
                changed|=!value.equals(values.get(field.key()));
                values.put(field.key(),value);
            }
            check(!enabled || values.get(field.key())!=null,BAD_REQUEST,"Save this value before switching mobile verification on: "+field.label()+".");
        }
        b.settings.updateOne(eq("id",ID),new Document("$set",new Document("enabled",enabled).append("provider",company.get().id())
                .append("encrypted",b.seal(ID,values)).append("updated_at",now()).append("updated_by",a.id())),new com.mongodb.client.model.UpdateOptions().upsert(true));
        b.log(a,"sms_settings_changed","settings",ID,"Mobile verification "+(enabled?"switched on":"switched off"),
                new Document("enabled",enabled).append("provider",company.get().id()).append("key_changed",changed));
        return view();
    }

    private SmsProvider ready(Document s,String phone) {
        check(yes(s,"enabled"),CONFLICT,"Mobile verification is switched off.");
        // Only listed numbers can receive a message, until CW_MAIL_AUDIENCE opens the release to everyone.
        check(fixture || Mailer.audience(env,"CW_SMS_PREVIEW_RECIPIENT",phone),SERVICE_UNAVAILABLE,"SMS is not available in this environment.");
        return company(s.get("provider")).orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(SERVICE_UNAVAILABLE));
    }

    void send(String phone) {
        var s=settings();
        var company=ready(s,phone);
        check(company.send(values(s,company),phone),BAD_GATEWAY,"The SMS could not be sent. Check the number and try again.");
    }
    boolean matches(String phone,String code) {
        var s=settings();
        var company=ready(s,phone);
        return company.matches(values(s,company),phone,code);
    }
}

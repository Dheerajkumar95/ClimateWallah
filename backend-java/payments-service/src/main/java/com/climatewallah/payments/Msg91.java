package com.climatewallah.payments;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static com.climatewallah.payments.Billing.*;
import static org.springframework.http.HttpStatus.*;

/** MSG91, version 5 of its OTP operations. */
@Component
@Profile("payments-preview")
final class Msg91 implements SmsProvider {
    private final String host;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    Msg91(@Value("${cw.pay.fixture-port:0}") int fixture) { host=fixture>0?"http://127.0.0.1:"+fixture:"https://api.msg91.com"; }

    public String id() { return "msg91"; }
    public String label() { return "MSG91"; }
    public List<Setting> settings() {
        return List.of(new Setting("auth_key","Authentication key","[A-Za-z0-9]{10,128}",true),new Setting("template_id","OTP template ID","[A-Za-z0-9]{6,64}",false));
    }

    /** MSG91 answers a wrong code and a refused request with status 200 and the type "error". */
    private boolean call(String path,Document settings,String phone,Map<String,String> values) {
        var query=new StringJoiner("&");
        var all=new LinkedHashMap<>(values);
        all.put("mobile",phone.substring(1));
        all.put("authkey",settings.getString("auth_key"));
        all.forEach((k,v) -> query.add(k+"="+URLEncoder.encode(v,StandardCharsets.UTF_8)));
        try {
            var answer=http.send(HttpRequest.newBuilder(URI.create(host+"/api/v5/"+path+"?"+query)).timeout(Duration.ofSeconds(12))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
            check(answer.statusCode()/100==2 && answer.body().length()<=65536,BAD_GATEWAY,"The SMS service did not answer. Please try again.");
            return "success".equals(Document.parse(answer.body()).get("type"));
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        } catch (java.io.IOException | org.bson.json.JsonParseException failure) {
            throw new ResponseStatusException(BAD_GATEWAY,"The SMS service did not answer. Please try again.");
        }
    }

    public boolean send(Document settings,String phone) {
        return call("otp",settings,phone,Map.of("template_id",settings.getString("template_id"),"otp_length","6","otp_expiry","5"));
    }
    public boolean matches(Document settings,String phone,String code) { return call("otp/verify",settings,phone,Map.of("otp",code)); }
}

package com.climatewallah.payments;

import java.util.*;
import java.time.*;
import java.math.*;
import java.io.*;
import jakarta.servlet.http.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;
import static com.climatewallah.payments.Billing.*;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

/** Preview only. A loopback fixture accepts synthetic keys. No live key is usable here. */
final class Gateway {
    /** The provider answered and did not carry out the request. After any other failure the result is unknown. */
    static final class Rejected extends ResponseStatusException {
        Rejected(){super(BAD_GATEWAY);}
    }
    private static final Set<Integer> REFUSALS=Set.of(400,401,403,404,422);
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final int port;
    boolean fixture(){return port>0;}
    /** A Razorpay test account. The owner enables it for one environment, and only test keys pass. */
    private static boolean sandbox(){return "true".equals(System.getenv("CW_PAY_ALLOW_RAZORPAY_SANDBOX"));}
    boolean transfers(){return fixture()||sandbox();}
    Gateway(int port){this.port=port;}
    static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static void verify(String key,byte[] body,String signature){
        check(key!=null&&!key.isBlank()&&signature!=null&&signature.matches("[a-fA-F0-9]{64}"),BAD_REQUEST);
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(bytes(key),"HmacSHA256"));
            check(MessageDigest.isEqual(mac.doFinal(body),HexFormat.of().parseHex(signature)),BAD_REQUEST);
        }catch(GeneralSecurityException e){throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
    }
    Document call(Document credentials,String path,Document data,String retry){
        String id=str(credentials,"key_id",1,128),secret=str(credentials,"key_secret",1,256);
        check(port>0?id.startsWith("rzp_test_fixture_"):id.startsWith("rzp_test_")&&sandbox(),SERVICE_UNAVAILABLE);
        String host=port>0?"http://127.0.0.1:"+port:"https://api.razorpay.com";
        var req=HttpRequest.newBuilder(URI.create(host+"/v1/"+path)).timeout(Duration.ofSeconds(12))
                .header("Authorization","Basic "+Base64.getEncoder().encodeToString(bytes(id+":"+secret)));
        if(data!=null)req.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(data.toJson()));
        if(retry!=null)req.header(path.equals("payouts")?"X-Payout-Idempotency":"X-Refund-Idempotency",retry);
        try{
            var res=http.send(req.build(),HttpResponse.BodyHandlers.ofInputStream());
            try(var in=res.body()){
                if(REFUSALS.contains(res.statusCode()))throw new Rejected();
                check(res.statusCode()/100==2,BAD_GATEWAY);
                byte[] body=in.readNBytes(262145);
                check(body.length<=262144,BAD_GATEWAY);
                return Document.parse(new String(body,StandardCharsets.UTF_8));
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
        catch(IOException|org.bson.json.JsonParseException e){throw new ResponseStatusException(BAD_GATEWAY);}
    }
}

package com.climatewallah.identity;

import com.climatewallah.platform.web.Mailer;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

interface OtpDelivery {
    void send(String recipient,String code,String purpose);
}

@Component
final class SmtpOtpDelivery implements OtpDelivery {
    private final Environment env;

    SmtpOtpDelivery(Environment env) { this.env=env; }

    public void send(String recipient,String code,String purpose) {
        // Isolated identity rehearsals must never email arbitrary live recipients.
        if (!Mailer.listed(env.getProperty("CW_OTP_PREVIEW_RECIPIENT",""),recipient)) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        try {
            String title=purpose.equals("reset")?"Reset your password":"Verify your email";
            new Mailer(env).send(new Mailer.Letter(null,recipient,"ClimateWallah | "+title,title+". Your code is "+code+". It expires in five minutes. Do not share this code.",
                    "<div style='font-family:Arial,sans-serif;background:#f4f7f5;padding:24px;color:#163b32'>"
                    +"<div style='background:white;max-width:480px;margin:auto;padding:32px;border-radius:18px'>"
                    +"<b>ClimateWallah</b><h2>"+title+"</h2><p>Enter this code in the window where you requested it.</p>"
                    +"<div style='background:#eaf5ef;text-align:center;font-size:30px;letter-spacing:6px;padding:18px'>"+code+"</div>"
                    +"<p>It expires in five minutes. Never share this code.</p><small>If you did not request this, ignore this email.</small></div></div>",List.of()));
        } catch (Exception unavailable) { throw new ResponseStatusException(SERVICE_UNAVAILABLE); }
    }
}
